package io.relay.app.e2e

import android.content.res.Configuration
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.MainActivity
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.ErrorCode
import io.relay.app.core.PcPath
import io.relay.app.core.QrPayload
import io.relay.app.core.WarningCode
import io.relay.app.core.WgParams
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.WifiDirectLink
import io.relay.app.net.lan.OwnHelper
import io.relay.app.service.AppLanguage
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.ConnectionRepository.LiveTelemetry
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.WindowsInstaller
import io.relay.app.ui.HomeCard
import io.relay.app.ui.MainViewModel
import io.relay.app.ui.Page
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.Locale

/**
 * Every screen, in both languages and both themes, on a small and a large phone, and again with
 * text at twice its size. The pictures are for a person to look at. What a person would miss in
 * three hundred of them is asserted: text that is cut off, a word broken in two, something that
 * runs off the side, a control too small to press or without a name, the wrong language.
 *
 * The states are put into [ConnectionRepository] by hand, so that the rare ones are drawn too;
 * that they come about is what the other tests are for. It has an emulator of its own, because it
 * changes the size of the screen.
 */
@RunWith(Parameterized::class)
class ScreensTest(private val look: Look) {

    data class Look(val language: String, val theme: String, val large: Boolean, val text: Float = 1f, val onItsSide: Boolean = false) {
        override fun toString() =
            "$language-$theme-" + (if (onItsSide) "side" else if (large) "large" else "small") + if (text > 1f) "-text${(text * 100).toInt()}" else ""
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun looks(): List<Look> {
            val huge = listOf("en", "fa").flatMap { l -> listOf(false, true).map { Look(l, if (it) "light" else "dark", it, 2f) } }
            // Android 11 is where Relay keeps the language itself; the drawing is the same.
            if (Build.VERSION.SDK_INT < 33) return listOf(Look("fa", "dark", false), Look("en", "light", true)) + huge.take(3)
            return listOf("en", "fa").flatMap { l ->
                listOf("light", "dark").flatMap { t -> listOf(false, true).map { Look(l, t, it) } }
            } + huge + listOf(Look("en", "dark", true, 2f, onItsSide = true), Look("fa", "light", true, onItsSide = true))
        }
    }

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val asking = CoroutineScope(Dispatchers.IO)
    private val problems = linkedSetOf<String>()
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var model: MainViewModel
    private lateinit var activity: MainActivity
    private var shots = 0

    @Before
    fun setUp() {
        idle()
        context.getSharedPreferences("relay", 0).edit().clear().commit()
        ConnectionRepository.trustedDevices.clear()
        shell("wm size " + if (look.onItsSide) "2280x1080" else if (look.large) "1080x2280" else "720x1280")
        shell("wm density " + if (look.large) "420" else "360")
        shell("settings put system font_scale ${look.text}")
        Settings(context).themeMode = look.theme
        AppLanguage.set(context, look.language)
    }

    @After
    fun tearDown() {
        asking.cancel()
        scenario?.close()
        idle()
        context.getSharedPreferences("relay", 0).edit().clear().commit()
        ConnectionRepository.trustedDevices.clear()
        AppLanguage.set(context, AppLanguage.SYSTEM)
        shell("settings put system font_scale 1.0")
        // The system applies it later. If the next look asks for its own size before this one
        // has landed, the late 1.0 can win, and that look then opens with ordinary text.
        val deadline = System.currentTimeMillis() + 10_000
        while (context.resources.configuration.fontScale != 1f && System.currentTimeMillis() < deadline) Thread.sleep(100)
        shell("wm density reset")
        shell("wm size reset")
        shell("dumpsys deviceidle whitelist -${context.packageName}")
    }

    @Test
    fun everyScreen() {
        firstRun()
        home()
        // The other screens are one column that scrolls, however high the phone is.
        if (!look.onItsSide) {
            questions()
            settings()
        }
        assertEquals("What is wrong on the screens of $look", "", problems.joinToString("\n"))
    }

    // --- the screens ------------------------------------------------------------------------

    private fun firstRun() {
        shell("dumpsys deviceidle whitelist -${context.packageName}")
        open(onboarded = false)
        shoot("first-run")
    }

    private fun home() {
        open()
        shoot("home-battery")
        shell("dumpsys deviceidle whitelist +${context.packageName}")
        compose.runOnUiThread { model.refreshBatteryExempt() }
        shoot("home")

        ConnectionRepository.dispatch("start") { ConnectionState.Preparing }
        shoot("home-preparing")

        val vpn = report(vpnActive = true, inside = true)
        val locked = vpn.copy(lockdown = VpnLockdown.State.ON, finding = VpnPreFlight.Finding.LOCKDOWN_BLOCKING_LAN)
        waiting(LiveTelemetry())
        ConnectionRepository.setWarning(WarningCode.NO_VPN_ACTIVE, true)
        shoot("home-waiting-no-vpn")
        waiting(LiveTelemetry(path = PcPath.NONE), locked)
        shoot("home-waiting-lockdown")
        waiting(LiveTelemetry(path = PcPath.NONE), vpn)
        shoot("home-waiting-vpn-blocks")
        waiting(LiveTelemetry(path = PcPath.VPN_MAY_BLOCK), vpn)
        shoot("home-waiting-may-block")
        ConnectionRepository.setWarning(WarningCode.PC_GOT_NO_REPLY, true)
        shoot("home-waiting-no-reply")
        waiting(LiveTelemetry(), report(vpnActive = true, inside = false, VpnPreFlight.Finding.RELAY_OUTSIDE_VPN))
        shoot("home-waiting-outside-vpn")
        waiting(LiveTelemetry(path = PcPath.CABLE_ONLY), vpn)
        shoot("home-waiting-cable-only")
        val group = WifiDirectLink.Group("DIRECT-7k-Relay", "h4Xq82Lm")
        waiting(LiveTelemetry(wifiDirect = WifiDirectLink.State.Active(group)))
        shoot("home-waiting-wifi-direct")
        ConnectionRepository.annotateReconnecting(true)
        shoot("home-waiting-reconnecting")

        connected()
        shoot("home-connected-no-speed")
        // The second reading is what makes a speed.
        Thread.sleep(300)
        ConnectionRepository.dispatch("clientCountChanged") {
            (it as ConnectionState.Connected).copy(bytesUp = it.bytesUp + 94_000, bytesDown = it.bytesDown + 1_260_000)
        }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(perSecond(R.string.traffic_mb))).fetchSemanticsNodes().isNotEmpty() }
        shoot("home-connected")
        // The counters stand still now, and a quiet PC must not keep its last speed.
        val fell = runCatching {
            compose.waitUntil(20_000) { compose.onAllNodes(hasText(perSecond(R.string.traffic_mb))).fetchSemanticsNodes().isEmpty() }
        }
        if (fell.isFailure) problems += "home-connected: a quiet PC keeps its last speed"
        press(R.string.connected_show_code)
        waitForCode()
        shoot("home-connected-code")
        connected(TRAFFIC.copy(quotaUsedBytes = 2_147_483_648, quotaLimitBytes = 2_147_483_648, quotaExceeded = true))
        shoot("home-connected-limit-reached")
        connected()
        ConnectionRepository.annotateReconnecting(true)
        shoot("home-connected-reconnecting")

        for (code in listOf(ErrorCode.HOTSPOT_OFF, ErrorCode.ONLY_VPN, ErrorCode.WG_START_FAILED)) {
            idle()
            ConnectionRepository.dispatch("start") { ConnectionState.Preparing }
            ConnectionRepository.dispatch("failure") { ConnectionState.Error(code) }
            shoot("home-error-${code.name.lowercase().replace('_', '-')}")
        }
        idle()
    }

    private fun questions() {
        val gate = ConnectionRepository.clientGate
        // The last look's answers: they are kept a moment after its questions are gone.
        gate.reset()
        for (key in listOf(null, ByteArray(65) { 4 })) {
            val address = if (key == null) "192.168.43.20" else "192.168.43.21"
            asking.launch { gate.authorize(address, "LAPTOP-7Q2", key) }
            compose.waitUntil(5_000) { gate.pending.value?.address == address }
            shoot(if (key == null) "ask-pc" else "ask-pc-always")
            gate.resolve(address, allowed = false)
            compose.waitUntil(5_000) { gate.pending.value == null }
        }

        OwnHelper.sharing = object : OwnHelper.Sharing {
            override fun wantsHelper() = true
            override fun place() = "192.168.43.1" to 51820
            override fun helped() = false
        }
        asking.launch { OwnHelper.ask("LAPTOP-7Q2", null, { OwnHelper.Consent.UNASKED }, {}) }
        compose.waitUntil(5_000) { OwnHelper.question.value != null }
        shoot("ask-helper")
        OwnHelper.answer(OwnHelper.question.value, false)
        compose.waitUntil(5_000) { OwnHelper.question.value == null }
        OwnHelper.sharing = null
    }

    private fun settings() {
        compose.onNodeWithContentDescription(text(R.string.settings)).let {
            // With large text the header scrolls with the rest, and otherwise it stays.
            runCatching { it.performScrollTo() }
            it.performClick()
        }
        shoot("settings", Page.SETTINGS)

        page(Page.GENERAL)
        press(R.string.setup_title)
        shoot("settings-setup", Page.SETUP)
        back()
        back()

        // Asked for by its first line, and it follows what the phone does.
        page(Page.CHECK)
        connected()
        shoot("settings-check-connected", Page.CHECK)
        ConnectionRepository.annotateReconnecting(true)
        shoot("settings-check-reconnecting", Page.CHECK)
        waiting(LiveTelemetry(path = PcPath.NONE))
        shoot("settings-check-blocked", Page.CHECK)
        idle()
        back()

        page(Page.CONNECTION)
        press(R.string.windows_title)
        shoot("settings-windows", Page.WINDOWS)
        // The installer an earlier run kept is offered again, once a PC could come for it.
        val kept = java.io.File(activity.noBackupFilesDir, "windows").apply { mkdirs() }
        java.io.File(kept, "Relay-Setup-x64.exe").writeText("not really one")
        java.io.File(kept, "about").writeText("2.15.0\n" + sha256("not really one"))
        WindowsInstaller.recall(activity)
        compose.waitUntil(5_000) { WindowsInstaller.offer() != null }
        shoot("settings-windows-kept", Page.WINDOWS)
        waiting(LiveTelemetry())
        shoot("settings-windows-sharing", Page.WINDOWS)
        idle()
        press(R.string.windows_delete)
        if (WindowsInstaller.offer() != null) problems += "settings-windows: a deleted installer is still offered"
        back()
        connected()
        shoot("settings-connection-sharing", Page.CONNECTION)
        press(R.string.setting_reset_page)
        shoot("ask-reset")
        press(R.string.phone_start_cancel)
        idle()
        back()

        page(Page.PRIVACY)
        compose.runOnUiThread {
            ConnectionRepository.trustedDevices.add(ByteArray(65) { it.toByte() }, "LAPTOP-7Q2")
            ConnectionRepository.trustedDevices.add(ByteArray(65) { (it * 3).toByte() }, null)
            model.setDohUrl("https://dns.example/dns-query")
        }
        shoot("settings-privacy-used", Page.PRIVACY)
        back()

        page(Page.LIMITS)
        back()

        page(Page.EXPERT)
        back()
        compose.runOnUiThread {
            model.setUpstreamProxy("127.0.0.1")
            model.setCustomDns("8.8.8")
            model.setDohUrl("https:/dns")
            model.setIcmpRelay(true)
            check(model.addInboundForwardRule("tcp:8080->10.13.37.2:80")) { "not a rule" }
        }
        page(Page.EXPERT, "settings-expert-used")
        back()

        LocalLog.info(LocalLog.Area.SERVICE, "Sharing started")
        LocalLog.warn(LocalLog.Area.SERVICE, "The PC got no reply")
        LocalLog.error(LocalLog.Area.SERVICE, "The endpoint did not start")
        connected()
        page(Page.HELP)
        press(R.string.monitor_toggle_show)
        shoot("settings-details", Page.DETAILS)
        idle()
        ConnectionRepository.setTelemetry(LiveTelemetry())
        shoot("settings-details-empty", Page.DETAILS)
        back()
        back()

        // VPN help, last: it is the one that follows what happens.
        ConnectionRepository.setPreFlight(report(vpnActive = false, inside = false, VpnPreFlight.Finding.NO_VPN))
        page(Page.VPN)
        val vpn = report(vpnActive = true, inside = true)
        waiting(LiveTelemetry(path = PcPath.NONE), vpn.copy(lockdown = VpnLockdown.State.ON))
        compose.runOnUiThread { model.setAdbBridgeEnabled(false) }
        shoot("settings-vpn-blocks", Page.VPN)
        // One step is open at a time, so each has its own picture.
        for ((title, name) in listOf(
            R.string.vpn_step_cable_title to "cable", R.string.vpn_step_phone_title to "phone", R.string.vpn_step_shizuku_title to "shizuku",
        )) {
            press(title)
            // The step that closed stood above it, and must not take it off the screen.
            if (runCatching { compose.onAllNodes(hasText(text(title)) and hasClickAction()).onFirst().assertIsDisplayed() }.isFailure) problems += "settings-vpn-step-$name: its title is not on the screen"
            shoot("settings-vpn-step-$name", Page.VPN)
            val lan = compose.onAllNodes(hasText(text(R.string.vpn_step_lan_body))).fetchSemanticsNodes()
            if (lan.isNotEmpty()) problems += "settings-vpn-step-$name: two steps are open"
        }
        connected(TRAFFIC.copy(path = PcPath.HELPER, lanHelper = true, ownHelper = true), vpn)
        shoot("settings-vpn-connected", Page.VPN)
        waiting(LiveTelemetry(), report(vpnActive = true, inside = false, VpnPreFlight.Finding.RELAY_OUTSIDE_VPN))
        shoot("settings-vpn-outside", Page.VPN)
        back()
        // A paired phone is one that has the key. Nothing reads what is in it here.
        val key = java.io.File(activity.noBackupFilesDir, "local-adb.key").apply { writeText("a key") }
        try {
            compose.runOnUiThread { model.setOwnHelper(io.relay.app.net.lan.OwnHelper.Consent.ALLOWED) }
            page(Page.VPN, "settings-vpn-paired")
            waiting(LiveTelemetry(path = PcPath.NONE), vpn.copy(lockdown = VpnLockdown.State.ON))
            press(R.string.vpn_step_phone_title)
            shoot("settings-vpn-step-phone-paired", Page.VPN)
        } finally {
            key.delete()
            compose.runOnUiThread { model.setOwnHelper(io.relay.app.net.lan.OwnHelper.Consent.UNASKED) }
        }
        idle()
    }

    // --- getting there ----------------------------------------------------------------------

    private fun open(onboarded: Boolean = true) {
        scenario?.close()
        Settings(context).onboarded = onboarded
        ConnectionRepository.setPreFlight(null)
        val now = ActivityScenario.launch(MainActivity::class.java)
        scenario = now
        // On its side the phone may keep some of the width for its own bar.
        val width = if (look.onItsSide) "wide" else if (look.large) "411dp" else "320dp"
        // The language and the size arrive one after the other, and each draws the screen again.
        val wanted = "${look.language} $width x${look.text}"
        val deadline = System.currentTimeMillis() + 20_000
        var found: String
        var again = System.currentTimeMillis() + 5_000
        do {
            Thread.sleep(200)
            now.onActivity { activity = it }
            val here = activity.resources.configuration
            val wide = if (look.onItsSide && here.screenWidthDp > 700) "wide" else "${here.screenWidthDp}dp"
            found = "${here.locales[0].language} $wide x${here.fontScale}"
            // Seen on API 34: the phone stayed at x1.0 with x2.0 asked for, right after the
            // test before had put 1.0 back. Writing the same value again tells nobody, so
            // another one goes in between.
            if (here.fontScale != look.text && System.currentTimeMillis() > again) {
                shell("settings put system font_scale 1.15")
                Thread.sleep(500)
                shell("settings put system font_scale ${look.text}")
                again = System.currentTimeMillis() + 5_000
            }
        } while (found != wanted && System.currentTimeMillis() < deadline)
        assertEquals("the phone this is meant to be", wanted, found)
        model = ViewModelProvider(activity)[MainViewModel::class.java]
        // The watch over the VPN looks once and then only speaks of a change, so what is put
        // there after its first look stays.
        if (onboarded) compose.waitUntil(15_000) { ConnectionRepository.preFlight.value != null }
        compose.waitForIdle()
    }

    private fun page(page: Page, name: String = "settings-${page.name.lowercase()}") {
        press(page.title)
        shoot(name, page)
    }

    private fun press(text: Int) {
        compose.waitForIdle()
        val node = compose.onAllNodes(hasText(text(text)) and hasClickAction()).onFirst()
        // A dialog does not scroll.
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun back() {
        // On a small screen with large text the top of the page scrolls away with the rest.
        compose.onNodeWithContentDescription(text(R.string.settings_back)).let {
            runCatching { it.performScrollTo() }
            it.performClick()
        }
        compose.waitForIdle()
    }

    private fun text(id: Int) = activity.getString(id)

    private fun sha256(text: String) = io.relay.app.core.UpdateDownload.sha256(text.byteInputStream())

    /** What stands under a speed. */
    private fun perSecond(unit: Int) = activity.getString(R.string.traffic_rate, activity.getString(unit, "")).trim()

    private fun idle() {
        ConnectionRepository.dispatch("stop") { ConnectionState.Idle }
        ConnectionRepository.dispatch("dismiss") { ConnectionState.Idle }
        ConnectionRepository.setTelemetry(LiveTelemetry())
        ConnectionRepository.clearWarnings()
    }

    private fun waiting(telemetry: LiveTelemetry, vpn: VpnPreFlight.Report? = null) {
        idle()
        ConnectionRepository.dispatch("start") { ConnectionState.Preparing }
        ConnectionRepository.dispatch("ready") { ConnectionState.Advertising(PAYLOAD, "7KQ2-M9XA", "42") }
        ConnectionRepository.setTelemetry(telemetry)
        if (vpn != null) {
            ConnectionRepository.setPreFlight(vpn)
            // The phone under test has no VPN, and says so every two seconds.
            compose.waitForIdle()
            compose.runOnUiThread { model.closeCard(HomeCard.NO_VPN) }
        }
        // A build of the tests always finds a newer release. It has its picture before sharing starts.
        compose.runOnUiThread { model.closeCard(HomeCard.UPDATE) }
        compose.waitForIdle()
        if (compose.onAllNodesWithContentDescription(text(R.string.settings_back)).fetchSemanticsNodes().isEmpty()) waitForCode()
    }

    private fun connected(telemetry: LiveTelemetry = TRAFFIC, vpn: VpnPreFlight.Report = report(vpnActive = true, inside = true)) {
        waiting(telemetry, vpn)
        ConnectionRepository.dispatch("clientConnected") {
            ConnectionState.Connected(PAYLOAD, "7KQ2-M9XA", "42", clientCount = 2, bytesUp = 48_300_000, bytesDown = 1_260_000_000)
        }
        compose.waitForIdle()
    }

    private fun waitForCode() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription(text(R.string.qr_content_description)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun report(
        vpnActive: Boolean,
        inside: Boolean,
        finding: VpnPreFlight.Finding = VpnPreFlight.Finding.RELAY_IN_VPN_OK,
    ) = VpnPreFlight.Report(vpnActive, inside, VpnLockdown.State.UNKNOWN, null, finding)

    // --- looking ----------------------------------------------------------------------------

    /** Photographs the whole of what is there, a screenful at a time, and checks it. */
    private fun shoot(name: String, page: Page? = null) {
        compose.waitForIdle()
        // From the top: a page that changed under the test is where it was scrolled to.
        scroller()?.let { scroll(it, -it.config[SemanticsProperties.VerticalScrollAxisRange].value()) }
        inspect(name, page)
        var part = 1
        shots++
        photograph("$name-$part")
        while (part < 9) {
            val node = scroller() ?: break
            val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
            if (range.value() >= range.maxValue() - 1f) break
            scroll(node, node.size.height * 0.85f)
            photograph("$name-${++part}")
        }
    }

    private fun photograph(name: String) {
        // Compose is done before the phone has drawn it, and the picture is of what is drawn.
        runCatching { instrumentation.uiAutomation.waitForIdle(100, 3_000) }
        Thread.sleep(100)
        uncover(name)
        DeviceEvidence.shot("$look-%02d-$name".format(Locale.ROOT, shots))
    }

    /**
     * The emulator's launcher sometimes hangs, and Android says so on top of Relay: every check here
     * passed, and a thousand pictures showed that message. It is closed, unless it is about Relay.
     */
    private fun uncover(name: String) {
        repeat(10) {
            val top = instrumentation.uiAutomation.rootInActiveWindow ?: return
            if (top.packageName == context.packageName) return
            val title = top.findAccessibilityNodeInfosByViewId("android:id/alertTitle").firstOrNull()?.text?.toString().orEmpty()
            if (title.contains("Relay") || title.contains("رله")) {
                problems += "$name: Android says \"$title\""
                return
            }
            top.findAccessibilityNodeInfosByViewId("android:id/aerr_close").firstOrNull()
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Thread.sleep(500)
        }
        problems += "$name: ${instrumentation.uiAutomation.rootInActiveWindow?.packageName} is on top of Relay"
    }

    /** What scrolls: a question's own text, or else the tallest, because the activity log scrolls inside a page. */
    private fun scroller(): SemanticsNode? {
        val scrolls = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        return compose.onAllNodes(scrolls and hasAnyAncestor(isDialog())).fetchSemanticsNodes(atLeastOneRootRequired = false).firstOrNull()
            ?: compose.onAllNodes(scrolls).fetchSemanticsNodes(atLeastOneRootRequired = false).maxByOrNull { it.size.height }
    }

    private fun scroll(node: SemanticsNode, by: Float) {
        compose.runOnUiThread { node.config[SemanticsActions.ScrollBy].action!!.invoke(0f, by) }
        compose.waitForIdle()
    }

    private fun inspect(name: String, page: Page?) {
        fun wrong(what: String) { problems += "$name: $what" }

        val words = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(look.language)) }
        if (page != null) {
            val title = context.createConfigurationContext(words).getString(page.title)
            val shown = compose.onAllNodes(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            if (shown.fetchSemanticsNodes().isEmpty()) wrong("the heading is not \"$title\"")
        }
        val rtl = activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        if (rtl != (look.language == "fa")) wrong("runs in the wrong direction")

        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
        compose.runOnUiThread {
            texts.forEach { node ->
                val laid = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(laid)
                laid.firstOrNull()?.let { result -> textFault(node, result)?.let(::wrong) }
            }
        }
        // What is drawn in place of text, or takes a press.
        val px = activity.resources.displayMetrics.density
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { node ->
            val said = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() +
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
            if (said.isBlank()) wrong("a control at ${node.boundsInRoot} has no name")
            val touch: Rect = node.touchBoundsInRoot
            val high = maxOf(node.size.height.toFloat(), touch.height) / px
            val wide = maxOf(node.size.width.toFloat(), touch.width) / px
            // Half a dp is lost to rounding on some densities.
            if (high < 47.5f || wide < 47.5f) wrong("\"$said\" is ${wide.toInt()}x${high.toInt()}dp")
        }
    }

    private fun textFault(node: SemanticsNode, result: TextLayoutResult): String? {
        val text = result.layoutInput.text.text
        // What someone types scrolls inside its field.
        if (text.isBlank() || SemanticsProperties.EditableText in node.config) return null
        val screen = activity.window.decorView.width
        val left = node.positionInRoot.x
        val broken = (0 until result.lineCount - 1).map { result.getLineEnd(it) }
            .firstOrNull { text[it - 1].isLetter() && text[it].isLetter() }
        // Not hasVisualOverflow: asked for this way, Compose sets it for text that is whole.
        val lines = 0 until result.lineCount
        val cut = result.multiParagraph.height > node.size.height + 1f || result.multiParagraph.didExceedMaxLines ||
            lines.any { result.isLineEllipsized(it) || result.getLineRight(it) - result.getLineLeft(it) > node.size.width + 1f }
        return when {
            cut -> "\"$text\" is cut off"
            left < -1f || left + node.size.width > screen + 1f -> "\"$text\" runs off the side"
            // Addresses and rules have no spaces to break at.
            broken != null && result.layoutInput.style.fontFamily != FontFamily.Monospace -> "\"$text\" breaks inside a word"
            else -> null
        }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }
}

private fun key(fill: Int) = Base64.encodeToString(ByteArray(32) { fill.toByte() }, Base64.NO_WRAP)

private val PAYLOAD = QrPayload(
    v = 1,
    mode = QrPayload.MODE_WIREGUARD,
    host = "192.168.43.1",
    port = 51820,
    name = "Pixel",
    wg = WgParams(
        serverPublicKey = key(7),
        clientPrivateKey = key(9),
        allowedIps = "0.0.0.0/0, ::/0",
        endpointPort = 51820,
        dns = "1.1.1.1",
        clientAddress = "10.13.37.2/32",
    ),
)

private val TRAFFIC = LiveTelemetry(
    peers = listOf(
        ConnectionRepository.PeerSummary(key(3), "192.168.43.20:51123", 1, 48_300_000, 1_260_000_000),
        ConnectionRepository.PeerSummary(key(5), "", 0, 0, 0),
    ),
    flows = listOf(
        ConnectionRepository.FlowSummary(1, "tcp", "10.13.37.2:50112", "142.250.74.46:443", 21_000, 5_400_000),
        ConnectionRepository.FlowSummary(2, "udp", "10.13.37.2:50113", "[2a00:1450:4001:82f::200e]:443", 4_000, 88_000),
    ),
)

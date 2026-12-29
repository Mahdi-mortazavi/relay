package io.relay.app.e2e

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.MainActivity
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.net.lan.OwnHelper
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.SharingService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Holds a sharing session with the LAN helper turned on or off (ADR-0013), while
 * `.github/scripts/shizuku-e2e.sh` plays the PC from outside the phone. The VPN,
 * the Shizuku server and the verdict are all the script's; this is the person
 * who turned the setting, pressed Start and taps Allow.
 */
@HostHarness
@RunWith(AndroidJUnit4::class)
class LanHelperSessionTest {

    @get:Rule(order = 0)
    val skipOnboarding = SkipOnboarding()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val helper = InstrumentationRegistry.getArguments().getString("helper").orEmpty()

    /** Shizuku's, which has to be there from the start. */
    private val wanted = helper == "true"

    /** What the person has said about Relay's own before this session (ADR-0017). */
    private val consent = when (helper) {
        // "own-absent": allowed as well, on a phone where nothing has started it.
        // "own-later": allowed, and the VPN comes up once the PC is connected.
        "own-allowed", "own-absent", "own-later" -> OwnHelper.Consent.ALLOWED
        // "own-cut": turned off, and the VPN comes up once the PC is connected.
        "own-denied", "own-cut" -> OwnHelper.Consent.DENIED
        else -> OwnHelper.Consent.UNASKED
    }

    @After
    fun tearDown() {
        Settings(compose.activity).lanHelper = false
        runCatching { SharingService.stop(compose.activity) }
        val deadline = System.currentTimeMillis() + 10_000
        while (ConnectionRepository.state.value !is ConnectionState.Idle && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
        }
        // The goodbye and the helper's own end are queued behind the state change.
        Thread.sleep(1_000)
    }

    @Test
    fun holdsASessionForThePcOutside() {
        val ready = File(DeviceEvidence.directory, "ready").apply { delete() }
        val done = File(DeviceEvidence.directory, "host-done").apply { delete() }
        Settings(compose.activity).lanHelper = wanted
        Settings(compose.activity).ownHelper = consent
        SharingService.start(compose.activity)

        var used: Boolean? = null
        val deadline = System.currentTimeMillis() + 180_000
        while (!done.exists() && System.currentTimeMillis() < deadline) {
            val state = ConnectionRepository.state.value
            if (state is ConnectionState.Error) throw AssertionError("sharing failed with ${state.code}")
            // The telemetry is a second behind the state, and says which it is.
            if (used == null && state is ConnectionState.Advertising) {
                Thread.sleep(2_500)
                // Relay's own is called again and again, so it may be a little later.
                val patience = System.currentTimeMillis() + 15_000
                while ((helper == "own-allowed" && !ConnectionRepository.telemetry.value.ownHelper ||
                        wanted && !ConnectionRepository.telemetry.value.lanHelper) &&
                    System.currentTimeMillis() < patience
                ) Thread.sleep(200)
                val running = ConnectionRepository.telemetry.value.lanHelper
                ready.writeText("${state.payload.host} helper=$running")
                File(DeviceEvidence.directory, "lan-helper-log.txt")
                    .appendText(LocalLog.entries.value.joinToString("\n", postfix = "\n\n") { it.toString() })
                used = running
            }
            ConnectionRepository.clientGate.pending.value?.let {
                DeviceEvidence.note("LAN helper $wanted: ${it.address} asked to pair; allowing")
                ConnectionRepository.clientGate.resolve(it.address, allowed = true)
            }
            OwnHelper.question.value?.let {
                assertEquals("a question nobody should be asked", "own-ask", helper)
                DeviceEvidence.note("${it.pc} asked to start Relay's helper; allowing")
                // On the screen, as the person sees it.
                compose.waitForIdle()
                compose.onNodeWithText(compose.activity.getString(R.string.helper_ask_title)).assertIsDisplayed()
                DeviceEvidence.screenshot("helper-question")
                // The battery card behind it has an "Allow" of its own.
                compose.onNode(hasText(compose.activity.getString(R.string.approve_allow)) and hasAnyAncestor(isDialog())).performClick()
                compose.waitForIdle()
            }
            Thread.sleep(50)
        }
        // What the phone's end knew while the PC was there: a PC that got no answer cannot say why.
        val seen = ConnectionRepository.telemetry.value
        File(DeviceEvidence.directory, "session-ends.txt").appendText(
            "helper=$helper state=${ConnectionRepository.state.value::class.simpleName}\n" +
                "peers=${seen.peers}\nflows=${seen.flows}\n" +
                LocalLog.entries.value.joinToString("\n", postfix = "\n\n") { it.toString() },
        )
        assertEquals("the helper runs exactly when it was asked for", wanted || helper == "own-allowed", used)
        val said = LocalLog.entries.value.map { it.message }
        if (wanted || helper == "own-allowed") {
            // The helper takes seconds on many a phone, and the person waits for the code.
            val code = said.indexOf("Pairing code issued")
            assertTrue("the code waited for the helper: $said", code >= 0 && code < said.indexOf("LAN helper carries the PC's packets"))
        }
        if (helper == "own-cut") {
            assertTrue("a PC the VPN has cut off still counts as connected", ConnectionRepository.state.value is ConnectionState.Advertising)
            assertTrue("$said", "The VPN on this phone keeps the connected PC out" in said)
        }
        if (helper == "own-ask") {
            assertEquals("the answer is kept", OwnHelper.Consent.ALLOWED, Settings(compose.activity).ownHelper)
        }
    }
}

package io.relay.app.e2e

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.MainActivity
import io.relay.app.core.ConnectionState
import io.relay.app.net.lan.OwnHelper
import io.relay.app.service.AppLanguage
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.Settings
import io.relay.app.service.SharingNotification
import io.relay.app.service.SharingService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Changing Relay's language while a PC may be connected, and an update over an older Relay's
 * settings. The words are spelled out here: taken from the resources they would agree with
 * whatever is on the screen.
 */
@RunWith(AndroidJUnit4::class)
class LanguageTest {

    @get:Rule(order = 0)
    val skipOnboarding = SkipOnboarding()

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = context.getSharedPreferences("relay", Context.MODE_PRIVATE)
    private var before: Map<String, *> = emptyMap<String, Any>()

    @Before
    fun keep() {
        before = preferences.all
        AppLanguage.set(context, AppLanguage.ENGLISH)
    }

    @After
    fun putBack() {
        runCatching { SharingService.stop(context) }
        AppLanguage.set(context, AppLanguage.SYSTEM)
        restore(before)
    }

    @Test
    fun aNewLanguageLeavesTheSessionAlone() {
        ActivityScenario.launch(MainActivity::class.java).use {
            press("Start Sharing")
            compose.waitUntil(30_000) { ConnectionRepository.state.value is ConnectionState.Advertising }
            val session = ConnectionRepository.state.value
            compose.waitUntil(10_000) { "Sharing is on" in notice() }

            compose.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
            press("General")
            settle()
            press("فارسی")

            // The same page, now in Persian, and the notice with it.
            compose.waitUntil(20_000) { shown("زبان") }
            assertTrue("English is still on the page", !shown("Language"))
            compose.waitUntil(10_000) { notice().any { it in 'آ'..'ی' } }
            assertEquals("the session a PC is connected to", session, ConnectionRepository.state.value)
            DeviceEvidence.note("The language changed while sharing; the notice says: ${notice()}")

            settle()
            press("English")
            compose.waitUntil(20_000) { shown("Language") }
            compose.waitUntil(10_000) { "Sharing is on" in notice() }
            assertEquals("the session a PC is connected to", session, ConnectionRepository.state.value)
        }
    }

    /** Written the way Relay 2.13.1 wrote them, with the option that is gone. */
    @Test
    fun theSettingsOfAnOlderRelayAreKept() {
        preferences.edit().clear()
            .putBoolean("onboarded", true)
            .putString("theme_mode", "light")
            .putString("upstream_proxy", "127.0.0.1:10808")
            .putBoolean("automatic_route", false)
            .putString("custom_dns", "8.8.8.8")
            .putString("doh_url", "https://dns.quad9.net/dns-query")
            .putBoolean("icmp_relay", true)
            .putInt("up_limit_kbps", 512)
            .putInt("down_limit_kbps", 4096)
            .putInt("quota_mb", 2048)
            .putString("inbound_forwards", "tcp:8080->10.13.37.2:80")
            .putBoolean("adb_bridge_enabled", false)
            .putBoolean("lan_helper", true)
            .putBoolean("tether_ttl65", true)
            .commit()
        val settings = Settings(context)
        // Opening Relay is what an update does first, and what could write a default over a choice.
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
            press("Expert")
            compose.waitForIdle()
        }
        assertEquals(
            listOf(
                true, "light", "127.0.0.1:10808", false, "8.8.8.8", "https://dns.quad9.net/dns-query", true, 512, 4096, 2048,
                "tcp:8080->10.13.37.2:80", false, true,
                // Nobody was asked these yet.
                OwnHelper.Consent.UNASKED, "",
            ),
            settings.run {
                listOf(
                    onboarded, themeMode, upstreamProxy, automaticRoute, customDns, dohUrl, icmpRelay, uploadLimitKbps,
                    downloadLimitKbps, quotaMb, inboundForwardsSpec, adbBridgeEnabled, lanHelper, ownHelper,
                    language,
                )
            },
        )
    }

    /** The tunnel and the PC read what is stored, and neither knows these digits. */
    @Test
    fun persianDigitsAreStoredForTheTunnelToRead() {
        val settings = Settings(context)
        settings.upstreamProxy = "۱۲۷.۰.۰.۱:۱۰۸۰۸"
        settings.customDns = "۸.۸.۸.۸"
        assertEquals("127.0.0.1:10808", settings.upstreamProxy)
        assertEquals("8.8.8.8", settings.usableDns)
    }

    /**
     * Android drops a notice's updates above about five a second, which only a test reaches: the
     * tests before this one count too, and the drop is logged only once in five seconds.
     */
    private fun settle() = Thread.sleep(2_000)

    private fun press(text: String) {
        val button = hasText(text) and hasClickAction()
        compose.waitUntil(20_000) { compose.onAllNodes(button).fetchSemanticsNodes().size == 1 }
        compose.onNode(button).let {
            // The action of the home screen stands under what scrolls, and is always in sight.
            if (text != "Start Sharing") it.performScrollTo()
            it.assertIsDisplayed().performClick()
        }
        compose.waitForIdle()
    }

    /** False while Android draws the screen again. */
    private fun shown(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun notice(): String =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == SharingNotification.ID }?.notification?.extras?.let {
                "${it.getCharSequence(Notification.EXTRA_TITLE)} ${it.getCharSequence(Notification.EXTRA_TEXT)}"
            }.orEmpty()

    @Suppress("UNCHECKED_CAST")
    private fun restore(values: Map<String, *>) {
        preferences.edit().clear().apply {
            values.forEach { (name, value) ->
                when (value) {
                    is String -> putString(name, value)
                    is Boolean -> putBoolean(name, value)
                    is Int -> putInt(name, value)
                    is Long -> putLong(name, value)
                }
            }
        }.commit()
    }
}

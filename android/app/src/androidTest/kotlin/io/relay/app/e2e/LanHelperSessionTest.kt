package io.relay.app.e2e

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.MainActivity
import io.relay.app.core.ConnectionState
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.SharingService
import org.junit.After
import org.junit.Assert.assertEquals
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

    private val wanted = InstrumentationRegistry.getArguments().getString("helper") == "true"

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
        SharingService.start(compose.activity)

        var written = false
        val deadline = System.currentTimeMillis() + 180_000
        while (!done.exists() && System.currentTimeMillis() < deadline) {
            val state = ConnectionRepository.state.value
            if (state is ConnectionState.Error) throw AssertionError("sharing failed with ${state.code}")
            // The telemetry is a second behind the state, and says which it is.
            if (!written && state is ConnectionState.Advertising) {
                Thread.sleep(2_500)
                val helper = ConnectionRepository.telemetry.value.lanHelper
                ready.writeText("${state.payload.host} helper=$helper")
                File(DeviceEvidence.directory, "lan-helper-log.txt")
                    .appendText(LocalLog.entries.value.joinToString("\n", postfix = "\n\n") { it.toString() })
                written = true
            }
            ConnectionRepository.clientGate.pending.value?.let {
                DeviceEvidence.note("LAN helper $wanted: ${it.address} asked to pair; allowing")
                ConnectionRepository.clientGate.resolve(it.address, allowed = true)
            }
            Thread.sleep(50)
        }
        assertEquals("the helper runs exactly when it was asked for", wanted, ConnectionRepository.telemetry.value.lanHelper)
    }
}

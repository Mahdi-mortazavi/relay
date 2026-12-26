package io.relay.app.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.net.VpnStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What Relay says about the VPN it is in, next to what that VPN does to a PC's packets.
 * `.github/scripts/vpn-reply-path.sh` brings each VPN up, measures the packets and says
 * which answer they call for.
 */
@HostHarness
@RunWith(AndroidJUnit4::class)
class VpnIsolationTest {

    @Test
    fun relayKnowsWhetherTheVpnDropsThePc() {
        val expected = InstrumentationRegistry.getArguments().getString("isolated") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(expected, VpnStatus.isRelayIsolated(context))
    }
}

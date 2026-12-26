package io.relay.app

import io.relay.app.net.VpnStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The packets themselves are measured by `.github/scripts/vpn-reply-path.sh`; these are the cases it has no device for. */
class VpnIsolationRulesTest {

    private fun isolates(
        sdk: Int = 34,
        kernel: String = "6.1.23-android14-4",
        takesIpv4: Boolean = true,
        takesIpv6: Boolean = true,
        ownedByAnApp: Boolean = true,
        leavesSomeOut: Boolean = false,
        mayGoAround: Boolean = false,
    ) = VpnStatus.isolates(sdk, kernel, takesIpv4, takesIpv6, ownedByAnApp, leavesSomeOut) { mayGoAround }

    @Test
    fun `a VPN that takes everything and lets nothing around it stops the PC`() {
        assertTrue(isolates())
        assertTrue(isolates(sdk = 30, kernel = "5.4.86-android11"))
    }

    @Test
    fun `any way out of the VPN means nothing is certain`() {
        assertFalse(isolates(takesIpv4 = false))
        assertFalse("IPv6 goes around it", isolates(takesIpv6 = false))
        assertFalse("Android's own VPN is let off", isolates(ownedByAnApp = false))
        assertFalse(isolates(leavesSomeOut = true))
        assertFalse(isolates(mayGoAround = true))
    }

    @Test
    fun `a phone whose kernel may not filter by app is never said to be blocked`() {
        assertFalse(isolates(sdk = 30, kernel = "4.4.177"))
        assertFalse(isolates(sdk = 30, kernel = "4.19.110"))
        assertFalse(isolates(sdk = 30, kernel = ""))
        assertFalse(isolates(sdk = 29, kernel = "5.4.0"))
        assertTrue("Android 13 does not start without the filter", isolates(sdk = 33, kernel = "4.19.110"))
    }
}

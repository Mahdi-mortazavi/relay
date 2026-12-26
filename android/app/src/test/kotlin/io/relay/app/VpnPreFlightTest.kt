package io.relay.app

import io.relay.app.net.VpnLockdown.State
import io.relay.app.net.VpnPreFlight.Finding
import io.relay.app.net.VpnPreFlight.findingFor
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the banner says about this phone's VPN.
 *
 * It used to tell someone who had already excluded Relay that "a VPN captures
 * Relay" and to exclude it, which is the opposite of what the phone had just
 * reported.
 */
class VpnPreFlightTest {

    @Test
    fun `without a VPN there is nothing to say about one`() {
        assertEquals(Finding.NO_VPN, findingFor(false, false, State.OFF, hasProxy = false))
        assertEquals(Finding.NO_VPN, findingFor(false, false, State.ON, hasProxy = false))
    }

    @Test
    fun `lockdown drops the replies whichever side of the VPN Relay is on`() {
        for (inside in listOf(true, false)) {
            assertEquals(Finding.LOCKDOWN_BLOCKING_LAN, findingFor(true, inside, State.ON, hasProxy = !inside))
        }
    }

    @Test
    fun `inside the VPN the PC gets the VPN`() {
        assertEquals(Finding.RELAY_IN_VPN_OK, findingFor(true, true, State.OFF, hasProxy = false))
        assertEquals(Finding.RELAY_IN_VPN_OK, findingFor(true, true, State.UNKNOWN, hasProxy = false))
    }

    @Test
    fun `outside the VPN it depends on whether there is a proxy into it`() {
        assertEquals(Finding.PROXY_AVAILABLE, findingFor(true, false, State.OFF, hasProxy = true))
        assertEquals(Finding.RELAY_OUTSIDE_VPN, findingFor(true, false, State.OFF, hasProxy = false))
    }
}

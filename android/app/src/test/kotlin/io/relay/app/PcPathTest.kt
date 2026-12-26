package io.relay.app

import io.relay.app.core.PcPath
import org.junit.Assert.assertEquals
import org.junit.Test

class PcPathTest {

    private fun path(
        network: Boolean = true,
        helper: Boolean = false,
        cable: Boolean = false,
        lockdown: Boolean = false,
        insideVpn: Boolean = false,
    ) = PcPath.choose(network, helper, cable, lockdown, insideVpn)

    @Test
    fun `the network is used when nothing is in its way`() {
        assertEquals(PcPath.NETWORK, path())
        assertEquals(PcPath.NETWORK, path(cable = true))
        assertEquals("no VPN to get past", PcPath.NETWORK, path(helper = true))
    }

    @Test
    fun `lockdown leaves the helper, then the cable, then nothing`() {
        assertEquals(PcPath.HELPER, path(lockdown = true, insideVpn = true, helper = true, cable = true))
        assertEquals(PcPath.CABLE, path(lockdown = true, insideVpn = true, cable = true))
        assertEquals(PcPath.NONE, path(lockdown = true, insideVpn = true))
        // Lockdown also stops an app the VPN leaves out.
        assertEquals(PcPath.NONE, path(lockdown = true, insideVpn = false))
    }

    @Test
    fun `a VPN without lockdown is only said to be able to block`() {
        assertEquals(PcPath.NETWORK_OR_CABLE, path(insideVpn = true, cable = true))
        assertEquals(PcPath.VPN_MAY_BLOCK, path(insideVpn = true))
    }

    @Test
    fun `with no network only the cable is left`() {
        assertEquals(PcPath.CABLE_ONLY, path(network = false, cable = true, lockdown = true))
        assertEquals(PcPath.CABLE_MISSING, path(network = false))
    }
}

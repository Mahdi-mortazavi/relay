package io.relay.app

import io.relay.app.core.HelperCall
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HelperCallTest {

    private fun due(
        captured: Boolean = true,
        pcConnected: Boolean = true,
        pcOnCable: Boolean = false,
        vpnBlocks: Boolean = false,
        pcSilentMs: Long = 0,
    ) = HelperCall.due(captured, pcConnected, pcOnCable, vpnBlocks, pcSilentMs)

    @Test
    fun `there is nothing to get past without a VPN`() {
        assertFalse(due(captured = false, pcConnected = false))
        assertFalse(due(captured = false, pcSilentMs = 60_000))
    }

    @Test
    fun `it is called under any VPN while no PC is there`() {
        assertTrue(due(pcConnected = false))
    }

    @Test
    fun `a VPN that came up and blocks for certain does not wait for silence`() {
        assertTrue(due(vpnBlocks = true))
    }

    @Test
    fun `a PC that still gets through is not moved`() {
        assertFalse(due(pcSilentMs = 0))
        // One keepalive is every 25 seconds.
        assertFalse(due(pcSilentMs = 26_000))
        assertTrue(due(pcSilentMs = HelperCall.SILENT_MS))
    }

    @Test
    fun `a PC on the cable does not need the network`() {
        assertFalse(due(pcOnCable = true, vpnBlocks = true, pcSilentMs = 60_000))
    }
}

package io.relay.app

import io.relay.app.core.PcPath
import io.relay.app.core.WarningCode
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.ui.HomeCard
import io.relay.app.ui.VpnState
import io.relay.app.ui.limitOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which one card the home screen shows, and which one line VPN help opens with (docs/design/2.14.md). */
class HomeCardTest {

    private fun vpn(
        active: Boolean = true,
        inside: Boolean = true,
        lockdown: VpnLockdown.State = VpnLockdown.State.OFF,
    ) = VpnPreFlight.Report(active, inside, lockdown, null, VpnPreFlight.findingFor(active, inside, lockdown, hasProxy = false))

    private val on = VpnLockdown.State.ON

    /** Everything is wrong at once, unless said otherwise. */
    private fun card(
        sharing: Boolean = true,
        connected: Boolean = false,
        path: PcPath = PcPath.NONE,
        report: VpnPreFlight.Report? = vpn(inside = false, lockdown = on),
        warnings: Set<WarningCode> = WarningCode.entries.toSet(),
        cable: Boolean = true,
        exempt: Boolean = false,
        update: Boolean = true,
        closed: Set<HomeCard> = emptySet(),
    ) = HomeCard.choose(sharing, connected, path, report, warnings, cable, exempt, update, closed)

    @Test
    fun `one card at a time, in the order of the design`() {
        val shown = mutableListOf<HomeCard>()
        var closed = emptySet<HomeCard>()
        // Without lockdown, so that the VPN is what blocks, and Relay is outside of it.
        while (true) {
            val next = card(report = vpn(inside = false), closed = closed) ?: break
            shown += next
            closed = closed + next.closes
        }
        assertEquals(HomeCard.entries - HomeCard.LOCKDOWN - HomeCard.NO_REPLY, shown)
    }

    @Test
    fun `the setting is named when it is the cause, and closing it closes the general one too`() {
        assertEquals(HomeCard.LOCKDOWN, card())
        assertEquals(HomeCard.USB, card(closed = HomeCard.LOCKDOWN.closes))
        assertEquals(HomeCard.LOCKDOWN.closes, HomeCard.VPN_BLOCKS.closes)
    }

    @Test
    fun `a PC that is connected is not told that something blocks it`() {
        assertEquals(HomeCard.USB, card(connected = true))
        assertEquals(HomeCard.NO_REPLY, card(path = PcPath.VPN_MAY_BLOCK, report = vpn()))
        assertEquals(HomeCard.USB, card(path = PcPath.VPN_MAY_BLOCK, report = vpn(), connected = true))
    }

    @Test
    fun `what is about sharing waits for sharing`() {
        assertEquals(HomeCard.BATTERY, card(sharing = false, path = PcPath.NETWORK))
        assertEquals(HomeCard.OUTSIDE_VPN, card(sharing = false, path = PcPath.NETWORK, report = vpn(inside = false)))
        assertNull(card(sharing = false, report = vpn(active = false), exempt = true, update = false))
    }

    @Test
    fun `nothing wrong shows nothing`() {
        assertNull(card(path = PcPath.NETWORK, report = vpn(), warnings = emptySet(), cable = false, exempt = true, update = false))
        assertNull(card(path = PcPath.NETWORK, report = null, warnings = emptySet(), cable = false, exempt = true, update = false))
    }

    private fun line(
        report: VpnPreFlight.Report = vpn(),
        sharing: Boolean = true,
        connected: Boolean = false,
        path: PcPath = PcPath.NETWORK,
        own: Boolean = false,
        noReply: Boolean = false,
    ) = VpnState.of(report, sharing, connected, path, own, noReply)

    @Test
    fun `VPN help says the first thing that is true, as in the table of the design`() {
        // Each row, with the rows under it true as well where they can be.
        assertEquals(VpnState.OUTSIDE, line(vpn(inside = false), connected = true, path = PcPath.NONE, noReply = true))
        assertEquals(VpnState.CONNECTED, line(vpn(lockdown = on), connected = true, path = PcPath.HELPER, noReply = true))
        assertEquals(VpnState.CABLE_ONLY, line(vpn(lockdown = on), path = PcPath.CABLE_ONLY, noReply = true))
        assertEquals(VpnState.CABLE_MISSING, line(vpn(lockdown = on), path = PcPath.CABLE_MISSING, noReply = true))
        assertEquals(VpnState.HELPER, line(vpn(lockdown = on), path = PcPath.HELPER, own = true, noReply = true))
        assertEquals(VpnState.SHIZUKU, line(vpn(lockdown = on), path = PcPath.HELPER, noReply = true))
        assertEquals(VpnState.CABLE, line(vpn(lockdown = on), path = PcPath.CABLE, noReply = true))
        assertEquals(VpnState.BLOCKS, line(path = PcPath.NONE, noReply = true))
        assertEquals(VpnState.NO_REPLY, line(path = PcPath.VPN_MAY_BLOCK, noReply = true))
        assertEquals(VpnState.MAY_BLOCK, line(path = PcPath.VPN_MAY_BLOCK))
        assertEquals(VpnState.MAY_BLOCK, line(path = PcPath.NETWORK_OR_CABLE))
        assertEquals(VpnState.NO_VPN, line(vpn(active = false)))
        assertEquals(VpnState.IDLE, line(sharing = false))
        assertEquals(VpnState.OK, line())
    }

    @Test
    fun `lockdown blocks before sharing starts, and while the VPN is off`() {
        assertEquals(VpnState.BLOCKS, line(vpn(active = false, lockdown = on), sharing = false))
    }

    @Test
    fun `a typed limit is a whole number, in either set of digits, or nothing`() {
        assertEquals(0, limitOf(""))
        assertEquals(500, limitOf(" 500 "))
        assertEquals(500, limitOf("۵۰۰"))
        for (wrong in listOf("-1", "1.5", "5 0", "12345678", "x")) assertNull(wrong, limitOf(wrong))
    }
}

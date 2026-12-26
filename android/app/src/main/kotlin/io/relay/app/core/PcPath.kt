package io.relay.app.core

/**
 * How a PC can reach this phone right now, best way first, for the line the
 * sharing screen shows (ADR-0014). The PC makes the same choice on its side.
 */
enum class PcPath {
    /** Over the network, with nothing known to be in the way. */
    NETWORK,

    /** Over the network through the Shizuku helper, which the VPN does not catch (ADR-0013). */
    HELPER,

    /** Relay is inside a VPN, which may stop the PC on the network. The cable is ready if it does. */
    NETWORK_OR_CABLE,

    /** As above, with nothing ready if it does. */
    VPN_MAY_BLOCK,

    /** The VPN stops the network for certain. The cable is ready. */
    CABLE,

    /** There is no network to share on. The cable is ready. */
    CABLE_ONLY,

    /** Sharing over the cable only, and no usable cable is in. */
    CABLE_MISSING,

    /** The VPN stops the network for certain and nothing else is ready: no PC can get in. */
    NONE;

    companion object {
        fun choose(
            network: Boolean,
            helper: Boolean,
            cable: Boolean,
            /** Known, not suspected: lockdown, or a VPN that isolates the apps inside it. */
            vpnBlocks: Boolean,
            insideVpn: Boolean,
        ): PcPath = when {
            !network -> if (cable) CABLE_ONLY else CABLE_MISSING
            helper && (vpnBlocks || insideVpn) -> HELPER
            vpnBlocks -> if (cable) CABLE else NONE
            // Not a promise either way: whether it blocks depends on the routes and
            // options the VPN app chose (docs/vpn-compat.md).
            insideVpn -> if (cable) NETWORK_OR_CABLE else VPN_MAY_BLOCK
            else -> NETWORK
        }
    }
}

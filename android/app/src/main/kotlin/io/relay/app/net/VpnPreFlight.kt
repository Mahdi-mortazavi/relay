package io.relay.app.net

import android.content.Context
import io.relay.app.service.Settings

/**
 * Pre-flight diagnosis for strict Android VPN / "Block connections without VPN"
 * lockdown scenarios before or while starting sharing.
 */
object VpnPreFlight {

    enum class Finding {
        NO_VPN,
        RELAY_IN_VPN_OK,
        PROXY_AVAILABLE,
        LOCKDOWN_BLOCKING_LAN,

        /**
         * The VPN is up but does not carry Relay, and there is no proxy into it:
         * the PC gets the phone's ordinary connection.
         */
        RELAY_OUTSIDE_VPN,
    }

    data class Report(
        val vpnActive: Boolean,
        val relayInsideVpn: Boolean,
        val lockdown: VpnLockdown.State,
        val localProxy: String?,
        val finding: Finding,
    )

    suspend fun inspect(context: Context, configuredUpstreamProxy: String): Report {
        val vpnActive = VpnStatus.isVpnActive(context)
        val relayInVpn = if (vpnActive) VpnStatus.isRelayInsideVpn(context) else false
        val lockdown = VpnLockdown.read(context)
        val manual = configuredUpstreamProxy.trim().takeIf { it.isNotEmpty() && Settings.isUsableProxy(it) }
        val localProxy = when {
            !vpnActive || relayInVpn -> null
            manual != null -> manual
            else -> ProxyScan.find()
        }

        return Report(
            vpnActive = vpnActive,
            relayInsideVpn = relayInVpn,
            lockdown = lockdown,
            localProxy = localProxy,
            finding = findingFor(vpnActive, relayInVpn, lockdown, hasProxy = localProxy != null),
        )
    }

    internal fun findingFor(
        vpnActive: Boolean,
        relayInsideVpn: Boolean,
        lockdown: VpnLockdown.State,
        hasProxy: Boolean,
    ): Finding = when {
        !vpnActive -> Finding.NO_VPN
        lockdown == VpnLockdown.State.ON -> Finding.LOCKDOWN_BLOCKING_LAN
        relayInsideVpn -> Finding.RELAY_IN_VPN_OK
        hasProxy -> Finding.PROXY_AVAILABLE
        else -> Finding.RELAY_OUTSIDE_VPN
    }
}

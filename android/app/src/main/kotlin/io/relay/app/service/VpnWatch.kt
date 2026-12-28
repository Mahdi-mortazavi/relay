package io.relay.app.service

import android.content.Context
import io.relay.app.core.ConnectionState
import io.relay.app.core.WarningCode
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.VpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Keeps what the screen says about this phone's VPN true while it is on the screen.
 *
 * It looks instead of listening: Android does not tell an app about a VPN that leaves it out,
 * which is one of the cases to notice, nor about "Block connections without VPN".
 */
object VpnWatch {

    /** Runs until it is cancelled. The first look always counts. */
    suspend fun run(context: Context, settings: Settings) = withContext(Dispatchers.IO) {
        var seen: Any? = null
        var looks = 0
        var report: VpnPreFlight.Report? = null
        while (true) {
            val active = VpnStatus.isVpnActive(context)
            val now = listOf(active, VpnStatus.isRelayInsideVpn(context), VpnLockdown.read(context), settings.upstreamProxy)
            // Only on a change, because it may go looking for a proxy. Outside the VPN that proxy
            // is the whole answer, and it comes and goes on its own, so there it looks again.
            val outside = active && report?.relayInsideVpn == false && ++looks % LOOKS_AGAIN == 0
            if (now != seen || outside) {
                val found = VpnPreFlight.inspect(context, settings.upstreamProxy)
                if (now != seen || found != report) ConnectionRepository.setPreFlight(found)
                seen = now
                report = found
            }
            when (ConnectionRepository.state.value) {
                is ConnectionState.Advertising, is ConnectionState.Connected ->
                    ConnectionRepository.setWarning(WarningCode.NO_VPN_ACTIVE, !active)
                else -> Unit
            }
            delay(LOOK_MS)
        }
    }

    private const val LOOK_MS = 2_000L
    private const val LOOKS_AGAIN = 5
}

package io.relay.app.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import io.relay.app.core.ConnectionState
import io.relay.app.core.RouteChoice
import io.relay.app.net.ProxyScan
import io.relay.app.net.VpnStatus
import io.relay.app.net.wg.WgForwarder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Which way the PC's traffic leaves this phone, for as long as sharing lasts.
 * [RouteChoice] decides; this looks at the phone and tells the endpoint.
 *
 * [beforeLook] runs before every look while sharing.
 */
class RouteKeeper(
    private val context: Context,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val beforeLook: (WgForwarder) -> Unit,
) {

    private var switcher = RouteChoice.Switcher()
    private var watcher: Job? = null

    /** The route a new session starts on. */
    suspend fun first(): RouteChoice.Route {
        switcher = RouteChoice.Switcher()
        return lookForRoute() ?: RouteChoice.Route("", RouteChoice.Why.NO_PROXY)
    }

    /** The endpoint would not take the VPN's proxy: the phone's own route, until a look says otherwise. */
    fun withoutProxy(): RouteChoice.Route =
        RouteChoice.Route("", RouteChoice.Why.NO_PROXY).also { switcher.restore(it) }

    /**
     * One look at how this phone's VPN treats Relay, turned into a route.
     * Returns null when the route in force is still right.
     *
     * Read fresh every time — the typed proxy and the automatic switch as well
     * as the network — so a change in Settings or in the VPN app reaches the PC
     * within one [RouteChoice.POLL_MS] without restarting anything.
     */
    private suspend fun lookForRoute(): RouteChoice.Route? {
        val manual = settings.upstreamProxy.takeIf { Settings.isUsableProxy(it) }.orEmpty()
        val automatic = settings.automaticRoute
        val inside = VpnStatus.isRelayInsideVpn(context)
        // Knocked on only when the answer could change the route: inside the
        // VPN, or with a typed proxy, or with automatic off, it cannot.
        val found = if (manual.isEmpty() && automatic && !inside) ProxyScan.find() else null
        return switcher.next(manual, automatic, inside, found)
    }

    /** The log line a report needs to say which way the PC's traffic went, and why. */
    fun note(message: String, route: RouteChoice.Route) {
        ConnectionRepository.setRoute(route)
        LocalLog.info(
            LocalLog.Area.TUNNEL, message,
            "via" to route.proxy.ifEmpty { "phone" },
            "why" to route.why.name,
        )
    }

    /**
     * Keeps the PC on the best way out for as long as sharing lasts (ADR-0011).
     *
     * A VPN app can open its proxy after sharing started, close it, or be
     * switched between full-tunnel and proxy-only mode; the person can exclude
     * Relay in its per-app list mid-session because the banner told them to.
     * Each of those changes which route gives the PC the VPN, and none of them
     * tells Relay. So it looks, every [RouteChoice.POLL_MS], and moves the
     * endpoint's next flows to the right path without dropping the tunnel.
     */
    fun start(forwarder: WgForwarder) {
        watcher?.cancel()
        watcher = scope.launch {
            launch { watchNetwork(forwarder) }
            while (isActive) {
                delay(RouteChoice.POLL_MS)
                val state = ConnectionRepository.state.value
                if (state !is ConnectionState.Advertising && state !is ConnectionState.Connected) continue
                val before = switcher.current ?: continue
                beforeLook(forwarder)
                val next = lookForRoute()
                if (next == null) {
                    // Same path; the reason may still have changed.
                    switcher.current?.let { ConnectionRepository.setRoute(it) }
                    continue
                }
                if (forwarder.setUpstream(next.proxy)) {
                    note("Route switched", next)
                } else {
                    switcher.restore(before)
                    LocalLog.warn(
                        LocalLog.Area.TUNNEL, "Could not switch route mid-session; it takes effect when sharing restarts",
                        "wanted" to next.proxy.ifEmpty { "phone" },
                    )
                }
            }
        }
    }

    /**
     * Tells the endpoint when a VPN comes up or goes, or Wi-Fi becomes mobile data. Quicker
     * than [RouteChoice.POLL_MS]: until the PC hears of it, it goes on using the addresses
     * the last network gave for a name, and those can be a provider's block page.
     */
    private suspend fun watchNetwork(forwarder: WgForwarder) {
        var network = ownNetwork()
        while (true) {
            delay(NETWORK_POLL_MS)
            val now = ownNetwork() ?: continue
            if (now == network) continue
            if (network != null) {
                LocalLog.info(
                    LocalLog.Area.TUNNEL, "This phone's own network changed",
                    "internet" to VpnStatus.describeInternet(context),
                )
                forwarder.networkChanged()
            }
            network = now
        }
    }

    /** The network a plain socket of Relay's takes: the VPN, when Relay is inside one. */
    private fun ownNetwork(): Network? =
        context.getSystemService(ConnectivityManager::class.java)?.activeNetwork

    fun stop() {
        watcher?.cancel()
        watcher = null
        ConnectionRepository.setRoute(null)
    }

    private companion object {
        const val NETWORK_POLL_MS = 1_000L
    }
}

package io.relay.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address

/** Whether a VPN transport is currently active on the phone (for the NO_VPN_ACTIVE advisory). */
object VpnStatus {
    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true
        }
        return false
    }

    /**
     * Whether *Relay's own* traffic goes through a VPN — not whether one is up.
     *
     * The two differ on exactly the phones this matters for. An Android VPN
     * routes by UID, and the default network the platform hands an app is the
     * one for that app's UID: the VPN for an app inside it, the underlying
     * Wi-Fi or mobile network for an app the VPN excluded. So this is the
     * phone telling Relay, with no guessing, whether a plain socket from here
     * reaches the VPN (ADR-0011).
     */
    fun isRelayInsideVpn(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    /**
     * Whether Android is certain to drop what a PC sends before Relay sees it, with no
     * lockdown on: the "strict VPN" case (docs/vpn-compat.md, "What Android does with a
     * PC's packet"). False also means "cannot tell", so it is never a promise that a PC
     * gets in. `vpn-reply-path.sh` holds the answer against the packets themselves.
     */
    fun isRelayIsolated(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        if (true) return false // The lab has to see this fail first.
        val routes = cm.activeNetwork?.let(cm::getLinkProperties)?.routes ?: return false
        return isolates(
            sdk = Build.VERSION.SDK_INT,
            kernel = System.getProperty("os.version").orEmpty(),
            takesEverything = routes.any { it.isDefaultRoute && it.destination.address is Inet4Address },
            leavesSomeOut = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                routes.any { it.type == RouteInfo.RTN_THROW },
            mayGoAround = { !isHeldInside(cm) },
        )
    }

    /** The conditions of Android's own `requiresVpnIsolation`, and a kernel that carries them out. */
    internal fun isolates(
        sdk: Int,
        kernel: String,
        takesEverything: Boolean,
        leavesSomeOut: Boolean,
        mayGoAround: () -> Boolean,
    ): Boolean = canFilterByApp(sdk, kernel) && takesEverything && !leavesSomeOut && !mayGoAround()

    /**
     * The filter is an eBPF program. Android 13 does not run without one; before that
     * an old kernel went without, and there the PC's packets do arrive.
     */
    private fun canFilterByApp(sdk: Int, kernel: String): Boolean {
        if (sdk >= Build.VERSION_CODES.TIRAMISU) return true
        val (major, minor) = Regex("""^(\d+)\.(\d+)""").find(kernel)?.destructured ?: return false
        return sdk >= Build.VERSION_CODES.R && major.toInt() * 100 + minor.toInt() >= 504
    }

    /** `allowBypass` cannot be read, but a VPN without it refuses a socket on any other network. */
    private fun isHeldInside(cm: ConnectivityManager): Boolean = cm.allNetworks.any { network ->
        val caps = cm.getNetworkCapabilities(network)
        // Any other kind of network may refuse for a reason of its own.
        val ordinary = caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND)
        ordinary && try {
            DatagramSocket(null).use(network::bindSocket)
            false
        } catch (e: IOException) {
            (e.cause as? ErrnoException)?.errno == OsConstants.EPERM
        }
    }

    /**
     * The network Relay's own traffic takes, for a report, and whether Android has
     * reached the internet over it. Said and never warned about: Android decides by
     * asking a Google address, which some networks block while everything else works.
     */
    fun describeInternet(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "unknown"
        val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return "no network"
        val kind = listOf(
            NetworkCapabilities.TRANSPORT_VPN to "VPN",
            NetworkCapabilities.TRANSPORT_WIFI to "Wi-Fi",
            NetworkCapabilities.TRANSPORT_CELLULAR to "mobile data",
            NetworkCapabilities.TRANSPORT_ETHERNET to "Ethernet",
        ).filter { (transport, _) -> caps.hasTransport(transport) }.joinToString(" over ") { it.second }
        val checked = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return "${kind.ifEmpty { "other" }}, ${if (checked) "reached" else "not reached"} by Android's own check"
    }
}

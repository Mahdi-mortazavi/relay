package io.relay.app.service

import io.relay.app.core.PhoneCheck
import io.relay.app.core.RouteChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * Asks one server on the internet which address and country it sees, by the way the PC's own
 * traffic takes. Only when the person presses the button for it (docs/adr/0023-check-the-connection.md).
 */
object ExitProbe {

    private const val TRACE = "https://1.1.1.1/cdn-cgi/trace"

    suspend fun ask(route: RouteChoice.Route?): PhoneCheck.Exit? = withContext(Dispatchers.IO) {
        try {
            val connection = URL(TRACE).openConnection(proxyOf(route)) as HttpURLConnection
            connection.connectTimeout = 6_000
            connection.readTimeout = 6_000
            connection.instanceFollowRedirects = false
            try {
                val said = connection.inputStream.use { it.readNBytesOf(MAX_BYTES) }
                PhoneCheck.parseTrace(String(said))
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null // A typed proxy that is not one.
        }
    }

    private fun proxyOf(route: RouteChoice.Route?): Proxy {
        if (route == null || !route.viaProxy) return Proxy.NO_PROXY
        val (host, port) = route.proxy.substringBeforeLast(':') to route.proxy.substringAfterLast(':').toInt()
        return Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
    }

    /** `InputStream.readNBytes` came with Android 13. */
    private fun java.io.InputStream.readNBytesOf(most: Int): ByteArray {
        val all = ByteArray(most)
        var have = 0
        while (have < most) {
            val read = read(all, have, most - have)
            if (read < 0) break
            have += read
        }
        return all.copyOf(have)
    }

    private const val MAX_BYTES = 8 * 1024
}

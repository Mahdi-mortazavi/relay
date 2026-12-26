package io.relay.app.net

import io.relay.app.net.wg.WgForwarder
import io.relay.app.service.LocalLog

/**
 * The tunnel over TCP on loopback, for a PC on a USB cable: `adb forward` carries
 * TCP only (/shared/pairing-beacon.md → "Over a USB cable").
 */
object AdbBridge {
    const val TUNNEL_PORT = 51821

    /** False when something else on the phone holds the port. */
    fun start(forwarder: WgForwarder, wgUdpPort: Int): Boolean {
        val open = runCatching { forwarder.startWgTcpBridge(TUNNEL_PORT, wgUdpPort) }.getOrDefault(-1) > 0
        if (open) {
            LocalLog.info(LocalLog.Area.LINK, "Ready for a PC on the USB cable", "tcp_port" to TUNNEL_PORT.toString())
        } else {
            LocalLog.warn(
                LocalLog.Area.LINK, "Could not open the USB cable's port; a PC on the cable cannot connect",
                "tcp_port" to TUNNEL_PORT.toString(),
            )
        }
        return open
    }

    fun stop(forwarder: WgForwarder?) {
        runCatching { forwarder?.stopWgTcpBridge() }
    }
}

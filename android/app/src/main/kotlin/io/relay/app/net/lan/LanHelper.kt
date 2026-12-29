package io.relay.app.net.lan

import android.content.Context
import android.net.VpnService
import android.os.Binder
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.relay.app.net.IP_UNICAST_IF
import io.relay.app.net.LocalAddress
import java.io.FileDescriptor
import java.net.DatagramSocket
import java.net.NetworkInterface
import kotlin.system.exitProcess

/**
 * The part of Relay that runs as the shell's UID, started by Shizuku (ADR-0013) or
 * over the cable by a PC (ADR-0017, [HelperMain]).
 *
 * A VPN that captures Relay does not isolate the shell, so a PC's packets reach
 * this process. That is all it is for: it holds LAN sockets and a [LanCarrier],
 * and has no other call. Its binder goes to Relay alone; [onlyRelay] checks that
 * on every call.
 */
class LanHelper(private val owner: Int) : ILanHelper.Stub() {

    /** Shizuku creates it by name, through this one. */
    constructor(context: Context) : this(context.applicationInfo.uid)

    private var carrier: LanCarrier? = null

    @Synchronized
    override fun open(endpointPort: Int, doorPort: Int, token: ByteArray, tunnelPort: Int) {
        onlyRelay()
        require(token.size == LanCarrier.TOKEN_BYTES)
        carrier?.close()
        val ports = LanCarrier.Ports(tunnel = tunnelPort)
        carrier = LanCarrier(endpointPort, doorPort, token, ports, linkOf = ::linkOf, pin = ::pin, report = { Log.w(TAG, it) })
    }

    @Synchronized
    override fun listen(addresses: Array<String>): Array<String> {
        onlyRelay()
        return carrier?.listen(addresses.toList()).orEmpty().toTypedArray()
    }

    override fun announce(addresses: Array<String>, beacons: Array<String>, leaving: Boolean) {
        onlyRelay()
        carrier?.announce(addresses.zip(beacons).toMap(), leaving)
    }

    override fun pcBehind(flowPort: Int): String? {
        onlyRelay()
        return carrier?.pcBehind(flowPort)
    }

    /** Called by Shizuku's server, which runs under this same UID, and not by Relay. */
    override fun destroy() {
        if (Binder.getCallingUid() != Process.myUid()) onlyRelay()
        carrier?.close()
        exitProcess(0)
    }

    private fun onlyRelay() {
        if (Binder.getCallingUid() != owner) throw SecurityException("Not Relay")
    }

    /** Only an address a PC could reach: never mobile data, a tunnel or loopback. */
    private fun linkOf(address: String): LanCarrier.Link? =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && LocalAddress.isReachableFromClient(it.name.lowercase()) }
            .firstNotNullOfOrNull { nic ->
                nic.interfaceAddresses.firstNotNullOfOrNull { entry ->
                    val broadcast = entry.broadcast
                    if (broadcast == null || entry.address.hostAddress != address || !entry.address.isSiteLocalAddress) {
                        null
                    } else {
                        LanCarrier.Link(nic.index, entry.address, broadcast, entry.networkPrefixLength.toInt())
                    }
                }
            }

    /**
     * Two things, because neither is enough everywhere. Naming the interface
     * takes the packet out of the VPN's routes (measured, docs/vpn-compat.md).
     * The protect mark is what lockdown looks for, and what a tethered link
     * needs, since that is not a network an app can name.
     */
    private fun pin(socket: DatagramSocket, link: LanCarrier.Link) {
        // The public way to netd's "protect this socket". It asks what the caller
        // may do, not whether there is a VPN here, so an unstarted service will do.
        val protected = runCatching { object : VpnService() {}.protect(socket) }
            .onFailure { Log.w(TAG, "protect failed", it) }
            .getOrDefault(false)
        if (!protected) Log.w(TAG, "Android would not mark the socket; only the interface is named")
        val fd = DatagramSocket::class.java.getMethod("getFileDescriptor\$").invoke(socket) as FileDescriptor
        // The kernel wants the index in network byte order, and Android is little-endian.
        Os.setsockoptInt(fd, OsConstants.IPPROTO_IP, IP_UNICAST_IF, Integer.reverseBytes(link.interfaceIndex))
        Log.i(TAG, "standing on ${link.address.hostAddress}, interface ${link.interfaceIndex}, protected=$protected")
    }

    private companion object {
        const val TAG = "RelayLanHelper"
    }
}

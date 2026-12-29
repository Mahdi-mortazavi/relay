package io.relay.app.net.lan

import io.relay.app.net.Beacon
import io.relay.app.net.PairingServer
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Stands on the phone's LAN addresses and carries what a PC sends there to
 * Relay's own ports on loopback, and the answers back.
 *
 * It runs in [LanHelper]'s process because Android does not deliver a PC's
 * packets to an app inside a full-tunnel VPN (docs/vpn-compat.md). It holds no
 * keys and decides nothing: WireGuard authenticates the tunnel, and the person
 * holding the phone still approves the pairing, in Relay.
 */
class LanCarrier(
    private val endpointPort: Int,
    private val doorPort: Int,
    private val token: ByteArray,
    private val ports: Ports = Ports(),
    /** The link an address belongs to, or null for one nobody should listen on. */
    private val linkOf: (address: String) -> Link?,
    /** Makes a UDP socket's packets leave by its link and not by the VPN. */
    private val pin: (socket: DatagramSocket, link: Link) -> Unit,
    /** Told why an address could not be held. */
    private val report: (String) -> Unit = {},
    /** Past the minute the person has to answer the prompt. A test need not wait it out. */
    private val pairingMs: Int = 90_000,
) : Closeable {

    /**
     * The pairing port has to be the one every PC knows, because an
     * eight-character code carries no other; Relay keeps to loopback on it while
     * this runs. The tunnel's port travels in the configuration, so it can
     * differ from the one Relay's endpoint already holds on every address.
     */
    data class Ports(
        val tunnel: Int = TUNNEL_PORT,
        val pairing: Int = PairingServer.DEFAULT_PORT,
        val discovery: Int = Beacon.PORT,
    )

    data class Link(
        val interfaceIndex: Int,
        val address: InetAddress,
        val broadcast: InetAddress,
        val prefixBits: Int,
    )

    private val stands = ConcurrentHashMap<String, Stand>()
    private val pairing = mutableListOf<InetAddress>()
    private var ears: DatagramSocket? = null

    @Synchronized
    fun listen(addresses: List<String>): List<String> {
        for (address in stands.keys - addresses.toSet()) stands.remove(address)?.end()
        for (address in addresses) {
            if (stands[address]?.closed == false) continue
            val link = linkOf(address) ?: continue
            // An address still being taken away, or a port in use: the caller
            // sees it missing from the answer and asks again a second later.
            runCatching { Stand(link) }
                .onSuccess { stands[address] = it }
                .onFailure { report("cannot stand on $address: $it") }
        }
        if (addresses.isEmpty()) {
            ears?.close()
        } else if (ears?.isClosed != false) {
            ears = runCatching(::openEars).getOrNull()
        }
        return stands.filterValues { !it.closed }.keys.toList()
    }

    fun announce(beacons: Map<String, String>, leaving: Boolean) {
        for ((address, beacon) in beacons) {
            val stand = stands[address] ?: continue
            val bytes = beacon.toByteArray(Charsets.UTF_8)
            stand.beacon = bytes.takeUnless { leaving }
            stand.shout(bytes)
        }
    }

    /** The PC whose packets reach Relay from this loopback port, for the screen that lists PCs. */
    fun pcBehind(flowPort: Int): String? = stands.values.firstNotNullOfOrNull { it.pcBehind(flowPort) }

    override fun close() {
        listen(emptyList())
    }

    /**
     * Hears probes sent to a broadcast address, which a socket bound to one of
     * the phone's own addresses does not. It never sends.
     */
    private fun openEars(): DatagramSocket {
        val socket = shared(InetSocketAddress(ports.discovery))
        background("ears") {
            hear(socket) { asker ->
                stands.values.firstOrNull { Beacon.inSameNetwork(it.link.address, asker, it.link.prefixBits) }
            }
        }
        return socket
    }

    /** Relay itself may still hold the discovery port, so it has to be shared. */
    private fun shared(at: InetSocketAddress) = DatagramSocket(null).apply {
        reuseAddress = true
        broadcast = true
        bind(at)
    }

    private fun hear(socket: DatagramSocket, standFor: (InetAddress) -> Stand?) = socket.use {
        val packet = DatagramPacket(ByteArray(MAX_PROBE), MAX_PROBE)
        while (true) {
            packet.length = MAX_PROBE
            socket.receive(packet)
            if (!Beacon.isProbe(String(packet.data, 0, packet.length, Charsets.UTF_8))) continue
            val stand = standFor(packet.address) ?: continue
            stand.beacon?.let { stand.say(it, packet.socketAddress) }
        }
    }

    /** Everything held on one address of the phone. */
    private inner class Stand(val link: Link) : Closeable {
        @Volatile
        var closed = false
            private set

        @Volatile
        var beacon: ByteArray? = null

        private val held = mutableListOf<Closeable>()
        private val workers = mutableListOf<Thread>()
        private val flows = ConcurrentHashMap<SocketAddress, DatagramSocket>()

        private val tunnel: DatagramSocket
        private val door: ServerSocket
        private val voice: DatagramSocket

        /** Broadcasts leave from a port of their own, as Relay's do; [voice] only answers. */
        private val shouter: DatagramSocket

        init {
            try {
                tunnel = DatagramSocket(InetSocketAddress(link.address, ports.tunnel)).also { held += it }
                pin(tunnel, link)
                voice = shared(InetSocketAddress(link.address, ports.discovery)).also { held += it }
                pin(voice, link)
                shouter = shared(InetSocketAddress(link.address, 0)).also { held += it }
                pin(shouter, link)
                // Not pinned: an accepted connection takes the mark of the packet
                // that opened it, and that already leads back to the PC.
                door = ServerSocket().also { held += it }
                door.reuseAddress = true
                door.bind(InetSocketAddress(link.address, ports.pairing))
            } catch (e: Exception) {
                close()
                throw e
            }
            serve("tunnel", ::carryTunnel)
            serve("pairing", ::carryPairings)
            serve("voice") { hear(voice) { this } }
        }

        /** Any of the three stopping means the address is going: give it all up, and be asked again. */
        private fun serve(name: String, work: () -> Unit) {
            workers += background(name) {
                try {
                    work()
                } finally {
                    close()
                }
            }
        }

        /**
         * Closes, and waits until the ports are free: a thread still inside
         * accept() holds its port for a moment after the socket is closed, and
         * Relay may be about to take that port back.
         */
        fun end() {
            close()
            workers.forEach { it.join(END_MS) }
        }

        fun pcBehind(flowPort: Int): String? =
            flows.entries.firstOrNull { it.value.localPort == flowPort }
                ?.let { (pc, _) -> (pc as InetSocketAddress).run { "${address.hostAddress}:$port" } }

        fun shout(bytes: ByteArray) {
            val to = InetSocketAddress(link.broadcast, ports.discovery)
            runCatching { shouter.send(DatagramPacket(bytes, bytes.size, to)) }
        }

        fun say(bytes: ByteArray, to: SocketAddress) {
            runCatching { voice.send(DatagramPacket(bytes, bytes.size, to)) }
        }

        override fun close() {
            closed = true
            held.forEach { runCatching { it.close() } }
            flows.values.forEach { it.close() }
        }

        private fun carryTunnel() {
            val buffer = ByteArray(MAX_DATAGRAM)
            val fromPc = DatagramPacket(buffer, buffer.size)
            while (true) {
                fromPc.length = buffer.size
                tunnel.receive(fromPc)
                val pc = fromPc.socketAddress
                val flow = flows[pc] ?: openFlow(pc, buffer, fromPc.length) ?: continue
                try {
                    flow.send(DatagramPacket(buffer, fromPc.length, LOOPBACK, endpointPort))
                } catch (_: IOException) {
                    flow.close() // Relay's endpoint is gone; its reader forgets the flow.
                }
            }
        }

        /**
         * Only what looks like WireGuard opens a flow, so noise on the port costs nothing. A
         * PC that was connected before this stood here goes on with data, not a handshake.
         * Relay has to hear it here at once: until then it answers from its own port, and an
         * answer from there leads the PC back to where nothing it sends arrives.
         */
        private fun openFlow(pc: SocketAddress, packet: ByteArray, length: Int): DatagramSocket? {
            if (!(isHandshake(packet, length) || isData(packet, length)) || flows.size >= MAX_FLOWS) return null
            val address = (pc as InetSocketAddress).address
            if (flows.keys.count { (it as InetSocketAddress).address == address } >= MAX_FLOWS_PER_PC) return null
            val flow = try {
                DatagramSocket(InetSocketAddress(LOOPBACK, 0)).apply { connect(LOOPBACK, endpointPort) }
            } catch (_: IOException) {
                return null
            }
            flow.soTimeout = UNANSWERED_MS
            flows[pc] = flow
            if (closed) flow.close()
            background("flow") {
                try {
                    answer(flow, pc)
                } finally {
                    flows.remove(pc, flow)
                    flow.close()
                }
            }
            return flow
        }

        private fun answer(flow: DatagramSocket, pc: SocketAddress) {
            val buffer = ByteArray(MAX_DATAGRAM)
            val fromRelay = DatagramPacket(buffer, buffer.size)
            while (true) {
                fromRelay.length = buffer.size
                flow.receive(fromRelay)
                // Relay answers only a PC that holds a key it gave out.
                flow.soTimeout = SILENT_MS
                runCatching { tunnel.send(DatagramPacket(buffer, fromRelay.length, pc)) }
            }
        }

        private fun carryPairings() {
            while (true) {
                val pc = door.accept()
                val from = pc.inetAddress
                val admitted = synchronized(pairing) {
                    pairing.size < MAX_PAIRINGS && pairing.count { it == from } < MAX_PAIRINGS_PER_PC && pairing.add(from)
                }
                if (!admitted) {
                    pc.close()
                    continue
                }
                background("pairing") {
                    try {
                        carryPairing(pc)
                    } finally {
                        synchronized(pairing) { pairing.remove(from) }
                    }
                }
            }
        }
    }

    private fun carryPairing(pc: Socket) = pc.use {
        Socket().use { relay ->
            relay.connect(InetSocketAddress(LOOPBACK, doorPort), CONNECT_MS)
            relay.getOutputStream().write(token + pc.inetAddress.address)
            pc.soTimeout = pairingMs
            relay.soTimeout = pairingMs
            val answered = AtomicLong(System.nanoTime())
            val answer = background("pairing answer") {
                // Closing both is what ends the copy below, whichever side left first.
                pc.use {
                    relay.use {
                        relay.getInputStream().carryTo(pc.getOutputStream()) { answered.set(System.nanoTime()) }
                    }
                }
            }
            val asking = pc.getInputStream()
            while (true) {
                try {
                    asking.carryTo(relay.getOutputStream())
                    break
                } catch (e: SocketTimeoutException) {
                    // A browser asks once and then only listens, for as long as the installer takes (ADR-0024).
                    if (System.nanoTime() - answered.get() > TimeUnit.MILLISECONDS.toNanos(pairingMs.toLong())) throw e
                }
            }
            // The PC has finished asking, not necessarily listening.
            relay.shutdownOutput()
            answer.join()
        }
    }

    private fun InputStream.carryTo(to: OutputStream, moved: () -> Unit = {}) {
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) return
            to.write(buffer, 0, count)
            moved()
        }
    }

    companion object {
        const val TUNNEL_PORT = 51822
        const val TOKEN_BYTES = 32

        /**
         * [first], or the next port nobody holds. Android hands this range out to any socket
         * that asks for "some port", so another app can sit on [TUNNEL_PORT] for as long as
         * it runs, and a helper that insisted on it would never start. The port is asked for
         * on every address, so one held on any of them counts.
         */
        fun freeTunnelPort(first: Int = TUNNEL_PORT): Int =
            (first until first + PORT_TRIES).firstOrNull { port ->
                runCatching { DatagramSocket(port).close() }.isSuccess
            } ?: first

        private const val PORT_TRIES = 20

        private val LOOPBACK = PairingServer.LOOPBACK

        private const val MAX_DATAGRAM = 65_535
        private const val MAX_PROBE = 512
        private const val MAX_FLOWS = 64
        private const val MAX_PAIRINGS = 32

        /** So one computer on the network cannot take every place. */
        private const val MAX_FLOWS_PER_PC = 16
        private const val MAX_PAIRINGS_PER_PC = 4
        private const val CONNECT_MS = 3_000
        private const val END_MS = 500L

        /** A flow Relay has not answered is not a PC it knows. */
        private const val UNANSWERED_MS = 10_000

        /** WireGuard rekeys every two minutes, so a live PC is answered sooner than this. */
        private const val SILENT_MS = 180_000

        /** WireGuard's handshake initiation: type 1, three zero bytes, 148 in all. */
        internal fun isHandshake(packet: ByteArray, length: Int): Boolean =
            length == 148 && packet[0].toInt() == 1 &&
                packet[1].toInt() == 0 && packet[2].toInt() == 0 && packet[3].toInt() == 0

        /** WireGuard's data message: a header of 16 bytes, padded contents, a tag of 16. */
        internal fun isData(packet: ByteArray, length: Int): Boolean =
            length >= 32 && length % 16 == 0 && packet[0].toInt() == 4 &&
                packet[1].toInt() == 0 && packet[2].toInt() == 0 && packet[3].toInt() == 0

        /** A socket that closed or went quiet is how every one of these ends. */
        private fun background(name: String, work: () -> Unit): Thread =
            thread(isDaemon = true, name = "relay-lan-$name") {
                try {
                    work()
                } catch (_: IOException) {
                }
            }
    }
}

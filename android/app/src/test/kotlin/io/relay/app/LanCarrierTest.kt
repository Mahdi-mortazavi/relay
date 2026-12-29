package io.relay.app

import io.relay.app.net.Beacon
import io.relay.app.net.lan.LanCarrier
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * The part of the LAN helper that needs no Android (ADR-0013), over real
 * sockets: 127.0.0.2 plays the phone's Wi-Fi address and 127.0.0.1 is where
 * Relay's own ports are. That a VPN leaves it alone is what
 * `.github/scripts/shizuku-e2e.sh` measures; here it is only what is carried.
 */
class LanCarrierTest {

    private val lan = InetAddress.getByName("127.0.0.2")
    private val home = InetAddress.getByName("127.0.0.1")
    private val relayEndpoint = DatagramSocket(InetSocketAddress(home, 0)).apply { soTimeout = 3_000 }
    private val relayDoor = ServerSocket(0, 5, home).apply { soTimeout = 3_000 }
    private val token = ByteArray(LanCarrier.TOKEN_BYTES) { it.toByte() }
    private val ports = LanCarrier.Ports(freePort(), freePort(), freePort())
    private var pinned = 0
    private val carrier = LanCarrier(
        endpointPort = relayEndpoint.localPort,
        doorPort = relayDoor.localPort,
        token = token,
        ports = ports,
        linkOf = { if (it == "127.0.0.2") LanCarrier.Link(1, lan, lan, 8) else null },
        pin = { _, _ -> pinned++ },
        pairingMs = 1_000,
    )

    private fun freePort() = ServerSocket(0).use { it.localPort }

    @After
    fun tearDown() {
        carrier.close()
        relayEndpoint.close()
        relayDoor.close()
    }

    private val handshake = ByteArray(148).also { it[0] = 1 }

    private fun DatagramSocket.sendTo(bytes: ByteArray, port: Int) =
        send(DatagramPacket(bytes, bytes.size, lan, port))

    private fun DatagramSocket.take(): DatagramPacket =
        DatagramPacket(ByteArray(2048), 2048).also(::receive)

    private fun DatagramSocket.hearsNothing(): Boolean {
        soTimeout = 400
        return try {
            take()
            false
        } catch (_: SocketTimeoutException) {
            true
        }
    }

    @Test
    fun `stands only on an address that is a link of this phone`() {
        assertEquals(listOf("127.0.0.2"), carrier.listen(listOf("127.0.0.2", "8.8.8.8")))
        assertEquals("every UDP socket that sends is pinned", 3, pinned)
    }

    @Test
    fun `a tunnel port another app holds is passed over`() {
        val first = LanCarrier.freeTunnelPort()
        assertEquals("free is free", first, LanCarrier.freeTunnelPort(first))
        // On one address only, as a VPN or a call holds it, and on every address.
        for (held in listOf(InetSocketAddress(home, first), InetSocketAddress(first))) {
            DatagramSocket(held).use {
                val next = LanCarrier.freeTunnelPort(first)
                assertTrue("$held is held, and $next was chosen", next > first)
                DatagramSocket(next).close()
            }
        }
    }

    @Test
    fun `a handshake reaches the endpoint and its answer reaches the same PC`() {
        carrier.listen(listOf("127.0.0.2"))
        DatagramSocket().use { pc ->
            pc.soTimeout = 3_000
            pc.sendTo(handshake, ports.tunnel)
            val arrived = relayEndpoint.take()
            assertArrayEquals(handshake, arrived.data.copyOf(arrived.length))
            assertEquals("Relay is told which PC is behind the port", "127.0.0.1:${pc.localPort}", carrier.pcBehind(arrived.port))

            relayEndpoint.send(DatagramPacket("answer".toByteArray(), 6, arrived.socketAddress))
            val back = pc.take()
            assertEquals("answer", String(back.data, 0, back.length))
            assertEquals("from the address the PC wrote to", InetSocketAddress(lan, ports.tunnel), back.socketAddress)

            // Once open, the flow carries whatever the tunnel does.
            pc.sendTo("data".toByteArray(), ports.tunnel)
            assertEquals(4, relayEndpoint.take().length)
        }
    }

    @Test
    fun `a PC that was connected before goes on without a handshake`() {
        carrier.listen(listOf("127.0.0.2"))
        val keepalive = ByteArray(32).also { it[0] = 4 }
        DatagramSocket().use { pc ->
            pc.soTimeout = 3_000
            pc.sendTo(keepalive, ports.tunnel)
            val arrived = relayEndpoint.take()
            assertArrayEquals(keepalive, arrived.data.copyOf(arrived.length))
            relayEndpoint.send(DatagramPacket("answer".toByteArray(), 6, arrived.socketAddress))
            assertEquals(6, pc.take().length)
        }
    }

    @Test
    fun `what is not WireGuard does not reach the endpoint`() {
        carrier.listen(listOf("127.0.0.2"))
        DatagramSocket().use {
            it.sendTo(ByteArray(148) { 4 }, ports.tunnel)
            it.sendTo(ByteArray(33).also { data -> data[0] = 4 }, ports.tunnel)
            it.sendTo(ByteArray(16).also { data -> data[0] = 4 }, ports.tunnel)
        }
        assertTrue(relayEndpoint.hearsNothing())
    }

    @Test
    fun `a pairing connection is introduced with the token and the PC's address`() {
        carrier.listen(listOf("127.0.0.2"))
        Socket(lan, ports.pairing).use { pc ->
            pc.soTimeout = 3_000
            pc.getOutputStream().write("ask\n".toByteArray())
            relayDoor.accept().use { relay ->
                val said = ByteArray(token.size + 4)
                val input = DataInputStream(relay.getInputStream())
                input.readFully(said)
                assertArrayEquals(token + pc.localAddress.address, said)
                assertEquals("ask", input.bufferedReader().readLine())
                relay.getOutputStream().write("answer\n".toByteArray())
            }
            assertEquals("answer", pc.getInputStream().bufferedReader().readLine())
        }
    }

    @Test
    fun `an answer that takes longer than the patience with silence arrives whole`() {
        carrier.listen(listOf("127.0.0.2"))
        Socket(lan, ports.pairing).use { pc ->
            pc.soTimeout = 3_000
            pc.getOutputStream().write("GET\n".toByteArray())
            relayDoor.accept().use { relay ->
                DataInputStream(relay.getInputStream()).readFully(ByteArray(token.size + 4 + 4))
                // The PC has nothing more to say all the while.
                repeat(8) {
                    relay.getOutputStream().write(it)
                    Thread.sleep(400)
                }
            }
            assertArrayEquals(ByteArray(8) { it.toByte() }, pc.getInputStream().readBytes())
        }
    }

    @Test
    fun `a connection on which nobody speaks is ended`() {
        carrier.listen(listOf("127.0.0.2"))
        Socket(lan, ports.pairing).use { pc ->
            pc.soTimeout = 5_000
            relayDoor.accept().use { assertEquals(-1, pc.getInputStream().read()) }
        }
    }

    @Test
    fun `a probe is answered with the last beacon, and not after leaving`() {
        carrier.listen(listOf("127.0.0.2"))
        DatagramSocket().use { pc ->
            pc.soTimeout = 3_000
            carrier.announce(mapOf("127.0.0.2" to "here"), leaving = false)
            pc.sendTo(Beacon.probeDatagram(), ports.discovery)
            val answer = pc.take()
            assertEquals("here", String(answer.data, 0, answer.length))
            assertEquals("a firewall lets the answer back only from the port asked", ports.discovery, answer.port)

            carrier.announce(mapOf("127.0.0.2" to "gone"), leaving = true)
            pc.sendTo(Beacon.probeDatagram(), ports.discovery)
            assertTrue(pc.hearsNothing())
        }
    }

    @Test
    fun `giving up an address frees its ports`() {
        carrier.listen(listOf("127.0.0.2"))
        assertEquals(emptyList<String>(), carrier.listen(emptyList()))
        ServerSocket(ports.pairing, 1, lan).close()
        DatagramSocket(InetSocketAddress(lan, ports.tunnel)).close()
        assertNull(carrier.pcBehind(1))
    }
}

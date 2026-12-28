package io.relay.app

import io.relay.app.core.PeerPool
import io.relay.app.core.QrPayload
import io.relay.app.core.WgConfig
import io.relay.app.service.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerPoolTest {

    private val keys = WgConfig.KeySet(
        serverPrivateKey = "P2GJ1aWQb5UrrLNLl/iwYX/AA8K6C/BS9L1e2Jnewpo=",
        serverPublicKey = "a1yn3fwDEBl6ZPc+KD67rwGn0oia5dlFElp9lkWxGI4=",
        clientPrivateKey = "6dE0jvo6/PbUqznG29Xkno78HyGGwtH1UYl3WXQEkZQ=",
        clientPublicKey = "alMc1KaITw/vbYW3PmNUub6swP8d+rw3I0fu01FVefc=",
    )

    @Test
    fun `peer pool allocates distinct ips and keys per pc`() {
        val endpoint = Endpoint()
        val pool = pool()

        val pc1 = endpoint.pair(pool, "192.168.43.10")!!
        val pc2 = endpoint.pair(pool, "192.168.43.11")!!

        assertEquals("10.13.37.3", pc1.ipv4)
        assertEquals("fd13:37::3", pc1.ipv6)
        assertEquals("10.13.37.4", pc2.ipv4)
        assertEquals("fd13:37::4", pc2.ipv6)
        assertNotEquals(pc1.clientPublicKey, pc2.clientPublicKey)

        val params = pool.toWgParams(pc2, dns = "9.9.9.9", dohUrl = "https://dns.quad9.net/dns-query")
        assertEquals("10.13.37.4/32", params.clientAddress)
        assertEquals("fd13:37::4/128", params.clientIpv6)
        assertEquals("fd13:37::1", params.dnsIpv6)
        assertEquals("https://dns.quad9.net/dns-query", params.dohUrl)
        assertEquals("0.0.0.0/0,::/0", params.allowedIps)
    }

    @Test
    fun `pairing again keeps the address and replaces the key`() {
        val endpoint = Endpoint()
        val pool = pool()
        val first = endpoint.pair(pool, "192.168.43.10")!!
        now += PeerPool.OVERLAP_MS
        val second = endpoint.pair(pool, "192.168.43.10")!!

        // An address can belong to a different computer by now, so it must not
        // be answered with the key the last one was given.
        assertNotEquals(first.clientPrivateKey, second.clientPrivateKey)
        assertEquals(first.ipv4, second.ipv4)
        assertEquals(mapOf(second.clientPublicKey to second.allowedIpsForServer), endpoint.peers)
    }

    @Test
    fun `a request the pc gave up on does not take the key of the one it is using`() {
        val endpoint = Endpoint()
        val pool = pool()
        val used = endpoint.pair(pool, "192.168.43.10")!!
        now += 10
        val late = endpoint.pair(pool, "192.168.43.10")!!

        assertNotEquals("one address cannot lead to two keys", used.ipv4, late.ipv4)
        assertNotEquals(used.clientPrivateKey, late.clientPrivateKey)
        assertEquals(setOf(used.clientPublicKey, late.clientPublicKey), endpoint.peers.keys)

        // Pairing again later clears both away.
        now += PeerPool.OVERLAP_MS
        val next = endpoint.pair(pool, "192.168.43.10")!!
        assertEquals(setOf(next.clientPublicKey), endpoint.peers.keys)
    }

    @Test
    fun `one pc asking again and again cannot fill the pool`() {
        val endpoint = Endpoint()
        val pool = pool()
        repeat(500) {
            now += 10
            endpoint.pair(pool, "192.168.43.10")!!
        }
        assertEquals(PeerPool.MAX_OVERLAP + 1, endpoint.peers.size)
        assertTrue(endpoint.pair(pool, "192.168.43.11") != null)
    }

    @Test
    fun `a pc that would ignore its address gets the peer whose address it uses`() {
        val endpoint = Endpoint()
        val pool = pool()

        val old = endpoint.pair(pool, "192.168.43.10", usesItsAddress = false)!!

        assertEquals(WgConfig.CLIENT_TUNNEL_IP, old.ipv4)
        assertEquals(keys.clientPrivateKey, old.clientPrivateKey)
        assertTrue("it is already on the endpoint", endpoint.peers.isEmpty())
    }

    @Test
    fun `a peer the endpoint refuses is not handed out and is tried again`() {
        val endpoint = Endpoint(accepts = false)
        val pool = pool()
        assertNull(endpoint.pair(pool, "192.168.43.10"))

        endpoint.accepts = true
        val retried = endpoint.pair(pool, "192.168.43.10")!!
        assertTrue(retried.clientPublicKey in endpoint.peers)
    }

    @Test
    fun `a full pool refuses rather than sharing a key`() {
        val endpoint = Endpoint()
        val pool = pool()
        val given = (1..251).map { endpoint.pair(pool, "pc$it")!!.ipv4 }

        assertEquals(251, given.toSet().size)
        assertNull(endpoint.pair(pool, "one too many"))
    }

    @Test
    fun `the qr describes the tunnel the shared vector describes`() {
        val vector = SharedContracts.json("test-vectors.json").jsonObject.getValue("valid").jsonArray
            .map { it.jsonObject.getValue("payload").jsonObject }
            .single { "transport" in it }
        val expected = Json.decodeFromJsonElement(QrPayload.serializer(), vector).wg!!
        val vectorKeys = keys.copy(
            serverPublicKey = expected.serverPublicKey,
            clientPrivateKey = expected.clientPrivateKey,
        )
        val pool = PeerPool(vectorKeys.serverPublicKey, vectorKeys.endpointPort, vectorKeys) { "" to "" }

        assertEquals(expected, pool.toWgParams(pool.initialAllocation))
    }

    private var minted = 0
    private var now = 1_000_000L

    private fun pool() = PeerPool(keys.serverPublicKey, keys.endpointPort, keys, { now }) {
        minted++
        "priv$minted" to "pub$minted"
    }

    /** What the WireGuard endpoint would hold. */
    private class Endpoint(var accepts: Boolean = true) {
        val peers = mutableMapOf<String, String>()

        fun pair(pool: PeerPool, client: String, usesItsAddress: Boolean = true) = pool.pair(
            clientId = client,
            usesItsAddress = usesItsAddress,
            addPeer = { key, ips -> if (accepts) peers[key] = ips; accepts },
            removePeer = { peers.remove(it) },
        )
    }

    @Test
    fun `inbound forward rule parser accepts valid rules and rejects invalid ones`() {
        val rule = Settings.parseInboundForwardRule("tcp:8080->10.13.37.2:8080")
        assertEquals("tcp", rule?.proto)
        assertEquals(8080, rule?.listenPort)
        assertEquals("10.13.37.2", rule?.targetHost)
        assertEquals(8080, rule?.targetPort)

        assertNull(Settings.parseInboundForwardRule("icmp:8080->10.13.37.2:80"))
        assertNull(Settings.parseInboundForwardRule("tcp:99999->10.13.37.2:80"))
        assertNull(Settings.parseInboundForwardRule("bad"))
        // Android would refuse the port, and Go would refuse the name.
        assertNull(Settings.parseInboundForwardRule("tcp:80->10.13.37.2:80"))
        assertNull(Settings.parseInboundForwardRule("tcp:8080->my-pc:80"))
    }
}

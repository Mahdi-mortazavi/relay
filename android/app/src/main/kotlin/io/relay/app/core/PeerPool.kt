package io.relay.app.core

import java.util.concurrent.ConcurrentHashMap

/**
 * Allocates distinct WireGuard tunnel addresses (`10.13.37.k` and `fd13:37::k`)
 * and per-client key pairs so multiple PCs can share one session simultaneously
 * without colliding on cryptokey routing.
 */
class PeerPool(
    private val serverPublicKey: String,
    private val endpointPort: Int,
    initialKeys: WgConfig.KeySet,
    private val generateClientKeyPair: () -> Pair<String, String>,
) {
    data class PeerAllocation(
        val clientId: String,
        val slot: Int,
        val clientPrivateKey: String,
        val clientPublicKey: String,
        val ipv4: String,
        val ipv6: String,
    ) {
        val allowedIpsForServer: String get() = "$ipv4/32,$ipv6/128"
    }

    private val peers = ConcurrentHashMap<String, PeerAllocation>()

    init {
        peers[INITIAL_PEER_ID] = PeerAllocation(
            clientId = INITIAL_PEER_ID,
            slot = 2,
            clientPrivateKey = initialKeys.clientPrivateKey,
            clientPublicKey = initialKeys.clientPublicKey,
            ipv4 = WgConfig.CLIENT_TUNNEL_IP,
            ipv6 = WgConfig.CLIENT_TUNNEL_IPV6,
        )
    }

    val initialAllocation: PeerAllocation get() = peers.getValue(INITIAL_PEER_ID)

    /**
     * The peer [clientId] is to use for this pairing, already on the endpoint, or
     * null if it cannot have one -- in which case it must be refused, because a
     * configuration for a peer the endpoint does not know never handshakes.
     *
     * A PC that [usesItsAddress] gets a slot of its own (3..253). Pairing again
     * keeps the slot and replaces the key: [clientId] may be only an address, and
     * an address passes from one computer to another. A PC that does not is
     * always 10.13.37.2 whatever it is told, so it gets the QR's peer; any other
     * would handshake and carry nothing. See /shared/pairing-beacon.md,
     * "Addresses inside the tunnel".
     */
    @Synchronized
    fun pair(
        clientId: String,
        usesItsAddress: Boolean,
        addPeer: (publicKey: String, allowedIps: String) -> Boolean,
        removePeer: (publicKey: String) -> Unit,
    ): PeerAllocation? {
        if (!usesItsAddress) return initialAllocation
        val previous = peers[clientId]
        val taken = peers.values.map { it.slot }
        val slot = previous?.slot ?: (FIRST_SLOT..MAX_SLOT).firstOrNull { it !in taken } ?: return null
        previous?.let { removePeer(it.clientPublicKey) }
        val (priv, pub) = generateClientKeyPair()
        val allocation = PeerAllocation(
            clientId = clientId,
            slot = slot,
            clientPrivateKey = priv,
            clientPublicKey = pub,
            ipv4 = "10.13.37.$slot",
            ipv6 = "fd13:37::${slot.toString(16)}",
        )
        if (!addPeer(pub, allocation.allowedIpsForServer)) {
            peers.remove(clientId)
            return null
        }
        peers[clientId] = allocation
        return allocation
    }

    fun toWgParams(
        allocation: PeerAllocation,
        dns: String = WgConfig.DEFAULT_DNS,
        dohUrl: String? = null,
        dualStackIpv6: Boolean = true,
    ): WgParams = WgParams(
        serverPublicKey = serverPublicKey,
        clientPrivateKey = allocation.clientPrivateKey,
        allowedIps = if (dualStackIpv6) WgConfig.CLIENT_ALLOWED_IPS_DUAL else WgConfig.CLIENT_ALLOWED_IPS,
        endpointPort = endpointPort,
        dns = dns.ifBlank { WgConfig.DEFAULT_DNS },
        clientAddress = "${allocation.ipv4}/32",
        clientIpv6 = if (dualStackIpv6) "${allocation.ipv6}/128" else null,
        dnsIpv6 = if (dualStackIpv6) WgConfig.SERVER_TUNNEL_IPV6 else null,
        dohUrl = dohUrl?.takeIf { it.isNotBlank() },
    )

    fun snapshot(): List<PeerAllocation> = peers.values.sortedBy { it.slot }

    companion object {
        const val INITIAL_PEER_ID = "primary"
        private const val FIRST_SLOT = 3 // 2 is the QR's peer
        private const val MAX_SLOT = 253
    }
}

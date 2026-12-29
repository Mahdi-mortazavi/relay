package io.relay.app.net

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.relay.app.core.PairingCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

/** From linux/in.h; OsConstants has no name for it. */
internal const val IP_UNICAST_IF = 50

/**
 * Announces this phone on the local network so a PC can find it from a
 * two-digit code instead of an eight-character one.
 *
 * Contract: /shared/pairing-beacon.md.
 *
 * Sends to the broadcast address of every up, non-loopback interface rather
 * than to 255.255.255.255: Android drops the latter on some hotspot
 * configurations, and a phone acting as a hotspot has the interface that
 * matters sitting behind a route the global address does not reach.
 */
class Beacon(
    private val code: String,
    private val mode: String,
    private val host: String,
    private val port: Int,
    private val deviceName: String?,
    /**
     * Where this phone will hand out a tunnel configuration, or null when it
     * could not bind that port. Null means the beacon omits `pairingPort`, which
     * the contract defines as "QR only" — the PC then says to scan rather than
     * reporting a correct code as invalid.
     * See /shared/pairing-beacon.md → "The pairing exchange".
     */
    private val pairingPort: Int? = null,
    /**
     * What to put in `blocked`, asked once per datagram.
     *
     * A supplier rather than a value because the answer changes inside a
     * session: lockdown is read when sharing starts, and a PC going unanswered
     * is only known twenty seconds after one asks. The beacon already rebuilds
     * its payload every tick, so this costs nothing and means the field is
     * never a second out of date. See [VpnLockdown.blockedValue].
     */
    private val blocked: () -> String? = { null },
    private val intervalMs: Long = INTERVAL_MS,
    /**
     * Something else that stands on the LAN for this phone (ADR-0013). Given one
     * datagram per address, it broadcasts them and answers probes with them;
     * false means it is gone, and this class uses its own sockets again.
     */
    private val carry: ((beacons: Map<String, String>, leaving: Boolean) -> Boolean)? = null,
    /**
     * Addresses of PCs that paired lately. They are told directly too: a PC's firewall drops a
     * broadcast nobody allowed, and the probe that opens it does not arrive under a strict VPN.
     */
    private val knownPcs: () -> List<String> = { emptyList() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var answerJob: Job? = null

    /** The socket on [PORT]: a PC's firewall lets in what comes from the port it has just asked. */
    @Volatile
    private var answering: DatagramSocket? = null

    /**
     * Whether this phone can be found on the network at all — i.e. whether the
     * two-digit code means anything.
     *
     * The two-digit code is a *selector*: it carries no address, so it is only
     * useful if a PC can hear this phone. On a network that supports neither
     * path — no interface with a broadcast address, and 47654 already taken so
     * probes go unanswered — the phone would still show two digits, the PC
     * would search for them forever, and the "my phone shows a longer code"
     * escape hatch on the PC led to a code the phone had decided not to print.
     * Asking this lets the UI fall back to the self-describing eight-character
     * code, which needs no discovery at all.
     */
    @Volatile
    var canAnnounce: Boolean = false
        private set

    fun start() {
        if (job != null) return

        // Bind the probe socket here rather than inside the coroutine so that
        // `canAnnounce` has an answer by the time start() returns — the caller
        // decides what to put on screen from it, and cannot wait for a
        // coroutine to be scheduled first. Both operations are local socket and
        // interface lookups; neither talks to the network.
        val probeSocket = if (carry == null) openProbeSocket() else null
        answering = probeSocket
        canAnnounce = probeSocket != null || waysOut().isNotEmpty()
        if (!canAnnounce) {
            Log.d(TAG, "no way to announce on this network; the short code would be a dead end")
        }

        job = scope.launch {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                while (isActive) {
                    // Rebuilt every tick rather than once: a cable can be
                    // plugged in, or Wi-Fi joined, long after sharing started,
                    // and the new link has to start being announced without
                    // making the person stop and start sharing again.
                    send(socket, STATE_SHARING)
                    delay(intervalMs)
                }
            }
        }
        answerJob = probeSocket?.let { socket -> scope.launch { answerProbes(socket) } }
    }

    /**
     * Replies to probes (/shared/pairing-beacon.md) with one unicast beacon.
     *
     * Broadcasting alone is not enough to be found. Windows Firewall drops
     * unsolicited inbound UDP to an unelevated app, and Relay's Windows
     * installer is per-user so it cannot add a rule — the PC never hears a word
     * of this, and the user is left holding a phone showing a code the PC
     * insists nobody is using. When the PC speaks first, its own firewall lets
     * the answer back through, so this is the path that works on a machine
     * nobody configured.
     *
     * Best effort by design: if 47654 is already taken, broadcasting still
     * happens on its own socket and the passive path still works. Failing to
     * bind must not stop the phone from sharing.
     */
    // Note: on a phone whose own VPN captures this app, an answer sent from this
    // socket is routed into the tunnel unless leaveBy names the way out — send()
    // succeeds either way. Under most full-tunnel VPNs the probe does not even
    // arrive; and Network.bindSocket fails EPERM for an app inside a VPN. See /shared/pairing-beacon.md → "The answer cannot
    // always be sent".
    private fun openProbeSocket(): DatagramSocket? = try {
        DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            soTimeout = PROBE_POLL_MS
            bind(java.net.InetSocketAddress(PORT))
        }
    } catch (e: IOException) {
        Log.d(TAG, "not answering probes: ${e.message}")
        null
    }

    private suspend fun answerProbes(socket: DatagramSocket) {
        socket.use {
            val buffer = ByteArray(512)
            while (currentCoroutineContext().isActive) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: IOException) {
                    continue // soTimeout, so cancellation is noticed promptly
                }
                // Everything else on this port is ignored, including this
                // phone's own broadcasts, which the host loops straight back.
                if (!isProbe(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))) continue
                // Answer with the address *this asker* can reach, chosen by the
                // link their probe arrived on. A single pre-built answer would
                // hand a laptop on the cable the phone's Wi-Fi address, which is
                // the same fault the broadcast had.
                val ways = waysOut()
                val way = wayTowards(packet.address, ways) ?: continue
                // Same rule as the broadcast, and for the same reason: answering
                // every probe with v1 would put two v1 addresses in front of a
                // laptop that is on both links and probes on each of them.
                val answer = payload(STATE_SHARING, way.address, way.link, versionFor(way == ways.first()))
                tell(socket, way, answer, packet.address, packet.port)
            }
        }
    }

    /** Sends [bytes] to one PC by [way]. One at a time, because the way out is the socket's and not the packet's. */
    private fun tell(socket: DatagramSocket, way: WayOut, bytes: ByteArray, pc: InetAddress, port: Int) = synchronized(socket) {
        leaveBy(socket, way.address.takeIf { sharesNetwork(way, pc) })
        try {
            socket.send(DatagramPacket(bytes, bytes.size, pc, port))
        } catch (e: IOException) {
            Log.d(TAG, "beacon to $pc failed: ${e.message}")
        }
    }

    /**
     * Names the interface that holds [address], so a VPN that let the probe in does
     * not take the answer (docs/vpn-compat.md). Refused, or null for an asker beyond
     * the link, the answer goes wherever the routes say, as it always did.
     */
    private fun leaveBy(socket: DatagramSocket, address: String?) {
        try {
            val index = address?.let { NetworkInterface.getByInetAddress(InetAddress.getByName(it)) }?.index ?: 0
            ParcelFileDescriptor.fromDatagramSocket(socket).use {
                // The kernel wants network byte order, and Android is little-endian.
                Os.setsockoptInt(it.fileDescriptor, OsConstants.IPPROTO_IP, IP_UNICAST_IF, Integer.reverseBytes(index))
            }
        } catch (e: Exception) {
            Log.d(TAG, "the answer's interface was not named: ${e.message}")
        }
    }

    /**
     * Stops announcing and sends one last datagram saying so, so a listener
     * removes this phone at once instead of waiting out its timeout.
     *
     * Not suspending, and it owns its own teardown. The first version asked the
     * *service's* scope to run the goodbye, which meant that if the service was
     * already tearing down -- the usual case -- the launch never ran, this
     * scope was never cancelled, and the loop went on broadcasting once a
     * second for the life of the process. A phone that had been told to stop
     * sharing would keep advertising a proxy that no longer existed.
     *
     * The goodbye rides a plain daemon thread for the same reason: by the time
     * anyone calls this, no coroutine scope in the app is guaranteed to still
     * be alive to carry it. Best effort -- if the network is already gone, the
     * listener falls back to its staleness timeout, which is what that timeout
     * is for.
     */
    fun stop() {
        job?.cancel()
        job = null
        answerJob?.cancel()
        answerJob = null
        // The carrier queues it, so it goes out before whatever is asked of it next.
        if (carry != null && carry(offers(STATE_STOPPED), true)) {
            scope.cancel()
            return
        }
        kotlin.concurrent.thread(isDaemon = true, name = "relay-beacon-goodbye") {
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    send(socket, STATE_STOPPED)
                }
            } catch (e: IOException) {
                Log.d(TAG, "final beacon not sent: ${e.message}")
            }
        }
        scope.cancel()
    }

    /**
     * One datagram, describing the way out it is about to take.
     *
     * [advertisedHost] is this phone's address *on the interface this copy
     * leaves by*, which is what /shared/pairing-beacon.md has always asked for
     * and what this did not do: a single payload was built with one address and
     * sent to every interface's broadcast. A broadcast only reaches its own
     * link, so a laptop on the USB cable was handed the phone's Wi-Fi address —
     * an address it usually has no route to. The phone appeared in the list and
     * nothing could connect to it, which is exactly how USB tethering failed.
     */
    private fun payload(state: String, advertisedHost: String, link: String?, version: Int): ByteArray {
        val json = JSONObject()
            .put("v", version)
            .put("code", code)
            .put("mode", mode)
            .put("host", advertisedHost)
            .put("port", port)
            .put("state", state)
        deviceName?.take(NAME_MAX)?.let { json.put("name", it) }
        pairingPort?.let { json.put("pairingPort", it) }
        // Optional by contract: a listener that does not know it ignores it,
        // and an older phone that never sends it still pairs exactly as before.
        link?.let { json.put("link", it) }
        // The one thing this phone can still say when its replies are being
        // swallowed. Only on `sharing`: a goodbye datagram removes the phone
        // from the PC's list outright, so a reason attached to it would be read
        // and then immediately thrown away.
        if (state == STATE_SHARING) blocked()?.let { json.put("blocked", it) }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    private fun send(socket: DatagramSocket, state: String) {
        val ways = waysOut()
        if (ways.isEmpty()) {
            // Nothing to announce on. Falling back to the constructor's address
            // would be worse than silence: it would put an unreachable address
            // on a link that has no listener anyway.
            return
        }
        val offers = offers(state, ways)
        if (carry != null && carry(offers, state == STATE_STOPPED)) return
        for (way in ways) {
            val bytes = offers.getValue(way.address).toByteArray(Charsets.UTF_8)
            try {
                socket.send(DatagramPacket(bytes, bytes.size, way.broadcast, PORT))
            } catch (e: IOException) {
                // One interface refusing is normal — a VPN's tun device has no
                // broadcast peer. Only every interface failing is interesting,
                // and that shows up as the PC never finding the phone.
                Log.d(TAG, "beacon to ${way.broadcast} failed: ${e.message}")
            }
        }
        val known = answering?.takeUnless { it.isClosed } ?: return
        for (pc in knownPcs()) {
            // Only on a network this phone is on now. Elsewhere the address is somebody else's.
            val address = InetAddress.getByName(pc)
            val way = ways.firstOrNull { sharesNetwork(it, address) } ?: continue
            tell(known, way, offers.getValue(way.address).toByteArray(Charsets.UTF_8), address, PORT)
        }
    }

    /**
     * What to say on each link, by the phone's address there.
     *
     * The best path keeps v1 so a client that predates paths is left with
     * exactly one address instead of listing this phone once per link and
     * refusing to connect to either. See /shared/pairing-beacon.md ->
     * "What an older client does with a second path".
     */
    private fun offers(state: String, ways: List<WayOut> = waysOut()): Map<String, String> =
        ways.withIndex().associate { (index, way) ->
            way.address to String(payload(state, way.address, way.link, versionFor(index == 0)), Charsets.UTF_8)
        }

    /**
     * The way out that shares a network with [asker].
     *
     * Matched by prefix rather than by guessing: the laptop probing over the
     * cable and the laptop probing over Wi-Fi are the same code asking the same
     * question, and the only honest answer is the address on the link the
     * question came in on. Falls back to the first way out when nothing matches,
     * which is a router doing something unusual rather than a normal setup.
     */
    private fun wayTowards(asker: InetAddress, ways: List<WayOut>): WayOut? =
        ways.firstOrNull { way -> sharesNetwork(way, asker) } ?: ways.firstOrNull()

    private fun sharesNetwork(way: WayOut, asker: InetAddress): Boolean = try {
        NetworkInterface.getNetworkInterfaces().toList().any { nic ->
            nic.interfaceAddresses.any { entry ->
                entry.address?.hostAddress == way.address &&
                    inSameNetwork(entry.address, asker, entry.networkPrefixLength.toInt())
            }
        }
    } catch (_: Exception) {
        false
    }

    /** One way out: where to shout, the address to shout about, and how good it is. */
    private data class WayOut(
        val broadcast: InetAddress,
        val address: String,
        val link: String?,
        val score: Int,
    )

    /**
     * Every link this phone can be reached on, each with its own address.
     *
     * A VPN's tun has no broadcast peer and is skipped by that alone; mobile
     * interfaces are skipped by LocalAddress, whose job is knowing which names
     * a laptop could never route to.
     */
    private fun waysOut(): List<WayOut> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nic ->
                nic.interfaceAddresses.mapNotNull { entry ->
                    val broadcast = entry.broadcast ?: return@mapNotNull null
                    val ip = entry.address?.hostAddress ?: return@mapNotNull null
                    if (!LocalAddress.isReachable(nic.name, ip)) return@mapNotNull null
                    WayOut(broadcast, ip, LocalAddress.linkKind(nic.name), LocalAddress.score(nic.name, ip))
                }
            }
            // Best first, so the head of the list is the path that keeps v1 and
            // the fallback in wayTowards is the best guess rather than whichever
            // interface the system happened to enumerate first.
            .sortedByDescending { it.score }
    } catch (e: Exception) {
        Log.d(TAG, "no interfaces to announce on: ${e.message}")
        emptyList()
    }

    companion object {
        const val PORT = 47654

        /**
         * The version every client has always spoken, and the one this phone
         * puts on its **best** path.
         */
        const val VERSION = 1

        /**
         * The version carried by every *additional* path.
         *
         * A client that predates paths requires `v == 1` and drops these, which
         * is the point: without it, a laptop on the cable and Wi-Fi at once was
         * shown the same phone twice and could not connect to either. See
         * /shared/pairing-beacon.md -> "What an older client does with a second
         * path", and the `beaconVersions` vectors.
         */
        const val VERSION_EXTRA_PATH = 2

        /** Versions this build understands when reading someone else's beacon. */
        val KNOWN_VERSIONS = setOf(VERSION, VERSION_EXTRA_PATH)

        /** [VERSION] for the phone's best way out, [VERSION_EXTRA_PATH] for the rest. */
        internal fun versionFor(isBestPath: Boolean): Int =
            if (isBestPath) VERSION else VERSION_EXTRA_PATH
        const val INTERVAL_MS = 1000L
        const val STATE_SHARING = "sharing"
        const val STATE_STOPPED = "stopped"

        /**
         * How long a blocked receive waits before looking at cancellation.
         * A probe answered a fifth of a second late is invisible to a person;
         * a coroutine that cannot be cancelled for a whole second outlives the
         * service that owns it.
         */
        const val PROBE_POLL_MS = 200

        private const val NAME_MAX = 32
        private const val TAG = "RelayBeacon"

        /**
         * The probe a listener sends (/shared/pairing-beacon.md → The probe),
         * asserted byte-for-byte against `pairingProbe.datagram` in
         * /shared/test-vectors.json by the Windows suite.
         */
        const val PROBE_JSON = """{"v":1,"probe":1}"""

        fun probeDatagram(): ByteArray = PROBE_JSON.toByteArray(Charsets.UTF_8)

        /**
         * True when [text] is a probe this phone should answer.
         *
         * Deliberately narrow, in both directions. Answering reveals that this
         * phone is sharing and at what address, so a datagram has to say the
         * version it speaks and actually ask the question before it gets a
         * reply — but a phone that answers nothing is invisible behind a
         * Windows firewall, so refusing too much is not the safe default it
         * looks like. The exact set either way is in /shared/test-vectors.json.
         *
         * Parsed with kotlinx.serialization rather than org.json so this is
         * reachable from a plain JVM test: org.json is an android.jar stub off
         * the device, and a rule this consequential being untestable until it
         * reaches hardware is how it goes wrong quietly.
         */
        fun isProbe(text: String): Boolean = try {
            val obj = Json.parseToJsonElement(text).jsonObject
            val version = obj["v"]?.jsonPrimitive?.intOrNull
            val probe = obj["probe"]?.jsonPrimitive
            version == VERSION && probe != null &&
                (probe.booleanOrNull == true || (probe.intOrNull ?: 0) != 0)
        } catch (_: Exception) {
            false // not ours; something else uses this port
        }

        /**
         * Whether two addresses sit on the same link, given that link's prefix.
         *
         * This is what decides which of the phone's addresses answers a probe,
         * so getting it wrong is not a near miss: a laptop on the cable would be
         * told the phone's Wi-Fi address and never connect. Kept here, and
         * internal, so the boundary cases are asserted off the device rather
         * than discovered on it.
         */
        internal fun inSameNetwork(a: InetAddress, b: InetAddress, prefixBits: Int): Boolean {
            val left = a.address
            val right = b.address
            if (left.size != right.size || prefixBits !in 0..(left.size * 8)) return false
            var bitsLeft = prefixBits
            for (i in left.indices) {
                if (bitsLeft <= 0) return true
                val take = minOf(8, bitsLeft)
                val mask = (0xFF shl (8 - take)) and 0xFF
                if ((left[i].toInt() and mask) != (right[i].toInt() and mask)) return false
                bitsLeft -= take
            }
            return true
        }

        /** Codes currently claimed by other phones, for [PairingCode.draw]. */
        fun observedCodes(listenMs: Long = 1200): Set<String> = try {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.broadcast = true
                socket.soTimeout = 250
                socket.bind(java.net.InetSocketAddress(PORT))
                val seen = mutableSetOf<String>()
                val deadline = System.currentTimeMillis() + listenMs
                val buffer = ByteArray(1024)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: IOException) {
                        continue // soTimeout: just keep waiting out the window
                    }
                    parseCode(String(packet.data, 0, packet.length, Charsets.UTF_8))?.let(seen::add)
                }
                seen
            }
        } catch (e: IOException) {
            // Port busy, or no permission. Drawing without knowing what is taken
            // risks a collision, which the PC handles by asking which device --
            // worse than unique, far better than refusing to share.
            Log.d(TAG, "could not survey codes in use: ${e.message}")
            emptySet()
        }

        private fun parseCode(text: String): String? = try {
            val json = JSONObject(text)
            // Both versions: a phone on two links announces v2 on the second,
            // and a survey that ignored those would happily draw a code that is
            // already in use by a phone it simply refused to hear.
            if (json.optInt("v") !in KNOWN_VERSIONS) null
            else if (json.optString("state") != STATE_SHARING) null
            else PairingCode.normalize(json.optString("code"))
        } catch (_: Exception) {
            null // not our datagram; something else uses this port
        }
    }
}

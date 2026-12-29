package io.relay.app.net

import io.relay.app.core.InstallerPage
import io.relay.app.core.TrustProof
import io.relay.app.core.WgParams
import io.relay.app.core.shortLine
import io.relay.app.service.LocalLog
import io.relay.app.service.TrustedDevices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Hands a laptop the tunnel configuration, once the person holding the phone
 * has allowed it.
 *
 * This is what makes a two-digit code work for Full Mode. The keys cannot ride
 * the beacon — a beacon is broadcast, unauthenticated, and readable by anything
 * on the network — so the beacon carries only this port and the configuration
 * comes over a connection a human has to approve.
 * Contract: /shared/pairing-beacon.md → "The pairing exchange"; ADR-0009.
 *
 * What this is worth is exactly what Fast Mode's SOCKS port was worth: anything
 * on the network can open it, and the person holding the phone is the gate. The
 * code selects; the human consents.
 */
class PairingServer(
    private val preferredPort: Int,
    private val gate: ClientGate,
    /**
     * The configuration to hand out, read at approval time rather than captured
     * at construction: sharing can rebind onto a new address mid-session, and a
     * captured host would send the laptop to where the phone used to be.
     *
     * Built for the client that asked, so the caller can also judge whether this
     * particular PC can be reached back at all. Only called once that client has
     * been allowed: it adds a peer to the endpoint.
     */
    private val configuration: (client: Client) -> Configuration?,
    /** Overridable so a test can prove the idle close without waiting it out. */
    private val idleTimeoutMs: Int = IDLE_TIMEOUT_MS,
    /**
     * The computers the person chose "Always allow" for, or null for a phone
     * that remembers nobody. ADR-0012.
     */
    private val trust: TrustedDevices? = null,
    /** Overridable so a test can know the challenge it is expected to sign. */
    private val newChallenge: () -> ByteArray = { TrustProof.newChallenge() },
    /** Where to listen, or null for every address. Loopback while [openDoor]'s caller has the LAN. */
    private val bindTo: InetAddress? = null,
    /**
     * Whether a PC may be on a USB cable right now. While it says no, a loopback
     * connection can only be an app on this phone, and is closed unanswered.
     */
    private val cable: () -> Boolean = { true },
    /** Relay for Windows, for a browser that asks (ADR-0024), or null while none is offered. */
    private val installer: () -> InstallerPage.Offer? = { null },
) {
    /** Everything a client needs, matching the `wg` block in qr-payload.schema.json. */
    data class Configuration(val host: String, val port: Int, val wg: WgParams)

    /** The PC a configuration is for. */
    data class Client(
        val address: String,
        /** The base64 key it proved it holds, or null. */
        val provenKey: String?,
        /** Whether it uses the tunnel address it is given (`addr` in the request). */
        val usesItsAddress: Boolean,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: ServerSocket? = null

    /** A browser is anybody on the network, so a few of them must not take what pairing needs. */
    private val browsers = Semaphore(MAX_BROWSERS)
    private var job: Job? = null

    /** Opens once nothing is inside accept() on [socket] any more. */
    private var accepting: CountDownLatch? = null
    private var door: ServerSocket? = null

    /** The port actually bound, or -1 before [start] succeeds. */
    var boundPort: Int = -1
        private set

    /**
     * Binds and begins serving.
     *
     * @throws IOException if the port cannot be bound. The caller turns that
     * into a phone that is QR-only rather than a phone that cannot share: the
     * beacon then omits `pairingPort`, and the PC says to scan instead of
     * reporting a correct code as invalid.
     */
    @Throws(IOException::class)
    fun start() {
        if (socket != null) return
        val server = ServerSocket(preferredPort, BACKLOG, bindTo)
        socket = server
        boundPort = server.localPort
        val done = CountDownLatch(1)
        accepting = done
        job = scope.launch {
            while (isActive) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    done.countDown()
                    return@launch // closed, or the interface went away
                }
                // One connection per coroutine: approval blocks for up to a
                // minute, and a second laptop has to be able to queue behind it
                // rather than find a port that never answers.
                val from = client.inetAddress?.takeIf { !it.isLoopbackAddress || cable() }
                launch { serve(client, from?.hostAddress) }
            }
        }
    }

    /**
     * Opens a second port, on loopback only, for the helper that stands on the
     * LAN for this phone (ADR-0013). Returns the port.
     *
     * Such a connection comes from this phone, so the PC behind it is whoever the
     * helper says. Only a caller that starts with [token] is believed: without
     * it, any app here could ask in the name of a computer already allowed.
     */
    @Throws(IOException::class)
    fun openDoor(token: ByteArray): Int {
        val opened = ServerSocket(0, BACKLOG, LOOPBACK)
        door = opened
        scope.launch {
            while (isActive) {
                val client = try {
                    opened.accept()
                } catch (_: IOException) {
                    return@launch
                }
                launch { serve(client, introduced(client, token)) }
            }
        }
        return opened.localPort
    }

    /** The PC's address from the helper's opening bytes, or null when it is not the helper. */
    private fun introduced(client: Socket, token: ByteArray): String? = try {
        client.soTimeout = INTRODUCTION_MS
        val said = ByteArray(token.size + 4)
        java.io.DataInputStream(client.getInputStream()).readFully(said)
        if (MessageDigest.isEqual(token, said.copyOf(token.size))) {
            InetAddress.getByAddress(said.copyOfRange(token.size, said.size)).hostAddress
        } else {
            null
        }
    } catch (_: IOException) {
        null
    }

    /**
     * The port is free on return: a thread still inside accept() holds it for a
     * moment after the close, and the next server may want it at once.
     */
    fun stop() {
        job?.cancel()
        job = null
        runCatching { socket?.close() }
        socket = null
        accepting?.await(STOP_MS, TimeUnit.MILLISECONDS)
        accepting = null
        runCatching { door?.close() }
        door = null
        boundPort = -1
        scope.cancel()
    }

    private suspend fun serve(client: Socket, address: String?) {
        if (address == null) {
            runCatching { client.close() }
            return
        }
        try {
            client.soTimeout = idleTimeoutMs
            val reader = client.getInputStream().bufferedReader()
            val writer = client.getOutputStream().bufferedWriter()

            val line = try {
                reader.shortLine()
            } catch (_: SocketTimeoutException) {
                // This port is reachable by anything on the network, so a socket
                // that opens and then says nothing is not held open for it.
                return
            } ?: return

            if (InstallerPage.isBrowser(line)) {
                installer()?.let { offer -> showInstaller(client, line, reader, offer, address) }
                return
            }

            when (classify(line)) {
                Request.IGNORE -> return // not ours; say nothing at all

                // Answered rather than dropped: a newer PC has to learn it is
                // talking to an older phone, instead of waiting out a timeout and
                // reporting the phone as unreachable.
                Request.WRONG_VERSION -> {
                    writer.appendLine(error(ERR_VERSION)); writer.flush()
                    LocalLog.warn(
                        LocalLog.Area.PAIRING, "A PC asked in a newer pairing version",
                        "pc" to address,
                    )
                }

                Request.PAIR -> {
                    LocalLog.info(LocalLog.Area.PAIRING, "A PC asked to pair", "pc" to address)
                    // The PC's own name, so the prompt names a computer rather
                    // than only an address — which is what the contract has
                    // always said it shows, and what this phone used to drop.
                    val name = requestName(line)

                    // A PC that sent a key is asked to prove it holds it, always
                    // -- not only when the key is on the list -- so this phone's
                    // answer never reveals who is on it. Failing to prove is not
                    // an error: the request simply carries on as an ordinary one,
                    // and an unproven key is never offered "Always allow".
                    val proven = proveKey(line, reader, writer)
                    val trusted = proven != null && trust?.isTrusted(proven) == true
                    if (trusted && proven != null) {
                        gate.admit(address)
                        trust?.used(proven, name)
                        LocalLog.info(
                            LocalLog.Area.PAIRING, "A trusted PC paired without asking",
                            "pc" to address,
                            "id" to TrustProof.fingerprint(proven),
                        )
                    }
                    val allowed = trusted || gate.authorize(address, name, proven)
                    val config = if (allowed) {
                        configuration(Client(address, proven?.let(TrustProof::encode), usesItsAddress(line)))
                    } else {
                        null
                    }
                    if (config == null) {
                        writer.appendLine(error(ERR_DENIED)); writer.flush()
                        // Warn, not error: the overwhelmingly common reason is
                        // that the person tapped Deny, which is the feature
                        // working. A reader still wants to find it quickly.
                        LocalLog.warn(
                            LocalLog.Area.PAIRING, "Refused a PC",
                            "pc" to address,
                            "reason" to if (!allowed) "not-allowed" else "no-configuration",
                        )
                        return
                    }
                    writer.appendLine(accepted(config)); writer.flush()
                    LocalLog.info(LocalLog.Area.PAIRING, "Sent the configuration", "pc" to address)
                }
            }
        } catch (_: IOException) {
            // A client that hangs up mid-exchange is ordinary, not an error
            // worth putting in front of someone.
        } finally {
            runCatching { client.close() }
        }
    }

    private fun showInstaller(client: Socket, line: String, reader: java.io.BufferedReader, offer: InstallerPage.Offer, address: String) {
        if (!browsers.tryAcquire()) return
        val out = client.getOutputStream()
        val moved = AtomicLong(System.nanoTime())
        // A write to a PC that takes nothing waits without end, so somebody else has to end it:
        // then, when the person takes the installer back, and when sharing stops.
        val guard = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                while (installer() === offer && System.nanoTime() - moved.get() < BROWSER_PATIENCE_NS) delay(500)
            } finally {
                runCatching { client.close() }
            }
        }
        try {
            LocalLog.info(LocalLog.Area.PAIRING, "A browser asked for Relay for Windows", "pc" to address)
            InstallerPage.answer(line, reader, out, offer) { moved.set(System.nanoTime()) }
            client.shutdownOutput()
        } finally {
            guard.cancel()
            browsers.release()
        }
    }

    /**
     * Sends the challenge for the key in [line] and checks the answer. The key
     * if the PC proved it holds it; null for no key, a malformed one, silence,
     * or a wrong proof -- all of which mean the same thing to everything after.
     */
    private fun proveKey(
        line: String,
        reader: java.io.BufferedReader,
        writer: java.io.BufferedWriter,
    ): ByteArray? {
        val key = requestKey(line) ?: return null
        val challenge = newChallenge()
        writer.appendLine(challengeLine(challenge)); writer.flush()
        val reply = try {
            reader.shortLine()
        } catch (_: SocketTimeoutException) {
            null
        } ?: return null
        val proof = proofOf(reply) ?: return null
        return if (TrustProof.verify(key, challenge, proof)) key else null
    }

    internal enum class Request { PAIR, WRONG_VERSION, IGNORE }

    companion object {
        /** Where the phone offers configurations. Announced in the beacon. */
        const val DEFAULT_PORT = 47655

        /** 127.0.0.1 by number; Android's getLoopbackAddress() is ::1. */
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        private const val BACKLOG = 50
        private const val MAX_BROWSERS = 6
        private val BROWSER_PATIENCE_NS = TimeUnit.SECONDS.toNanos(30)
        private const val STOP_MS = 500L
        private const val INTRODUCTION_MS = 2_000

        /** How long a connection may stay silent before it is closed. */
        const val IDLE_TIMEOUT_MS = 10_000

        const val VERSION = 1
        const val ERR_DENIED = "ERR_PAIRING_DENIED"
        const val ERR_VERSION = "ERR_PAIRING_VERSION"

        /**
         * What a line on this port means.
         *
         * Deliberately narrow in both directions, exactly as [Beacon.isProbe]
         * is. Serving anything that arrives hands key material to whatever
         * opened the socket; refusing too much leaves a laptop with no way in
         * while the phone plainly shows a code. The exact set either way is in
         * /shared/test-vectors.json → pairingExchange.
         *
         * Parsed with kotlinx.serialization rather than org.json so this is
         * reachable from a plain JVM test — org.json is an android.jar stub off
         * the device, and a rule this consequential being untestable until it
         * reaches hardware is how it goes wrong quietly.
         */
        /**
         * The name a pairing request carries, cleaned for display, or null.
         *
         * Attacker-controlled like every other name on this port: control and
         * bidi-override characters are removed so a name cannot reorder the
         * sentence it is shown in, and it is cut to 32 characters as the
         * contract allows. Blank means absent.
         */
        internal fun requestName(text: String): String? = try {
            val raw = Json.parseToJsonElement(text).jsonObject["name"]?.jsonPrimitive
                ?.takeIf { it.isString }?.content
            raw?.filter { ch ->
                !ch.isISOControl() && Character.getType(ch) != Character.FORMAT.toInt()
            }?.trim()?.take(MAX_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        /** The longest name the contract lets a request carry. */
        const val MAX_NAME = 32

        /**
         * The PC's key from a request, or null if there is none or it is not an
         * uncompressed P-256 point on the curve. Untrusted like everything else
         * here; [TrustProof.decodeKey] does the checking.
         */
        internal fun requestKey(text: String): ByteArray? = try {
            val raw = Json.parseToJsonElement(text).jsonObject["key"]?.jsonPrimitive
                ?.takeIf { it.isString }?.content
            TrustProof.decodeKey(raw)
        } catch (_: Exception) {
            null
        }

        /**
         * Whether the PC uses the `clientAddress` it is given. Only the number 1
         * says so; every PC up to 2.12 says nothing and does not.
         */
        internal fun usesItsAddress(text: String): Boolean = try {
            Json.parseToJsonElement(text).jsonObject["addr"]?.jsonPrimitive
                ?.takeIf { !it.isString }?.intOrNull == 1
        } catch (_: Exception) {
            false
        }

        /** The proof's 64 bytes from a `{"v":1,"proof":"…"}` line, or null. */
        internal fun proofOf(text: String): ByteArray? = try {
            val obj = Json.parseToJsonElement(text).jsonObject
            val ours = obj["v"]?.jsonPrimitive?.intOrNull == VERSION
            val raw = obj["proof"]?.jsonPrimitive?.takeIf { it.isString }?.content
            if (ours) TrustProof.decode(raw)?.takeIf { it.size == TrustProof.PROOF_BYTES } else null
        } catch (_: Exception) {
            null
        }

        /** The line that asks a PC to prove its key. Pinned by the shared vectors. */
        internal fun challengeLine(challenge: ByteArray): String = buildJsonObject {
            put("v", VERSION)
            put("challenge", TrustProof.encode(challenge))
        }.toString()

        internal fun classify(text: String): Request = try {
            val obj = Json.parseToJsonElement(text).jsonObject
            val version = obj["v"]?.jsonPrimitive?.intOrNull
            val pair = obj["pair"]?.jsonPrimitive
            val asks = pair != null &&
                (pair.booleanOrNull == true || (pair.intOrNull ?: 0) != 0)
            when {
                !asks || version == null -> Request.IGNORE
                version != VERSION -> Request.WRONG_VERSION
                else -> Request.PAIR
            }
        } catch (_: Exception) {
            Request.IGNORE // not ours; something else found this port
        }

        /**
         * The refusal, and the only thing a denied client ever learns.
         *
         * Built with kotlinx.serialization rather than org.json for the same
         * reason [classify] parses with it: org.json is an android.jar stub off
         * the device, and these two functions are exactly what
         * /shared/test-vectors.json pins. A response format that cannot be
         * asserted until it reaches hardware is one that drifts.
         */
        internal fun error(code: String): String = buildJsonObject {
            put("v", VERSION)
            put("error", code)
        }.toString()

        /**
         * The configuration, in the shape /shared/test-vectors.json pins. The
         * `wg` object is the one from qr-payload.schema.json, so both pairing
         * paths hand the client the same structure.
         */
        internal fun accepted(config: Configuration): String = buildJsonObject {
            put("v", VERSION)
            put("ok", 1)
            put("host", config.host)
            put("port", config.port)
            putJsonObject("wg") {
                put("serverPublicKey", config.wg.serverPublicKey)
                put("clientPrivateKey", config.wg.clientPrivateKey)
                put("allowedIps", config.wg.allowedIps)
                put("endpointPort", config.wg.endpointPort)
                put("dns", config.wg.dns)
                config.wg.clientAddress?.let { put("clientAddress", it) }
                config.wg.clientIpv6?.let { put("clientIpv6", it) }
                config.wg.dnsIpv6?.let { put("dnsIpv6", it) }
                config.wg.dohUrl?.let { put("dohUrl", it) }
            }
        }.toString()
    }
}

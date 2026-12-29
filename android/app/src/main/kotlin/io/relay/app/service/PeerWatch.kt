package io.relay.app.service

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import io.relay.app.core.ConnectionState
import io.relay.app.core.HandshakeWatch
import io.relay.app.core.HelperCall
import io.relay.app.core.PcPath
import io.relay.app.core.WarningCode
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnStatus
import io.relay.app.net.WifiDirectLink
import io.relay.app.net.lan.LanSession
import io.relay.app.net.wg.WgForwarder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Watches the tunnel for the PC: whether one is there, whether it was answered,
 * and what it moves. Holds the partial WakeLock, and only while a PC is
 * connected (ADR-0003).
 *
 * One of these lives as long as the service. [onTick] runs first on every tick;
 * the other functions are asked afresh each time, because their answers change
 * during a session.
 */
class PeerWatch(
    private val context: Context,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val onTick: (WgForwarder) -> Unit,
    private val lan: () -> LanSession?,
    private val path: () -> PcPath,
    private val wifiDirect: () -> WifiDirectLink?,
    private val cable: () -> Boolean,
    /** Whether this phone knows that its VPN drops what a PC on the network sends. */
    private val cutOff: () -> Boolean = { false },
) {

    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastTrafficPush = 0L

    /**
     * When a PC last took a configuration, which is when a handshake starts
     * being owed. Written on the pairing server's accept thread and read by the
     * peer watcher's coroutine, hence volatile. See [HandshakeWatch].
     */
    @Volatile
    private var configuredAtMs: Long? = null

    /**
     * Whether a PC has already taken a configuration and left the tunnel
     * unanswered this session. Half of what the beacon's `blocked` field is
     * built from; the other half is the lockdown setting, read fresh each time.
     */
    @Volatile
    var pcWentUnanswered = false
        private set

    /** Whether a connected PC is on the cable, as the last tick saw it. */
    @Volatile
    var pcOnCable = false
        private set

    /** How long a connected PC has not been heard from, or 0 when none is connected. */
    @Volatile
    var silentMs = 0L
        private set

    @Volatile
    private var moved = false

    /**
     * This phone is at another address now, so who is there is an open question
     * again. A PC that follows with the same keys may not handshake for two
     * minutes; what answers is that it is heard from.
     */
    fun moved() {
        moved = true
    }

    /** A PC took a configuration. It may do so before [start], which therefore clears nothing. */
    fun configured() {
        configuredAtMs = System.currentTimeMillis()
    }

    /**
     * Turns the tunnel's handshake into the "a PC is here" signal that drives
     * the screen, the wake lock and the notification.
     *
     * There is nothing else to count. Its endpoint is a UDP port, which answers
     * identically whether or not a laptop is behind it, so without this the
     * phone would say "waiting for a PC" through an entire download. WireGuard
     * itself provides the answer: a peer that is really there rekeys, and the
     * client's 25-second keepalive keeps that happening even while idle.
     */
    fun start(forwarder: WgForwarder) {
        watcher?.cancel()
        watcher = scope.launch {
            var lastCount = 0
            var saidNoReply = false
            var sayFailedAt = FAILED_DIALS_WORTH_SAYING
            var raised: WarningCode? = null
            var heardBeforeMove = emptyMap<String, Long>()
            var heardBytes = 0L
            var heardAt = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(PEER_POLL_MS)
                onTick(forwarder)
                // It can have waited for a teardown, which cleared what follows.
                if (!isActive) return@launch
                val nowSec = System.currentTimeMillis() / 1000
                val peers = EndpointStats.peers(forwarder.peersStatsJson()).map { peer ->
                    // The helper's PCs all reach the endpoint from loopback.
                    val port = peer.endpoint.removePrefix("127.0.0.1:").toIntOrNull()
                    val pc = port?.let { lan()?.pcBehind(it) }
                    if (pc == null) peer else peer.copy(endpoint = pc)
                }
                val handshake = peers.maxOfOrNull { it.lastHandshake } ?: forwarder.lastHandshakeUnix()
                val age = nowSec - handshake

                val noReply = HandshakeWatch.replyLost(
                    configuredAtMs = configuredAtMs,
                    lastHandshakeUnix = handshake,
                    nowMs = System.currentTimeMillis(),
                )
                pcWentUnanswered = noReply
                if (noReply != saidNoReply) {
                    saidNoReply = noReply
                    if (noReply) {
                        val lockdown = VpnLockdown.read(context)
                        val code = VpnLockdown.warningFor(lockdown)
                        raised = code
                        ConnectionRepository.setWarning(code, true)
                        LocalLog.warn(
                            LocalLog.Area.TUNNEL,
                            "A PC took the settings and the tunnel never handshaked; " +
                                "replies are not leaving this phone",
                            "waited_s" to (HandshakeWatch.GRACE_MS / 1000).toString(),
                            "vpn" to VpnStatus.isVpnActive(context).toString(),
                            "lockdown" to VpnLockdown.describe(lockdown),
                            "shown" to code.name,
                        )
                    } else {
                        raised?.let { ConnectionRepository.setWarning(it, false) }
                        raised = null
                    }
                }

                if (moved) {
                    moved = false
                    heardBeforeMove = peers.associate { it.publicKey to it.rxBytes }
                }
                val alive = EndpointStats.alive(peers, nowSec, heardBeforeMove)
                // The helper's PCs were given their own address above.
                pcOnCable = cable() && alive.any { it.endpoint.startsWith("127.") }
                val bytes = peers.sumOf { it.rxBytes }
                if (bytes != heardBytes || alive.isEmpty()) {
                    heardBytes = bytes
                    heardAt = SystemClock.elapsedRealtime()
                }
                silentMs = SystemClock.elapsedRealtime() - heardAt
                // Silence alone can be a PC with nothing to say. With this known it is not, and the
                // person would look at "Connected" for the three minutes a handshake counts.
                val cut = alive.isNotEmpty() && !pcOnCable && silentMs >= HelperCall.CUT_OFF_MS && cutOff()
                if (cut && lastCount > 0) {
                    LocalLog.warn(
                        LocalLog.Area.TUNNEL, "The VPN on this phone keeps the connected PC out",
                        "silent_s" to (silentMs / 1000).toString(),
                    )
                }
                val activePeers = if (peers.isNotEmpty()) {
                    if (cut) 0 else alive.size
                } else {
                    if (handshake > 0 && age in 0..PEER_ALIVE_SECONDS) 1 else 0
                }
                if (activePeers != lastCount) {
                    val prev = lastCount
                    lastCount = activePeers
                    if (prev == 0 || activePeers == 0) {
                        onClientsChanged(activePeers)
                    } else {
                        ConnectionRepository.dispatch("clientCountChanged") { current ->
                            (current as ConnectionState.Connected).copy(clientCount = activePeers)
                        }
                    }
                }

                // For the report of a PC that is connected and has no internet: this
                // is the phone's side failing, not the tunnel.
                val failed = forwarder.failedDials()
                if (failed >= sayFailedAt) {
                    sayFailedAt = failed * 2
                    LocalLog.warn(
                        LocalLog.Area.TUNNEL, "This phone could not open some of the PC's connections",
                        "failed" to failed.toString(),
                        "from_pc_bytes" to forwarder.bytesReceived().toString(),
                        "to_pc_bytes" to forwarder.bytesSent().toString(),
                        "internet" to VpnStatus.describeInternet(context),
                    )
                }

                val flows = EndpointStats.flows(forwarder.activeFlowsJson())
                ConnectionRepository.setTelemetry(
                    ConnectionRepository.LiveTelemetry(
                        peers = peers,
                        flows = flows,
                        quotaUsedBytes = forwarder.quotaUsedBytes(),
                        quotaLimitBytes = settings.quotaMb * 1024L * 1024L,
                        quotaExceeded = forwarder.quotaExceeded(),
                        path = path(),
                        pcOnCable = pcOnCable,
                        lanHelper = lan() != null,
                        ownHelper = lan()?.own == true,
                        wifiDirect = wifiDirect()?.state?.value ?: WifiDirectLink.State.Inactive,
                    ),
                )

                if (activePeers > 0) {
                    onTraffic(
                        bytesUp = forwarder.bytesReceived(),
                        bytesDown = forwarder.bytesSent(),
                    )
                }
            }
        }
    }

    fun cancel() {
        watcher?.cancel()
        watcher = null
    }

    /**
     * Forgets the session. Apart from [cancel], and after the endpoint has
     * stopped: a tick already running when it was cancelled can still take the
     * wake lock.
     */
    fun reset() {
        pcOnCable = false
        silentMs = 0L
        moved = false
        configuredAtMs = null
        pcWentUnanswered = false
        releaseWakeLock()
    }

    /**
     * The peer arriving or leaving, as [start] observes it.
     *
     * Plain methods rather than a listener interface: there was one
     * implementation of it and one caller, and the interface only existed
     * because a separate class used to raise these.
     */
    private fun onClientsChanged(devices: Int) {
        LocalLog.info(
            LocalLog.Area.TUNNEL, "Connected client count changed",
            "clients" to devices.toString(),
        )
        if (devices > 0) {
            acquireWakeLock()
            ConnectionRepository.dispatch("clientConnected") { current ->
                val advertising = current as ConnectionState.Advertising
                ConnectionState.Connected(
                    advertising.payload,
                    advertising.typedCode,
                    advertising.shortCode,
                    devices,
                )
            }
            ConnectionRepository.dispatch("clientCountChanged") { current ->
                (current as ConnectionState.Connected).copy(clientCount = devices)
            }
        } else {
            releaseWakeLock()
            ConnectionRepository.dispatch("lastClientDisconnected") { current ->
                val connected = current as ConnectionState.Connected
                ConnectionState.Advertising(connected.payload, connected.typedCode, connected.shortCode)
            }
        }
    }

    private fun onTraffic(bytesUp: Long, bytesDown: Long) {
        // Throttle: at most one state push per second.
        val now = System.currentTimeMillis()
        if (now - lastTrafficPush < 1000) return
        lastTrafficPush = now
        ConnectionRepository.dispatch("clientCountChanged") { current ->
            (current as ConnectionState.Connected).copy(bytesUp = bytesUp, bytesDown = bytesDown)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "relay:transfer")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private companion object {
        const val PEER_POLL_MS = 1000L

        /** A few failures are ordinary: hosts that are not there. */
        const val FAILED_DIALS_WORTH_SAYING = 20L

        const val PEER_ALIVE_SECONDS = EndpointStats.PEER_ALIVE_SECONDS
    }
}

package io.relay.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import io.relay.app.MainActivity
import io.relay.app.core.ConnectionState
import io.relay.app.core.ShouldRetarget
import io.relay.app.core.UpdateCheck
import io.relay.app.core.DirectPairingStrategy
import io.relay.app.core.ErrorCode
import io.relay.app.core.HandshakeWatch
import io.relay.app.core.HelperCall
import io.relay.app.core.LinkWait
import io.relay.app.core.PcPath
import io.relay.app.core.PeerPool
import io.relay.app.core.QrPayload
import io.relay.app.core.ReconnectPolicy
import io.relay.app.core.RouteChoice
import io.relay.app.core.WarningCode
import io.relay.app.core.WgConfig
import io.relay.app.net.AdbBridge
import io.relay.app.net.LinkSnapshot
import io.relay.app.net.LocalAddress
import io.relay.app.core.PairingCode
import io.relay.app.net.Beacon
import io.relay.app.net.PairingServer
import io.relay.app.net.UsbLink
import io.relay.app.net.VpnCapture
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.VpnStatus
import io.relay.app.net.WifiDirectLink
import io.relay.app.net.lan.LanCarrier
import io.relay.app.net.lan.ILanHelper
import io.relay.app.net.lan.LanSession
import io.relay.app.net.lan.LocalAdb
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.lan.ShizukuLink
import io.relay.app.net.wg.WgForwarder
import io.relay.app.net.wg.WgForwarderException
import io.relay.app.net.wg.WgForwarderProvider
import io.relay.app.net.wg.WgKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Foreground service owning the WireGuard endpoint (ADR-0003, ADR-0009). Runs with a
 * persistent notification from the first frame.
 *
 * What it says is [SharingNotification]'s, the way out is [RouteKeeper]'s, and
 * whether a PC is there is [PeerWatch]'s. The address, the helper, the cable
 * and the pairing port stay here together: they change under one lock.
 */
class SharingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pairing = DirectPairingStrategy()
    private val settings by lazy { Settings(this) }
    private val endpointSettings by lazy { EndpointSettings(settings) }
    private var beacon: Beacon? = null

    /** Null when the port could not be bound, which makes this phone QR-only. */
    private var pairingServer: PairingServer? = null

    /**
     * The code this session announces. Kept even when it is not shown, so a
     * rebind re-announces the same number rather than drawing a new one.
     */
    private var pairingCode: String? = null

    /** The code the UI shows — null when announcing cannot work here (see [pairingCode]). */
    private var shortCode: String? = null

    /**
     * What actually protects a two-digit code: the person holding the phone.
     * See /shared/pairing-beacon.md -- the code selects, the human consents.
     */
    private val clientGate get() = ConnectionRepository.clientGate
    private var currentHost: String? = null
    private var hotspotWatcher: Job? = null

    private val peers by lazy {
        PeerWatch(
            this, settings, scope,
            onTick = ::tendCable,
            lan = { lan },
            path = ::pcPath,
            wifiDirect = { wifiDirectLink },
            cable = { cableOpen },
            cutOff = { lan == null && !helperComing && vpnBlocksForCertain() },
        )
    }

    /** Where the PC's traffic goes, decided while sharing. See [RouteChoice]. */
    private val routes by lazy {
        RouteKeeper(this, settings, scope) { forwarder ->
            currentHost?.let { endpointSettings.apply(forwarder, it) }
        }
    }

    // The session's forwarder, initial keys, and multi-peer pool (ADR-0008).
    private var wgForwarder: WgForwarder? = WgForwarderProvider.create()
    private var wgKeys: WgConfig.KeySet? = null
    private var peerPool: PeerPool? = null
    private var wifiDirectLink: WifiDirectLink? = null
    private var wifiDirectTransport: Boolean = false
    private var adbTransportOnly: Boolean = false

    /** The helper standing on the LAN for this phone, or null when Relay does it itself (ADR-0013). */
    @Volatile
    private var lan: LanSession? = null

    /** Looks in a row that found Relay's own helper with nothing to do. Only the watcher touches it. */
    private var helperIdleLooks = 0

    /** When a helper that came was no use, so it is not called at every look. */
    private var helperFailedAt = 0L

    /** Whether this session has tried [startOwnHelperHere]. */
    private var startedHere = false
    private var refusedHereAt = 0L

    /**
     * A helper is on its way and has not failed yet. Until then nobody is told that the VPN keeps
     * PCs out: it is about to be no longer true, and a PC would turn away.
     */
    @Volatile
    private var helperComing = false

    /** What a PC on the cable is told about this session (ADR-0017). */
    private val sharing = object : OwnHelper.Sharing {
        // Not under a connected PC: see [tendOwnHelper].
        override fun wantsHelper() = ConnectionRepository.state.value is ConnectionState.Advertising &&
            OwnHelper.supported && settings.adbBridgeEnabled && vpnCapturesRelay() && mayUseTheNetwork()
        override fun helped() = lan != null
        override fun place(): Pair<String, Int>? {
            val state = ConnectionRepository.state.value
            if (state !is ConnectionState.Advertising && state !is ConnectionState.Connected) return null
            val keys = wgKeys ?: return null
            return currentHost?.takeUnless { adbTransportOnly }?.let { it to offeredPort(keys) }
        }
    }

    /** Sharing over the cable because there was no network, so one that appears is taken. */
    private var cableUntilNetwork = false

    /** What [tendCable] last asked for, and whether loopback is served as a result. */
    private var cableWanted = false

    @Volatile
    private var cableOpen = false

    private var qrHasIpv6 = false

    /**
     * What the beacon should say about this phone's replies, asked once per
     * datagram.
     *
     * Read at send time rather than captured, because every ground can appear
     * mid-session and the broadcast is the only channel that still leaves a
     * captured phone. See [VpnLockdown.blockedValue] and
     * /shared/pairing-beacon.md.
     */
    private fun blockedForBeacon(): String? =
        VpnLockdown.blockedValue(
            // Neither reaches the helper, so with it they are no ground to turn a PC away.
            if (lan != null || helperComing) VpnLockdown.State.OFF else VpnLockdown.read(this),
            lan == null && !helperComing && VpnStatus.isRelayIsolated(this),
            peers.pcWentUnanswered,
        )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SharingNotification(this).createChannel()
        OwnHelper.sharing = sharing
        // The list of computers the person said "Always allow" to. The pairing
        // server consults it, so it must be loaded before the first request
        // whichever of the activity and this service starts first.
        ConnectionRepository.trustedDevices.attach(
            load = { settings.trustedDevicesJson },
            save = { settings.trustedDevicesJson = it },
        )
        scope.launch {
            // Only when something these two actually show has changed.
            //
            // The byte counters update once a second while connected, and every
            // one of those used to rebuild the notification and push a fresh
            // RemoteViews across a binder to the launcher. Neither surface
            // displays bytes -- the notification counts devices, the widget
            // shows the code -- so that was a cross-process round trip every
            // second to redraw the identical pixels, on the CPU that is already
            // the bottleneck. A user reported 2.2 as slower than 2.0 at
            // transferring data; the widget push is what 2.2 added.
            var shown: String? = null
            combine(
                ConnectionRepository.state,
                ConnectionRepository.telemetry.map { it.path }.distinctUntilChanged(),
                AppLanguage.changes,
            ) { state, path, language -> Triple(state, path, language) }.collectLatest { (state, path, language) ->
                val notification = SharingNotification(this@SharingService)
                val signature = notification.visibleSignature(state, path) + ":" + language
                if (signature == shown) return@collectLatest
                shown = signature

                if (state !is ConnectionState.Idle) {
                    notification.post(state, path)
                }
                // The widget lives in the launcher's process and cannot watch a
                // flow, so it has to be pushed. Idle is included deliberately:
                // the transition a widget most needs to hear about is sharing
                // stopping.
                SharingWidgetProvider.refresh(this@SharingService)
            }
        }

        // Ask about a waiting computer even when nobody is looking at the app.
        //
        // The dialog in MainActivity only reaches someone already watching the
        // screen, which is the opposite of the normal case: you press Connect
        // on the laptop, because that is where you are, and the phone is face
        // down on the desk. Before this, that request simply timed out having
        // shown nothing at all.
        scope.launch {
            ConnectionRepository.clientGate.pending.collect { waiting ->
                if (waiting == null) {
                    ApprovalNotice.clear(this@SharingService)
                } else {
                    ApprovalNotice.show(this@SharingService, waiting.address, waiting.name, waiting.id)
                }
            }
        }

        // A PC that wants to start Relay's helper is as easily missed (ADR-0017).
        scope.launch {
            OwnHelper.question.collect { asked ->
                if (asked == null) {
                    ApprovalNotice.clearHelper(this@SharingService)
                } else {
                    ApprovalNotice.showHelper(this@SharingService, asked.pc)
                }
            }
        }

        // The only update check that reaches someone who never opens the app.
        //
        // Relay is designed to be started from the tile, the widget or a
        // long-press, and someone doing that goes months without seeing a
        // screen -- which is exactly the person left behind on an old build.
        // The check in MainActivity cannot reach them by definition.
        //
        // Cheap enough to sit on the start path: one conditional GET that
        // fails silently, off the main thread, on a service that is about to
        // enumerate interfaces and bind four sockets anyway.
        scope.launch { announceUpdateIfAny() }

        scope.launch { VpnWatch.run(this@SharingService, settings) }
    }

    /** Also how Android 13 and later say that Relay's language changed. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.changed()
    }

    /**
     * Raises the update notification if GitHub has something newer. Silent on
     * failure and silent when current: this is a courtesy on a background path
     * and must never be the reason sharing did not start.
     */
    private suspend fun announceUpdateIfAny() {
        runCatching {
            val installed = packageManager.getPackageInfo(packageName, 0).versionName
            val latest = UpdateFetcher.latestVersion() ?: return
            if (!UpdateCheck.isNewer(latest, installed)) return
            UpdateNotice.show(this, latest.trimStart('v'))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Null intent = START_STICKY restart after a system kill: resume sharing, the
        // same way. Someone who chose the cable did not ask to be on the network.
        when (val action = intent?.action ?: settings.lastStart ?: ACTION_START) {
            ACTION_START, ACTION_START_WIFI_DIRECT, ACTION_START_ADB -> {
                settings.lastStart = action
                val preferWifiDirect = action == ACTION_START_WIFI_DIRECT
                val preferAdb = action == ACTION_START_ADB
                // Must be synchronous: startForegroundService() gives us a few
                // seconds to post the notification or the process is killed.
                startInForeground()
                scope.launch {
                    // An error stays on screen after the service has stopped. Starting
                    // from there without clearing it left the notification just posted
                    // pinned to a service that shares nothing.
                    if (ConnectionRepository.state.value is ConnectionState.Error) {
                        ConnectionRepository.dispatch("dismiss") { ConnectionState.Idle }
                    }
                    if (ConnectionRepository.state.value is ConnectionState.Idle) {
                        startSharing(preferWifiDirect = preferWifiDirect, preferAdbOnly = preferAdb)
                    }
                }
            }
            ACTION_STOP -> stopSharing()
            ACTION_ALLOW_CLIENT, ACTION_DENY_CLIENT -> {
                val address = intent?.getStringExtra(EXTRA_CLIENT_ADDRESS)
                if (address != null) {
                    ConnectionRepository.clientGate.resolve(
                        address,
                        allowed = action == ACTION_ALLOW_CLIENT,
                        id = intent?.getLongExtra(EXTRA_PROMPT_ID, -1) ?: -1,
                    )
                }
                ApprovalNotice.clear(this)
            }
            ACTION_ALLOW_HELPER, ACTION_DENY_HELPER ->
                OwnHelper.answer(OwnHelper.question.value, allowed = action == ACTION_ALLOW_HELPER)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (OwnHelper.sharing === sharing) OwnHelper.sharing = null
        teardown()
        ApprovalNotice.clearHelper(this)
        // A destroy without user stop (system kill) leaves state consistent:
        ConnectionRepository.dispatch("stop") { ConnectionState.Idle }
        scope.cancel()
        super.onDestroy()
    }

    // --- lifecycle steps -----------------------------------------------------

    private fun startInForeground() {
        val type = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this, SharingNotification.ID,
            SharingNotification(this).build(ConnectionRepository.state.value, ConnectionRepository.telemetry.value.path),
            type,
        )
    }

    private suspend fun startSharing(
        preferWifiDirect: Boolean = false,
        preferAdbOnly: Boolean = false,
    ) {
        if (!ConnectionRepository.dispatch("start") { ConnectionState.Preparing }) return
        val preFlight = VpnPreFlight.inspect(this, settings.upstreamProxy)
        ConnectionRepository.setPreFlight(preFlight)

        val vpnActive = preFlight.vpnActive
        LocalLog.info(
            LocalLog.Area.SERVICE, "Starting sharing",
            "vpn" to vpnActive.toString(),
            "relay_in_vpn" to preFlight.relayInsideVpn.toString(),
            "lockdown" to VpnLockdown.describe(preFlight.lockdown),
            "isolated" to VpnStatus.isRelayIsolated(this).toString(),
            "preflight" to preFlight.finding.name,
            "mode" to when {
                preferAdbOnly -> "adb_bridge"
                preferWifiDirect -> "wifi_direct"
                else -> "lan"
            },
        )
        ConnectionRepository.clearWarnings()
        ConnectionRepository.setWarning(WarningCode.NO_VPN_ACTIVE, !vpnActive)

        wifiDirectTransport = false
        adbTransportOnly = false
        cableUntilNetwork = false

        val host: String? = when {
            preferAdbOnly -> {
                adbTransportOnly = true
                "127.0.0.1"
            }
            preferWifiDirect -> {
                val p2p = WifiDirectLink(this).also { wifiDirectLink = it }
                val group = p2p.startGroup()
                if (group != null) {
                    wifiDirectTransport = true
                    group.ownerIp
                } else {
                    awaitAdvertisableIpv4()
                }
            }
            else -> {
                val lan = awaitAdvertisableIpv4()
                if (lan != null) {
                    lan
                } else {
                    // Fallback automatically to Wi-Fi Direct if permission is already granted.
                    val p2p = WifiDirectLink(this)
                    val group = if (p2p.hasRequiredPermission()) {
                        wifiDirectLink = p2p
                        p2p.startGroup()
                    } else null
                    if (group != null) {
                        wifiDirectTransport = true
                        group.ownerIp
                    } else if (settings.adbBridgeEnabled && UsbLink.adbReady(this) && UsbLink.cableToComputer(this)) {
                        LocalLog.info(LocalLog.Area.LINK, "No network to share on; sharing over the USB cable")
                        adbTransportOnly = true
                        cableUntilNetwork = true
                        "127.0.0.1"
                    } else null
                }
            }
        }

        if (host == null) {
            val links = LinkSnapshot.take()
            val code = LinkSnapshot.diagnose(links)
            LocalLog.error(
                LocalLog.Area.LINK, "No usable Wi-Fi, hotspot, Wi-Fi Direct or USB link",
                "code" to code.name,
                "waited_ms" to LinkWait.totalBoundMs.toString(),
                "looks" to LinkWait.looks.toString(),
                "vpn" to VpnStatus.isVpnActive(this).toString(),
                "links" to LinkSnapshot.summarise(links),
            )
            fail(code)
            return
        }

        val payload = prepareFull(host) ?: return

        currentHost = host
        if (!adbTransportOnly) {
            noteReplyPath(host)
        }

        val code = PairingCode.draw()
        val announcer = if (adbTransportOnly) null else Beacon(
            code = code,
            mode = payload.mode,
            host = payload.host,
            port = payload.port,
            deviceName = payload.name,
            pairingPort = pairingServer?.boundPort,
            blocked = ::blockedForBeacon,
            carry = lan?.let { it::carry },
                knownPcs = { settings.recentPcs },
        ).also { it.start() }
        beacon = announcer

        val announced = announcer?.canAnnounce == true
        pairingCode = code
        shortCode = code.takeIf { announced }
        if (announced) {
            LocalLog.info(LocalLog.Area.PAIRING, "Pairing code issued", "code" to code)
        } else {
            LocalLog.warn(
                LocalLog.Area.PAIRING,
                "Cannot announce on this network; showing fallback code instead",
                "code" to code,
            )
        }

        ConnectionRepository.dispatch("ready") {
            ConnectionState.Advertising(payload, pairing.issueTypedCode(payload), shortCode)
        }
        startHotspotWatcher()
    }

    /** Full Mode: mint per-pairing keys, start the userspace WG endpoint, return its wireguard payload. */
    private suspend fun prepareFull(host: String): QrPayload? {
        val forwarder = wgForwarder
        if (forwarder == null) {
            LocalLog.error(LocalLog.Area.TUNNEL, "No WireGuard forwarder in this build")
            fail(ErrorCode.WG_START_FAILED)
            return null
        }
        val keys = WgKeys.generate(dns = settings.usableDns)
        val pool = PeerPool(
            serverPublicKey = keys.serverPublicKey,
            endpointPort = keys.endpointPort,
            initialKeys = keys,
            generateClientKeyPair = { WgKeys.generateClientPair() },
        )
        var route = routes.first()
        try {
            try {
                forwarder.start(WgConfig.serverConfig(keys), route.proxy)
            } catch (e: WgForwarderException) {
                if (route.why != RouteChoice.Why.VPN_PROXY) throw e
                LocalLog.warn(
                    LocalLog.Area.TUNNEL, "The VPN's proxy would not take the endpoint; using the phone's route",
                    "proxy" to route.proxy, "error" to (e.message ?: "no message"),
                )
                route = routes.withoutProxy()
                forwarder.start(WgConfig.serverConfig(keys), "")
            }
        } catch (e: WgForwarderException) {
            LocalLog.error(
                LocalLog.Area.TUNNEL, "The WireGuard endpoint would not start",
                "error" to (e.message ?: "no message"),
            )
            fail(ErrorCode.WG_START_FAILED)
            return null
        }
        // WgConfig.serverConfig is IPv4 only; this adds IPv6 to the QR's peer. If
        // it does not take, the QR must not promise IPv6 either.
        qrHasIpv6 = forwarder.addPeer(keys.clientPublicKey, pool.initialAllocation.allowedIpsForServer)
        endpointSettings.apply(forwarder, host, force = true)
        routes.note("Route chosen", route)
        wgKeys = keys
        peerPool = pool
        LocalLog.info(
            LocalLog.Area.TUNNEL, "WireGuard endpoint up",
            "host" to host, "port" to keys.endpointPort.toString(),
        )
        // Not here: it takes seconds on many a phone, and the code is what the person waits for.
        helperComing = helperWanted()
        startPairingServer()
        tendCable(forwarder)
        peers.start(forwarder)
        routes.start(forwarder)

        val transport = when {
            adbTransportOnly -> QrPayload.TRANSPORT_ADB
            wifiDirectTransport -> QrPayload.TRANSPORT_WIFI_DIRECT
            else -> QrPayload.TRANSPORT_LAN
        }
        return pairing.issuePayload(
            mode = QrPayload.MODE_WIREGUARD,
            host = host,
            port = offeredPort(keys),
            deviceName = Build.MODEL.take(64),
            wg = pool.toWgParams(
                allocation = pool.initialAllocation,
                dns = settings.usableDns,
                dohUrl = settings.usableDohUrl.ifBlank { null },
                dualStackIpv6 = qrHasIpv6,
            ).copy(endpointPort = offeredPort(keys)),
        ).copy(transport = transport)
    }

    /** The tunnel port a PC is told: the helper's while it stands on the LAN, else the endpoint's own. */
    private fun offeredPort(keys: WgConfig.KeySet): Int =
        lan?.tunnelPort ?: keys.endpointPort

    /** What Relay's own helper is for. Whether this VPN also blocks the PC cannot always be known. */
    private fun vpnCapturesRelay(): Boolean =
        VpnStatus.isRelayInsideVpn(this) || VpnLockdown.read(this) == VpnLockdown.State.ON

    private fun vpnBlocksForCertain(): Boolean =
        VpnLockdown.read(this) == VpnLockdown.State.ON || VpnStatus.isRelayIsolated(this)

    /** A helper is not bound by what the person refused Relay itself. */
    private fun mayUseTheNetwork(): Boolean = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** Whether a helper is called as soon as sharing has started. */
    private fun helperWanted(): Boolean = !adbTransportOnly && mayUseTheNetwork() &&
        (settings.lanHelper || (settings.ownHelper == OwnHelper.Consent.ALLOWED && vpnCapturesRelay()))

    /** The first call for a helper, behind the code that is on the screen already. */
    private suspend fun bringTheHelper() {
        try {
            if (!helperComing) return
            if (settings.lanHelper && !vpnCapturesRelay()) {
                // Shizuku's is what the person asked for, with a VPN or without.
                goOverToTheHelper(currentHost ?: return, wgKeys ?: return, null)
                return
            }
            // Twice, because the first may only have found that its starter has to be started again.
            repeat(2) {
                if (lan == null) tendOwnHelper(waiting = ConnectionRepository.state.value is ConnectionState.Advertising)
            }
        } finally {
            helperComing = false
        }
    }

    /** Relay's own helper, when it is wanted, allowed and its starter waits (ADR-0017). */
    private suspend fun callOwnHelper(): ILanHelper? =
        if (settings.ownHelper == OwnHelper.Consent.ALLOWED && !adbTransportOnly && vpnCapturesRelay() && mayUseTheNetwork()) {
            OwnHelper.call { helperComing = true }
        } else {
            null
        }

    /**
     * Lets a helper running as the shell's UID stand on the LAN for Relay: Relay's
     * own when [came] is there (ADR-0017), else Shizuku's when the person asked
     * for it and Shizuku can start it (ADR-0013). It starts the pairing server too, on
     * loopback, because the helper takes that port on the LAN. False means that no
     * helper stands there, and the caller starts the pairing server.
     */
    private suspend fun standOnTheLan(host: String, endpointPort: Int, came: ILanHelper?): Boolean {
        if ((came == null && !settings.lanHelper) || adbTransportOnly) return false
        if (!mayUseTheNetwork()) {
            LocalLog.warn(LocalLog.Area.LINK, "LAN helper not used: Relay has no local network permission")
            return false
        }
        // It takes seconds, and until it is there a PC that asks is still answered at the old place.
        val shizuku = if (came == null) ShizukuLink.start(this) else null
        if (came == null && shizuku == null) {
            LocalLog.warn(
                LocalLog.Area.LINK, "LAN helper not running; Relay answers the PC itself",
                "shizuku" to ShizukuLink.state.value.name, "started" to "false",
            )
            return false
        }
        // Moving the pairing port would hang up on a PC the person is being asked about.
        try {
            while (clientGate.pending.value != null) delay(PENDING_LOOK_MS)
        } catch (e: CancellationException) {
            came?.let(OwnHelper::end)
            shizuku?.end()
            throw e
        }
        startPairingServer(bindTo = PairingServer.LOOPBACK)
        val token = ByteArray(LanCarrier.TOKEN_BYTES).also { SecureRandom().nextBytes(it) }
        val door = try {
            pairingServer?.openDoor(token)
        } catch (_: IOException) {
            null
        }
        val tunnelPort = LanCarrier.freeTunnelPort()
        val session = when {
            door == null -> {
                came?.let(OwnHelper::end)
                shizuku?.end()
                null
            }
            came != null -> OwnHelper.open(came, endpointPort, door, token, tunnelPort)
            else -> shizuku?.open(endpointPort, door, token, tunnelPort)
        }
        var carrying = false
        try {
            carrying = session?.standsOn(host) == true &&
                ConnectionRepository.state.value.let {
                    it is ConnectionState.Preparing || it is ConnectionState.Advertising || it is ConnectionState.Connected
                }
            // Assigned in here, so that a Stop in the meantime closes it below.
            if (carrying) lan = session
        } finally {
            if (!carrying) session?.close()
        }
        if (!carrying) {
            LocalLog.warn(
                LocalLog.Area.LINK, "LAN helper not running; Relay answers the PC itself",
                "shizuku" to ShizukuLink.state.value.name, "started" to (session != null).toString(),
            )
            synchronized(this) { if (wgKeys != null) startPairingServer() } // It was on loopback for the helper.
            return false
        }
        LocalLog.info(
            LocalLog.Area.LINK, "LAN helper carries the PC's packets",
            "host" to host, "port" to tunnelPort.toString(),
            "started_by" to if (session?.own == true) "relay" else "shizuku",
        )
        return true
    }

    /**
     * Keeps Relay's own helper for exactly as long as it has something to do (ADR-0017):
     * calls it when a PC has started it, a VPN has come up or it died, and lets it go
     * when the VPN has gone or the person turned it off. Not under a connected PC, whose
     * tunnel would have to move, except when it was turned off, or when a VPN that came
     * up since has cut that PC off ([HelperCall]).
     */
    private suspend fun tendOwnHelper(waiting: Boolean) {
        if (lan?.own == true) {
            helperIdleLooks = if (vpnCapturesRelay()) 0 else helperIdleLooks + 1
            val turnedOff = settings.ownHelper != OwnHelper.Consent.ALLOWED
            if (turnedOff || (waiting && helperIdleLooks >= HELPER_IDLE_LOOKS)) {
                leaveTheHelper(if (turnedOff) "turned off" else "no VPN around Relay")
            }
            return
        }
        helperIdleLooks = 0
        // Moving the pairing port would hang up on a PC the person is being asked about.
        if (lan != null || clientGate.pending.value != null) return
        if (!HelperCall.due(vpnCapturesRelay(), !waiting, peers.pcOnCable, vpnBlocksForCertain(), peers.silentMs)) return
        if (helperFailedAt != 0L && SystemClock.elapsedRealtime() - helperFailedAt < HELPER_RETRY_MS) return
        val host = currentHost ?: return
        val keys = wgKeys ?: return
        val calledAt = SystemClock.elapsedRealtime()
        val first = helperComing
        try {
            callAndGoOver(host, keys, calledAt)
        } finally {
            helperComing = first
        }
    }

    private suspend fun callAndGoOver(host: String, keys: WgConfig.KeySet, calledAt: Long) {
        val came = callOwnHelper()
        if (came == null) {
            // No starter is a refusal at once. A wait for nothing is something else on its port.
            val now = SystemClock.elapsedRealtime()
            if (now - calledAt > HELPER_REFUSED_MS) helperFailedAt = now
            startOwnHelperHere()
            // Shizuku's may have been started since, or be needed only now.
            // With the first call it may still be about to say that it is there.
            if (!settings.lanHelper || !(helperComing || ShizukuLink.ready())) return
            helperComing = true
        }
        goOverToTheHelper(host, keys, came)
    }

    /** Has [came], or else Shizuku's, stand on the LAN, and says where the phone is then. */
    private suspend fun goOverToTheHelper(host: String, keys: WgConfig.KeySet, came: ILanHelper?) {
        val carried = standOnTheLan(host, keys.endpointPort, came)
        helperFailedAt = if (carried) 0L else SystemClock.elapsedRealtime()
        if (!carried) return
        synchronized(this) {
            if (wgKeys == null) return // Stopped meanwhile.
            rebind(host)
        }
    }

    /**
     * Starts Relay's helper through this phone's own wireless debugging, when the person has
     * paired it before and it is on now (ADR-0018). Once a session: what does not work is
     * theirs to see in Settings, not something to be told again and again.
     */
    private suspend fun startOwnHelperHere() {
        if (settings.ownHelper != OwnHelper.Consent.ALLOWED || !mayUseTheNetwork()) return
        val adb = LocalAdb(this)
        if (!adb.paired()) return
        // It ends with Android's debugging, which a cable pulled out can restart (ADR-0020).
        // Every time it is gone, for as long as the way back is open.
        if (settings.keepHelper && withContext(Dispatchers.IO) { adb.restart() } == LocalAdb.Result.DONE) {
            LocalLog.info(LocalLog.Area.LINK, "Relay's helper was gone; started it again")
            return
        }
        if (startedHere || !LocalAdb.wirelessDebuggingOn(this)) return
        val now = SystemClock.elapsedRealtime()
        if (refusedHereAt != 0L && now - refusedHereAt < HELPER_RETRY_MS) return
        // Android refuses it while Relay is not on the screen. Tried again later.
        runCatching { HelperSetupService.start(this) }
            .onSuccess {
                startedHere = true
                LocalLog.info(LocalLog.Area.LINK, "Starting the helper through wireless debugging, as paired before")
            }
            .onFailure {
                refusedHereAt = now
                LocalLog.warn(LocalLog.Area.LINK, "The helper cannot be started from the background", "error" to it.toString())
            }
    }

    /** The helper went away mid-session, or is let go: take its ports back and say where they are now. */
    private fun leaveTheHelper(why: String = "it ended") {
        val gone = lan ?: return
        // It may only have lost the address, and still hold the pairing port.
        gone.close(wait = true)
        synchronized(this) {
            if (lan !== gone) return // Stopped meanwhile.
            LocalLog.warn(LocalLog.Area.LINK, "LAN helper is gone; Relay answers the PC itself", "why" to why)
            lan = null
            startPairingServer()
            currentHost?.let(::rebind)
        }
    }

    /**
     * Serves loopback exactly while a PC could be on a USB cable, and says so in
     * the log once per change. Called once a second, so a cable plugged in
     * mid-session works and one pulled out leaves nothing open.
     */
    @Synchronized // With [teardown], which must not find it reopened.
    private fun tendCable(forwarder: WgForwarder) {
        val keys = wgKeys ?: return
        // Without the pairing port there is nothing to hand such a PC.
        val want = (settings.adbBridgeEnabled || (adbTransportOnly && !cableUntilNetwork)) &&
            pairingServer?.boundPort == PairingServer.DEFAULT_PORT && UsbLink.adbReady(this)
        // A port that was taken is tried again when the cable is next plugged in.
        if (want == cableWanted) return
        cableWanted = want
        if (want) {
            cableOpen = AdbBridge.start(forwarder, keys.endpointPort)
        } else {
            AdbBridge.stop(forwarder)
            cableOpen = false
            LocalLog.info(LocalLog.Area.LINK, "No USB cable with debugging on; its port is closed")
        }
    }

    /** What the screen says about how a PC gets in. */
    private fun pcPath(): PcPath = PcPath.choose(
        network = !adbTransportOnly,
        helper = lan != null,
        cable = cableOpen,
        vpnBlocks = !helperComing && vpnBlocksForCertain(),
        insideVpn = !helperComing && VpnStatus.isRelayInsideVpn(this),
    )

    /**
     * Looks for an advertisable address, giving a link that is still coming up
     * a few seconds to appear. See [LinkWait] for why, and for the report that
     * showed what failing instantly felt like.
     *
     * The first look is immediate, so a phone already on Wi-Fi pays nothing.
     * Only a phone that would previously have failed waits at all — and waiting
     * is what it should have been doing.
     */
    private suspend fun awaitAdvertisableIpv4(): String? {
        var waited = 0L
        for (delayMs in LinkWait.lookDelaysMs) {
            if (delayMs > 0) {
                delay(delayMs)
                waited += delayMs
            }
            val host = LocalAddress.findAdvertisableIpv4()
            if (host != null) {
                // Only worth a line when waiting actually did something. On the
                // common path this says nothing at all.
                if (waited > 0) {
                    LocalLog.info(
                        LocalLog.Area.LINK, "A usable link appeared",
                        "waited_ms" to waited.toString(), "host" to host,
                    )
                }
                return host
            }
        }
        return null
    }

    /**
     * Writes the reply path into the diagnostic log at the moment sharing
     * starts, before any PC is involved.
     *
     * This does **not** raise the warning banner, deliberately. The same probe
     * has been seen to say "swallowed" on a link that then carried 35 MB
     * without trouble, so acting on it would put an alarming message in front
     * of people whose connection is working. What it is good for is triage: it
     * costs one route lookup, and it means a diagnostic report carries the
     * answer even when the session never got far enough to produce one.
     *
     * The warning itself still comes from the pairing path, where a real client
     * address is known — see [startPairingServer].
     */
    private fun noteReplyPath(host: String) {
        val peer = VpnCapture.aPeerOn(host) ?: return
        val swallowed = VpnCapture.wouldSwallow(client = peer, advertisedHost = host)
        LocalLog.info(
            LocalLog.Area.LINK, "Reply path checked before any PC asked",
            "probe" to peer,
            "advertised" to host,
            "verdict" to if (swallowed) "would-leave-by-vpn" else "leaves-by-the-link",
        )
    }

    /**
     * Opens the port a laptop asks on when it has only two digits and no camera
     * (ADR-0009). Best effort by design: a phone that cannot bind it is still a
     * phone you can pair by QR, so the beacon simply omits `pairingPort` and the
     * PC says to scan — which is true — rather than reporting a correct code as
     * invalid.
     */
    private fun startPairingServer(bindTo: InetAddress? = null) {
        pairingServer?.stop()
        val server = PairingServer(
            preferredPort = PairingServer.DEFAULT_PORT,
            gate = clientGate,
            bindTo = bindTo,
            cable = { cableOpen },
            trust = ConnectionRepository.trustedDevices,
            installer = WindowsInstaller::offer,
            // Read at approval time, not captured: a rebind onto a new hotspot
            // address mid-session would otherwise send the laptop to where this
            // phone used to be.
            configuration = { client ->
                val keys = wgKeys
                val host = currentHost
                // A PC only reaches this line because someone pressed Connect on
                // it, so from this instant a handshake is owed. [PeerWatch]
                // holds the other half of the check: if none arrives within
                // HandshakeWatch.GRACE_MS, replies are not leaving this phone,
                // and that is an observation rather than the prediction this
                // used to raise a banner on. See [HandshakeWatch].
                peers.configured()
                // Log-only, for the same reason as the one at start-up: the probe
                // has been seen to say "swallowed" on a link that then carried a
                // pairing and 35 MB of traffic, so it is worth having in a report
                // and not worth alarming anyone with.
                if (host != null && !adbTransportOnly) {
                    settings.rememberPc(client.address)
                    val swallowed = VpnCapture.wouldSwallow(client = client.address, advertisedHost = host)
                    LocalLog.info(
                        LocalLog.Area.LINK, "Reply path checked for the PC that asked",
                        "pc" to client.address,
                        "advertised" to host,
                        "verdict" to if (swallowed) "would-leave-by-vpn" else "leaves-by-the-link",
                    )
                }
                val pool = peerPool
                val forwarder = wgForwarder
                val allocation = if (host == null || pool == null || forwarder == null) {
                    null
                } else {
                    pool.pair(
                        clientId = client.provenKey ?: client.address,
                        usesItsAddress = client.usesItsAddress,
                        addPeer = forwarder::addPeer,
                        removePeer = { forwarder.removePeer(it) },
                    )
                }
                LocalLog.info(
                    LocalLog.Area.TUNNEL, "Tunnel peer for the PC that asked",
                    "pc" to client.address,
                    "tunnel_ip" to (allocation?.ipv4 ?: "none"),
                )
                if (keys == null || host == null || pool == null || allocation == null) {
                    null
                } else {
                    PairingServer.Configuration(
                        host = host,
                        port = offeredPort(keys),
                        wg = pool.toWgParams(
                            allocation = allocation,
                            dns = settings.usableDns,
                            dohUrl = settings.usableDohUrl.ifBlank { null },
                        ).copy(endpointPort = offeredPort(keys)),
                    )
                }
            },
        )
        pairingServer = try {
            server.start()
            LocalLog.info(
                LocalLog.Area.PAIRING, "Pairing by code available",
                "port" to server.boundPort.toString(),
            )
            server
        } catch (e: IOException) {
            LocalLog.warn(
                LocalLog.Area.PAIRING, "Pairing port busy; this phone is QR-only",
                "error" to (e.message ?: "no message"),
            )
            null
        }
    }

    /**
     * Watches for the hotspot interface disappearing while sharing and drives
     * the bounded reconnect policy (ADR-0007): a brief drop is absorbed
     * silently; only exhausting the budget surfaces HOTSPOT_LOST.
     */
    private fun startHotspotWatcher() {
        hotspotWatcher?.cancel()
        hotspotWatcher = scope.launch {
            var groupSeen = false
            bringTheHelper()
            while (isActive) {
                delay(HOTSPOT_POLL_MS)
                val state = ConnectionRepository.state.value
                if (state !is ConnectionState.Advertising && state !is ConnectionState.Connected) continue
                if (adbTransportOnly) {
                    val found = if (cableUntilNetwork) LocalAddress.findAdvertisableIpv4() else null
                    // Not under a connected PC, for the reason ShouldRetarget gives.
                    if (found != null && state is ConnectionState.Advertising) joinNetwork(found)
                    continue
                }
                if (lan?.alive == false) leaveTheHelper()
                // On Wi-Fi Direct too: a VPN drops what comes in there just the same.
                tendOwnHelper(waiting = state is ConnectionState.Advertising)
                if (wifiDirectTransport) {
                    // The group has its own address, and Android can take the group
                    // away (Wi-Fi off, another app). Judged only once the address has
                    // been seen, so a phone that uses a different one is not cut off.
                    val up = currentHost?.let { host ->
                        runCatching { NetworkInterface.getByInetAddress(InetAddress.getByName(host)) }.getOrNull()
                    } != null
                    if (up) {
                        groupSeen = true
                    } else if (groupSeen) {
                        LocalLog.error(LocalLog.Area.LINK, "The Wi-Fi Direct group is gone")
                        fail(ErrorCode.HOTSPOT_LOST)
                        return@launch
                    }
                    continue
                }
                val host = LocalAddress.findAdvertisableIpv4()
                if (host != null) {
                    // A *better* way out can appear mid-session, which is exactly
                    // what the cable offer invites someone to do: "Turn on USB
                    // tethering" while already sharing. The beacon picks it up on
                    // its own — it rebuilds its links every tick — but the QR and
                    // the address in Settings are fixed at the payload, so
                    // without this a laptop that scans the QR over the new cable
                    // is handed the Wi-Fi address it has no route to.
                    if (ShouldRetarget.now(advertised = currentHost, best = host, connected = state is ConnectionState.Connected)) {
                        LocalLog.info(
                            LocalLog.Area.LINK, "A better address appeared",
                            "host" to host,
                            "links" to LinkSnapshot.summarise(LinkSnapshot.take()),
                        )
                        rebind(host)
                    }
                    continue
                }
                // The PC is not on the link that went away.
                if (peers.pcOnCable) continue
                if (!runReconnect()) return@launch // exhausted → Error, stop watching
            }
        }
    }

    /** A network came up while sharing over the cable for lack of one. The cable stays. */
    private suspend fun joinNetwork(host: String) {
        LocalLog.info(LocalLog.Area.LINK, "A network appeared; sharing on it too", "host" to host)
        val keys = wgKeys ?: return
        adbTransportOnly = false
        cableUntilNetwork = false
        // As at the start: under a VPN the helper is what makes this network worth announcing on.
        if (lan == null) standOnTheLan(host, keys.endpointPort, callOwnHelper())
        synchronized(this) {
            if (wgKeys == null) return // Stopped meanwhile.
            rebind(host)
        }
    }

    /** Returns true when the hotspot came back (session restored), false when the budget was exhausted. */
    private suspend fun runReconnect(): Boolean {
        LocalLog.warn(
            LocalLog.Area.LINK, "The link dropped; reconnecting",
            "links" to LinkSnapshot.summarise(LinkSnapshot.take()),
        )
        ConnectionRepository.annotateReconnecting(true)
        for ((attempt, wait) in ReconnectPolicy.attemptDelaysMs.withIndex()) {
            delay(wait)
            if (peers.pcOnCable) {
                ConnectionRepository.annotateReconnecting(false)
                return true
            }
            val host = LocalAddress.findAdvertisableIpv4()
            if (host != null) {
                LocalLog.info(
                    LocalLog.Area.LINK, "The link came back",
                    "attempt" to (attempt + 1).toString(),
                )
                ConnectionRepository.annotateReconnecting(false)
                if (host != currentHost) rebind(host)
                return true
            }
        }
        if (cableOpen) {
            LocalLog.warn(LocalLog.Area.LINK, "The network did not come back; sharing over the USB cable")
            ConnectionRepository.annotateReconnecting(false)
            synchronized(this) {
                if (wgKeys == null) return false // Stopped meanwhile.
                adbTransportOnly = true
                cableUntilNetwork = true
                rebind("127.0.0.1")
            }
            return true
        }
        LocalLog.error(
            LocalLog.Area.LINK, "Reconnect budget exhausted",
            "links" to LinkSnapshot.summarise(LinkSnapshot.take()),
        )
        fail(ErrorCode.HOTSPOT_LOST)
        return false
    }

    /**
     * Hotspot returned on a different IP: re-advertise.
     *
     * Nothing has to be rebound. The endpoint listens on a UDP port regardless
     * of which interface carries it, and so does the pairing port, so both stay
     * up and the keys are unchanged — only the address being advertised moves.
     */
    private fun rebind(host: String) {
        currentHost = host
        val keys = wgKeys ?: return
        val pool = peerPool
        LocalLog.info(
            LocalLog.Area.TUNNEL, "Re-advertising WireGuard",
            "host" to host, "port" to offeredPort(keys).toString(),
        )
        val wg = if (pool != null) {
            pool.toWgParams(
                allocation = pool.initialAllocation,
                dns = settings.usableDns,
                dohUrl = settings.usableDohUrl.ifBlank { null },
                dualStackIpv6 = qrHasIpv6,
            )
        } else {
            WgConfig.toWgParams(keys)
        }
        val payload = pairing.issuePayload(
            mode = QrPayload.MODE_WIREGUARD, host = host, port = offeredPort(keys),
            deviceName = Build.MODEL.take(64), wg = wg.copy(endpointPort = offeredPort(keys)),
        ).copy(
            transport = when {
                adbTransportOnly -> QrPayload.TRANSPORT_ADB
                wifiDirectTransport -> QrPayload.TRANSPORT_WIFI_DIRECT
                else -> QrPayload.TRANSPORT_LAN
            },
        )
        // The beacon was built with the address the phone had a moment ago, and
        // it carries that address in every datagram. Left alone it goes on
        // announcing an address nothing answers at, so a PC that finds the code
        // connects to the old IP and fails with no visible cause. Restart it on
        // the new one, keeping the code: the number on screen must not change
        // under someone who is part-way through typing it.
        val code = pairingCode
        if (adbTransportOnly) {
            beacon?.stop()
            beacon = null
            shortCode = null
        } else if (code != null) {
            beacon?.stop()
            val announcer = Beacon(
                code = code,
                mode = payload.mode,
                host = payload.host,
                port = payload.port,
                deviceName = payload.name,
                // The pairing server survives a rebind — it listens on a port,
                // not on an address — so it keeps announcing the same one.
                pairingPort = pairingServer?.boundPort,
                blocked = ::blockedForBeacon,
                carry = lan?.let { it::carry },
                knownPcs = { settings.recentPcs },
            ).also { it.start() }
            beacon = announcer
            // The new network may be able to carry the announcement where the
            // old one could not, or the other way round. Re-ask rather than
            // keeping an answer that was true of a network we have left.
            shortCode = code.takeIf { announcer.canAnnounce }
            if (announcer.canAnnounce) {
                LocalLog.info(
                    LocalLog.Area.PAIRING, "Re-announcing on the new network",
                    "code" to code, "host" to payload.host, "port" to payload.port.toString(),
                )
            } else {
                LocalLog.warn(
                    LocalLog.Area.PAIRING,
                    "Cannot announce on this network; showing the 8-character code instead",
                    "code" to code, "host" to payload.host,
                )
            }
        }

        // Present the fresh payload in place; the client count (if any) is stale
        // after a rebind, so drop back to Advertising until a client is heard again.
        peers.moved()
        ConnectionRepository.reissue(payload, pairing.issueTypedCode(payload), shortCode)
    }

    /**
     * Surfaces [code] and shuts the service down.
     *
     * Setting the Error state alone used to leave a *running foreground service*
     * behind an ongoing, non-dismissible "Sharing stopped" notification: the user
     * dismissed the error in the app, the UI went back to Idle, and the
     * notification stayed pinned to the shade forever with no way to remove it
     * short of force-stopping the app. The Error state itself lives in
     * [ConnectionRepository], which outlives the service, so the app still shows
     * the error after the service is gone.
     */
    private fun fail(code: ErrorCode) {
        teardown()
        ConnectionRepository.dispatch("failure") { ConnectionState.Error(code) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopSharing() {
        teardown()
        ConnectionRepository.dispatch("stop") { ConnectionState.Idle }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Synchronized // With [leaveTheHelper], which must not start a server after this.
    private fun teardown() {
        hotspotWatcher?.cancel()
        hotspotWatcher = null
        // First, and inside the tunnel: the helper that carries it under a VPN goes below.
        wgForwarder?.sayGoodbye()
        // Announce the stop so a PC drops this phone at once rather than waiting
        // out the staleness window, then forget who was approved: those answers
        // were about this network, and the next session may be a different one.
        // Direct, not through this scope: teardown often runs while the scope
        // is already being cancelled, and a launch there would never execute --
        // leaving the beacon broadcasting after the user pressed Stop.
        beacon?.stop()
        beacon = null
        // After the goodbye above, which the helper sends for the beacon.
        lan?.close()
        lan = null
        // Stop offering configurations before the keys they describe are
        // discarded, or a laptop could be handed a tunnel that no longer exists.
        pairingServer?.stop()
        pairingServer = null
        pairingCode = null
        shortCode = null
        clientGate.reset()
        helperIdleLooks = 0
        helperFailedAt = 0L
        helperComing = false
        startedHere = false
        refusedHereAt = 0L
        // Full Mode: stop watching before stopping the endpoint, or the next
        // tick reads a torn-down session and pushes a state change after the
        // service has already said it is idle.
        peers.cancel()
        routes.stop()
        AdbBridge.stop(wgForwarder)
        cableWanted = false
        cableOpen = false
        cableUntilNetwork = false
        wifiDirectLink?.stopGroup()
        wifiDirectLink = null
        wifiDirectTransport = false
        adbTransportOnly = false
        ConnectionRepository.setTelemetry(ConnectionRepository.LiveTelemetry())
        runCatching { wgForwarder?.stop() }
        wgKeys = null
        peerPool = null
        endpointSettings.forget()
        currentHost = null
        peers.reset()
        ConnectionRepository.clearWarnings()
    }

    companion object {
        const val ACTION_START = "io.relay.app.action.START"
        const val ACTION_START_WIFI_DIRECT = "io.relay.app.action.START_WIFI_DIRECT"
        const val ACTION_START_ADB = "io.relay.app.action.START_ADB"
        const val ACTION_STOP = "io.relay.app.action.STOP"

        /** Answers to the approval notification, carrying the address asked about. */
        const val ACTION_ALLOW_CLIENT = "io.relay.app.action.ALLOW_CLIENT"
        const val ACTION_DENY_CLIENT = "io.relay.app.action.DENY_CLIENT"
        const val EXTRA_CLIENT_ADDRESS = "io.relay.app.extra.CLIENT_ADDRESS"
        const val EXTRA_PROMPT_ID = "io.relay.app.extra.PROMPT_ID"
        const val HOTSPOT_POLL_MS = 2000L

        /** Answers to a PC that wants to start Relay's own helper (ADR-0017). */
        const val ACTION_ALLOW_HELPER = "io.relay.app.action.ALLOW_HELPER"
        const val ACTION_DENY_HELPER = "io.relay.app.action.DENY_HELPER"

        private const val PENDING_LOOK_MS = 300L

        /** Half a minute without a VPN, so one that is reconnecting does not cost the helper. */
        private const val HELPER_IDLE_LOOKS = 15
        private const val HELPER_RETRY_MS = 30_000L
        private const val HELPER_REFUSED_MS = 1_000L

        fun start(context: Context) {
            context.startForegroundService(
                Intent(context, SharingService::class.java).setAction(ACTION_START)
            )
        }

        fun startWifiDirect(context: Context) {
            context.startForegroundService(
                Intent(context, SharingService::class.java).setAction(ACTION_START_WIFI_DIRECT)
            )
        }

        fun startAdbBridge(context: Context) {
            context.startForegroundService(
                Intent(context, SharingService::class.java).setAction(ACTION_START_ADB)
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, SharingService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}

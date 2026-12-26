package io.relay.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.relay.app.MainActivity
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.ShouldRetarget
import io.relay.app.core.UpdateCheck
import io.relay.app.core.DirectPairingStrategy
import io.relay.app.core.ErrorCode
import io.relay.app.core.HandshakeWatch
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
import io.relay.app.net.ProxyScan
import io.relay.app.net.UsbLink
import io.relay.app.net.VpnCapture
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.VpnStatus
import io.relay.app.net.WifiDirectLink
import io.relay.app.net.lan.LanCarrier
import io.relay.app.net.lan.ShizukuLink
import io.relay.app.net.wg.WgForwarder
import io.relay.app.net.wg.WgForwarderException
import io.relay.app.net.wg.WgForwarderProvider
import io.relay.app.net.wg.WgKeys
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Foreground service owning the WireGuard endpoint (ADR-0003, ADR-0009). Runs with a
 * persistent notification from the first frame; holds a partial WakeLock only
 * while at least one client is transferring.
 */
class SharingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pairing = DirectPairingStrategy()
    private val settings by lazy { Settings(this) }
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
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastTrafficPush = 0L
    private var currentHost: String? = null
    private var hotspotWatcher: Job? = null
    private var peerWatcher: Job? = null
    private var routeWatcher: Job? = null

    /** Where the PC's traffic goes, decided while sharing. See [RouteChoice]. */
    private var routes = RouteChoice.Switcher()

    // The session's forwarder, initial keys, and multi-peer pool (ADR-0008).
    private var wgForwarder: WgForwarder? = WgForwarderProvider.create()
    private var wgKeys: WgConfig.KeySet? = null
    private var peerPool: PeerPool? = null
    private var wifiDirectLink: WifiDirectLink? = null
    private var wifiDirectTransport: Boolean = false
    private var adbTransportOnly: Boolean = false

    /** The helper standing on the LAN for this phone, or null when Relay does it itself (ADR-0013). */
    @Volatile
    private var lan: ShizukuLink.Session? = null

    /** Sharing over the cable because there was no network, so one that appears is taken. */
    private var cableUntilNetwork = false

    /** What [tendCable] last asked for, and whether loopback is served as a result. */
    private var cableWanted = false

    @Volatile
    private var cableOpen = false

    /** Whether a connected PC is on the cable, as [startPeerWatcher] last saw it. */
    @Volatile
    private var pcOnCable = false
    private var appliedSettingsSignature: String = ""
    private var failedSettingsSignature: String = ""
    private var qrHasIpv6 = false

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
    private var pcWentUnanswered = false

    /**
     * What the beacon should say about this phone's replies, asked once per
     * datagram.
     *
     * Read at send time rather than captured, because both grounds appear
     * mid-session and the broadcast is the only channel that still leaves a
     * captured phone. See [VpnLockdown.blockedValue] and
     * /shared/pairing-beacon.md.
     */
    private fun blockedForBeacon(): String? =
        VpnLockdown.blockedValue(
            // Lockdown does not reach the helper, so it is no ground to turn a PC away.
            if (lan != null) VpnLockdown.State.OFF else VpnLockdown.read(this),
            pcWentUnanswered,
        )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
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
            ConnectionRepository.state.collectLatest { state ->
                val signature = visibleSignature(state)
                if (signature == shown) return@collectLatest
                shown = signature

                if (state !is ConnectionState.Idle) {
                    notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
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
        when (intent?.action) {
            // Null intent = START_STICKY restart after a system kill: resume sharing.
            ACTION_START, ACTION_START_WIFI_DIRECT, ACTION_START_ADB, null -> {
                val preferWifiDirect = intent?.action == ACTION_START_WIFI_DIRECT
                val preferAdb = intent?.action == ACTION_START_ADB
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
                val address = intent.getStringExtra(EXTRA_CLIENT_ADDRESS)
                if (address != null) {
                    ConnectionRepository.clientGate.resolve(
                        address,
                        allowed = intent.action == ACTION_ALLOW_CLIENT,
                        id = intent.getLongExtra(EXTRA_PROMPT_ID, -1),
                    )
                }
                ApprovalNotice.clear(this)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        teardown()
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
            this, NOTIFICATION_ID, buildNotification(ConnectionRepository.state.value), type,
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
        routes = RouteChoice.Switcher()
        var route = lookForRoute() ?: RouteChoice.Route("", RouteChoice.Why.NO_PROXY)
        try {
            try {
                forwarder.start(WgConfig.serverConfig(keys), route.proxy)
            } catch (e: WgForwarderException) {
                if (route.why != RouteChoice.Why.VPN_PROXY) throw e
                LocalLog.warn(
                    LocalLog.Area.TUNNEL, "The VPN's proxy would not take the endpoint; using the phone's route",
                    "proxy" to route.proxy, "error" to (e.message ?: "no message"),
                )
                route = RouteChoice.Route("", RouteChoice.Why.NO_PROXY)
                routes.restore(route)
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
        applyPowerUserSettings(forwarder, host, force = true)
        noteRoute("Route chosen", route)
        wgKeys = keys
        peerPool = pool
        LocalLog.info(
            LocalLog.Area.TUNNEL, "WireGuard endpoint up",
            "host" to host, "port" to keys.endpointPort.toString(),
        )
        if (!standOnTheLan(host, keys.endpointPort)) startPairingServer()
        tendCable(forwarder)
        startPeerWatcher(forwarder)
        startRouteWatcher(forwarder)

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
        if (lan != null) LanCarrier.TUNNEL_PORT else keys.endpointPort

    /**
     * Lets a helper running as the shell's UID stand on the LAN for Relay, when
     * the person asked for it and Shizuku can start it (ADR-0013). It starts the
     * pairing server too, on loopback, because the helper takes that port on the
     * LAN. False means nothing was started and sharing goes on as it always did.
     */
    private suspend fun standOnTheLan(host: String, endpointPort: Int): Boolean {
        if (!settings.lanHelper || adbTransportOnly) return false
        // The helper is not bound by what the person refused Relay itself.
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            LocalLog.warn(LocalLog.Area.LINK, "LAN helper not used: Relay has no local network permission")
            return false
        }
        startPairingServer(bindTo = PairingServer.LOOPBACK)
        val token = ByteArray(LanCarrier.TOKEN_BYTES).also { SecureRandom().nextBytes(it) }
        val door = try {
            pairingServer?.openDoor(token)
        } catch (_: IOException) {
            null
        }
        val session = door?.let { ShizukuLink.open(this, endpointPort, it, token) }
        var carrying = false
        try {
            carrying = session?.standsOn(host) == true &&
                ConnectionRepository.state.value.let { it is ConnectionState.Preparing || it is ConnectionState.Advertising }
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
            return false
        }
        LocalLog.info(LocalLog.Area.LINK, "LAN helper carries the PC's packets", "host" to host)
        return true
    }

    /** The helper went away mid-session: take its ports back and say where they are now. */
    private fun leaveTheHelper() {
        val gone = lan ?: return
        // It may only have lost the address, and still hold the pairing port.
        gone.close(wait = true)
        synchronized(this) {
            if (lan !== gone) return // Stopped meanwhile.
            LocalLog.warn(LocalLog.Area.LINK, "LAN helper is gone; Relay answers the PC itself")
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
        lockdown = VpnLockdown.read(this) == VpnLockdown.State.ON,
        insideVpn = VpnStatus.isRelayInsideVpn(this),
    )

    private fun applyPowerUserSettings(forwarder: WgForwarder, host: String, force: Boolean = false) {
        val sig = listOf(
            host, // the forwards listen on it, and it can change mid-session
            settings.usableDns,
            settings.usableDohUrl,
            settings.uploadLimitKbps.toString(),
            settings.downloadLimitKbps.toString(),
            settings.quotaMb.toString(),
            settings.tetherTtl65.toString(),
            settings.icmpRelay.toString(),
            settings.inboundForwardsSpec,
        ).joinToString("|")
        if (!force && sig == appliedSettingsSignature) return

        val refused = mutableListOf<String>()
        if (!forwarder.setTunnelDns(settings.usableDns, settings.usableDohUrl)) refused += "dns"
        forwarder.setTrafficLimits(
            upBytesPerSec = settings.uploadLimitKbps * 1024L,
            downBytesPerSec = settings.downloadLimitKbps * 1024L,
            quotaBytes = settings.quotaMb * 1024L * 1024L,
        )
        forwarder.setTetherTtl(if (settings.tetherTtl65) 65 else 0)
        forwarder.enableIcmpRelay(settings.icmpRelay)

        // Sync inbound port forwards cleanly with Settings.
        val desired = Settings.parseInboundForwards(settings.inboundForwardsSpec)
        val desiredByKey = desired.associateBy { "${it.proto}:${it.listenPort}" }
        val unchangedKeys = mutableSetOf<String>()
        runCatching {
            val active = Json.parseToJsonElement(forwarder.inboundForwardsJson()).jsonArray
            for (el in active) {
                val obj = el.jsonObject
                val proto = obj["proto"]?.jsonPrimitive?.contentOrNull ?: continue
                val port = obj["listenPort"]?.jsonPrimitive?.longOrNull?.toInt() ?: continue
                val listenIp = obj["listenIp"]?.jsonPrimitive?.contentOrNull
                val targetIp = obj["targetIp"]?.jsonPrimitive?.contentOrNull
                val targetPort = obj["targetPort"]?.jsonPrimitive?.longOrNull?.toInt()
                val key = "$proto:$port"
                val wanted = desiredByKey[key]
                if (wanted == null) {
                    forwarder.removeInboundForward(proto, port)
                } else if (listenIp == host && wanted.targetHost == targetIp && wanted.targetPort == targetPort) {
                    unchangedKeys += key
                }
            }
        }
        for (rule in desired) {
            if ("${rule.proto}:${rule.listenPort}" !in unchangedKeys) {
                if (!forwarder.addInboundForward(host, rule.proto, rule.listenPort, rule.targetHost, rule.targetPort)) {
                    refused += rule.encode()
                }
            }
        }

        // Only what took effect counts as applied, so a port another app holds is
        // tried again on the next look. Logged once per set of settings.
        if (refused.isEmpty()) {
            appliedSettingsSignature = sig
        } else {
            appliedSettingsSignature = ""
            if (sig != failedSettingsSignature) {
                LocalLog.warn(
                    LocalLog.Area.TUNNEL, "Some advanced settings did not take effect; trying again",
                    "refused" to refused.joinToString(", "),
                )
            }
            failedSettingsSignature = sig
        }
    }

    /**
     * One look at how this phone's VPN treats Relay, turned into a route.
     * Returns null when the route in force is still right.
     *
     * Read fresh every time — the typed proxy and the automatic switch as well
     * as the network — so a change in Advanced or in the VPN app reaches the PC
     * within one [RouteChoice.POLL_MS] without restarting anything.
     */
    private suspend fun lookForRoute(): RouteChoice.Route? {
        val manual = settings.upstreamProxy.takeIf { Settings.isUsableProxy(it) }.orEmpty()
        val automatic = settings.automaticRoute
        val inside = VpnStatus.isRelayInsideVpn(this)
        // Knocked on only when the answer could change the route: inside the
        // VPN, or with a typed proxy, or with automatic off, it cannot.
        val found = if (manual.isEmpty() && automatic && !inside) ProxyScan.find() else null
        return routes.next(manual, automatic, inside, found)
    }

    /** The log line a report needs to say which way the PC's traffic went, and why. */
    private fun noteRoute(message: String, route: RouteChoice.Route) {
        ConnectionRepository.setRoute(route)
        LocalLog.info(
            LocalLog.Area.TUNNEL, message,
            "via" to route.proxy.ifEmpty { "phone" },
            "why" to route.why.name,
        )
    }

    /**
     * Keeps the PC on the best way out for as long as sharing lasts (ADR-0011).
     *
     * A VPN app can open its proxy after sharing started, close it, or be
     * switched between full-tunnel and proxy-only mode; the person can exclude
     * Relay in its per-app list mid-session because the banner told them to.
     * Each of those changes which route gives the PC the VPN, and none of them
     * tells Relay. So it looks, every [RouteChoice.POLL_MS], and moves the
     * endpoint's next flows to the right path without dropping the tunnel.
     */
    private fun startRouteWatcher(forwarder: WgForwarder) {
        routeWatcher?.cancel()
        routeWatcher = scope.launch {
            while (isActive) {
                delay(RouteChoice.POLL_MS)
                val state = ConnectionRepository.state.value
                if (state !is ConnectionState.Advertising && state !is ConnectionState.Connected) continue
                val before = routes.current ?: continue
                currentHost?.let { applyPowerUserSettings(forwarder, it) }
                val next = lookForRoute()
                if (next == null) {
                    // Same path; the reason may still have changed.
                    routes.current?.let { ConnectionRepository.setRoute(it) }
                    continue
                }
                if (forwarder.setUpstream(next.proxy)) {
                    noteRoute("Route switched", next)
                } else {
                    routes.restore(before)
                    LocalLog.warn(
                        LocalLog.Area.TUNNEL, "Could not switch route mid-session; it takes effect when sharing restarts",
                        "wanted" to next.proxy.ifEmpty { "phone" },
                    )
                }
            }
        }
    }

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
            // Read at approval time, not captured: a rebind onto a new hotspot
            // address mid-session would otherwise send the laptop to where this
            // phone used to be.
            configuration = { client ->
                val keys = wgKeys
                val host = currentHost
                // A PC only reaches this line because someone pressed Connect on
                // it, so from this instant a handshake is owed. [startPeerWatcher]
                // holds the other half of the check: if none arrives within
                // HandshakeWatch.GRACE_MS, replies are not leaving this phone,
                // and that is an observation rather than the prediction this
                // used to raise a banner on. See [HandshakeWatch].
                configuredAtMs = System.currentTimeMillis()
                // Log-only, for the same reason as the one at start-up: the probe
                // has been seen to say "swallowed" on a link that then carried a
                // pairing and 35 MB of traffic, so it is worth having in a report
                // and not worth alarming anyone with.
                if (host != null && !adbTransportOnly) {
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
     * Turns the tunnel's handshake into the "a PC is here" signal that drives
     * the screen, the wake lock and the notification.
     *
     * There is nothing else to count. Its endpoint is a UDP port, which answers
     * identically whether or not a laptop is behind it, so without this the
     * phone would say "waiting for a PC" through an entire download. WireGuard
     * itself provides the answer: a peer that is really there rekeys, and the
     * client's 25-second keepalive keeps that happening even while idle.
     */
    private fun startPeerWatcher(forwarder: WgForwarder) {
        peerWatcher?.cancel()
        peerWatcher = scope.launch {
            var lastCount = 0
            var saidNoReply = false
            var sayFailedAt = FAILED_DIALS_WORTH_SAYING
            var raised: WarningCode? = null
            while (isActive) {
                delay(PEER_POLL_MS)
                tendCable(forwarder)
                val nowSec = System.currentTimeMillis() / 1000
                val peers = parsePeerSummaries(forwarder.peersStatsJson()).map { peer ->
                    // The helper's PCs all reach the endpoint from loopback.
                    val port = peer.endpoint.removePrefix("127.0.0.1:").toIntOrNull()
                    val pc = port?.let { lan?.pcBehind(it) }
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
                        val lockdown = VpnLockdown.read(this@SharingService)
                        val code = VpnLockdown.warningFor(lockdown)
                        raised = code
                        ConnectionRepository.setWarning(code, true)
                        LocalLog.warn(
                            LocalLog.Area.TUNNEL,
                            "A PC took the settings and the tunnel never handshaked; " +
                                "replies are not leaving this phone",
                            "waited_s" to (HandshakeWatch.GRACE_MS / 1000).toString(),
                            "vpn" to VpnStatus.isVpnActive(this@SharingService).toString(),
                            "lockdown" to VpnLockdown.describe(lockdown),
                            "shown" to code.name,
                        )
                    } else {
                        raised?.let { ConnectionRepository.setWarning(it, false) }
                        raised = null
                    }
                }

                val alive = peers.filter { it.lastHandshake > 0 && (nowSec - it.lastHandshake) in 0..PEER_ALIVE_SECONDS }
                // The helper's PCs were given their own address above.
                pcOnCable = alive.any { it.endpoint.startsWith("127.") }
                val activePeers = if (peers.isNotEmpty()) {
                    alive.size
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
                        "internet" to VpnStatus.describeInternet(this@SharingService),
                    )
                }

                val flows = parseFlowSummaries(forwarder.activeFlowsJson())
                ConnectionRepository.setTelemetry(
                    ConnectionRepository.LiveTelemetry(
                        peers = peers,
                        flows = flows,
                        quotaUsedBytes = forwarder.quotaUsedBytes(),
                        quotaLimitBytes = settings.quotaMb * 1024L * 1024L,
                        quotaExceeded = forwarder.quotaExceeded(),
                        path = pcPath(),
                        pcOnCable = pcOnCable,
                        lanHelper = lan != null,
                        wifiDirect = wifiDirectLink?.state?.value ?: WifiDirectLink.State.Inactive,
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

    private fun parsePeerSummaries(raw: String): List<ConnectionRepository.PeerSummary> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.map { el ->
            val obj = el.jsonObject
            ConnectionRepository.PeerSummary(
                publicKey = obj["publicKey"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                endpoint = obj["endpoint"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                lastHandshake = obj["lastHandshake"]?.jsonPrimitive?.longOrNull ?: 0L,
                rxBytes = obj["rxBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                txBytes = obj["txBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
    }.getOrDefault(emptyList())

    private fun parseFlowSummaries(raw: String): List<ConnectionRepository.FlowSummary> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.map { el ->
            val obj = el.jsonObject
            ConnectionRepository.FlowSummary(
                id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                proto = obj["proto"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                client = obj["client"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                target = (obj["destination"] ?: obj["target"])?.jsonPrimitive?.contentOrNull.orEmpty(),
                txBytes = (obj["bytesUp"] ?: obj["txBytes"])?.jsonPrimitive?.longOrNull ?: 0L,
                rxBytes = (obj["bytesDown"] ?: obj["rxBytes"])?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
    }.getOrDefault(emptyList())

    /**
     * Watches for the hotspot interface disappearing while sharing and drives
     * the bounded reconnect policy (ADR-0007): a brief drop is absorbed
     * silently; only exhausting the budget surfaces HOTSPOT_LOST.
     */
    private fun startHotspotWatcher() {
        hotspotWatcher?.cancel()
        hotspotWatcher = scope.launch {
            var groupSeen = false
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
                    // the address in Advanced are fixed at the payload, so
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
                if (pcOnCable) continue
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
        val carried = lan != null || standOnTheLan(host, keys.endpointPort)
        synchronized(this) {
            if (wgKeys == null) return // Stopped meanwhile.
            if (!carried) startPairingServer()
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
            if (pcOnCable) {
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
        // after a rebind, so drop back to Advertising until a client reconnects.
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
        // Full Mode: stop watching before stopping the endpoint, or the next
        // tick reads a torn-down session and pushes a state change after the
        // service has already said it is idle.
        peerWatcher?.cancel()
        peerWatcher = null
        routeWatcher?.cancel()
        routeWatcher = null
        ConnectionRepository.setRoute(null)
        AdbBridge.stop(wgForwarder)
        cableWanted = false
        cableOpen = false
        pcOnCable = false
        cableUntilNetwork = false
        wifiDirectLink?.stopGroup()
        wifiDirectLink = null
        wifiDirectTransport = false
        adbTransportOnly = false
        ConnectionRepository.setTelemetry(ConnectionRepository.LiveTelemetry())
        runCatching { wgForwarder?.stop() }
        wgKeys = null
        peerPool = null
        appliedSettingsSignature = ""
        currentHost = null
        configuredAtMs = null
        pcWentUnanswered = false
        releaseWakeLock()
        ConnectionRepository.clearWarnings()
    }

    // --- what the tunnel reports ---------------------------------------------

    /**
     * The peer arriving or leaving, as [startPeerWatcher] observes it.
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

    // --- wake lock (held only during active transfer, ADR-0003) --------------

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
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

    // --- notification ---------------------------------------------------------

    private val notificationManager: NotificationManager
        get() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannel() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }

    /**
     * Everything the notification and the widget can actually display, and
     * nothing else. Two states with the same signature look identical on
     * screen, so redrawing between them is work with no observer.
     *
     * Deliberately excludes bytesUp and bytesDown: they change every second and
     * neither surface shows them.
     */
    private fun visibleSignature(state: ConnectionState): String = when (state) {
        is ConnectionState.Idle -> "idle"
        is ConnectionState.Preparing -> "preparing"
        is ConnectionState.Advertising -> "advertising:${state.shortCode}:${state.reconnecting}"
        is ConnectionState.Connected ->
            "connected:${state.shortCode}:${state.clientCount}:${state.reconnecting}"
        is ConnectionState.Error -> "error:${state.code}"
    }

    private fun buildNotification(state: ConnectionState): Notification {
        val text = when (state) {
            is ConnectionState.Idle, ConnectionState.Preparing -> getString(R.string.notification_starting)
            is ConnectionState.Advertising ->
                if (state.reconnecting) getString(R.string.notification_reconnecting)
                else getString(R.string.notification_waiting)
            is ConnectionState.Connected ->
                if (state.reconnecting) getString(R.string.notification_reconnecting)
                else resources.getQuantityString(
                    R.plurals.notification_connected, state.clientCount, state.clientCount,
                )
            is ConnectionState.Error -> getString(R.string.notification_error)
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, SharingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.action_stop), stop)
            .build()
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
        const val CHANNEL_ID = "sharing"
        const val NOTIFICATION_ID = 1
        const val HOTSPOT_POLL_MS = 2000L
        const val PEER_POLL_MS = 1000L

        /** A few failures are ordinary: hosts that are not there. */
        const val FAILED_DIALS_WORTH_SAYING = 20L

        const val PEER_ALIVE_SECONDS = 180L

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

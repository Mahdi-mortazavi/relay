package io.relay.app.ui

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import io.relay.app.core.ConnectionState
import io.relay.app.core.WarningCode
import io.relay.app.net.ProxyScan
import io.relay.app.net.UsbLink
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.lan.LocalAdb
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.lan.ShizukuLink
import io.relay.app.net.wg.WgForwarderProvider
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.HelperSetupService
import io.relay.app.service.InstallSource
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.TrustedDevice
import io.relay.app.service.SharingService
import io.relay.app.core.UpdateCheck
import io.relay.app.service.UpdateFetcher
import io.relay.app.service.UpdateNotice
import io.relay.app.service.VpnWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

class MainViewModel(application: Application) : AndroidViewModel(application) {


    private val settings = Settings(application)

    init {
        // The sharing service does the same on start; whichever runs first
        // loads the list and the other is a no-op. The screen needs it before a
        // session exists, to show who is already trusted.
        ConnectionRepository.trustedDevices.attach(
            load = { settings.trustedDevicesJson },
            save = { settings.trustedDevicesJson = it },
        )
    }

    /** The computers the person chose "Always allow" for, most recent first. */
    val trustedDevices: StateFlow<List<TrustedDevice>> = ConnectionRepository.trustedDevices.devices

    /** Stops trusting one computer; it is asked about again from its next request. */
    fun removeTrusted(key: String) = ConnectionRepository.trustedDevices.remove(key)

    /** Stops trusting every computer. */
    fun clearTrusted() = ConnectionRepository.trustedDevices.clear()

    val state: StateFlow<ConnectionState> = ConnectionRepository.state
    val warnings: StateFlow<Set<WarningCode>> = ConnectionRepository.warnings
    val telemetry: StateFlow<ConnectionRepository.LiveTelemetry> = ConnectionRepository.telemetry
    val preFlight: StateFlow<VpnPreFlight.Report?> = ConnectionRepository.preFlight
    val logs: StateFlow<List<LocalLog.Entry>> = LocalLog.entries

    private val _customDns = MutableStateFlow(settings.customDns)
    val customDns: StateFlow<String> = _customDns.asStateFlow()

    fun setCustomDns(value: String) {
        settings.customDns = value
        _customDns.value = settings.customDns
    }

    private val _dohUrl = MutableStateFlow(settings.dohUrl)
    val dohUrl: StateFlow<String> = _dohUrl.asStateFlow()

    fun setDohUrl(value: String) {
        settings.dohUrl = value
        _dohUrl.value = value.trim()
    }

    private val _icmpRelay = MutableStateFlow(settings.icmpRelay)
    val icmpRelay: StateFlow<Boolean> = _icmpRelay.asStateFlow()

    fun setIcmpRelay(enabled: Boolean) {
        settings.icmpRelay = enabled
        _icmpRelay.value = enabled
    }

    private val _uploadLimitKbps = MutableStateFlow(settings.uploadLimitKbps)
    val uploadLimitKbps: StateFlow<Int> = _uploadLimitKbps.asStateFlow()

    fun setUploadLimitKbps(kbps: Int) {
        settings.uploadLimitKbps = kbps
        _uploadLimitKbps.value = kbps.coerceAtLeast(0)
    }

    private val _downloadLimitKbps = MutableStateFlow(settings.downloadLimitKbps)
    val downloadLimitKbps: StateFlow<Int> = _downloadLimitKbps.asStateFlow()

    fun setDownloadLimitKbps(kbps: Int) {
        settings.downloadLimitKbps = kbps
        _downloadLimitKbps.value = kbps.coerceAtLeast(0)
    }

    private val _quotaMb = MutableStateFlow(settings.quotaMb)
    val quotaMb: StateFlow<Int> = _quotaMb.asStateFlow()

    fun setQuotaMb(mb: Int) {
        settings.quotaMb = mb
        _quotaMb.value = mb.coerceAtLeast(0)
    }

    private val _inboundForwardsSpec = MutableStateFlow(settings.inboundForwardsSpec)
    val inboundForwardsSpec: StateFlow<String> = _inboundForwardsSpec.asStateFlow()

    fun addInboundForwardRule(ruleText: String): Boolean {
        val parsed = Settings.parseInboundForwardRule(ruleText) ?: return false
        val existing = Settings.parseInboundForwards(settings.inboundForwardsSpec)
            .filterNot { it.proto == parsed.proto && it.listenPort == parsed.listenPort }
        val updated = (existing + parsed).joinToString(";") { it.encode() }
        settings.inboundForwardsSpec = updated
        _inboundForwardsSpec.value = updated
        return true
    }

    fun clearInboundForwards() {
        settings.inboundForwardsSpec = ""
        _inboundForwardsSpec.value = ""
    }

    fun removeInboundForwardRule(proto: String, listenPort: Int) {
        val updated = Settings.parseInboundForwards(settings.inboundForwardsSpec)
            .filterNot { it.proto == proto && it.listenPort == listenPort }
            .joinToString(";") { it.encode() }
        settings.inboundForwardsSpec = updated
        _inboundForwardsSpec.value = updated
    }

    private val _adbBridgeEnabled = MutableStateFlow(settings.adbBridgeEnabled)
    val adbBridgeEnabled: StateFlow<Boolean> = _adbBridgeEnabled.asStateFlow()

    fun setAdbBridgeEnabled(enabled: Boolean) {
        settings.adbBridgeEnabled = enabled
        _adbBridgeEnabled.value = enabled
    }

    private val _lanHelper = MutableStateFlow(settings.lanHelper)
    val lanHelper: StateFlow<Boolean> = _lanHelper.asStateFlow()
    val shizuku: StateFlow<ShizukuLink.State> = ShizukuLink.state

    /** Takes effect the next time sharing starts. Turning it on is also what asks Shizuku for permission. */
    fun setLanHelper(enabled: Boolean) {
        settings.lanHelper = enabled
        _lanHelper.value = enabled
        if (enabled) ShizukuLink.requestPermission()
    }

    private val _ownHelper = MutableStateFlow(settings.ownHelper)
    val ownHelper: StateFlow<OwnHelper.Consent> = _ownHelper.asStateFlow()

    init {
        // The answer to a PC's question changes it from outside this screen.
        viewModelScope.launch { OwnHelper.consent.collect { _ownHelper.value = settings.ownHelper } }
    }

    /** Anything but yes also ends what is waiting for Relay as the shell (ADR-0017). */
    fun setOwnHelper(answer: OwnHelper.Consent) {
        settings.ownHelper = answer
        _ownHelper.value = answer
        if (answer != OwnHelper.Consent.ALLOWED) {
            HelperSetupService.cancel(getApplication())
            OwnHelper.dismiss()
            if (settings.keepHelper) closeDebugging()
        }
    }

    private val _keepHelper = MutableStateFlow(settings.keepHelper)
    val keepHelper: StateFlow<Boolean> = _keepHelper.asStateFlow()

    /** Turning it on takes effect when the helper is next started; turning it off closes the port (ADR-0020). */
    fun setKeepHelper(enabled: Boolean) {
        settings.keepHelper = enabled
        _keepHelper.value = enabled
        if (!enabled) closeDebugging()
    }

    /** Relay can no longer start its helper here, and leaves nothing open behind it. */
    fun forgetPairing() {
        HelperSetupService.cancel(getApplication())
        val kept = settings.keepHelper
        settings.keepHelper = false
        _keepHelper.value = false
        val adb = LocalAdb(getApplication())
        // The key is what closes it, so it goes last.
        viewModelScope.launch(Dispatchers.IO + NonCancellable) {
            if (kept) adb.stopKeeping()
            adb.forget()
        }
    }

    private fun closeDebugging() {
        val adb = LocalAdb(getApplication())
        viewModelScope.launch(Dispatchers.IO + NonCancellable) { adb.stopKeeping() }
    }

    /** Runs while the screen is in front of someone. */
    suspend fun watchVpn() = VpnWatch.run(getApplication(), settings)

    private val _closedCards = MutableStateFlow<Set<HomeCard>>(emptySet())

    /** The cards that were closed, until sharing stops or Relay is opened again without sharing. */
    val closedCards: StateFlow<Set<HomeCard>> = _closedCards.asStateFlow()

    init {
        viewModelScope.launch { state.collect { if (it.stopped) reopenCards() } }
    }

    fun closeCard(card: HomeCard) {
        // The cable has its own rule: plugged in again, it is a new question.
        if (card == HomeCard.USB) dismissUsbOffer() else _closedCards.update { it + card.closes }
    }

    /** Relay came back to the front. */
    fun cameBack() {
        if (state.value.stopped) reopenCards()
    }

    private fun reopenCards() {
        _closedCards.value = emptySet()
        offer = UsbLink.Offer()
    }

    fun startWifiDirect() = SharingService.startWifiDirect(getApplication())

    fun startAdbBridge() = SharingService.startAdbBridge(getApplication())

    /**
     * The newer release, once a check has found one. Null covers both "this is
     * the current build" and "the check could not be made" -- someone offline
     * should not be told anything is wrong with their app.
     */
    private val _updateAvailable = MutableStateFlow<String?>(null)
    val updateAvailable: StateFlow<String?> = _updateAvailable.asStateFlow()

    /**
     * Asks GitHub once per launch. Failure is silence by design: the whole
     * feature is a courtesy, and a courtesy that interrupts you when the
     * network is down is not one.
     *
     * Nothing called this until now, so [updateAvailable] was permanently null
     * and the banner HomeScreen draws for it had never been drawn for anybody.
     * The whole update path -- check, compare, download, verify, install -- was
     * written and tested and connected to no caller, on both platforms.
     */
    fun checkForUpdate(currentVersion: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // Not ours to offer. If Relay came from an app repository, that
            // repository updates it, and a banner asking someone to sideload a
            // file instead quietly pulls them out of the channel they chose.
            // See [InstallSource]; it fails safe toward showing the banner.
            if (!InstallSource.weOwnUpdates(getApplication())) {
                LocalLog.info(
                    LocalLog.Area.UPDATE,
                    "Updates are the installer's job, not ours",
                    "installer" to (InstallSource.installerOf(getApplication()) ?: "unknown"),
                )
                return@launch
            }

            val latest = UpdateFetcher.latestVersion() ?: return@launch
            if (!UpdateCheck.isNewer(latest, currentVersion)) return@launch

            val version = latest.trimStart('v')
            LocalLog.info(
                LocalLog.Area.UPDATE, "A newer release is available",
                "latest" to latest, "current" to currentVersion,
            )
            _updateAvailable.value = version
            // The banner only reaches someone already opening the app, which is
            // the person least likely to be on an old build.
            UpdateNotice.show(getApplication(), version)
        }
    }

    /** True while an update is being fetched, so the button cannot be tapped twice. */
    private val _updating = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = _updating

    /**
     * Downloads the release APK, verifies it against the release's published
     * checksums, and opens the system installer.
     *
     * The "Get it" button used to call nothing at all: HomeScreen took an
     * onGetUpdate lambda, MainActivity never passed one, and the default was
     * empty — so the banner offered an update it had no way to deliver.
     */
    fun getUpdate() {
        if (_updating.value) return
        _updating.value = true
        viewModelScope.launch {
            val result = UpdateFetcher.downloadAndInstall(getApplication())
            _updating.value = false
            when (result) {
                UpdateFetcher.Result.Installing -> {
                    _updateAvailable.value = null
                    UpdateNotice.clear(getApplication())
                }
                UpdateFetcher.Result.ChecksumMismatch ->
                    LocalLog.error(
                        LocalLog.Area.UPDATE,
                        "Update refused: the download did not match the published checksum",
                    )
                UpdateFetcher.Result.Unverifiable ->
                    LocalLog.error(
                        LocalLog.Area.UPDATE, "Update refused: that release published no checksums",
                    )
                UpdateFetcher.Result.Unavailable ->
                    LocalLog.warn(
                        LocalLog.Area.UPDATE, "Update could not be downloaded; try again later",
                    )
            }
        }
    }

    // --- the cable ----------------------------------------------------------

    private val _cable = MutableStateFlow(UsbLink.Cable.Absent)

    /**
     * What the USB cable is doing, for the offer and the "over USB" line.
     * Absent while the offer stands dismissed, so the screen needs no second
     * flag to consult.
     */
    val cable: StateFlow<UsbLink.Cable> = _cable.asStateFlow()

    /** Applies the dismissal rule; see [UsbLink.Offer]. */
    private var offer = UsbLink.Offer()

    /**
     * Polls the cable for as long as the screen is in front of someone.
     *
     * Polling rather than listening, because neither half of this has a
     * broadcast worth trusting: a USB interface appearing is not a
     * ConnectivityManager network this app is ever told about, and the one
     * broadcast that would say a host is on the other end of the cable is
     * @hide. Twice a second would be a waste; every two seconds is faster than
     * anyone can plug a cable in and look up.
     *
     * Suspends forever by design — the caller runs it inside repeatOnLifecycle,
     * so it starts when the screen appears and is cancelled when it leaves.
     */
    suspend fun watchCable() {
        while (true) {
            // Interface enumeration is a syscall; the battery read crosses a
            // binder. Neither belongs on the frame-drawing thread.
            val now = withContext(Dispatchers.IO) { UsbLink.read(getApplication()) }
            _cable.value = offer.observe(now)
            delay(CABLE_POLL_MS)
        }
    }

    /**
     * Hides the offer until the cable situation changes.
     *
     * Deliberately not remembered across launches. The signal behind the offer
     * is a guess (see [UsbLink.cableToComputer]), so a person dismissing it once
     * on a wall charger should not lose the feature on the day they actually
     * plug into their PC.
     */
    private fun dismissUsbOffer() {
        offer.dismiss()
        _cable.value = UsbLink.Cable.Absent
    }

    /** Opens the one screen with the USB tethering switch on it. */
    fun openTetheringSettings() = UsbLink.openTetheringSettings(getApplication())

    /**
     * Opens Android's VPN list. Not the page with the switch on it — Android
     * exports no activity for that one. See [VpnLockdown.openVpnSettings].
     */
    fun openVpnSettings() = VpnLockdown.openVpnSettings(getApplication())

    private val _batteryExempt = MutableStateFlow(readBatteryExempt())
    val batteryExempt: StateFlow<Boolean> = _batteryExempt

    private val _themeMode = MutableStateFlow(settings.themeMode)
    val themeMode: StateFlow<String> = _themeMode

    private val _upstreamProxy = MutableStateFlow(settings.upstreamProxy)
    val upstreamProxy: StateFlow<String> = _upstreamProxy

    /**
     * Persisted on every keystroke, valid or not.
     *
     * Refusing to store a half-typed address would erase what someone was in
     * the middle of writing the moment the field lost focus. The service reads
     * it back through [io.relay.app.service.Settings.isUsableProxy] and ignores
     * anything that is not usable, so a stored typo costs nothing but the
     * message under the field.
     */
    fun setUpstreamProxy(value: String) {
        settings.upstreamProxy = value
        _upstreamProxy.value = settings.upstreamProxy
    }

    private val _automaticRoute = MutableStateFlow(settings.automaticRoute)
    val automaticRoute: StateFlow<Boolean> = _automaticRoute

    /**
     * Read by the service on its next look, so a change here reaches a running
     * session within [io.relay.app.core.RouteChoice.POLL_MS].
     */
    fun setAutomaticRoute(value: Boolean) {
        settings.automaticRoute = value
        _automaticRoute.value = value
    }

    /** The route in force while sharing. See [io.relay.app.core.RouteChoice]. */
    val currentRoute = ConnectionRepository.route

    private val _proxyScan = MutableStateFlow<ProxyScan.State>(ProxyScan.State.Idle)
    val proxyScan: StateFlow<ProxyScan.State> = _proxyScan.asStateFlow()

    /**
     * Knocks on the loopback ports a VPN client's proxy is found on.
     *
     * The setting above needs a port number that nothing tells the person, and
     * finding the one on the phone this feature was built against meant dumping
     * `/proc/net/tcp` over adb — which an app cannot do. So the app knocks
     * instead. See [ProxyScan].
     *
     * The result is *offered*, never applied: this is the only setting in Relay
     * that changes where packets go, and a scan filling it in unasked would
     * reroute someone's traffic because they opened a section.
     *
     * Re-entrant calls are dropped rather than queued. The screen runs this on
     * its own when Expert opens with the field empty, and a recomposition
     * must not start a second scan on top of the first.
     */
    fun scanForProxy() {
        if (_proxyScan.value is ProxyScan.State.Looking) return
        _proxyScan.value = ProxyScan.State.Looking
        viewModelScope.launch {
            val found = ProxyScan.find()
            _proxyScan.value =
                if (found == null) ProxyScan.State.NotFound
                else ProxyScan.State.Found(found)
            LocalLog.info(
                LocalLog.Area.LINK,
                "Looked for a local proxy on this phone",
                "found" to (found ?: "none"),
            )
        }
    }

    /** Takes what the scan offered. Nothing moves until this is called. */
    fun useFoundProxy() {
        val found = _proxyScan.value as? ProxyScan.State.Found ?: return
        setUpstreamProxy(found.address)
    }

    /**
     * Whether this build shipped the WireGuard forwarder at all.
     *
     * Since ADR-0009 there is no second transport to fall back to, so a build
     * without it cannot share anything. That is a packaging failure rather than
     * a user choice, and the screen says so up front instead of letting someone
     * press Start and collect an error.
     */
    val fullModeAvailable: Boolean = WgForwarderProvider.isAvailable

    fun refreshBatteryExempt() {
        _batteryExempt.value = readBatteryExempt()
    }

    fun startSharing() = SharingService.start(getApplication())

    fun stopSharing() = SharingService.stop(getApplication())

    /** Error → Idle; the service is already stopped when an error is showing. */
    fun dismissError() {
        ConnectionRepository.dispatch("dismiss") { ConnectionState.Idle }
    }

    fun retry() {
        ConnectionRepository.dispatch("dismiss") { ConnectionState.Idle }
        startSharing()
    }

    fun setThemeMode(mode: String) {
        settings.themeMode = mode
        _themeMode.value = mode
    }

    fun clearLogs() = LocalLog.clear()

    private companion object {
        /** How often [watchCable] looks, while the screen is in front of someone. */
        const val CABLE_POLL_MS = 2000L
    }

    private fun readBatteryExempt(): Boolean {
        val app = getApplication<Application>()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(app.packageName)
    }
}

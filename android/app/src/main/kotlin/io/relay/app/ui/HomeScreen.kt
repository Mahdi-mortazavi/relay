package io.relay.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.PcPath
import io.relay.app.core.WarningCode
import io.relay.app.net.ProxyScan
import io.relay.app.core.RouteChoice
import io.relay.app.net.UsbLink
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.lan.ShizukuLink
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.service.TrustedDevice
import io.relay.app.ui.theme.LocalGlass

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun HomeScreen(
    state: ConnectionState,
    batteryExempt: Boolean,
    warnings: Set<WarningCode>,
    themeMode: String,
    fullModeAvailable: Boolean,
    logs: List<LocalLog.Entry>,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onAllowBattery: () -> Unit,
    onDismissWarning: (WarningCode) -> Unit,
    onSetTheme: (String) -> Unit,
    onClearLogs: () -> Unit,
    onShareLogs: () -> Unit = {},
    /** Version string of a newer release, or null when this build is current. */
    updateAvailable: String? = null,
    onGetUpdate: () -> Unit = {},
    /** The computer waiting on an answer, or null. /shared/pairing-beacon.md. */
    pendingClient: String? = null,
    /** The name that computer gave, already sanitised, or null. */
    pendingClientName: String? = null,
    /** Opens the system's network settings, for the errors only a setting can fix. */
    onOpenNetworkSettings: () -> Unit = {},
    onApproveClient: (Boolean) -> Unit = {},
    /**
     * Whether the waiting computer proved a key, which is what lets the prompt
     * offer "Always allow" (ADR-0012). False for a computer that sent none, or
     * could not prove the one it sent.
     */
    pendingClientCanTrust: Boolean = false,
    /** A PC on the cable that asks to start Relay's own helper, or null (ADR-0017). */
    helperQuestion: OwnHelper.Question? = null,
    ownHelper: Boolean = false,
    onSetOwnHelper: (Boolean) -> Unit = {},
    onApproveClientAlways: () -> Unit = {},
    /** The computers the person chose "Always allow" for, most recent first. */
    trustedDevices: List<TrustedDevice> = emptyList(),
    onRemoveTrusted: (String) -> Unit = {},
    onClearTrusted: () -> Unit = {},
    /** What the USB cable is doing. See [UsbLink.Cable]. */
    cable: UsbLink.Cable = UsbLink.Cable.Absent,
    onTurnOnUsb: () -> Unit = {},
    onDismissUsbOffer: () -> Unit = {},
    /** Opens Android's VPN screen, for the one warning that can name a setting. */
    onOpenVpnSettings: () -> Unit = {},
    /** SOCKS5 `host:port` the PC's traffic is forwarded through, or empty. */
    upstreamProxy: String = "",
    onSetUpstreamProxy: (String) -> Unit = {},
    /** Where the search for a local proxy got to. See [ProxyScan]. */
    proxyScan: ProxyScan.State = ProxyScan.State.Idle,
    onScanForProxy: () -> Unit = {},
    onUseFoundProxy: () -> Unit = {},
    /** Whether Relay picks the PC's route itself. See [RouteChoice]. */
    automaticRoute: Boolean = true,
    onSetAutomaticRoute: (Boolean) -> Unit = {},
    /** The route in force while sharing, or null. */
    currentRoute: RouteChoice.Route? = null,
    telemetry: ConnectionRepository.LiveTelemetry = ConnectionRepository.LiveTelemetry(),
    preFlight: VpnPreFlight.Report? = null,
    customDns: String = "1.1.1.1",
    onSetCustomDns: (String) -> Unit = {},
    dohUrl: String = "",
    onSetDohUrl: (String) -> Unit = {},
    tetherTtl65: Boolean = false,
    onSetTetherTtl65: (Boolean) -> Unit = {},
    icmpRelay: Boolean = false,
    onSetIcmpRelay: (Boolean) -> Unit = {},
    uploadLimitKbps: Int = 0,
    onSetUploadLimitKbps: (Int) -> Unit = {},
    downloadLimitKbps: Int = 0,
    onSetDownloadLimitKbps: (Int) -> Unit = {},
    quotaMb: Int = 0,
    onSetQuotaMb: (Int) -> Unit = {},
    inboundForwardsSpec: String = "",
    onAddInboundForward: (String) -> Boolean = { false },
    onRemoveInboundForward: (String, Int) -> Unit = { _, _ -> },
    adbBridgeEnabled: Boolean = true,
    onSetAdbBridgeEnabled: (Boolean) -> Unit = {},
    lanHelper: Boolean = false,
    onSetLanHelper: (Boolean) -> Unit = {},
    onStartHelperHere: () -> Unit = {},
    shizuku: ShizukuLink.State = ShizukuLink.State.NOT_RUNNING,
    onStartAdbBridge: () -> Unit = {},
    onStartWifiDirect: () -> Unit = {},
) {
    // Survives the crossfade between Connected and Reconnecting, and resets
    // whenever sharing stops: a new session starts with the code hidden.
    var showCode by rememberSaveable { mutableStateOf(false) }
    val connected = state is ConnectionState.Connected
    LaunchedEffect(connected) { if (!connected) showCode = false }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // enableEdgeToEdge() draws behind the system bars, so the content
                // has to inset itself: without this the header sits under the
                // status bar and the Advanced panel under the navigation bar.
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Header(state)
            Spacer(Modifier.height(24.dp))

            // The battery request has its own banner with a button below, so
            // the warning of the same name would only say it twice.
            WarningBanners(warnings - WarningCode.BATTERY_UNRESTRICTED_DENIED, onDismissWarning, onOpenVpnSettings)

            if (telemetry.path == PcPath.NONE || preFlight?.finding == VpnPreFlight.Finding.RELAY_OUTSIDE_VPN) {
                PreFlightBanner(vpnBlocksPc = telemetry.path == PcPath.NONE, onOpenVpnSettings = onOpenVpnSettings)
            }

            updateTransition(targetState = state, label = "state").Crossfade(
                animationSpec = tween(320),
                contentKey = { it.stateName },
            ) { current ->
                when (current) {
                    is ConnectionState.Idle ->
                        IdlePanel(fullModeAvailable, onStart, onStartAdbBridge, onStartWifiDirect)
                    is ConnectionState.Preparing -> PreparingPanel()
                    is ConnectionState.Advertising ->
                        PairingPanel(
                            rememberQrText(current.payload), current.typedCode, current.shortCode,
                            subtitle = stringResource(
                                if (current.reconnecting) R.string.status_reconnecting
                                else R.string.status_waiting
                            ),
                            reconnecting = current.reconnecting,
                            traffic = null, onStop = onStop,
                            overUsb = cable == UsbLink.Cable.Carrying,
                            telemetry = telemetry,
                        )
                    is ConnectionState.Connected -> Column {
                        ConnectedPanel(
                            state = current,
                            overUsb = cable == UsbLink.Cable.Carrying || telemetry.pcOnCable,
                            telemetry = telemetry,
                            showCode = showCode,
                            onToggleCode = { showCode = !showCode },
                            onStop = onStop,
                        )
                        if (showCode) {
                            Spacer(Modifier.height(16.dp))
                            PairingPanel(
                                rememberQrText(current.payload), current.typedCode, current.shortCode,
                                subtitle = null,
                                reconnecting = current.reconnecting,
                                traffic = null, onStop = onStop,
                                telemetry = telemetry,
                                showStop = false,
                            )
                        }
                    }
                    is ConnectionState.Error ->
                        ErrorPanel(current.code, logs, onRetry, onDismissError, onOpenNetworkSettings)
                }
            }

            Spacer(Modifier.height(20.dp))
            // Only while sharing. On the idle screen the cable is a fact about
            // the phone; the moment Start is pressed it becomes the answer to
            // "how does the PC reach me", which is the question on screen.
            val sharing = state is ConnectionState.Advertising || state is ConnectionState.Connected
            if (sharing && cable == UsbLink.Cable.Offered) {
                UsbOffer(onTurnOn = onTurnOnUsb, onDismiss = onDismissUsbOffer)
                Spacer(Modifier.height(12.dp))
            }
            if (updateAvailable != null) {
                UpdateBanner(updateAvailable, onGetUpdate)
                Spacer(Modifier.height(12.dp))
            }
            if (!batteryExempt) {
                BatteryBanner(onAllowBattery)
                Spacer(Modifier.height(12.dp))
            }
            AdvancedSection(
                state, themeMode, logs, onSetTheme, onClearLogs, onShareLogs,
                upstreamProxy, onSetUpstreamProxy,
                proxyScan, onScanForProxy, onUseFoundProxy,
                automaticRoute, onSetAutomaticRoute, currentRoute,
                trustedDevices, onRemoveTrusted, onClearTrusted,
                customDns, onSetCustomDns,
                dohUrl, onSetDohUrl,
                tetherTtl65, onSetTetherTtl65,
                icmpRelay, onSetIcmpRelay,
                uploadLimitKbps, onSetUploadLimitKbps,
                downloadLimitKbps, onSetDownloadLimitKbps,
                quotaMb, onSetQuotaMb,
                inboundForwardsSpec, onAddInboundForward, onRemoveInboundForward,
                adbBridgeEnabled, onSetAdbBridgeEnabled,
                ownHelper, onSetOwnHelper,
                lanHelper, onSetLanHelper, onStartHelperHere, shizuku,
                telemetry,
            )
        }

        // Inside the Box and after the scrolling Column, so it sits above the
        // whole screen rather than scrolling away with the content.
        if (pendingClient != null) {
            ApprovalDialog(
                address = pendingClient,
                name = pendingClientName,
                canTrust = pendingClientCanTrust,
                onAnswer = onApproveClient,
                onAlways = onApproveClientAlways,
            )
        } else if (helperQuestion != null) {
            HelperDialog(helperQuestion.pc) { OwnHelper.answer(helperQuestion, it) }
        }
    }
}

@Composable
private fun Header(state: ConnectionState) {
    val glass = LocalGlass.current
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
            color = glass.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.weight(1f))
        // A dot alone made colour the only carrier of state on this platform,
        // while the Windows chip has said the word since 2.6. The row is a
        // polite live region, so TalkBack announces each change of state
        // without anyone having to go looking for it (docs/ux-audit.md P-24/P-25).
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusDot(state)
            Text(
                text = stringResource(statusWord(state)),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textSecondary,
            )
        }
    }
}

/** The one word that names the state, in the same order of precedence as the dot. */
private fun statusWord(state: ConnectionState): Int {
    val reconnecting = (state as? ConnectionState.Connected)?.reconnecting == true ||
        (state as? ConnectionState.Advertising)?.reconnecting == true
    return when {
        reconnecting -> R.string.status_word_reconnecting
        state is ConnectionState.Idle -> R.string.status_word_idle
        state is ConnectionState.Preparing -> R.string.status_word_starting
        state is ConnectionState.Advertising -> R.string.status_word_waiting
        state is ConnectionState.Connected -> R.string.status_word_connected
        else -> R.string.status_word_error
    }
}

@Composable
private fun StatusDot(state: ConnectionState) {
    val glass = LocalGlass.current
    val reconnecting = (state as? ConnectionState.Connected)?.reconnecting == true ||
        (state as? ConnectionState.Advertising)?.reconnecting == true
    val targetColor = when {
        reconnecting -> glass.warning
        state is ConnectionState.Idle -> glass.textTertiary
        state is ConnectionState.Preparing -> glass.warning
        state is ConnectionState.Advertising -> glass.accent
        state is ConnectionState.Connected -> glass.accent
        else -> glass.error
    }
    // Only run the pulse in the states that actually pulse. It used to be
    // started unconditionally, including in Idle and steady Connected where the
    // alpha it produced was discarded for a constant — an animation nobody can
    // see, invalidating a frame forever, for the life of the screen.
    val pulsing = !reducedMotion() && (
        reconnecting ||
            state is ConnectionState.Preparing ||
            state is ConnectionState.Advertising
        )
    val alpha = if (pulsing) {
        val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = InfiniteRepeatableSpec(tween(1200), RepeatMode.Reverse),
            label = "pulseAlpha",
        )
        pulse
    } else {
        1f
    }
    val color by animateColorAsState(targetColor, tween(300), label = "dotColor")
    Box(
        modifier = Modifier
            .size(10.dp)
            .alpha(alpha)
            .background(color, CircleShape),
    )
}

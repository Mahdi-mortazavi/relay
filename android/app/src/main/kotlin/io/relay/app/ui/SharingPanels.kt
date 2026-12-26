package io.relay.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.ErrorCode
import io.relay.app.core.QrPayload
import io.relay.app.core.QrPayloadCodec
import io.relay.app.core.TypedCode
import io.relay.app.core.PcPath
import io.relay.app.net.ClientGate
import io.relay.app.net.WifiDirectLink
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.ui.theme.LocalGlass
import io.relay.app.ui.theme.glassPanel

/** The exact QR string, recomputed only when the payload itself changes. */
@Composable
internal fun rememberQrText(payload: QrPayload): String =
    remember(payload) { QrPayloadCodec.encodeForQr(payload) }

/** The line under the code, or null when there is nothing to add. [PcPath.NONE] has the banner. */
private fun pathText(path: PcPath): Int? = when (path) {
    PcPath.NETWORK, PcPath.NONE -> null
    PcPath.HELPER -> R.string.path_helper
    PcPath.NETWORK_OR_CABLE -> R.string.path_network_or_cable
    PcPath.VPN_MAY_BLOCK -> R.string.path_vpn_may_block
    PcPath.CABLE -> R.string.path_cable
    PcPath.CABLE_ONLY -> R.string.path_cable_only
    PcPath.CABLE_MISSING -> R.string.path_cable_missing
}

@Composable
internal fun IdlePanel(
    fullModeAvailable: Boolean,
    onStart: () -> Unit,
    onStartAdbBridge: () -> Unit = {},
    onStartWifiDirect: () -> Unit = {},
) {
    val glass = LocalGlass.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.status_idle),
            style = MaterialTheme.typography.bodyMedium,
            color = glass.textSecondary,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(
                if (fullModeAvailable) R.string.mode_full_desc else R.string.mode_full_unavailable
            ),
            style = MaterialTheme.typography.labelSmall,
            color = glass.textTertiary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        PrimaryButton(
            text = stringResource(R.string.action_start),
            onClick = onStart,
            enabled = fullModeAvailable,
        )
        if (fullModeAvailable) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuietAction(stringResource(R.string.transport_adb_button), onClick = onStartAdbBridge)
                QuietAction(stringResource(R.string.transport_wifi_direct_button), onClick = onStartWifiDirect)
            }
        }
    }
}

@Composable
internal fun PreparingPanel() {
    val glass = LocalGlass.current
    val alpha = if (reducedMotion()) {
        1f
    } else {
        val pulse by rememberInfiniteTransition(label = "prep").animateFloat(
            initialValue = 0.4f,
            targetValue = 1f,
            animationSpec = InfiniteRepeatableSpec(tween(900), RepeatMode.Reverse),
            label = "prepAlpha",
        )
        pulse
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.status_preparing),
            style = MaterialTheme.typography.bodyMedium,
            color = glass.textSecondary,
            modifier = Modifier.alpha(alpha),
        )
        // This can take several seconds while a link is still getting an
        // address (LinkWait), and a word that only pulses gives no reason.
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.preparing_hint),
            style = MaterialTheme.typography.bodySmall,
            color = glass.textTertiary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The prompt that makes a two-digit code defensible: the code says which phone,
 * this says whether that computer may actually use it.
 *
 * Deliberately not dismissible by tapping outside. A stray tap that silently
 * means "no" is confusing; a stray tap that silently means "yes" is dangerous.
 * The person has to choose, or let it time out, which the gate counts as no.
 */
/** A PC on the cable asks to start Relay's own helper, once (ADR-0017). */
@Composable
internal fun HelperDialog(pc: String?, onAnswer: (Boolean) -> Unit) {
    val glass = LocalGlass.current
    AlertDialog(
        onDismissRequest = { },
        containerColor = glass.backgroundGradientTop,
        titleContentColor = glass.textPrimary,
        textContentColor = glass.textSecondary,
        title = { Text(stringResource(R.string.helper_ask_title)) },
        text = { Text(stringResource(R.string.helper_ask_body, pc?.let { isolate(it) } ?: stringResource(R.string.helper_ask_a_pc))) },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) {
                Text(stringResource(R.string.approve_allow), color = glass.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) {
                Text(stringResource(R.string.approve_deny), color = glass.textSecondary)
            }
        },
    )
}

@Composable
internal fun ApprovalDialog(
    address: String,
    name: String?,
    canTrust: Boolean,
    onAnswer: (Boolean) -> Unit,
    onAlways: () -> Unit,
) {
    val glass = LocalGlass.current
    // The name the PC gave, beside the address it came from. A name alone is
    // whatever the sender typed; an address alone is something nobody can
    // check. Isolated so neither can reorder the sentence (docs/ux-audit.md P-04).
    val from = if (ClientGate.isLoopback(address)) stringResource(R.string.approve_from_cable) else address
    val body = if (name != null) {
        stringResource(R.string.approve_body_named, isolate(name), isolate(from))
    } else {
        stringResource(R.string.approve_body, isolate(from))
    }
    AlertDialog(
        onDismissRequest = { },
        containerColor = glass.backgroundGradientTop,
        titleContentColor = glass.textPrimary,
        textContentColor = glass.textSecondary,
        title = { Text(stringResource(R.string.approve_title)) },
        text = {
            Column {
                Text(body)
                // Only for a computer that proved it holds its key: an unproven
                // one cannot be remembered, so offering it would be a button
                // that quietly does nothing.
                if (canTrust) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.approve_always_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = glass.textTertiary,
                    )
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onAlways) {
                        Text(stringResource(R.string.approve_always), color = glass.textSecondary)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) {
                Text(stringResource(R.string.approve_allow))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) {
                Text(stringResource(R.string.approve_deny))
            }
        },
    )
}

@Composable
internal fun PairingPanel(
    qrContent: String,
    typedCode: String?,
    shortCode: String?,
    subtitle: String?,
    reconnecting: Boolean,
    traffic: String?,
    onStop: () -> Unit,
    connected: Boolean = false,
    /** Whether the phone is currently reachable over the cable. */
    overUsb: Boolean = false,
    telemetry: ConnectionRepository.LiveTelemetry = ConnectionRepository.LiveTelemetry(),
    /** False when shown under the connected screen, which has its own Stop. */
    showStop: Boolean = true,
) {
    val glass = LocalGlass.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(raised = connected)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    reconnecting -> glass.warning
                    connected -> glass.accent
                    else -> glass.textSecondary
                },
            )
        }
        // The payoff for the whole feature: the person who plugged the cable in
        // gets told it is being used, rather than having to infer it from the
        // speed. Accent-coloured because it is good news, and it sits above the
        // byte counters because it explains them.
        if (overUsb) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.usb_carrying),
                style = MaterialTheme.typography.labelSmall,
                color = glass.accent,
            )
        }
        if (traffic != null && !reconnecting) {
            Spacer(Modifier.height(4.dp))
            Text(traffic, style = MaterialTheme.typography.labelSmall, color = glass.textTertiary)
        }
        Spacer(Modifier.height(20.dp))

        // The two digits come first and come biggest. Reading eight characters
        // off a screen and typing them was the slowest part of setup; this is
        // the part a person should see without looking for it. The QR stays,
        // one scroll down, for anyone who would rather point a camera.
        if (shortCode != null) {
            Text(
                text = stringResource(R.string.short_code_label),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = shortCode,
                style = MaterialTheme.typography.displayLarge,
                color = glass.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (reconnecting) 0.4f else 1f)
                    // Digits read left-to-right in every locale this ships in;
                    // without this they mirror under a right-to-left layout.
                    .semantics { contentDescription = shortCode.toList().joinToString(" ") },
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.short_code_hint),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(20.dp))
            // Stop sits with the code rather than after the QR. Leading with a
            // tall QR pushed it off the bottom of a small screen: the way out
            // of the screen has to be visible without scrolling.
            if (showStop) {
                SubtleButton(text = stringResource(R.string.action_stop), onClick = onStop)
                Spacer(Modifier.height(24.dp))
            }
            Text(
                text = stringResource(R.string.or_scan_qr),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
            )
            Spacer(Modifier.height(8.dp))
        }

        val qr = rememberQrBitmap(qrContent)
        val qrFrame = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .alpha(if (reconnecting) 0.4f else 1f)
            .clip(RoundedCornerShape(glass.radiusMd))
            .background(Color.White)
            .padding(12.dp)
        if (qr != null) {
            Image(
                bitmap = qr,
                contentDescription = stringResource(R.string.qr_content_description),
                contentScale = ContentScale.Fit,
                modifier = qrFrame,
            )
        } else {
            Box(modifier = qrFrame)
        }

        // The eight-character code, shown only when this phone could not
        // announce itself at all — then the QR and this are the only ways in.
        // The PC keeps a way to type it, behind a link that names what the user
        // would be looking at (/shared/pairing-beacon.md → Compatibility).
        if (shortCode == null && typedCode != null) {
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.or_type_code),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = TypedCode.format(typedCode),
                style = MaterialTheme.typography.headlineMedium,
                color = glass.textPrimary,
            )
        } else if (shortCode == null) {
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.code_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
            )
        }

        val p2pActive = telemetry.wifiDirect as? WifiDirectLink.State.Active
        if (p2pActive != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(
                    R.string.wifi_direct_credentials,
                    p2pActive.group.ssid,
                    p2pActive.group.passphrase,
                    p2pActive.group.ownerIp,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = glass.accent,
                textAlign = TextAlign.Center,
            )
        }
        pathText(telemetry.path)?.let { line ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(line),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        if (shortCode == null && showStop) {
            Spacer(Modifier.height(24.dp))
            SubtleButton(text = stringResource(R.string.action_stop), onClick = onStop)
        }
    }
}

/**
 * What the PC's traffic is doing, from the endpoint's own counters.
 *
 * Speed first, because it answers "is it working right now"; totals second,
 * because they answer "has it been working". Rates are the difference between
 * two readings of the counters the service already pushes once a second, so
 * nothing new is asked of the tunnel to show them. Figures are tabular so a
 * changing number does not make its neighbours jitter.
 */
@Composable
internal fun ConnectedPanel(
    state: ConnectionState.Connected,
    overUsb: Boolean,
    telemetry: ConnectionRepository.LiveTelemetry,
    showCode: Boolean,
    onToggleCode: () -> Unit,
    onStop: () -> Unit,
) {
    val glass = LocalGlass.current
    var previous by remember { mutableStateOf<Triple<Long, Long, Long>?>(null) }
    var upRate by remember { mutableStateOf<Long?>(null) }
    var downRate by remember { mutableStateOf<Long?>(null) }
    var showMonitor by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.bytesUp, state.bytesDown) {
        val now = SystemClock.elapsedRealtime()
        previous?.let { (up, down, at) ->
            val elapsed = now - at
            if (elapsed > 0) {
                upRate = (state.bytesUp - up).coerceAtLeast(0) * 1000 / elapsed
                downRate = (state.bytesDown - down).coerceAtLeast(0) * 1000 / elapsed
            }
        }
        previous = Triple(state.bytesUp, state.bytesDown, now)
    }

    Column(
        modifier = Modifier.fillMaxWidth().glassPanel(raised = true).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(
                if (state.reconnecting) R.string.status_reconnecting else R.string.connected_title,
            ),
            style = MaterialTheme.typography.titleLarge,
            color = if (state.reconnecting) glass.warning else glass.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.connected_devices_count, state.clientCount),
            style = MaterialTheme.typography.labelSmall,
            color = glass.textSecondary,
        )
        if (overUsb) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.usb_carrying),
                style = MaterialTheme.typography.bodySmall,
                color = glass.accent,
            )
        }
        if (telemetry.quotaExceeded) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.connected_quota_exceeded),
                style = MaterialTheme.typography.labelSmall,
                color = glass.error,
                textAlign = TextAlign.Center,
            )
        } else if (telemetry.quotaLimitBytes > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(
                    R.string.connected_quota_used,
                    isolate(formatBytes(telemetry.quotaUsedBytes)),
                    isolate(formatBytes(telemetry.quotaLimitBytes)),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textSecondary,
            )
        }
        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth().alpha(if (state.reconnecting) 0.4f else 1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RateColumn(R.string.connected_down, downRate, Modifier.weight(1f))
            RateColumn(R.string.connected_up, upRate, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(
                R.string.connected_totals,
                isolate(formatBytes(state.bytesDown)),
                isolate(formatBytes(state.bytesUp)),
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = glass.textTertiary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        SubtleButton(text = stringResource(R.string.action_stop), onClick = onStop)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            QuietAction(
                "${disclosure(showCode)}  " + stringResource(
                    if (showCode) R.string.connected_hide_code else R.string.connected_show_code,
                ),
                onClick = onToggleCode,
            )
            QuietAction(
                "${disclosure(showMonitor)}  " + stringResource(
                    if (showMonitor) R.string.monitor_toggle_hide else R.string.monitor_toggle_show,
                ),
                onClick = { showMonitor = !showMonitor },
            )
        }
        if (showMonitor) {
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassPanel(radius = 12.dp)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.monitor_peers_heading),
                    style = MaterialTheme.typography.labelSmall,
                    color = glass.textSecondary,
                )
                val pending = stringResource(R.string.monitor_peer_pending)
                telemetry.peers.forEach { peer ->
                    Text(
                        text = "${peer.publicKey.take(10)}… (${peer.endpoint.ifEmpty { pending }}) · ↓${formatBytes(peer.txBytes)} ↑${formatBytes(peer.rxBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = glass.textTertiary,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.monitor_flows_heading, telemetry.flows.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = glass.textSecondary,
                )
                if (telemetry.flows.isEmpty()) {
                    Text(
                        stringResource(R.string.monitor_empty),
                        style = MaterialTheme.typography.labelSmall,
                        color = glass.textTertiary,
                    )
                } else {
                    telemetry.flows.take(12).forEach { flow ->
                        Text(
                            text = "${flow.proto} ${flow.client} -> ${flow.target} (↑${formatBytes(flow.txBytes)} ↓${formatBytes(flow.rxBytes)})",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = glass.textTertiary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RateColumn(label: Int, bytesPerSecond: Long?, modifier: Modifier) {
    val glass = LocalGlass.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelSmall,
            color = glass.textTertiary,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = bytesPerSecond?.let { stringResource(R.string.traffic_rate, formatBytes(it)) } ?: "—",
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            color = glass.textPrimary,
            maxLines = 1,
        )
    }
}

/**
 * An error, what Relay already did about it, and the one thing to do next.
 *
 * Three of these are fixed in Settings and nowhere else, so for those the
 * accented action opens Settings: offering "Try Again" first sent people
 * through the same eight-second wait to the same failure (docs/ux-audit.md
 * P-08). Retry stays, one step quieter, for after the setting is changed.
 */
@Composable
internal fun ErrorPanel(
    code: ErrorCode,
    logs: List<LocalLog.Entry>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
) {
    val glass = LocalGlass.current
    val (title, body) = when (code) {
        ErrorCode.HOTSPOT_OFF -> R.string.error_hotspot_off_title to R.string.error_hotspot_off_body
        ErrorCode.LINK_NEGOTIATING ->
            R.string.error_link_negotiating_title to R.string.error_link_negotiating_body
        ErrorCode.ONLY_MOBILE_DATA ->
            R.string.error_only_mobile_data_title to R.string.error_only_mobile_data_body
        ErrorCode.ONLY_VPN -> R.string.error_only_vpn_title to R.string.error_only_vpn_body
        ErrorCode.HOTSPOT_LOST -> R.string.error_hotspot_lost_title to R.string.error_hotspot_lost_body
        ErrorCode.PORT_IN_USE -> R.string.error_port_in_use_title to R.string.error_port_in_use_body
        ErrorCode.SERVICE_FAILED -> R.string.error_service_failed_title to R.string.error_service_failed_body
        ErrorCode.WG_START_FAILED -> R.string.error_wg_start_title to R.string.error_wg_start_body
    }
    val tried = when (code) {
        ErrorCode.HOTSPOT_OFF, ErrorCode.LINK_NEGOTIATING,
        ErrorCode.ONLY_MOBILE_DATA, ErrorCode.ONLY_VPN -> R.string.error_tried_link
        ErrorCode.HOTSPOT_LOST -> R.string.error_tried_lost
        ErrorCode.WG_START_FAILED -> R.string.error_tried_tunnel
        else -> null
    }
    val needsSettings = code == ErrorCode.HOTSPOT_OFF ||
        code == ErrorCode.ONLY_MOBILE_DATA || code == ErrorCode.ONLY_VPN
    var details by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel()
            .padding(24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleLarge,
            color = glass.error,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(body),
            style = MaterialTheme.typography.bodyMedium,
            color = glass.textSecondary,
            textAlign = TextAlign.Center,
        )
        if (tried != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(tried),
                style = MaterialTheme.typography.bodySmall,
                color = glass.textTertiary,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(24.dp))
        if (needsSettings) {
            PrimaryButton(text = stringResource(R.string.error_action_network), onClick = onOpenNetworkSettings)
            Spacer(Modifier.height(8.dp))
            SubtleButton(text = stringResource(R.string.action_retry), onClick = onRetry)
        } else {
            PrimaryButton(text = stringResource(R.string.action_retry), onClick = onRetry)
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietAction(stringResource(R.string.action_dismiss), onClick = onDismiss)
            QuietAction(
                "${disclosure(details)}  " + stringResource(R.string.error_details),
                onClick = { details = !details },
            )
        }
        // The code and the last few log lines, for the person who will paste
        // them into an issue. Collapsed, because they are not the next step.
        AnimatedVisibility(visible = details) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(
                    stringResource(R.string.error_details_code, code.name),
                    style = MaterialTheme.typography.labelSmall,
                    color = glass.textSecondary,
                    fontFamily = FontFamily.Monospace,
                )
                logs.takeLast(4).forEach { entry ->
                    Text(
                        entry.renderCompact(),
                        style = MaterialTheme.typography.labelSmall,
                        color = glass.textTertiary,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

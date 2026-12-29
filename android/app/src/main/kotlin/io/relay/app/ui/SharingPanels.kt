package io.relay.app.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.ErrorCode
import io.relay.app.core.PcPath
import io.relay.app.core.QrPayload
import io.relay.app.core.QrPayloadCodec
import io.relay.app.core.TypedCode
import io.relay.app.net.ClientGate
import io.relay.app.net.WifiDirectLink
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.ui.theme.LocalColors
import kotlinx.coroutines.delay

/** The exact QR string, recomputed only when the payload itself changes. */
@Composable
internal fun rememberQrText(payload: QrPayload): String =
    remember(payload) { QrPayloadCodec.encodeForQr(payload) }

/** The line under the code, or null when there is nothing to add. */
private fun pathText(path: PcPath): Int? = when (path) {
    PcPath.NETWORK -> null
    PcPath.NONE -> R.string.preflight_vpn_blocks_title
    PcPath.HELPER -> R.string.path_helper
    PcPath.NETWORK_OR_CABLE -> R.string.path_network_or_cable
    PcPath.VPN_MAY_BLOCK -> R.string.path_vpn_may_block
    PcPath.CABLE -> R.string.path_cable
    PcPath.CABLE_ONLY -> R.string.path_cable_only
    PcPath.CABLE_MISSING -> R.string.path_cable_missing
}

/** The lines that a VPN is the reason for, which VPN help can do something about. */
private val aboutVpn = setOf(PcPath.NONE, PcPath.NETWORK_OR_CABLE, PcPath.VPN_MAY_BLOCK, PcPath.CABLE)

/** Brings the words of a [QuietAction] in line with the text above it. */
internal val Outdent: Modifier = Modifier.offset(x = -Edge)

/** What has happened, right under the Span. */
@Composable
internal fun Headline(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, LocalColors.current.ink, style = MaterialTheme.typography.titleLarge)
}

/** What it means, or what to do. */
@Composable
internal fun Lede(text: String, modifier: Modifier = Modifier, color: Color = LocalColors.current.ink2) {
    Text(text, modifier.padding(top = 8.dp), color, style = MaterialTheme.typography.bodyMedium)
}

/** The two digits while waiting, and the headline while a PC is online. Never a speed: the arc is not a gauge. */
@Composable
internal fun InsideTheSpan(state: ConnectionState, telemetry: ConnectionRepository.LiveTelemetry, low: Boolean) {
    when (state) {
        is ConnectionState.Advertising -> state.shortCode?.let { code ->
            val type = MaterialTheme.typography
            // On a small phone the arc curves in where the line above the large ones is.
            val tight = !crowded() && spanWidth(low).value / LocalDensity.current.fontScale < 300f
            val style = if (low) type.displayMedium else if (tight) type.displayLarge.copy(fontSize = 56.sp, lineHeight = 56.sp) else type.displayLarge
            Digits(code, style, state.reconnecting)
        }
        is ConnectionState.Connected -> if (!state.reconnecting && !telemetry.quotaExceeded) {
            // On a small phone the arc has no room for three lines of the large one.
            val small = !crowded() && spanWidth(low = false).value / LocalDensity.current.fontScale < 330f
            Text(
                stringResource(R.string.connected_title),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                LocalColors.current.ink,
                textAlign = TextAlign.Center,
                style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            )
        }
        else -> Unit
    }
}

/** The two digits. Reading them should take no looking for. */
@Composable
private fun Digits(code: String, style: TextStyle, stale: Boolean) {
    val colors = LocalColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(R.string.short_code_label),
            color = colors.ink2,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            code,
            Modifier
                .alpha(if (stale) 0.4f else 1f)
                // Said one by one: these are two digits to type and not a number.
                .semantics { contentDescription = code.toList().joinToString(" ") },
            colors.ink,
            style = style,
        )
    }
}

@Composable
internal fun Waiting(
    state: ConnectionState.Advertising,
    /** Whether the phone is currently reachable over the cable. */
    overUsb: Boolean,
    telemetry: ConnectionRepository.LiveTelemetry,
    /** Draws "Show me how", for a line that a VPN is the reason for. */
    vpnHelp: @Composable () -> Unit,
    /** Whether a card above already says that the VPN blocks the PC, and so what this would say. */
    blockSaid: Boolean,
    /** Draws the way to Relay for Windows, for a PC that has none. */
    noRelayThere: @Composable () -> Unit,
) {
    if (state.reconnecting) {
        Headline(stringResource(R.string.status_reconnecting))
    } else if (!blockSaid) {
        Headline(stringResource(R.string.status_waiting))
        if (state.shortCode != null) Lede(stringResource(R.string.short_code_hint))
    }
    if (overUsb) Lede(stringResource(R.string.usb_carrying))
    WaysIn(state.payload, state.typedCode, state.shortCode, state.reconnecting, telemetry, vpnHelp, blockSaid)
    noRelayThere()
}

/** Everything but the two digits that lets a PC in, and what may keep it out. */
@Composable
private fun WaysIn(
    payload: QrPayload,
    typedCode: String?,
    shortCode: String?,
    stale: Boolean,
    telemetry: ConnectionRepository.LiveTelemetry,
    vpnHelp: @Composable () -> Unit,
    blockSaid: Boolean,
) {
    val colors = LocalColors.current
    // Before the code and not after it: the PC has to be on this Wi-Fi first.
    (telemetry.wifiDirect as? WifiDirectLink.State.Active)?.group?.let { group ->
        Lede(stringResource(R.string.wifi_direct_credentials, group.ssid, group.passphrase, group.ownerIp), color = colors.ink)
    }
    pathText(telemetry.path)?.takeUnless { blockSaid && telemetry.path == PcPath.NONE }?.let { line ->
        Lede(stringResource(line), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, colors.ink)
        if (telemetry.path in aboutVpn) vpnHelp()
    }
    if (shortCode != null) Lede(stringResource(R.string.or_scan_qr))
    Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
        val frame = Modifier
            .widthIn(max = 280.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .alpha(if (stale) 0.4f else 1f)
            .background(colors.code, RoundedCornerShape(20.dp))
            .padding(12.dp)
        val code = rememberQrBitmap(rememberQrText(payload))
        if (code != null) {
            Image(code, stringResource(R.string.qr_content_description), frame, colorFilter = ColorFilter.tint(colors.codeInk))
        } else {
            Box(frame)
        }
    }
    // The eight-character code, shown only when this phone could not announce itself at all: then
    // the QR code and this are the only ways in. The PC keeps a way to type it, behind a link that
    // names what the person would be looking at (/shared/pairing-beacon.md, Compatibility).
    if (shortCode == null) {
        Lede(stringResource(if (typedCode != null) R.string.or_type_code else R.string.code_unavailable), Modifier.padding(top = 8.dp))
        if (typedCode != null) Text(TypedCode.format(typedCode), color = colors.ink, style = MaterialTheme.typography.headlineMedium)
    }
}

/** How long without a new count means that nothing moves. The service looks once a second. */
private const val QUIET_MS = 2_500L

/**
 * What the PC's traffic is doing, from the endpoint's own counters.
 *
 * Speed first, because it answers "is it working right now"; totals second,
 * because they answer "has it been working". A speed is the difference between
 * two readings of the counters the service already pushes, so nothing new is
 * asked of the tunnel. It pushes only what changed, so no news is a speed of
 * nothing: the last speed used to stay on the screen of a PC that had gone quiet.
 */
@Composable
internal fun Connected(
    state: ConnectionState.Connected,
    overUsb: Boolean,
    telemetry: ConnectionRepository.LiveTelemetry,
    showCode: Boolean,
    onToggleCode: () -> Unit,
    /** Draws the way to the data limit, once it is reached. */
    changeLimit: @Composable () -> Unit,
    vpnHelp: @Composable () -> Unit,
) {
    val colors = LocalColors.current
    var previous by remember { mutableStateOf<Triple<Long, Long, Long>?>(null) }
    var up by remember { mutableStateOf<Long?>(null) }
    var down by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.bytesUp, state.bytesDown) {
        val now = SystemClock.elapsedRealtime()
        previous?.let { (oldUp, oldDown, at) ->
            val elapsed = now - at
            if (elapsed > 0) {
                up = (state.bytesUp - oldUp).coerceAtLeast(0) * 1000 / elapsed
                down = (state.bytesDown - oldDown).coerceAtLeast(0) * 1000 / elapsed
            }
        }
        previous = Triple(state.bytesUp, state.bytesDown, now)
        delay(QUIET_MS)
        up = 0
        down = 0
        previous = Triple(state.bytesUp, state.bytesDown, SystemClock.elapsedRealtime())
    }

    if (state.reconnecting) {
        Headline(stringResource(R.string.status_reconnecting), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (telemetry.quotaExceeded) {
        Text(
            stringResource(R.string.connected_quota_exceeded),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            colors.bad,
            style = MaterialTheme.typography.titleMedium,
        )
        changeLimit()
    }
    Spacer(Modifier.height(8.dp))
    // Nothing is measured while the way is broken, and then their places stay empty.
    val downNow = down.takeUnless { state.reconnecting }
    val upNow = up.takeUnless { state.reconnecting }
    if (crowded()) {
        // Two empty places under each other would be half a screen of nothing.
        if (downNow != null) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Speed(R.string.connected_down, downNow)
                Speed(R.string.connected_up, upNow)
            }
        }
    } else {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Speed(R.string.connected_down, downNow, Modifier.weight(1f))
            Box(Modifier.width(1.dp).fillMaxHeight().background(colors.rule))
            Speed(R.string.connected_up, upNow, Modifier.weight(1f).padding(start = 24.dp))
        }
    }
    Lede(
        stringResource(
            R.string.connected_totals,
            isolate(formatBytes(state.bytesDown)),
            isolate(formatBytes(state.bytesUp)),
        ),
        Modifier.padding(top = 8.dp),
    )
    if (!telemetry.quotaExceeded && telemetry.quotaLimitBytes > 0) {
        Lede(
            stringResource(
                R.string.connected_quota_used,
                isolate(formatBytes(telemetry.quotaUsedBytes)),
                isolate(formatBytes(telemetry.quotaLimitBytes)),
            ),
        )
    }
    Lede(stringResource(R.string.connected_devices_count, state.clientCount))
    // Whoever plugged the cable in is told that it is used, and need not guess it from the speed.
    if (overUsb) Lede(stringResource(R.string.usb_carrying))
    Row(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .press(onClick = onToggleCode)
            .folds(showCode, onToggleCode)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(if (showCode) R.string.connected_hide_code else R.string.connected_show_code),
            Modifier.weight(1f),
            colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        FoldMark(showCode)
    }
    if (!showCode) return
    state.shortCode?.let {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Digits(it, MaterialTheme.typography.displayLarge, state.reconnecting)
        }
        Lede(stringResource(R.string.short_code_hint))
    }
    WaysIn(state.payload, state.typedCode, state.shortCode, state.reconnecting, telemetry, vpnHelp, blockSaid = false)
}

/** A figure to read from across a table, and its unit under it: in Persian that is a phrase. */
@Composable
private fun Speed(@StringRes label: Int, bytesPerSecond: Long?, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    val amount = bytesPerSecond?.let { amountOf(it, LocalConfiguration.current.locales[0]) }
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(stringResource(label), color = colors.ink2, style = MaterialTheme.typography.bodySmall)
        Text(amount?.first.orEmpty(), color = colors.ink, maxLines = 1, style = MaterialTheme.typography.displaySmall)
        Text(
            // The unit alone: the same words as in a sentence, with no number in them.
            amount?.let { stringResource(R.string.traffic_rate, stringResource(it.second, "")).trim() }.orEmpty(),
            color = colors.ink2,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * Whether it is fixed in Android's settings and nowhere else. For those the filled action opens
 * them: offering "Try again" first sent people through the same eight-second wait to the same
 * failure (docs/ux-audit.md P-08). Retry stays, one step quieter, for after the setting is changed.
 */
internal val ErrorCode.fixedInSettings: Boolean
    get() = this == ErrorCode.HOTSPOT_OFF || this == ErrorCode.ONLY_MOBILE_DATA || this == ErrorCode.ONLY_VPN

/** An error, what Relay already did about it, and what else there is to do. The next step is at the bottom. */
@Composable
internal fun Failure(
    code: ErrorCode,
    logs: List<LocalLog.Entry>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    /** Draws "Other ways to share", for when there is no network to share on. */
    otherWays: @Composable () -> Unit,
) {
    val colors = LocalColors.current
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
    var details by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Headline(stringResource(title))
        Lede(stringResource(body))
        if (tried != null) {
            Text(
                stringResource(tried),
                Modifier.padding(top = 8.dp),
                colors.muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (code.fixedInSettings) {
        SubtleButton(stringResource(R.string.action_retry), Modifier.padding(top = 16.dp), onClick = onRetry)
    }
    FlowRow(Outdent.padding(top = 8.dp)) {
        if (code.fixedInSettings || code == ErrorCode.LINK_NEGOTIATING || code == ErrorCode.HOTSPOT_LOST) otherWays()
        QuietAction(stringResource(R.string.action_dismiss), onClick = onDismiss)
        QuietAction(stringResource(R.string.error_details), expanded = details) { details = !details }
    }
    // The code and the last few log lines, for the person who will paste them into an issue.
    // Folded, because they are not the next step.
    if (!details) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.error_details_code, isolate(code.name)),
            color = colors.ink2,
            style = MaterialTheme.typography.labelSmall,
        )
        logs.takeLast(4).forEach { entry ->
            Text(
                entry.renderCompact(),
                Modifier.fillMaxWidth(),
                colors.muted,
                style = technical(MaterialTheme.typography.labelSmall),
            )
        }
    }
}

/** A PC on the cable asks to start Relay's own helper, once (ADR-0017). */
@Composable
internal fun HelperDialog(pc: String?, onAnswer: (Boolean) -> Unit) {
    val colors = LocalColors.current
    AlertDialog(
        onDismissRequest = { },
        modifier = Modifier.offTheEdges(),
        shape = RoundedCornerShape(20.dp),
        containerColor = colors.panel,
        titleContentColor = colors.ink,
        textContentColor = colors.ink2,
        title = { Text(stringResource(R.string.helper_ask_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.helper_ask_body, pc?.let { isolate(it) } ?: stringResource(R.string.helper_ask_a_pc)))
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) {
                Text(stringResource(R.string.approve_allow), color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) {
                Text(stringResource(R.string.approve_deny), color = colors.ink2)
            }
        },
    )
}

/**
 * The prompt that makes a two-digit code defensible: the code says which phone,
 * this says whether that computer may actually use it.
 *
 * Deliberately not dismissible by tapping outside. A stray tap that silently
 * means "no" is confusing; a stray tap that silently means "yes" is dangerous.
 * The person has to choose, or let it time out, which the gate counts as no.
 */
@Composable
internal fun ApprovalDialog(
    address: String,
    name: String?,
    canTrust: Boolean,
    onAnswer: (Boolean) -> Unit,
    onAlways: () -> Unit,
) {
    val colors = LocalColors.current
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
        modifier = Modifier.offTheEdges(),
        shape = RoundedCornerShape(20.dp),
        containerColor = colors.panel,
        titleContentColor = colors.ink,
        textContentColor = colors.ink2,
        title = { Text(stringResource(R.string.approve_title)) },
        text = {
            // Large text on a small screen is taller than the dialog.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(body)
                // Only for a computer that proved it holds its key: an unproven
                // one cannot be remembered, so offering it would be a button
                // that quietly does nothing.
                if (canTrust) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.approve_always_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                    )
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onAlways, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(0.dp)) {
                        Text(stringResource(R.string.approve_always), color = colors.ink2)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) {
                Text(stringResource(R.string.approve_allow), color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) {
                Text(stringResource(R.string.approve_deny), color = colors.ink2)
            }
        },
    )
}

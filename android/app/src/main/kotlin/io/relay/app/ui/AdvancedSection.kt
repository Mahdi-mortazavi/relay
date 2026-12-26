package io.relay.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.text.format.DateUtils
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.net.ProxyScan
import io.relay.app.core.RouteChoice
import io.relay.app.net.lan.LocalAdb
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.lan.ShizukuLink
import io.relay.app.net.wg.WgForwarderProvider
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.TrustedDevice
import io.relay.app.ui.theme.LocalGlass
import io.relay.app.ui.theme.glassPanel

@Composable
internal fun AdvancedSection(
    state: ConnectionState,
    themeMode: String,
    logs: List<LocalLog.Entry>,
    onSetTheme: (String) -> Unit,
    onClearLogs: () -> Unit,
    onShareLogs: () -> Unit,
    upstreamProxy: String,
    onSetUpstreamProxy: (String) -> Unit,
    proxyScan: ProxyScan.State,
    onScanForProxy: () -> Unit,
    onUseFoundProxy: () -> Unit,
    automaticRoute: Boolean,
    onSetAutomaticRoute: (Boolean) -> Unit,
    currentRoute: RouteChoice.Route?,
    trustedDevices: List<TrustedDevice>,
    onRemoveTrusted: (String) -> Unit,
    onClearTrusted: () -> Unit,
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
    ownHelper: Boolean = false,
    onSetOwnHelper: (Boolean) -> Unit = {},
    lanHelper: Boolean = false,
    onSetLanHelper: (Boolean) -> Unit = {},
    onStartHelperHere: () -> Unit = {},
    shizuku: ShizukuLink.State = ShizukuLink.State.NOT_RUNNING,
    telemetry: ConnectionRepository.LiveTelemetry = ConnectionRepository.LiveTelemetry(),
) {
    val glass = LocalGlass.current
    var expanded by rememberSaveable { mutableStateOf(false) }

    // Look for the VPN's proxy port the moment this section is opened with the
    // field empty, because that is the only moment the answer is useful and
    // nobody would think to ask for it. Keyed so it runs once per opening and
    // not on every recomposition, and skipped entirely once something is set —
    // a scan is cheap, but overwriting what someone typed would not be.
    LaunchedEffect(expanded, upstreamProxy.isEmpty()) {
        if (expanded && upstreamProxy.isEmpty()) onScanForProxy()
    }
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = "${disclosure(expanded)}  " + stringResource(R.string.advanced),
            style = MaterialTheme.typography.labelSmall,
            color = glass.textTertiary,
            modifier = Modifier
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.advanced),
                ) { expanded = !expanded }
                .minimumInteractiveComponentSize()
                .padding(8.dp),
        )
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(200)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(150)) + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().glassPanel(radius = 16.dp).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Three groups, each with a heading, instead of five unrelated
                // rows in one list (docs/ux-audit.md P-40).
                AdvancedHeading(R.string.advanced_section_connection)

                // Phone address (read-only, from current state)
                val host = when (state) {
                    is ConnectionState.Advertising -> "${state.payload.host}:${state.payload.port}"
                    is ConnectionState.Connected -> "${state.payload.host}:${state.payload.port}"
                    else -> "—"
                }
                LabeledValue(stringResource(R.string.advanced_ip), host)

                // Where the PC's traffic leaves this phone.
                //
                // The only setting here that changes routing, and it is last
                // because most people never need it: it earns its place on the
                // phones where a VPN captures Relay, where without it you can
                // have the connection or the VPN and not both.
                Column {
                    Text(
                        stringResource(R.string.advanced_upstream),
                        style = MaterialTheme.typography.labelSmall,
                        color = glass.textSecondary,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.advanced_route_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = glass.textTertiary,
                    )
                    Spacer(Modifier.height(6.dp))
                    // Automatic is the default since 2.10.0 (ADR-0011): the
                    // phone's route while Relay is inside the VPN, the VPN's
                    // own proxy while it is not. A typed address below beats
                    // both and is never dropped.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val chosen = if (automaticRoute) "auto" else "phone"
                        ThemeChip("auto", R.string.advanced_route_auto, chosen) { onSetAutomaticRoute(true) }
                        ThemeChip("phone", R.string.advanced_route_phone, chosen) { onSetAutomaticRoute(false) }
                    }
                    // What is actually happening, not what was asked for: the
                    // one setting that changes where packets go has to say so.
                    if (currentRoute != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            when (currentRoute.why) {
                                RouteChoice.Why.MANUAL, RouteChoice.Why.VPN_PROXY ->
                                    stringResource(R.string.advanced_route_now_proxy, currentRoute.proxy)
                                RouteChoice.Why.RELAY_IN_VPN -> stringResource(R.string.advanced_route_now_vpn)
                                RouteChoice.Why.NO_PROXY -> stringResource(R.string.advanced_route_now_bare)
                                RouteChoice.Why.AUTOMATIC_OFF -> stringResource(R.string.advanced_route_now_phone)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (currentRoute.why == RouteChoice.Why.NO_PROXY) glass.textSecondary else glass.accent,
                        )
                    }
                    // A typed proxy is for the few who need to pin one, so the
                    // field stays folded away unless one is already set.
                    var manual by rememberSaveable { mutableStateOf(upstreamProxy.isNotEmpty()) }
                    Spacer(Modifier.height(2.dp))
                    QuietAction("${disclosure(manual)}  " + stringResource(R.string.advanced_upstream_manual)) {
                        manual = !manual
                    }
                    val usable = Settings.isUsableProxy(upstreamProxy)
                    if (manual) {
                    Text(
                        stringResource(R.string.advanced_upstream_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = glass.textTertiary,
                    )
                    Spacer(Modifier.height(6.dp))
                    BasicTextField(
                        value = upstreamProxy,
                        onValueChange = onSetUpstreamProxy,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = glass.textPrimary,
                            fontFamily = FontFamily.Monospace,
                        ),
                        cursorBrush = SolidColor(glass.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassPanel(radius = 12.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        decorationBox = { field ->
                            if (upstreamProxy.isEmpty()) {
                                Text(
                                    stringResource(R.string.advanced_upstream_placeholder),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = glass.textTertiary,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            field()
                        },
                    )
                    // Said while it is still being typed, not after sharing
                    // fails: a bad address here produces a tunnel that comes up
                    // and carries nothing, which looks like a broken network.
                    if (!usable) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.advanced_upstream_invalid),
                            style = MaterialTheme.typography.labelSmall,
                            color = glass.error,
                        )
                    }
                    }

                    // What the search found. Only while the field is empty:
                    // once there is an address, the person has decided, and a
                    // line suggesting a different port is second-guessing them.
                    //
                    // A found port is *offered*, not filled in. This is the one
                    // setting that changes where packets go, and opening a
                    // section is not consent to reroute a connection.
                    if (upstreamProxy.isEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        when (proxyScan) {
                            is ProxyScan.State.Idle -> Unit

                            is ProxyScan.State.Looking -> Text(
                                stringResource(R.string.advanced_upstream_looking),
                                style = MaterialTheme.typography.labelSmall,
                                color = glass.textTertiary,
                            )

                            // Automatic already uses what was found whenever
                            // the PC needs it, so there is nothing to tap.
                            is ProxyScan.State.Found -> if (automaticRoute) Text(
                                stringResource(
                                    R.string.advanced_upstream_found_auto,
                                    proxyScan.address,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = glass.textTertiary,
                            ) else Text(
                                stringResource(
                                    R.string.advanced_upstream_found,
                                    proxyScan.address,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = glass.accent,
                                modifier = Modifier
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = stringResource(
                                            R.string.advanced_upstream_found_action,
                                        ),
                                        onClick = onUseFoundProxy,
                                    )
                                    .minimumInteractiveComponentSize(),
                            )

                            is ProxyScan.State.NotFound -> Text(
                                stringResource(R.string.advanced_upstream_none),
                                style = MaterialTheme.typography.labelSmall,
                                color = glass.textTertiary,
                                modifier = Modifier
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = stringResource(
                                            R.string.advanced_upstream_again,
                                        ),
                                        onClick = onScanForProxy,
                                    )
                                    .minimumInteractiveComponentSize(),
                            )
                        }
                    }
                }

                // Computers the person said "Always allow" to (ADR-0012). Between
                // the connection and the look of the app because it is the other
                // setting here that changes who may use the phone.
                AdvancedHeading(R.string.advanced_section_trusted)
                TrustedComputers(trustedDevices, onRemoveTrusted, onClearTrusted)

                AdvancedHeading(R.string.advanced_section_power)
                PowerUserControls(
                    customDns = customDns,
                    onSetCustomDns = onSetCustomDns,
                    dohUrl = dohUrl,
                    onSetDohUrl = onSetDohUrl,
                    tetherTtl65 = tetherTtl65,
                    onSetTetherTtl65 = onSetTetherTtl65,
                    icmpRelay = icmpRelay,
                    onSetIcmpRelay = onSetIcmpRelay,
                    uploadLimitKbps = uploadLimitKbps,
                    onSetUploadLimitKbps = onSetUploadLimitKbps,
                    downloadLimitKbps = downloadLimitKbps,
                    onSetDownloadLimitKbps = onSetDownloadLimitKbps,
                    quotaMb = quotaMb,
                    onSetQuotaMb = onSetQuotaMb,
                    inboundForwardsSpec = inboundForwardsSpec,
                    onAddInboundForward = onAddInboundForward,
                    onRemoveInboundForward = onRemoveInboundForward,
                    adbBridgeEnabled = adbBridgeEnabled,
                    onSetAdbBridgeEnabled = onSetAdbBridgeEnabled,
                    ownHelper = ownHelper,
                    onSetOwnHelper = onSetOwnHelper,
                    lanHelper = lanHelper,
                    onSetLanHelper = onSetLanHelper,
                    onStartHelperHere = onStartHelperHere,
                    shizuku = shizuku,
                    telemetry = telemetry,
                )

                // Appearance
                AdvancedHeading(R.string.advanced_theme)
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeChip("system", R.string.theme_system, themeMode, onSetTheme)
                        ThemeChip("dark", R.string.theme_dark, themeMode, onSetTheme)
                        ThemeChip("light", R.string.theme_light, themeMode, onSetTheme)
                    }
                }


                AdvancedHeading(R.string.advanced_section_diagnostics)
                // Which build this is. Two people holding two APKs with the same
                // name and different vintages had no way to discover that was
                // what they were doing, and the report they sent named a version
                // that never existed. Read from the installed package, so it is
                // the truth about this APK rather than about the source tree.
                LabeledValue(stringResource(R.string.advanced_version), installedVersion())

                // Local-only activity log
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.advanced_logs),
                            style = MaterialTheme.typography.labelSmall,
                            color = glass.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.advanced_logs_share),
                            style = MaterialTheme.typography.labelSmall,
                            color = glass.textSecondary,
                            modifier = Modifier
                                .clickable(role = Role.Button) { onShareLogs() }
                                .minimumInteractiveComponentSize()
                                .padding(4.dp),
                        )
                        Text(
                            stringResource(R.string.advanced_logs_clear),
                            style = MaterialTheme.typography.labelSmall,
                            color = glass.textSecondary,
                            modifier = Modifier
                                .clickable(role = Role.Button) { onClearLogs() }
                                .minimumInteractiveComponentSize()
                                .padding(4.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (logs.isEmpty()) {
                            Text(
                                stringResource(R.string.advanced_logs_empty),
                                style = MaterialTheme.typography.labelSmall,
                                color = glass.textTertiary,
                            )
                        } else {
                            logs.asReversed().forEach { entry ->
                                Text(
                                    text = entry.renderCompact(),
                                    style = MaterialTheme.typography.labelSmall,
                                    // The level as colour rather than as a
                                    // column: this box is 160dp on a phone, and
                                    // the whole reason for having levels is
                                    // being able to find the failure without
                                    // reading every line.
                                    color = when (entry.level) {
                                        LocalLog.Level.ERROR -> glass.error
                                        LocalLog.Level.WARN -> glass.warning
                                        LocalLog.Level.INFO -> glass.textTertiary
                                    },
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The versionName of the APK actually installed, or "unknown". */
@Composable
private fun installedVersion(): String {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "unknown"
    }
}

/**
 * The computers the phone no longer asks about, and the way to take one back.
 *
 * Each row names the computer by what it called itself and tells it apart from a
 * namesake by its fingerprint -- the name is whatever the sender typed, so on
 * its own it identifies nobody. Removing is one tap with no confirmation: the
 * cost of being wrong is one prompt, and a security control that asks "are you
 * sure?" before it tightens is one people stop using.
 */
@Composable
private fun TrustedComputers(
    devices: List<TrustedDevice>,
    onRemove: (String) -> Unit,
    onRemoveAll: () -> Unit,
) {
    val glass = LocalGlass.current
    if (devices.isEmpty()) {
        Text(
            stringResource(R.string.trusted_empty),
            style = MaterialTheme.typography.bodySmall,
            color = glass.textTertiary,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.trusted_hint),
            style = MaterialTheme.typography.bodySmall,
            color = glass.textTertiary,
        )
        devices.forEach { device ->
            val label = device.name?.let(::isolate) ?: stringResource(R.string.trusted_unnamed)
            val removeLabel = stringResource(R.string.trusted_remove_named, label)
            val relative = DateUtils.getRelativeTimeSpanString(
                device.activeAtMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
            ).toString()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = glass.textPrimary)
                    Text(
                        isolate(device.fingerprint) + " · " + stringResource(
                            if (device.lastUsedAtMs != null) R.string.trusted_used else R.string.trusted_added,
                            relative,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = glass.textTertiary,
                    )
                }
                Text(
                    stringResource(R.string.trusted_remove),
                    style = MaterialTheme.typography.labelSmall,
                    color = glass.textSecondary,
                    modifier = Modifier
                        .clickable(role = Role.Button) { onRemove(device.key) }
                        .minimumInteractiveComponentSize()
                        .padding(4.dp)
                        .semantics { contentDescription = removeLabel },
                )
            }
        }
        if (devices.size > 1) {
            QuietAction(stringResource(R.string.trusted_remove_all), onClick = onRemoveAll)
        }
    }
}

@Composable
private fun PowerUserControls(
    customDns: String,
    onSetCustomDns: (String) -> Unit,
    dohUrl: String,
    onSetDohUrl: (String) -> Unit,
    tetherTtl65: Boolean,
    onSetTetherTtl65: (Boolean) -> Unit,
    icmpRelay: Boolean,
    onSetIcmpRelay: (Boolean) -> Unit,
    uploadLimitKbps: Int,
    onSetUploadLimitKbps: (Int) -> Unit,
    downloadLimitKbps: Int,
    onSetDownloadLimitKbps: (Int) -> Unit,
    quotaMb: Int,
    onSetQuotaMb: (Int) -> Unit,
    inboundForwardsSpec: String,
    onAddInboundForward: (String) -> Boolean,
    onRemoveInboundForward: (String, Int) -> Unit,
    adbBridgeEnabled: Boolean,
    onSetAdbBridgeEnabled: (Boolean) -> Unit,
    ownHelper: Boolean,
    onSetOwnHelper: (Boolean) -> Unit,
    lanHelper: Boolean,
    onSetLanHelper: (Boolean) -> Unit,
    onStartHelperHere: () -> Unit,
    shizuku: ShizukuLink.State,
    telemetry: ConnectionRepository.LiveTelemetry,
) {
    val glass = LocalGlass.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Custom DNS & DoH selector inside tunnel
        Column {
            Text(stringResource(R.string.power_dns_label), style = MaterialTheme.typography.labelSmall, color = glass.textSecondary)
            Spacer(Modifier.height(4.dp))
            BasicTextField(
                value = customDns,
                onValueChange = onSetCustomDns,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = glass.textPrimary, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(glass.accent),
                modifier = Modifier.fillMaxWidth().glassPanel(radius = 12.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PresetChip("1.1.1.1", customDns == "1.1.1.1") { onSetCustomDns("1.1.1.1") }
                PresetChip("9.9.9.9", customDns == "9.9.9.9") { onSetCustomDns("9.9.9.9") }
                PresetChip("8.8.8.8", customDns == "8.8.8.8") { onSetCustomDns("8.8.8.8") }
            }
            if (!Settings.isValidDns(customDns)) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.power_dns_invalid), style = MaterialTheme.typography.labelSmall, color = glass.error)
            }
        }

        Column {
            Text(stringResource(R.string.power_doh_label), style = MaterialTheme.typography.labelSmall, color = glass.textSecondary)
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PresetChip(stringResource(R.string.power_doh_off), dohUrl.isBlank()) { onSetDohUrl("") }
                PresetChip(stringResource(R.string.power_doh_cloudflare), dohUrl == Settings.DOH_CLOUDFLARE) { onSetDohUrl(Settings.DOH_CLOUDFLARE) }
                PresetChip(stringResource(R.string.power_doh_google), dohUrl == Settings.DOH_GOOGLE) { onSetDohUrl(Settings.DOH_GOOGLE) }
                PresetChip(stringResource(R.string.power_doh_quad9), dohUrl == Settings.DOH_QUAD9) { onSetDohUrl(Settings.DOH_QUAD9) }
            }
            Spacer(Modifier.height(6.dp))
            BasicTextField(
                value = dohUrl,
                onValueChange = onSetDohUrl,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = glass.textPrimary, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(glass.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().glassPanel(radius = 12.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                decorationBox = { field ->
                    if (dohUrl.isEmpty()) {
                        Text(
                            stringResource(R.string.power_doh_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            color = glass.textTertiary,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    field()
                },
            )
            if (!Settings.isValidDohUrl(dohUrl)) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.power_doh_invalid), style = MaterialTheme.typography.labelSmall, color = glass.error)
            }
        }

        // Carrier tether TTL, ICMP relay, and ADB bridge toggles
        ToggleOptionChip(stringResource(R.string.power_tether_ttl), tetherTtl65, onSetTetherTtl65)
        ToggleOptionChip(stringResource(R.string.power_icmp_relay), icmpRelay, onSetIcmpRelay)
        ToggleOptionChip(stringResource(R.string.adb_bridge_toggle), adbBridgeEnabled, onSetAdbBridgeEnabled)
        Text(
            stringResource(R.string.adb_bridge_hint),
            style = MaterialTheme.typography.labelSmall,
            color = glass.textTertiary,
        )

        if (OwnHelper.supported) {
            ToggleOptionChip(stringResource(R.string.own_helper_toggle), ownHelper, onSetOwnHelper)
            Text(
                stringResource(if (telemetry.ownHelper) R.string.own_helper_active else R.string.own_helper_hint),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
            )
            if (LocalAdb.supported && WgForwarderProvider.isAvailable) HelperOnThisPhone(ownHelper, onStartHelperHere)
        }

        ToggleOptionChip(stringResource(R.string.lan_helper_toggle), lanHelper, onSetLanHelper)
        Text(
            stringResource(
                when {
                    !lanHelper -> R.string.lan_helper_hint
                    telemetry.lanHelper && !telemetry.ownHelper -> R.string.lan_helper_active
                    shizuku == ShizukuLink.State.READY -> R.string.lan_helper_ready
                    shizuku == ShizukuLink.State.NEEDS_PERMISSION -> R.string.lan_helper_needs_permission
                    shizuku == ShizukuLink.State.ROOT -> R.string.lan_helper_root
                    else -> R.string.lan_helper_not_running
                },
            ),
            style = MaterialTheme.typography.labelSmall,
            color = glass.textTertiary,
        )

        // Rate caps and session quota
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumericField(
                label = stringResource(R.string.power_up_limit),
                value = uploadLimitKbps,
                onChange = onSetUploadLimitKbps,
                modifier = Modifier.weight(1f),
            )
            NumericField(
                label = stringResource(R.string.power_down_limit),
                value = downloadLimitKbps,
                onChange = onSetDownloadLimitKbps,
                modifier = Modifier.weight(1f),
            )
            NumericField(
                label = stringResource(R.string.power_quota_mb),
                value = quotaMb,
                onChange = onSetQuotaMb,
                modifier = Modifier.weight(1f),
            )
        }

        // Inbound LAN-to-PC port forwards
        var forwardDraft by rememberSaveable { mutableStateOf("") }
        var forwardError by remember { mutableStateOf(false) }
        Column {
            Text(stringResource(R.string.power_forwards_label), style = MaterialTheme.typography.labelSmall, color = glass.textSecondary)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(R.string.power_forwards_hint), style = MaterialTheme.typography.labelSmall, color = glass.textTertiary)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicTextField(
                    value = forwardDraft,
                    onValueChange = { forwardDraft = it; forwardError = false },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = glass.textPrimary, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(glass.accent),
                    modifier = Modifier.weight(1f).glassPanel(radius = 12.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                )
                SubtleButton(text = stringResource(R.string.power_forwards_add)) {
                    if (onAddInboundForward(forwardDraft)) {
                        forwardDraft = ""
                        forwardError = false
                    } else {
                        forwardError = true
                    }
                }
            }
            if (forwardError) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.power_forwards_invalid), style = MaterialTheme.typography.labelSmall, color = glass.error)
            }
            Settings.parseInboundForwards(inboundForwardsSpec).forEach { rule ->
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        rule.encode(),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = glass.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    QuietAction(stringResource(R.string.trusted_remove)) {
                        onRemoveInboundForward(rule.proto, rule.listenPort)
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val glass = LocalGlass.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) glass.accentSubtle else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (selected) glass.accent else glass.textSecondary)
    }
}

@Composable
private fun ToggleOptionChip(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    val glass = LocalGlass.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (checked) glass.accentSubtle else Color.Transparent)
            .clickable(role = Role.Switch) { onToggle(!checked) }
            .minimumInteractiveComponentSize()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(if (checked) glass.accent else glass.textTertiary, CircleShape))
        Spacer(Modifier.size(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = if (checked) glass.textPrimary else glass.textSecondary,
        )
    }
}

@Composable
private fun NumericField(label: String, value: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val glass = LocalGlass.current
    var text by remember(value) { mutableStateOf(if (value == 0) "" else value.toString()) }
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = glass.textTertiary, maxLines = 2)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = text,
            onValueChange = { input ->
                val digits = input.filter { it.isDigit() }.take(7)
                text = digits
                onChange(digits.toIntOrNull() ?: 0)
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = MaterialTheme.typography.bodySmall.copy(color = glass.textPrimary, fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(glass.accent),
            modifier = Modifier.fillMaxWidth().glassPanel(radius = 12.dp).padding(horizontal = 10.dp, vertical = 8.dp),
            decorationBox = { field ->
                if (text.isEmpty()) {
                    Text("0", style = MaterialTheme.typography.bodySmall, color = glass.textTertiary, fontFamily = FontFamily.Monospace)
                }
                field()
            },
        )
    }
}

/** A group heading inside Advanced, announced as a heading by TalkBack. */
@Composable
private fun AdvancedHeading(label: Int) {
    val glass = LocalGlass.current
    Text(
        stringResource(label),
        style = MaterialTheme.typography.labelSmall,
        color = glass.textSecondary,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun LabeledValue(label: String, value: String) {
    val glass = LocalGlass.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = glass.textSecondary, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = glass.textPrimary, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun ThemeChip(value: String, labelRes: Int, current: String, onSet: (String) -> Unit) {
    val glass = LocalGlass.current
    val selected = value == current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) glass.accentSubtle else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton) { onSet(value) }
            .minimumInteractiveComponentSize()
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) glass.accent else glass.textSecondary,
        )
    }
}

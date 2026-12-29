package io.relay.app.ui

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.RouteChoice
import io.relay.app.net.ProxyScan
import io.relay.app.service.AppLanguage
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.TrustedDevice
import io.relay.app.ui.theme.LocalColors

/** What a page can ask for that only the activity can do. */
internal class PageActions(
    val allowBattery: () -> Unit,
    val shareReport: () -> Unit,
    val startHelperHere: () -> Unit,
    val startCableOnly: () -> Unit,
    val startWifiDirect: () -> Unit,
    val setLanguage: (String) -> Unit,
)

/** One page of Settings, over the home screen. */
@Composable
internal fun SettingsPage(
    page: Page,
    pages: Pages,
    model: MainViewModel,
    actions: PageActions,
    setup: @Composable () -> Unit,
) {
    val state by model.state.collectAsState()
    val telemetry by model.telemetry.collectAsState()
    PageFrame(stringResource(page.title), state, SpanState.of(state, telemetry), pages::back) {
        when (page) {
            Page.SETTINGS -> PageList(pages)
            Page.CHECK -> CheckPage(pages, model, state)
            Page.WINDOWS -> WindowsPage(state)
            Page.GENERAL -> General(pages, model, actions)
            Page.CONNECTION -> Connection(pages, model, state, actions)
            Page.VPN -> VpnHelp(model, state, actions)
            Page.PRIVACY -> Privacy(model)
            Page.LIMITS -> Limits(model)
            Page.EXPERT -> Expert(model)
            Page.HELP -> Help(pages, model, state, actions)
            Page.DETAILS -> Details(model)
            Page.SETUP -> setup()
        }
    }
}

/** What anyone may need, and apart from it what most people never do. */
@Composable
private fun PageList(pages: Pages) =
    Page.entries.filter { it.hint != null }.partition { it != Page.EXPERT && it != Page.HELP }.toList().forEach { group ->
        Panel {
            group.forEachIndexed { i, page ->
                if (i > 0) Line()
                LinkOption(
                    stringResource(page.title), stringResource(page.hint!!), Modifier.opens(pages, page), icon = page.icon,
                ) { pages.open(page) }
            }
        }
    }

@Composable
private fun General(pages: Pages, model: MainViewModel, actions: PageActions) = Panel {
    val theme by model.themeMode.collectAsState()
    val batteryExempt by model.batteryExempt.collectAsState()
    val context = LocalContext.current
    val language = remember(context) { AppLanguage.current(context) }
    ChoiceOption(
        name = stringResource(R.string.language_title),
        hint = stringResource(R.string.language_hint),
        choices = listOf(
            AppLanguage.SYSTEM to stringResource(R.string.language_system),
            AppLanguage.ENGLISH to stringResource(R.string.language_english),
            AppLanguage.PERSIAN to stringResource(R.string.language_persian),
        ),
        chosen = language,
        onChoose = actions.setLanguage,
        default = Default(stringResource(R.string.language_system), language != AppLanguage.SYSTEM) {
            actions.setLanguage(AppLanguage.SYSTEM)
        },
    )
    Line()
    ChoiceOption(
        name = stringResource(R.string.advanced_theme),
        hint = stringResource(R.string.theme_hint),
        choices = listOf(
            "system" to stringResource(R.string.theme_system),
            "light" to stringResource(R.string.theme_light),
            "dark" to stringResource(R.string.theme_dark),
        ),
        chosen = theme,
        onChoose = model::setThemeMode,
        default = Default(stringResource(R.string.theme_system), theme != "system") { model.setThemeMode("system") },
    )
    Line()
    // Android's own setting, so there is no default to say and nothing Relay may put back.
    LinkOption(
        name = stringResource(R.string.background_title),
        hint = stringResource(R.string.background_hint),
        value = if (batteryExempt) stringResource(R.string.background_allowed) else null,
        onClick = if (batteryExempt) null else actions.allowBattery,
    )
    Line()
    LinkOption(
        stringResource(R.string.setup_title), stringResource(R.string.setup_hint), Modifier.opens(pages, Page.SETUP),
    ) { pages.open(Page.SETUP) }
}

/** Whether a PC on a USB cable is let in. Also on VPN help, for whoever turned it off. */
@Composable
internal fun CableOption(model: MainViewModel) {
    val on by model.adbBridgeEnabled.collectAsState()
    SwitchOption(
        name = stringResource(R.string.adb_bridge_toggle),
        hint = stringResource(R.string.adb_bridge_hint),
        checked = on,
        onChange = model::setAdbBridgeEnabled,
        default = Default(stringResource(R.string.setting_on), !on) { model.setAdbBridgeEnabled(true) },
    )
}

@Composable
private fun Connection(pages: Pages, model: MainViewModel, state: ConnectionState, actions: PageActions) {
    Panel {
        LinkOption(
            stringResource(R.string.windows_title), stringResource(R.string.windows_hint), Modifier.opens(pages, Page.WINDOWS),
        ) { pages.open(Page.WINDOWS) }
        Line()
        CableOption(model)
        Line()
        // These two start sharing, which is not something to do on top of a session.
        val ready = state.stopped && model.fullModeAvailable
        val note = stringResource(if (state.stopped) R.string.mode_full_unavailable else R.string.transport_stop_first)
        LinkOption(
            stringResource(R.string.transport_adb_button), stringResource(R.string.transport_adb_hint),
            enabled = ready, note = note, onClick = actions.startCableOnly,
        )
        Line()
        LinkOption(
            stringResource(R.string.transport_wifi_direct_button), stringResource(R.string.transport_wifi_direct_hint),
            enabled = ready, note = note, onClick = actions.startWifiDirect,
        )
    }
    ResetPage { model.setAdbBridgeEnabled(true) }
}

@Composable
private fun Privacy(model: MainViewModel) {
    val trusted by model.trustedDevices.collectAsState()
    val doh by model.dohUrl.collectAsState()
    Panel { TrustedPcs(trusted, model::removeTrusted, model::clearTrusted) }
    Panel {
        val providers = listOf(
            "" to stringResource(R.string.power_doh_off),
            Settings.DOH_CLOUDFLARE to stringResource(R.string.power_doh_cloudflare),
            Settings.DOH_GOOGLE to stringResource(R.string.power_doh_google),
            Settings.DOH_QUAD9 to stringResource(R.string.power_doh_quad9),
        )
        ChoiceOption(
            name = stringResource(R.string.power_doh_label),
            term = stringResource(R.string.power_doh_term),
            hint = stringResource(R.string.power_doh_hint),
            // An address typed in Expert is shown here, or this would say that nothing is chosen.
            choices = if (Settings.isOwnDoh(doh)) providers + (doh to stringResource(R.string.power_doh_own)) else providers,
            chosen = doh,
            onChoose = model::setDohUrl,
            default = Default(stringResource(R.string.setting_off), doh.isNotEmpty()) { model.setDohUrl("") },
        )
    }
    ResetPage { model.setDohUrl("") }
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
private fun TrustedPcs(devices: List<TrustedDevice>, onRemove: (String) -> Unit, onRemoveAll: () -> Unit) {
    val colors = LocalColors.current
    Column(Modifier.padding(horizontal = Edge, vertical = 12.dp), Arrangement.spacedBy(4.dp)) {
        PartTitle(R.string.trusted_title)
        Text(
            stringResource(if (devices.isEmpty()) R.string.trusted_empty else R.string.trusted_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.ink2,
        )
    }
    devices.forEach { device ->
        val label = device.name?.let(::isolate) ?: stringResource(R.string.trusted_unnamed)
        val removeLabel = stringResource(R.string.trusted_remove_named, label)
        val relative = DateUtils.getRelativeTimeSpanString(
            device.activeAtMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
        ).toString()
        Line()
        Row(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    isolate(device.fingerprint) + " · " + stringResource(
                        if (device.lastUsedAtMs != null) R.string.trusted_used else R.string.trusted_added,
                        relative,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.muted,
                )
            }
            QuietAction(
                stringResource(R.string.trusted_remove),
                Modifier.semantics { contentDescription = removeLabel },
            ) { onRemove(device.key) }
        }
    }
    if (devices.size > 1) {
        Line()
        QuietAction(stringResource(R.string.trusted_remove_all), onClick = onRemoveAll)
    }
}

@Composable
private fun Limits(model: MainViewModel) {
    var resets by rememberSaveable { mutableIntStateOf(0) }
    val down by model.downloadLimitKbps.collectAsState()
    val up by model.uploadLimitKbps.collectAsState()
    val quota by model.quotaMb.collectAsState()
    // What is typed belongs to the fields, so putting the page back makes new ones.
    key(resets) {
        Panel {
            // Both speeds have this one explanation, so it is said once, above them.
            Note(R.string.limits_hint)
            NumberOption(R.string.power_down_limit, null, R.string.power_speed_unit, down, model::setDownloadLimitKbps)
            Line()
            NumberOption(R.string.power_up_limit, null, R.string.power_speed_unit, up, model::setUploadLimitKbps)
            Line()
            NumberOption(R.string.power_quota_mb, R.string.power_quota_hint, R.string.power_quota_unit, quota, model::setQuotaMb)
        }
    }
    ResetPage {
        model.setDownloadLimitKbps(0)
        model.setUploadLimitKbps(0)
        model.setQuotaMb(0)
        resets++
    }
}

/** What a typed limit means: 0 for none, null for something that is not a limit. Persian digits count. */
internal fun limitOf(text: String): Int? =
    if (text.isBlank()) 0 else text.trim().toIntOrNull()?.takeIf { it in 0..9_999_999 }

@Composable
private fun NumberOption(@StringRes name: Int, @StringRes hint: Int?, @StringRes unit: Int, stored: Int, onSet: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf(if (stored == 0) "" else stored.toString()) }
    val none = stringResource(R.string.setting_no_limit)
    val wrong = limitOf(text) == null
    FieldOption(
        name = stringResource(name),
        hint = hint?.let { stringResource(it) },
        value = text,
        // While it is not a number the last limit stays, rather than none at all.
        onChange = { typed -> text = typed; limitOf(typed)?.let(onSet) },
        default = Default(none, stored != 0 || wrong) { text = ""; onSet(0) },
        error = if (wrong) stringResource(R.string.limits_invalid) else null,
        unit = stringResource(unit),
        keyboard = KeyboardType.Number,
    )
}

@Composable
private fun Expert(model: MainViewModel) {
    var resets by rememberSaveable { mutableIntStateOf(0) }
    val automatic by model.automaticRoute.collectAsState()
    val route by model.currentRoute.collectAsState()
    val icmp by model.icmpRelay.collectAsState()
    val doh by model.dohUrl.collectAsState()
    Panel {
        ChoiceOption(
            name = stringResource(R.string.advanced_upstream),
            term = stringResource(R.string.advanced_upstream_term),
            hint = stringResource(R.string.advanced_route_hint),
            choices = listOf(
                true to stringResource(R.string.advanced_route_auto),
                false to stringResource(R.string.advanced_route_phone),
            ),
            chosen = automatic,
            onChoose = model::setAutomaticRoute,
            default = Default(stringResource(R.string.advanced_route_auto), !automatic) { model.setAutomaticRoute(true) },
            // What is happening, not what was asked for: the setting that changes where packets
            // go has to say so.
            status = route?.let { now ->
                when (now.why) {
                    RouteChoice.Why.MANUAL, RouteChoice.Why.VPN_PROXY ->
                        stringResource(R.string.advanced_route_now_proxy, isolate(now.proxy))
                    RouteChoice.Why.RELAY_IN_VPN -> stringResource(R.string.advanced_route_now_vpn)
                    RouteChoice.Why.NO_PROXY -> stringResource(R.string.advanced_route_now_bare)
                    RouteChoice.Why.AUTOMATIC_OFF -> stringResource(R.string.advanced_route_now_phone)
                }
            },
        )
        key(resets) {
            Line()
            ProxyOption(model, automatic)
            Line()
            DnsOption(model)
            Line()
            OwnDohOption(model, doh)
        }
        Line()
        SwitchOption(
            name = stringResource(R.string.power_icmp_relay),
            term = stringResource(R.string.power_icmp_term),
            hint = stringResource(R.string.power_icmp_hint),
            checked = icmp,
            onChange = model::setIcmpRelay,
            default = Default(stringResource(R.string.setting_off), icmp) { model.setIcmpRelay(false) },
        )
        Line()
        key(resets) { PortOption(model) }
    }
    ResetPage {
        model.setAutomaticRoute(true)
        model.setUpstreamProxy("")
        model.setCustomDns("")
        // A provider picked in Privacy is not on this page.
        if (Settings.isOwnDoh(doh)) model.setDohUrl("")
        model.setIcmpRelay(false)
        model.clearInboundForwards()
        resets++
    }
}

@Composable
private fun ProxyOption(model: MainViewModel, automatic: Boolean) {
    val stored by model.upstreamProxy.collectAsState()
    val scan by model.proxyScan.collectAsState()
    var text by rememberSaveable { mutableStateOf(stored) }
    val set = { typed: String -> text = typed; model.setUpstreamProxy(typed) }
    // This is the one moment the answer is of use, and nobody would think to ask for it. What it
    // finds is offered, never applied: opening a page is not consent to reroute a connection.
    LaunchedEffect(stored.isEmpty()) { if (stored.isEmpty()) model.scanForProxy() }
    FieldOption(
        name = stringResource(R.string.advanced_upstream_manual),
        term = stringResource(R.string.advanced_upstream_manual_term),
        hint = stringResource(R.string.advanced_upstream_hint),
        value = text,
        onChange = set,
        default = Default(stringResource(R.string.power_forwards_none), text.isNotEmpty()) { set("") },
        error = if (Settings.isUsableProxy(text)) null else stringResource(R.string.advanced_upstream_invalid),
        placeholder = stringResource(R.string.advanced_upstream_placeholder),
    ) {
        if (text.isNotEmpty()) return@FieldOption
        when (val found = scan) {
            ProxyScan.State.Idle -> Unit
            ProxyScan.State.Looking -> Status(stringResource(R.string.advanced_upstream_looking), LocalColors.current.ink2)
            is ProxyScan.State.Found ->
                if (automatic) {
                    Status(
                        stringResource(R.string.advanced_upstream_found_auto, isolate(found.address)),
                        LocalColors.current.ink2,
                    )
                } else {
                    QuietAction(
                        stringResource(R.string.advanced_upstream_found, isolate(found.address)),
                        Outdent,
                        clickLabel = stringResource(R.string.advanced_upstream_found_action),
                    ) { set(found.address) }
                }
            ProxyScan.State.NotFound ->
                QuietAction(
                    stringResource(R.string.advanced_upstream_none),
                    Outdent,
                    clickLabel = stringResource(R.string.advanced_upstream_again),
                    onClick = model::scanForProxy,
                )
        }
    }
}

@Composable
private fun DnsOption(model: MainViewModel) {
    val stored by model.customDns.collectAsState()
    var text by rememberSaveable { mutableStateOf(stored) }
    val set = { typed: String -> text = typed; model.setCustomDns(typed) }
    FieldOption(
        name = stringResource(R.string.power_dns_label),
        term = stringResource(R.string.power_dns_term),
        hint = stringResource(R.string.power_dns_hint),
        value = text,
        onChange = set,
        default = Default(Settings.DNS, text != Settings.DNS) { set(Settings.DNS) },
        // Empty is the default too, and nothing is wrong with it.
        error = if (Settings.isValidDns(text) || text.isBlank()) null else stringResource(R.string.power_dns_invalid),
        placeholder = Settings.DNS,
    ) {
        FlowRow(Outdent.padding(top = 4.dp)) {
            (Settings.KNOWN_DNS - text).forEach { address -> QuietAction(address) { set(address) } }
        }
    }
}

@Composable
private fun OwnDohOption(model: MainViewModel, stored: String) {
    var text by rememberSaveable { mutableStateOf(if (Settings.isOwnDoh(stored)) stored else "") }
    // The provider picked in Privacy, which is not to be lost by trying something here.
    val picked = rememberSaveable { if (Settings.isOwnDoh(stored)) "" else stored }
    val set = { typed: String ->
        text = typed
        if (typed.isBlank()) model.setDohUrl(picked) else if (Settings.isValidDohUrl(typed)) model.setDohUrl(typed)
    }
    FieldOption(
        name = stringResource(R.string.power_doh_label) + ": " + stringResource(R.string.power_doh_own),
        term = stringResource(R.string.power_doh_term),
        hint = stringResource(R.string.power_doh_hint),
        value = text,
        onChange = set,
        default = Default(stringResource(R.string.power_forwards_none), text.isNotEmpty()) { set("") },
        error = if (Settings.isValidDohUrl(text)) null else stringResource(R.string.power_doh_invalid),
        placeholder = stringResource(R.string.power_doh_placeholder),
    )
}

@Composable
private fun PortOption(model: MainViewModel) {
    val spec by model.inboundForwardsSpec.collectAsState()
    val rules = Settings.parseInboundForwards(spec)
    var draft by rememberSaveable { mutableStateOf("") }
    var refused by rememberSaveable { mutableStateOf(false) }
    FieldOption(
        name = stringResource(R.string.power_forwards_label),
        term = stringResource(R.string.power_forwards_term),
        hint = stringResource(R.string.power_forwards_hint),
        value = draft,
        onChange = { draft = it; refused = false },
        default = Default(stringResource(R.string.power_forwards_none), spec.isNotEmpty()) { model.clearInboundForwards() },
        // A rule is only whole at its end, so it is checked when it is added.
        error = if (refused) stringResource(R.string.power_forwards_invalid) else null,
    ) {
        SubtleButton(stringResource(R.string.power_forwards_add), Modifier.padding(top = 8.dp)) {
            refused = !model.addInboundForwardRule(draft)
            if (!refused) draft = ""
        }
        rules.forEach { rule ->
            val named = stringResource(R.string.trusted_remove) + " " + rule.encode()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(rule.encode(), Modifier.weight(1f), LocalColors.current.ink, style = technical())
                QuietAction(
                    stringResource(R.string.trusted_remove),
                    Modifier.semantics { contentDescription = named },
                ) { model.removeInboundForwardRule(rule.proto, rule.listenPort) }
            }
        }
    }
}

@Composable
private fun Help(pages: Pages, model: MainViewModel, state: ConnectionState, actions: PageActions) {
    val logs by model.logs.collectAsState()
    val update by model.updateAvailable.collectAsState()
    val updating by model.updating.collectAsState()
    Panel {
        LinkOption(
            stringResource(R.string.advanced_logs_share), stringResource(R.string.report_hint),
            onClick = actions.shareReport,
        )
        Line()
        LinkOption(
            stringResource(R.string.monitor_toggle_show), stringResource(R.string.monitor_hint),
            Modifier.opens(pages, Page.DETAILS),
        ) { pages.open(Page.DETAILS) }
        Line()
        val at = when (state) {
            is ConnectionState.Advertising -> state.payload
            is ConnectionState.Connected -> state.payload
            else -> null
        }
        FactRow(stringResource(R.string.advanced_ip), at?.let { "${it.host}:${it.port}" } ?: "—")
        Line()
        // Read from the installed package, so it is the truth about this APK
        // rather than about the source tree.
        FactRow(stringResource(R.string.advanced_version), installedVersion())
        update?.let {
            Line()
            LinkOption(
                stringResource(R.string.update_available, isolate(it)), stringResource(R.string.update_manual_note),
                enabled = !updating, onClick = model::getUpdate,
            )
        }
        Line()
        LinkOption(stringResource(R.string.licences_title), stringResource(R.string.licences_hint), onClick = null)
    }
    Panel { ActivityLog(logs, model::clearLogs) }
}

@Composable
private fun ActivityLog(logs: List<LocalLog.Entry>, onClear: () -> Unit) {
    val colors = LocalColors.current
    Column(Modifier.padding(horizontal = Edge, vertical = 12.dp), Arrangement.spacedBy(4.dp)) {
        PartTitle(R.string.advanced_logs)
        Text(
            stringResource(R.string.advanced_logs_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.ink2,
        )
        if (logs.isEmpty()) {
            Text(
                stringResource(R.string.advanced_logs_empty),
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
            return@Column
        }
        QuietAction(stringResource(R.string.advanced_logs_clear), Outdent, onClick = onClear)
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.well, RoundedCornerShape(Corner))
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            // More than between the lines of one entry.
            Arrangement.spacedBy(8.dp),
        ) {
            logs.asReversed().forEach { entry ->
                Text(
                    entry.renderCompact(),
                    // All from the left edge: a short line sat at the right of a Persian page.
                    Modifier.fillMaxWidth(),
                    style = technical(MaterialTheme.typography.labelSmall),
                    // The level as colour, so a failure is found without reading every line.
                    color = when (entry.level) {
                        LocalLog.Level.ERROR -> colors.bad
                        LocalLog.Level.WARN -> colors.warn
                        LocalLog.Level.INFO -> colors.muted
                    },
                )
            }
        }
    }
}

/** Which PCs are connected and what they are talking to. Every session is watched for this anyway. */
@Composable
private fun Details(model: MainViewModel) {
    val telemetry by model.telemetry.collectAsState()
    val pending = stringResource(R.string.monitor_peer_pending)
    Panel {
        Note(R.string.monitor_hint)
        if (telemetry.peers.isNotEmpty()) {
            Facts(stringResource(R.string.monitor_peers_heading)) {
                telemetry.peers.forEach { peer ->
                    Fact(
                        "${peer.publicKey.take(10)}… ${peer.endpoint}",
                        "↓ ${formatBytes(peer.txBytes)}  ↑ ${formatBytes(peer.rxBytes)}" +
                            if (peer.endpoint.isEmpty()) "  $pending" else "",
                    )
                }
            }
            Line()
        }
        Facts(stringResource(R.string.monitor_flows_heading, telemetry.flows.size)) {
            if (telemetry.flows.isEmpty()) {
                Text(
                    stringResource(R.string.monitor_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalColors.current.muted,
                )
            }
            // shortcut: the first 50 only, a lazy list when someone needs to see them all.
            telemetry.flows.take(50).forEach { flow ->
                Fact("${flow.proto} ${flow.target}", "↓ ${formatBytes(flow.rxBytes)}  ↑ ${formatBytes(flow.txBytes)}")
            }
        }
    }
}

@Composable
private fun Facts(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            Modifier.semantics { heading() },
            LocalColors.current.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        content()
    }
}

@Composable
private fun Fact(what: String, moved: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(what, Modifier.fillMaxWidth(), LocalColors.current.ink2, style = technical())
        Text(moved, style = MaterialTheme.typography.labelSmall, color = LocalColors.current.muted)
    }
}

@Composable
private fun PartTitle(@StringRes text: Int) {
    Text(
        stringResource(text),
        Modifier.semantics { heading() },
        LocalColors.current.ink,
        style = MaterialTheme.typography.titleSmall,
    )
}

/** A sentence for the whole page or panel. */
@Composable
internal fun Note(@StringRes text: Int, color: Color = LocalColors.current.ink2) {
    Text(
        stringResource(text),
        Modifier.padding(start = Edge, end = Edge),
        color,
        style = MaterialTheme.typography.bodySmall,
    )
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

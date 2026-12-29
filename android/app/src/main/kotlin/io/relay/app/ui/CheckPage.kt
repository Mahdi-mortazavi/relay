package io.relay.app.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.PcPath
import io.relay.app.core.PhoneCheck
import io.relay.app.core.PhoneCheck.Finding
import io.relay.app.core.PhoneCheck.Part
import io.relay.app.core.PhoneCheck.Verdict
import io.relay.app.net.LocalAddress
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnStatus
import io.relay.app.service.ConnectionRepository.LiveTelemetry
import io.relay.app.service.ExitProbe
import io.relay.app.ui.theme.LocalColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Each part of the way to the PC and out again, as it is now. All of it is known on the phone.
 * Only the address and the country take asking somebody, and that waits for the button
 * (docs/adr/0023-check-the-connection.md).
 */
@Composable
internal fun CheckPage(pages: Pages, model: MainViewModel, state: ConnectionState) {
    val context = LocalContext.current
    val telemetry by model.telemetry.collectAsState()
    val facts by produceState<PhoneCheck.Facts?>(null, state, telemetry) {
        while (true) {
            value = withContext(Dispatchers.IO) { facts(context, state, telemetry) }
            delay(LOOK_MS)
        }
    }
    val result = facts?.let(PhoneCheck::judge)
    Panel {
        if (result != null) CheckResult(result) { pages.open(Page.VPN) }
    }
    Panel { ExitPanel(model) }
}

@Composable
internal fun CheckResult(result: PhoneCheck.Result, onVpnHelp: () -> Unit) {
    val colors = LocalColors.current
    Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(textOf(result.finding)),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        if (result.finding == Finding.VPN_BLOCKS || result.finding == Finding.VPN_MAY_BLOCK) {
            QuietAction(stringResource(R.string.vpn_help_open), Outdent, onClick = onVpnHelp)
        }
    }
    result.parts.forEach { (part, verdict) ->
        Line()
        Column(Modifier.padding(horizontal = Edge, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
            Text(stringResource(nameOf(part)), style = MaterialTheme.typography.titleSmall, color = colors.ink)
            Text(
                stringResource(saidOf(part, verdict)),
                style = MaterialTheme.typography.bodySmall,
                color = when (verdict) {
                    Verdict.BAD -> colors.bad
                    Verdict.WARN -> colors.warn
                    else -> colors.ink2
                },
            )
        }
    }
}

@Composable
private fun ExitPanel(model: MainViewModel) {
    val route by model.currentRoute.collectAsState()
    val scope = rememberCoroutineScope()
    val locale = LocalConfiguration.current.locales[0]
    var asking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var exit by remember { mutableStateOf<PhoneCheck.Exit?>(null) }
    exit?.let { found ->
        FactRow(stringResource(R.string.check_address), found.address)
        found.country?.let {
            Line()
            FactRow(stringResource(R.string.check_country), Locale("", it).getDisplayCountry(locale))
        }
        Line()
    }
    Column(Modifier.padding(horizontal = Edge, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.check_exit_hint),
            style = MaterialTheme.typography.bodySmall,
            color = LocalColors.current.ink2,
        )
        if (failed) Status(stringResource(R.string.check_exit_failed), LocalColors.current.bad)
        SubtleButton(
            stringResource(if (asking) R.string.check_exit_asking else R.string.check_exit_ask),
            enabled = !asking,
        ) {
            asking = true
            failed = false
            scope.launch {
                exit = ExitProbe.ask(route)
                failed = exit == null
                asking = false
            }
        }
    }
}

private fun facts(context: Context, state: ConnectionState, telemetry: LiveTelemetry): PhoneCheck.Facts {
    val connected = state as? ConnectionState.Connected
    val sharing = connected != null || state is ConnectionState.Advertising
    // While it shares, the service already knows how a PC can get in, the helper and the cable included.
    val blocks = if (sharing) {
        telemetry.path == PcPath.NONE
    } else {
        VpnLockdown.read(context) == VpnLockdown.State.ON || VpnStatus.isRelayIsolated(context)
    }
    return PhoneCheck.Facts(
        sharing = sharing,
        link = sharing && telemetry.path == PcPath.CABLE_ONLY || LocalAddress.findAdvertisableIpv4() != null,
        vpnBlocks = blocks,
        vpnMayBlock = if (sharing) telemetry.path == PcPath.VPN_MAY_BLOCK else VpnStatus.isRelayInsideVpn(context),
        internet = VpnStatus.internetReached(context),
        pcs = connected?.clientCount ?: 0,
        reconnecting = connected?.reconnecting == true,
    )
}

@StringRes
private fun textOf(finding: Finding): Int = when (finding) {
    Finding.NOTHING -> R.string.check_found_nothing
    Finding.NOT_SHARING -> R.string.check_found_not_sharing
    Finding.NO_LINK -> R.string.check_found_no_link
    Finding.VPN_BLOCKS -> R.string.check_found_vpn_blocks
    Finding.VPN_MAY_BLOCK -> R.string.check_found_vpn_may_block
    Finding.NO_INTERNET -> R.string.check_found_no_internet
    Finding.INTERNET_UNSURE -> R.string.check_found_internet_unsure
    Finding.PC_SILENT -> R.string.check_found_pc_silent
    Finding.NO_PC -> R.string.check_found_no_pc
}

@StringRes
private fun nameOf(part: Part): Int = when (part) {
    Part.LINK -> R.string.check_link
    Part.WAY_IN -> R.string.check_way_in
    Part.INTERNET -> R.string.check_internet
    Part.PC -> R.string.check_pc
}

@StringRes
private fun saidOf(part: Part, verdict: Verdict): Int = when (part) {
    Part.LINK -> if (verdict == Verdict.GOOD) R.string.check_link_good else R.string.check_link_bad
    Part.WAY_IN -> when (verdict) {
        Verdict.BAD -> R.string.check_way_in_bad
        Verdict.WARN -> R.string.check_way_in_warn
        else -> R.string.check_way_in_good
    }
    Part.INTERNET -> if (verdict == Verdict.GOOD) R.string.check_internet_good else R.string.check_internet_warn
    Part.PC -> when (verdict) {
        Verdict.GOOD -> R.string.check_pc_good
        Verdict.BAD -> R.string.check_pc_bad
        else -> R.string.check_pc_none
    }
}

private const val LOOK_MS = 2_000L

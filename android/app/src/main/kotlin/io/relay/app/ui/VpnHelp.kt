package io.relay.app.ui

import android.content.Context
import android.provider.Settings.Global
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.PcPath
import io.relay.app.core.WarningCode
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.net.lan.HelperSetup
import io.relay.app.net.lan.LocalAdb
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.lan.ShizukuLink
import io.relay.app.service.HelperSetupService
import io.relay.app.ui.theme.LocalColors

/**
 * The line at the top of VPN help: the answer to "is it fixed yet"
 * (docs/design/2.14.md, "VPN help on Android").
 */
internal enum class VpnState(@StringRes val line: Int, val steps: Steps = Steps.OPEN, val warns: Boolean = false) {
    OUTSIDE(R.string.vpn_state_outside, Steps.NONE, warns = true),
    CONNECTED(R.string.vpn_state_connected, Steps.FOLDED),
    CABLE_ONLY(R.string.path_cable_only),
    CABLE_MISSING(R.string.path_cable_missing, warns = true),
    HELPER(R.string.vpn_state_helper),
    SHIZUKU(R.string.vpn_state_shizuku),
    CABLE(R.string.vpn_state_cable),
    BLOCKS(R.string.vpn_state_blocks, warns = true),
    NO_REPLY(R.string.vpn_state_no_reply, warns = true),
    MAY_BLOCK(R.string.vpn_state_may_block, warns = true),
    NO_VPN(R.string.vpn_state_none, Steps.FOLDED),
    IDLE(R.string.vpn_state_idle),
    OK(R.string.vpn_state_ok);

    /** Whether the first step under the line is open, none is, or they are of no help. */
    enum class Steps { OPEN, FOLDED, NONE }

    companion object {
        fun of(
            vpn: VpnPreFlight.Report,
            sharing: Boolean,
            /** And answering: one that is reconnecting is not solved. */
            connected: Boolean,
            path: PcPath,
            ownHelper: Boolean,
            noReply: Boolean,
        ): VpnState = when {
            vpn.finding == VpnPreFlight.Finding.RELAY_OUTSIDE_VPN -> OUTSIDE
            connected -> CONNECTED
            sharing && path == PcPath.CABLE_ONLY -> CABLE_ONLY
            sharing && path == PcPath.CABLE_MISSING -> CABLE_MISSING
            sharing && path == PcPath.HELPER -> if (ownHelper) HELPER else SHIZUKU
            sharing && path == PcPath.CABLE -> CABLE
            // Before "no VPN": with this setting on, Android blocks while the VPN is off too.
            sharing && path == PcPath.NONE || vpn.lockdown == VpnLockdown.State.ON -> BLOCKS
            noReply -> NO_REPLY
            sharing && (path == PcPath.VPN_MAY_BLOCK || path == PcPath.NETWORK_OR_CABLE) -> MAY_BLOCK
            !vpn.vpnActive -> NO_VPN
            !sharing -> IDLE
            else -> OK
        }
    }
}

@Composable
internal fun VpnHelp(model: MainViewModel, state: ConnectionState, actions: PageActions) {
    val vpn by model.preFlight.collectAsState()
    val telemetry by model.telemetry.collectAsState()
    val warnings by model.warnings.collectAsState()
    // Nothing to say before the first look, which takes a moment.
    val now = vpn?.let {
        VpnState.of(
            vpn = it,
            sharing = state.sharing,
            connected = (state as? ConnectionState.Connected)?.reconnecting == false,
            path = telemetry.path,
            ownHelper = telemetry.ownHelper,
            noReply = WarningCode.PC_GOT_NO_REPLY in warnings || WarningCode.VPN_LOCKDOWN_ON in warnings,
        )
    } ?: return
    // One at a time, or the first thing to do drowns in the rest. What the person opened or closed
    // stays so, whatever the VPN does meanwhile: 0 is none, null is that they have not touched it.
    var chosen by rememberSaveable { mutableStateOf<Int?>(null) }
    val open = chosen ?: if (now.steps == VpnState.Steps.OPEN) 1 else 0
    val steps = StepList(open) { chosen = if (open == it) 0 else it }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Notice(now.warns, Modifier.padding(horizontal = Edge)) {
            Text(
                stringResource(now.line),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                LocalColors.current.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            if (now == VpnState.OUTSIDE) VpnSettingsButton(model, Modifier.padding(top = 12.dp))
        }
        if (now.steps == VpnState.Steps.NONE) return@Column
        Panel {
            var number = 1
            steps.Step(number++, R.string.vpn_step_lan_title) {
                // The button stands under what it is for. Where the setting is known to be on, that
                // comes first; where Relay cannot tell, it is one more thing to look at.
                val lockdown = vpn?.lockdown
                if (lockdown == VpnLockdown.State.ON) {
                    StepText(R.string.vpn_step_lockdown_on)
                    VpnSettingsButton(model)
                }
                StepText(R.string.vpn_step_lan_body)
                if (lockdown == VpnLockdown.State.UNKNOWN) StepText(R.string.vpn_step_lockdown_body)
                if (lockdown != VpnLockdown.State.ON) VpnSettingsButton(model)
            }
            Line()
            CableStep(steps, number++, model, state)
            if (LocalAdb.supported && model.fullModeAvailable) {
                Line()
                val context = LocalContext.current
                val setup by HelperSetupService.step.collectAsState()
                // Changed by pairing, which is a step of the setup, and by the button that forgets it.
                var paired by remember(setup) { mutableStateOf(LocalAdb(context).paired()) }
                steps.Step(
                    number++,
                    R.string.vpn_step_phone_title,
                    option = { if (paired) HelperOnThisPhoneOptions(model, actions.startHelperHere) { paired = false } },
                ) {
                    val consent by model.ownHelper.collectAsState()
                    HelperOnThisPhone(consent == OwnHelper.Consent.ALLOWED, paired, actions.startHelperHere)
                }
            }
            Line()
            steps.Step(number, R.string.vpn_step_shizuku_title, option = { ShizukuOption(model, state) })
        }
    }
}

@Composable
private fun VpnSettingsButton(model: MainViewModel, modifier: Modifier = Modifier) {
    PrimaryButton(stringResource(R.string.warning_lockdown_action), modifier, onClick = model::openVpnSettings)
}

@Composable
private fun CableStep(steps: StepList, number: Int, model: MainViewModel, state: ConnectionState) {
    val context = LocalContext.current
    val cableOn by model.adbBridgeEnabled.collectAsState()
    // Stays once it was shown, or it would vanish from under the finger that turned it on.
    var showCable by rememberSaveable { mutableStateOf(!cableOn) }
    if (!cableOn) showCable = true
    val helper = OwnHelper.supported
    steps.Step(
        number,
        if (helper) R.string.vpn_step_cable_title else R.string.vpn_step_cable_keep_title,
        option = {
            if (showCable) CableOption(model)
            if (helper) OwnHelperOption(model, state)
        },
    ) {
        StepLines(R.string.vpn_step_cable_needs)
        PrimaryButton(stringResource(R.string.phone_start_open_settings)) {
            // Hidden until the build number was tapped, and then the way there is the first step.
            val screen = if (developerOptionsOn(context)) HelperSetup.Step.SWITCHES else HelperSetup.Step.DEVELOPER
            // Some makers have no such screen of their own.
            runCatching { context.startActivity(HelperSetupService.settingsFor(screen)) }
        }
        StepLines(if (helper) R.string.vpn_step_cable_body else R.string.vpn_step_cable_keep_body, first = 2)
    }
}

private fun developerOptionsOn(context: Context): Boolean =
    Global.getInt(context.contentResolver, Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0

@Composable
private fun OwnHelperOption(model: MainViewModel, state: ConnectionState) {
    val consent by model.ownHelper.collectAsState()
    val telemetry by model.telemetry.collectAsState()
    val connected = state is ConnectionState.Connected && telemetry.ownHelper
    val status = when {
        !connected -> null
        // On a cable with no network in common, pulling it would cut the PC off.
        telemetry.path == PcPath.HELPER && !telemetry.pcOnCable ->
            stringResource(R.string.own_helper_active) + " " + stringResource(R.string.own_helper_unplug)
        else -> stringResource(R.string.own_helper_active)
    }
    SwitchOption(
        name = stringResource(R.string.own_helper_toggle),
        hint = stringResource(R.string.own_helper_hint),
        checked = consent == OwnHelper.Consent.ALLOWED,
        onChange = { model.setOwnHelper(if (it) OwnHelper.Consent.ALLOWED else OwnHelper.Consent.DENIED) },
        default = Default(stringResource(R.string.own_helper_default), consent != OwnHelper.Consent.UNASKED) {
            model.setOwnHelper(OwnHelper.Consent.UNASKED)
        },
        status = status,
    )
}

@Composable
private fun ShizukuOption(model: MainViewModel, state: ConnectionState) {
    val on by model.lanHelper.collectAsState()
    val shizuku by model.shizuku.collectAsState()
    val telemetry by model.telemetry.collectAsState()
    SwitchOption(
        name = stringResource(R.string.lan_helper_toggle),
        hint = stringResource(R.string.lan_helper_hint),
        checked = on,
        onChange = model::setLanHelper,
        default = Default(stringResource(R.string.setting_off), on) { model.setLanHelper(false) },
        status = when {
            !on -> null
            state is ConnectionState.Connected && telemetry.lanHelper && !telemetry.ownHelper -> stringResource(R.string.lan_helper_active)
            else -> stringResource(
                when (shizuku) {
                    ShizukuLink.State.READY -> R.string.lan_helper_ready
                    ShizukuLink.State.NEEDS_PERMISSION -> R.string.lan_helper_needs_permission
                    ShizukuLink.State.ROOT -> R.string.lan_helper_root
                    else -> R.string.lan_helper_not_running
                },
            )
        },
    )
}

/** The ways past the VPN, of which [open] is the one that shows more than its name. */
private class StepList(val open: Int, val toggle: (Int) -> Unit)

@Composable
private fun StepList.Step(
    number: Int,
    @StringRes title: Int,
    /** An option row, which has its own margins. */
    option: @Composable () -> Unit = {},
    body: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = LocalColors.current
    val expanded = open == number
    val fold = { toggle(number) }
    // Opening one closes another, and when that stood above, this title would leave the screen.
    val place = remember { BringIntoViewRequester() }
    var was by remember { mutableStateOf(expanded) }
    LaunchedEffect(expanded) {
        if (expanded && !was) {
            withFrameNanos {} // until it stands where it goes
            place.bringIntoView()
        }
        was = expanded
    }
    Row(
        modifier = Modifier
            .bringIntoViewRequester(place)
            .fillMaxWidth()
            .press(onClick = fold)
            .folds(expanded, fold)
            .semantics { heading() }
            .heightIn(min = 56.dp)
            .padding(horizontal = Edge, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A count in prose, so it follows the reader's digits. It takes more room with larger text.
        Text(
            "%d".format(number),
            Modifier.widthIn(min = StepIndent),
            if (expanded) colors.ink else colors.muted,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(title),
            Modifier.weight(1f).padding(end = 12.dp),
            colors.ink,
            style = if (expanded) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
            },
        )
        FoldMark(expanded)
    }
    if (!expanded) return
    // Under the title, where there is the room for that.
    Column(Modifier.padding(start = if (crowded()) 0.dp else StepIndent, bottom = 16.dp)) {
        if (body != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = Edge), Arrangement.spacedBy(12.dp), content = body)
        }
        option()
    }
}

private val StepIndent = 32.dp

@Composable
private fun StepText(@StringRes text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = LocalColors.current.ink2)
}

/** Things to do in order, one to a line of [text], counted from [first]. */
@Composable
private fun StepLines(@StringRes text: Int, first: Int = 1) {
    val colors = LocalColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        stringResource(text).lines().forEachIndexed { i, line ->
            Row(Modifier.semantics(mergeDescendants = true) {}) {
                Text(
                    "%d".format(first + i),
                    Modifier.widthIn(min = 24.dp).padding(end = 8.dp),
                    colors.ink,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(line, Modifier.weight(1f), colors.ink2, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

package io.relay.app.ui

import android.content.Context
import android.provider.Settings.Global
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import io.relay.app.ui.theme.LocalGlass

/**
 * The line at the top of VPN help: the answer to "is it fixed yet"
 * (docs/design/2.14.md, "VPN help on Android").
 */
internal enum class VpnState(@StringRes val line: Int, val steps: Steps = Steps.OPEN) {
    OUTSIDE(R.string.vpn_state_outside, Steps.NONE),
    CONNECTED(R.string.vpn_state_connected, Steps.FOLDED),
    CABLE_ONLY(R.string.path_cable_only),
    CABLE_MISSING(R.string.path_cable_missing),
    HELPER(R.string.vpn_state_helper),
    SHIZUKU(R.string.vpn_state_shizuku),
    CABLE(R.string.vpn_state_cable),
    BLOCKS(R.string.vpn_state_blocks),
    NO_REPLY(R.string.vpn_state_no_reply),
    MAY_BLOCK(R.string.vpn_state_may_block),
    NO_VPN(R.string.vpn_state_none, Steps.FOLDED),
    IDLE(R.string.vpn_state_idle),
    OK(R.string.vpn_state_ok);

    /** Whether the steps under the line are open, folded, or of no help. */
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
    Panel {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Status(stringResource(now.line))
            if (now == VpnState.OUTSIDE) VpnSettingsButton(model)
        }
    }
    if (now.steps == VpnState.Steps.NONE) return
    val open = now.steps == VpnState.Steps.OPEN
    Panel {
        var number = 1
        Step(number++, R.string.vpn_step_lan_title, open) {
            StepText(R.string.vpn_step_lan_body)
            when (vpn?.lockdown) {
                VpnLockdown.State.ON -> StepText(R.string.vpn_step_lockdown_on)
                VpnLockdown.State.UNKNOWN -> StepText(R.string.vpn_step_lockdown_body)
                else -> Unit
            }
            VpnSettingsButton(model)
        }
        Line()
        CableStep(number++, open, model, state)
        if (LocalAdb.supported && model.fullModeAvailable) {
            Line()
            Step(number++, R.string.vpn_step_phone_title, open) {
                val consent by model.ownHelper.collectAsState()
                HelperOnThisPhone(consent == OwnHelper.Consent.ALLOWED, actions.startHelperHere)
            }
        }
        Line()
        Step(number, R.string.vpn_step_shizuku_title, open, option = { ShizukuOption(model, state) })
    }
}

@Composable
private fun VpnSettingsButton(model: MainViewModel) {
    SubtleButton(
        stringResource(R.string.warning_lockdown_action),
        Modifier.padding(top = 12.dp),
        onClick = model::openVpnSettings,
    )
}

@Composable
private fun CableStep(number: Int, open: Boolean, model: MainViewModel, state: ConnectionState) {
    val context = LocalContext.current
    val cableOn by model.adbBridgeEnabled.collectAsState()
    // Stays once it was shown, or it would vanish from under the finger that turned it on.
    var showCable by rememberSaveable { mutableStateOf(!cableOn) }
    if (!cableOn) showCable = true
    val helper = OwnHelper.supported
    Step(
        number,
        if (helper) R.string.vpn_step_cable_title else R.string.vpn_step_cable_keep_title,
        open,
        option = {
            if (showCable) CableOption(model)
            if (helper) OwnHelperOption(model, state)
        },
    ) {
        StepText(if (helper) R.string.vpn_step_cable_body else R.string.vpn_step_cable_keep_body)
        StepText(R.string.vpn_step_cable_needs)
        SubtleButton(stringResource(R.string.phone_start_open_settings), Modifier.padding(top = 12.dp)) {
            // Hidden until the build number was tapped, and then the way there is the first step.
            val screen = if (developerOptionsOn(context)) HelperSetup.Step.SWITCHES else HelperSetup.Step.DEVELOPER
            // Some makers have no such screen of their own.
            runCatching { context.startActivity(HelperSetupService.settingsFor(screen)) }
        }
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

/** One way past the VPN. It folds, and [open] is how it starts each time that changes. */
@Composable
private fun Step(
    number: Int,
    @StringRes title: Int,
    open: Boolean,
    /** An option row, which has its own margins. */
    option: @Composable ColumnScope.() -> Unit = {},
    body: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var expanded by rememberSaveable(open) { mutableStateOf(open) }
    val toggle = { expanded = !expanded }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = toggle)
            .folds(expanded, toggle)
            .semantics { heading() }
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // A count in prose, so it follows the reader's digits.
        Text("%d".format(number), style = MaterialTheme.typography.bodyMedium, color = LocalGlass.current.textTertiary)
        Text(
            stringResource(title),
            Modifier.weight(1f),
            LocalGlass.current.textPrimary,
            style = MaterialTheme.typography.bodyMedium,
        )
        FoldMark(expanded)
    }
    if (!expanded) return
    if (body != null) {
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            Arrangement.spacedBy(8.dp),
            content = body,
        )
    }
    option()
}

@Composable
private fun StepText(@StringRes text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = LocalGlass.current.textSecondary)
}

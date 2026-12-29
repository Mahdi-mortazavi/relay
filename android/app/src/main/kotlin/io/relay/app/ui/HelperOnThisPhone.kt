package io.relay.app.ui

import android.content.Intent
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import android.provider.Settings.Global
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.relay.app.R
import io.relay.app.net.lan.HelperSetup.Step
import io.relay.app.net.lan.OwnHelper
import io.relay.app.service.HelperSetupService
import io.relay.app.ui.theme.LocalColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Starts Relay's own helper with no PC and no cable (ADR-0018), one step at a time. */
@Composable
internal fun HelperOnThisPhone(allowed: Boolean, paired: Boolean, onStart: () -> Unit) {
    val colors = LocalColors.current
    val context = LocalContext.current
    val said by HelperSetupService.step.collectAsState()
    // Both change in Android's Settings, so they are read again on the way back from there.
    var mayNotify by remember { mutableStateOf(true) }
    var usbDebugging by remember { mutableStateOf(true) }
    LifecycleResumeEffect(said) {
        mayNotify = HelperSetupService.mayNotify(context)
        usbDebugging = Global.getInt(context.contentResolver, Global.ADB_ENABLED, 0) != 0
        onPauseOrDispose { }
    }
    // Turning either off ends the helper, and then "ready" is no longer true.
    val step = said?.takeUnless { it == Step.READY && !(allowed && usbDebugging) }
    // Starting is the next step, unless there is something to do in Android first.
    val canStart = step == null || step == Step.READY || step == Step.FAILED
    val inSettings = @Composable { open: () -> Unit ->
        val words = stringResource(R.string.phone_start_open_settings)
        if (canStart) SubtleButton(words, onClick = open) else PrimaryButton(words, onClick = open)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(step?.let(HelperSetupService::textOf) ?: if (paired) R.string.phone_start_paired else R.string.phone_start_hint),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = if (step == Step.FAILED) colors.bad else colors.ink2,
        )
        if (!mayNotify && step != Step.READY) {
            Text(
                stringResource(R.string.phone_start_notifications),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink2,
            )
            inSettings {
                runCatching {
                    context.startActivity(
                        Intent(ACTION_APP_NOTIFICATION_SETTINGS).putExtra(EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
            }
        } else if (step != null && step != Step.READY && step != Step.WORKING) {
            inSettings {
                // Some makers have no such screen of their own.
                runCatching { context.startActivity(HelperSetupService.settingsFor(step)) }
            }
        }
        if (canStart) {
            PrimaryButton(stringResource(R.string.phone_start_button), onClick = onStart)
        }
    }
}

/** What there is to turn on and off once this phone is paired. */
@Composable
internal fun HelperOnThisPhoneOptions(model: MainViewModel, onStart: () -> Unit, onForget: () -> Unit) {
    val consent by model.ownHelper.collectAsState()
    val telemetry by model.telemetry.collectAsState()
    val keep by model.keepHelper.collectAsState()
    val on = consent == OwnHelper.Consent.ALLOWED
    SwitchOption(
        name = stringResource(R.string.phone_helper_toggle),
        hint = stringResource(R.string.phone_helper_hint),
        checked = on,
        onChange = {
            model.setOwnHelper(if (it) OwnHelper.Consent.ALLOWED else OwnHelper.Consent.DENIED)
            if (it) onStart()
        },
        default = Default(stringResource(R.string.own_helper_default), consent != OwnHelper.Consent.UNASKED) {
            model.setOwnHelper(OwnHelper.Consent.UNASKED)
        },
        status = if (on && telemetry.ownHelper) stringResource(R.string.phone_helper_running) else null,
    )
    if (on) {
        val ready by produceState<Boolean?>(null, keep) {
            value = null
            while (keep) {
                value = withContext(Dispatchers.IO) { OwnHelper.canComeBack() }
                delay(KEPT_LOOK_MS)
            }
        }
        SwitchOption(
            name = stringResource(R.string.phone_keep_toggle),
            hint = stringResource(R.string.phone_keep_hint),
            checked = keep,
            onChange = {
                model.setKeepHelper(it)
                // It is set up by starting the helper once.
                if (it) onStart()
            },
            default = Default(stringResource(R.string.setting_off), keep) { model.setKeepHelper(false) },
            status = ready?.let { stringResource(if (it) R.string.phone_keep_ready else R.string.phone_keep_not_ready) },
        )
    }
    Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.phone_start_forget_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalColors.current.ink2,
        )
        SubtleButton(stringResource(R.string.phone_start_forget)) {
            model.forgetPairing()
            onForget()
        }
    }
}

private const val KEPT_LOOK_MS = 3_000L

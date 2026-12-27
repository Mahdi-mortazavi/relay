package io.relay.app.ui

import android.content.Intent
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import android.provider.Settings.Global
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import io.relay.app.net.lan.LocalAdb
import io.relay.app.service.HelperSetupService
import io.relay.app.ui.theme.LocalColors

/** Starts Relay's own helper with no PC and no cable (ADR-0018), one step at a time. */
@Composable
internal fun HelperOnThisPhone(allowed: Boolean, onStart: () -> Unit) {
    val colors = LocalColors.current
    val context = LocalContext.current
    val said by HelperSetupService.step.collectAsState()
    val adb = remember { LocalAdb(context) }
    var paired by remember(said) { mutableStateOf(adb.paired()) }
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
            stringResource(step?.let(HelperSetupService::textOf) ?: R.string.phone_start_hint),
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
        if (paired) {
            Text(
                stringResource(R.string.phone_start_forget_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink2,
            )
            QuietAction(stringResource(R.string.phone_start_forget), Outdent) {
                adb.forget()
                paired = false
            }
        }
    }
}

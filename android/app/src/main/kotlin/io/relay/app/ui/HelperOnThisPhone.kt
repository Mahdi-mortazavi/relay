package io.relay.app.ui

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
import androidx.core.app.NotificationManagerCompat
import io.relay.app.R
import io.relay.app.net.lan.HelperSetup.Step
import io.relay.app.net.lan.LocalAdb
import io.relay.app.service.HelperSetupService
import io.relay.app.ui.theme.LocalGlass

/** Starts Relay's own helper with no PC and no cable (ADR-0018), one step at a time. */
@Composable
internal fun HelperOnThisPhone(onStart: () -> Unit) {
    val glass = LocalGlass.current
    val context = LocalContext.current
    val step by HelperSetupService.step.collectAsState()
    val adb = remember { LocalAdb(context) }
    var paired by remember(step) { mutableStateOf(adb.paired()) }
    // Android's code can only be typed there.
    val mute = remember(step) { !NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val now = step
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(
                when {
                    now == null -> R.string.phone_start_hint
                    mute && now != Step.READY -> R.string.phone_start_notifications
                    else -> HelperSetupService.textOf(now)
                },
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelSmall,
            color = if (now == Step.FAILED) glass.error else glass.textTertiary,
        )
        if (now == null || now == Step.READY || now == Step.FAILED) {
            SubtleButton(stringResource(R.string.phone_start_button), onClick = onStart)
        }
        if (now != null && now != Step.READY && now != Step.WORKING) {
            SubtleButton(stringResource(R.string.phone_start_open_settings)) {
                // Some makers have no such screen of their own.
                runCatching { context.startActivity(HelperSetupService.settingsFor(now)) }
            }
        }
        if (paired) {
            SubtleButton(stringResource(R.string.phone_start_forget)) {
                adb.forget()
                paired = false
            }
        }
    }
}

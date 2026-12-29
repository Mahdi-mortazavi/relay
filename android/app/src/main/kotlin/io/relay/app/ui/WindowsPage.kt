package io.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.net.PairingServer
import io.relay.app.service.WindowsInstaller
import io.relay.app.service.WindowsInstaller.State
import io.relay.app.ui.theme.LocalColors

/** Relay for Windows, for a PC with no internet yet (docs/adr/0024-windows-installer-from-the-phone.md). */
@Composable
internal fun WindowsPage(state: ConnectionState) {
    val context = LocalContext.current
    val installer by WindowsInstaller.state.collectAsState()
    LaunchedEffect(Unit) { WindowsInstaller.recall(context) }
    val host = when (state) {
        is ConnectionState.Advertising -> state.payload.host
        is ConnectionState.Connected -> state.payload.host
        else -> null
    }
    WindowsSteps(installer, host, get = { WindowsInstaller.get(context) }, delete = { WindowsInstaller.delete(context) })
}

@Composable
internal fun WindowsSteps(installer: State, host: String?, get: () -> Unit, delete: () -> Unit) {
    val colors = LocalColors.current
    val words = Modifier.padding(horizontal = Edge, vertical = 12.dp)
    Panel {
        Column(words, Arrangement.spacedBy(12.dp)) {
            Step(R.string.windows_step_get)
            when (installer) {
                is State.Ready -> Status(stringResource(R.string.windows_have, isolate(installer.offer.version)))
                is State.Getting -> Text(
                    installer.percent?.let { stringResource(R.string.windows_getting_percent, it) }
                        ?: stringResource(R.string.windows_getting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.ink2,
                )
                else -> {
                    if (installer is State.Failed) {
                        Status(
                            stringResource(if (installer.altered) R.string.windows_altered else R.string.windows_failed),
                            colors.bad,
                        )
                    }
                    SubtleButton(stringResource(R.string.windows_get), onClick = get)
                }
            }
        }
        if (installer !is State.Ready) return@Panel
        Line()
        Column(words, Arrangement.spacedBy(12.dp)) {
            Step(R.string.windows_step_open)
            if (host == null) {
                Status(stringResource(R.string.windows_share_first))
            } else {
                Text(
                    stringResource(R.string.windows_open),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.ink2,
                )
                // Typed by hand on the PC, so it is as large as it can be.
                Text(
                    isolate("http://$host:${PairingServer.DEFAULT_PORT}"),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    colors.ink,
                    style = technical(MaterialTheme.typography.titleMedium),
                )
            }
        }
        Line()
        Column(words) {
            Step(R.string.windows_step_run)
            Text(
                stringResource(R.string.windows_run),
                Modifier.padding(top = 8.dp),
                colors.ink2,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Column(Modifier.padding(horizontal = Edge), Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.windows_careful), style = MaterialTheme.typography.bodySmall, color = colors.ink2)
        if (installer is State.Ready) QuietAction(stringResource(R.string.windows_delete), Outdent, onClick = delete)
    }
}

@Composable
private fun Step(title: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = LocalColors.current.ink)
}

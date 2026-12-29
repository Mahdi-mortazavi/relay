package io.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.net.UsbLink
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.ui.theme.LocalColors

/**
 * The header, then what there is to know, then one place for the action that never moves
 * (DESIGN.md, Layout). The Span is drawn here once for every state, so that a change of state is
 * seen as one and the same arc changing.
 */
/** The main screen's column at its widest, in dp. */
internal const val HomeWidth = 440

@Composable
internal fun HomeScreen(
    state: ConnectionState,
    /** The next step, or null when there is none. See [HomeCard]. */
    card: HomeCard?,
    onCard: (HomeCard) -> Unit,
    onCloseCard: (HomeCard) -> Unit,
    update: String?,
    updating: Boolean,
    fullModeAvailable: Boolean,
    logs: List<LocalLog.Entry>,
    cable: UsbLink.Cable,
    telemetry: ConnectionRepository.LiveTelemetry,
    pages: Pages,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
) {
    // Resets whenever sharing stops: a new session starts with the code hidden.
    var showCode by rememberSaveable { mutableStateOf(false) }
    val connected = state is ConnectionState.Connected
    LaunchedEffect(connected) { if (!connected) showCode = false }
    val vpnHelp = @Composable {
        QuietAction(stringResource(R.string.vpn_help_open), Outdent.opens(pages, Page.VPN)) { pages.open(Page.VPN) }
    }
    val blockSaid = card == HomeCard.LOCKDOWN || card == HomeCard.VPN_BLOCKS
    val span = SpanState.of(state, telemetry)
    val moves = crowded()
    // A phone on its side has no height to spare for the header. The action stays under the thumb.
    val headerMoves = moves || LocalConfiguration.current.screenHeightDp < 480
    val action = @Composable { HomeAction(state, fullModeAvailable, onStart, onStop, onRetry, onOpenNetworkSettings) }
    Box(
        // enableEdgeToEdge() draws behind the system bars, so the content has to inset itself.
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = HomeWidth.dp).fillMaxSize()) {
            if (!headerMoves) Header(state, span, pages)
            val scroll = rememberScrollState()
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = maxHeight)) {
                    if (headerMoves) Header(state, span, pages)
                    if (card != null) {
                        NextStep(
                            card,
                            version = update.orEmpty(),
                            enabled = card != HomeCard.UPDATE || !updating,
                            onAction = { onCard(card) },
                            onClose = { onCloseCard(card) },
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
                            actionModifier = if (card.aboutVpn) Modifier.opens(pages, Page.VPN) else Modifier,
                        )
                    }
                    // What is left over goes above and below, so the Span and its words stay together.
                    Spacer(Modifier.weight(1f))
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                        Stage(span, low = blockSaid, lift = if (connected) 32.dp else 0.dp) { InsideTheSpan(state, telemetry, blockSaid) }
                        Spacer(Modifier.height(16.dp))
                        when (state) {
                            is ConnectionState.Idle -> {
                                Headline(stringResource(R.string.status_idle))
                                Lede(stringResource(if (fullModeAvailable) R.string.mode_full_desc else R.string.mode_full_unavailable))
                            }
                            // This can take several seconds while a link is still getting an address
                            // (LinkWait), and a word alone gives no reason.
                            is ConnectionState.Preparing -> {
                                Headline(stringResource(R.string.status_preparing))
                                Lede(stringResource(R.string.preparing_hint))
                            }
                            is ConnectionState.Advertising -> Waiting(
                                state,
                                overUsb = cable == UsbLink.Cable.Carrying,
                                telemetry = telemetry,
                                vpnHelp = vpnHelp,
                                blockSaid = blockSaid,
                            ) {
                                QuietAction(
                                    stringResource(R.string.windows_from_home), Outdent.opens(pages, Page.WINDOWS),
                                ) { pages.open(Page.WINDOWS) }
                            }
                            is ConnectionState.Connected -> Connected(
                                state,
                                overUsb = cable == UsbLink.Cable.Carrying || telemetry.pcOnCable,
                                telemetry = telemetry,
                                showCode = showCode,
                                onToggleCode = { showCode = !showCode },
                                changeLimit = {
                                    QuietAction(
                                        stringResource(R.string.connected_quota_action),
                                        Outdent.opens(pages, Page.LIMITS),
                                    ) { pages.open(Page.LIMITS) }
                                },
                                vpnHelp = vpnHelp,
                            )
                            is ConnectionState.Error -> Failure(state.code, logs, onRetry, onDismissError) {
                                QuietAction(
                                    stringResource(R.string.error_other_ways),
                                    Modifier.opens(pages, Page.CONNECTION),
                                ) { pages.open(Page.CONNECTION) }
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (moves) Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) { action() }
                }
            }
            if (!moves) {
                // The line says that something goes on under the action.
                val more = scroll.maxValue in 1 until Int.MAX_VALUE
                Box(Modifier.fillMaxWidth().height(1.dp).background(if (more) LocalColors.current.rule else Color.Transparent))
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp)) { action() }
            }
        }
    }
}

/** The one action of the screen: 56dp high, all the way across, and under the thumb. */
@Composable
private fun HomeAction(
    state: ConnectionState,
    fullModeAvailable: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
) {
    val wide = Modifier.fillMaxWidth().heightIn(min = 56.dp)
    when (state) {
        is ConnectionState.Idle -> PrimaryButton(stringResource(R.string.action_start), wide, fullModeAvailable, onStart)
        // Nothing to press yet, and its place is kept.
        is ConnectionState.Preparing -> Spacer(wide)
        is ConnectionState.Advertising, is ConnectionState.Connected ->
            SubtleButton(stringResource(R.string.action_stop), wide, onClick = onStop)
        is ConnectionState.Error ->
            if (state.code.fixedInSettings) {
                PrimaryButton(stringResource(R.string.error_action_network), wide, onClick = onOpenNetworkSettings)
            } else {
                PrimaryButton(stringResource(R.string.action_retry), wide, onClick = onRetry)
            }
    }
}

@Composable
private fun Header(state: ConnectionState, span: SpanState, pages: Pages) {
    val moves = crowded()
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = Edge, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleMedium,
                color = LocalColors.current.ink,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (!moves) StateWord(state, span)
            IconAction(R.drawable.ic_settings, stringResource(R.string.settings), Modifier.opens(pages, Page.SETTINGS)) {
                pages.open(Page.SETTINGS)
            }
        }
        if (moves) StateWord(state, span)
    }
}

/**
 * The state in one word, on every page, with the Span small beside it. The row is a polite live
 * region, so TalkBack announces each change without anyone having to go looking for it, and neither
 * colour nor shape is the only thing that says it (docs/ux-audit.md P-24/P-25).
 */
@Composable
internal fun StateWord(state: ConnectionState, span: SpanState) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SmallSpan(span)
        Text(
            // A PC that is connected and may not use the internet is not what "Connected" promises.
            text = stringResource(if (span == SpanState.FAILED) R.string.status_word_error else statusWord(state)),
            style = MaterialTheme.typography.labelSmall,
            color = LocalColors.current.muted,
        )
    }
}

/** The one word that names the state. */
private fun statusWord(state: ConnectionState): Int {
    val reconnecting = (state as? ConnectionState.Connected)?.reconnecting == true ||
        (state as? ConnectionState.Advertising)?.reconnecting == true
    return when {
        reconnecting -> R.string.status_word_reconnecting
        state is ConnectionState.Idle -> R.string.status_word_idle
        state is ConnectionState.Preparing -> R.string.status_word_starting
        state is ConnectionState.Advertising -> R.string.status_word_waiting
        state is ConnectionState.Connected -> R.string.status_word_connected
        else -> R.string.status_word_error
    }
}

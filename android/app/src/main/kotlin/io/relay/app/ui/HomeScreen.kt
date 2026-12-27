package io.relay.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.net.UsbLink
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.LocalLog
import io.relay.app.ui.theme.LocalGlass

@OptIn(ExperimentalAnimationApi::class)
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
    // Survives the crossfade between Connected and Reconnecting, and resets
    // whenever sharing stops: a new session starts with the code hidden.
    var showCode by rememberSaveable { mutableStateOf(false) }
    val connected = state is ConnectionState.Connected
    LaunchedEffect(connected) { if (!connected) showCode = false }
    val vpnHelp = @Composable {
        QuietAction(stringResource(R.string.vpn_help_open), Modifier.opens(pages, Page.VPN), align = TextAlign.Center) { pages.open(Page.VPN) }
    }
    val blockSaid = card == HomeCard.LOCKDOWN || card == HomeCard.VPN_BLOCKS
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxSize()
                // enableEdgeToEdge() draws behind the system bars, so the content has to
                // inset itself. Before the scroll, or it runs through the clock.
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Header(state, pages)
            Spacer(Modifier.height(16.dp))

            if (card != null) {
                NextStep(
                    card,
                    version = update.orEmpty(),
                    enabled = card != HomeCard.UPDATE || !updating,
                    onAction = { onCard(card) },
                    onClose = { onCloseCard(card) },
                    actionModifier = if (card.aboutVpn) Modifier.opens(pages, Page.VPN) else Modifier,
                )
                Spacer(Modifier.height(16.dp))
            }

            updateTransition(targetState = state, label = "state").Crossfade(
                animationSpec = if (reducedMotion()) snap() else tween(320),
                contentKey = { it.stateName },
            ) { current ->
                when (current) {
                    is ConnectionState.Idle -> IdlePanel(fullModeAvailable, onStart)
                    is ConnectionState.Preparing -> PreparingPanel()
                    is ConnectionState.Advertising ->
                        PairingPanel(
                            rememberQrText(current.payload), current.typedCode, current.shortCode,
                            subtitle = stringResource(
                                if (current.reconnecting) R.string.status_reconnecting
                                else R.string.status_waiting
                            ),
                            reconnecting = current.reconnecting,
                            traffic = null, onStop = onStop,
                            overUsb = cable == UsbLink.Cable.Carrying,
                            telemetry = telemetry,
                            vpnHelp = vpnHelp,
                            blockSaid = blockSaid,
                        )
                    is ConnectionState.Connected -> Column {
                        ConnectedPanel(
                            state = current,
                            overUsb = cable == UsbLink.Cable.Carrying || telemetry.pcOnCable,
                            telemetry = telemetry,
                            showCode = showCode,
                            onToggleCode = { showCode = !showCode },
                            onStop = onStop,
                            changeLimit = {
                                QuietAction(
                                    stringResource(R.string.connected_quota_action),
                                    Modifier.opens(pages, Page.LIMITS),
                                    align = TextAlign.Center,
                                ) { pages.open(Page.LIMITS) }
                            },
                        )
                        if (showCode) {
                            Spacer(Modifier.height(16.dp))
                            PairingPanel(
                                rememberQrText(current.payload), current.typedCode, current.shortCode,
                                subtitle = null,
                                reconnecting = current.reconnecting,
                                traffic = null, onStop = onStop,
                                telemetry = telemetry,
                                showStop = false,
                                vpnHelp = vpnHelp,
                                blockSaid = blockSaid,
                            )
                        }
                    }
                    is ConnectionState.Error ->
                        ErrorPanel(current.code, logs, onRetry, onDismissError, onOpenNetworkSettings) {
                            QuietAction(
                                stringResource(R.string.error_other_ways),
                                Modifier.opens(pages, Page.CONNECTION),
                                align = TextAlign.Center,
                            ) { pages.open(Page.CONNECTION) }
                        }
                }
            }
        }
    }
}

@Composable
private fun Header(state: ConnectionState, pages: Pages) {
    val glass = LocalGlass.current
    val moves = narrow()
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = glass.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (!moves) StateWord(state)
            IconAction(
                R.drawable.ic_settings,
                stringResource(R.string.settings),
                // The picture inside the 48dp lines up with the edge of the content.
                Modifier.offset(x = 12.dp).opens(pages, Page.SETTINGS),
            ) { pages.open(Page.SETTINGS) }
        }
        if (moves) StateWord(state)
    }
}

/**
 * The state in one word, on every page. The row is a polite live region, so TalkBack announces
 * each change without anyone having to go looking for it, and colour is not the only thing that
 * says it (docs/ux-audit.md P-24/P-25).
 */
@Composable
internal fun StateWord(state: ConnectionState) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusDot(state)
        Text(
            text = stringResource(statusWord(state)),
            style = MaterialTheme.typography.labelSmall,
            color = LocalGlass.current.textSecondary,
        )
    }
}

/** The one word that names the state, in the same order of precedence as the dot. */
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

@Composable
private fun StatusDot(state: ConnectionState) {
    val glass = LocalGlass.current
    val reconnecting = (state as? ConnectionState.Connected)?.reconnecting == true ||
        (state as? ConnectionState.Advertising)?.reconnecting == true
    val targetColor = when {
        reconnecting -> glass.warning
        state is ConnectionState.Idle -> glass.textTertiary
        state is ConnectionState.Preparing -> glass.warning
        state is ConnectionState.Advertising -> glass.accent
        state is ConnectionState.Connected -> glass.accent
        else -> glass.error
    }
    // Only run the pulse in the states that actually pulse. It used to be
    // started unconditionally, including in Idle and steady Connected where the
    // alpha it produced was discarded for a constant — an animation nobody can
    // see, invalidating a frame forever, for the life of the screen.
    val pulsing = !reducedMotion() && (
        reconnecting ||
            state is ConnectionState.Preparing ||
            state is ConnectionState.Advertising
        )
    val alpha = if (pulsing) {
        val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = InfiniteRepeatableSpec(tween(1200), RepeatMode.Reverse),
            label = "pulseAlpha",
        )
        pulse
    } else {
        1f
    }
    val color by animateColorAsState(targetColor, tween(300), label = "dotColor")
    Box(
        modifier = Modifier
            .size(10.dp)
            .alpha(alpha)
            .background(color, CircleShape),
    )
}

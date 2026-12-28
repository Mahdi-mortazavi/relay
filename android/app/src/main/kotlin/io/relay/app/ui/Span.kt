package io.relay.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.ErrorCode
import io.relay.app.core.PcPath
import io.relay.app.service.ConnectionRepository
import io.relay.app.ui.theme.LocalColors

/**
 * What the Span says (DESIGN.md, "The Span"): the launcher icon's arc, between the phone and the
 * PC. It is lit up to [to], and once more from [again], and the way itself is missing between [gap] and its mirror. All are parts of the arc's length.
 */
internal enum class SpanState(
    val to: Float = 0f,
    val again: Float = 1f,
    val gap: Float = 0.5f,
    val wall: Boolean = false,
) {
    OFF,
    READY(to = 0.5f),
    WORKING,
    LIVE(to = 1f),
    RECONNECTING(to = 0.36f, again = 0.64f),
    BLOCKED(to = 0.39f, gap = 0.39f, wall = true),
    FAILED(to = 0.39f, gap = 0.39f, wall = true),
    BROKEN(gap = 0.36f);

    companion object {
        /** Only what Relay knows: where a VPN *may* be in the way, the Span stays ready. */
        fun of(state: ConnectionState, telemetry: ConnectionRepository.LiveTelemetry): SpanState = when (state) {
            is ConnectionState.Idle -> OFF
            is ConnectionState.Preparing -> WORKING
            is ConnectionState.Advertising -> when {
                state.reconnecting -> RECONNECTING
                telemetry.path == PcPath.NONE -> BLOCKED
                else -> READY
            }
            is ConnectionState.Connected -> when {
                state.reconnecting -> RECONNECTING
                // Relay itself stands in the way: the PC is offline.
                telemetry.quotaExceeded -> FAILED
                else -> LIVE
            }
            is ConnectionState.Error -> when (state.code) {
                // There is no network for a PC to come over.
                ErrorCode.HOTSPOT_OFF, ErrorCode.LINK_NEGOTIATING, ErrorCode.ONLY_MOBILE_DATA,
                ErrorCode.ONLY_VPN, ErrorCode.HOTSPOT_LOST -> BROKEN
                // Android, or another app, is in the way.
                ErrorCode.PORT_IN_USE, ErrorCode.SERVICE_FAILED, ErrorCode.WG_START_FAILED -> FAILED
            }
        }
    }
}

/** The icon's own path, `M29.5,67 C29.5,33 78.5,33 78.5,67`, in a box 320 wide. */
private const val BOX = 320f

private const val CHANGE_MS = 420
private const val CROSSING_MS = 1_600
private val decelerate = CubicBezierEasing(0f, 0f, 0.2f, 1f)

/**
 * The arc alone. It is decoration to a screen reader: the state word beside it says the same.
 * When the state changes it draws the difference, from where it is.
 */
@Composable
private fun Arc(
    state: SpanState,
    modifier: Modifier,
    /** How wide the band is, the line around an empty way, and the wall; [top] is the first thing drawn. */
    band: Float,
    line: Float,
    wall: Float,
    top: Float,
    gap: Float = state.gap,
) {
    val colors = LocalColors.current
    val still = reducedMotion()
    @Composable
    fun moved(target: Float) =
        animateFloatAsState(target, if (still) snap() else tween(CHANGE_MS, easing = decelerate), label = "span")
    val to by moved(if (state.wall) gap else state.to)
    val again by moved(state.again)
    val near by moved(gap)
    val height by moved(if (state.wall) 1f else 0f)
    val lit by animateColorAsState(
        when (state) {
            SpanState.LIVE -> colors.accent
            SpanState.RECONNECTING -> colors.warn
            else -> colors.ready
        },
        if (still) snap() else tween(CHANGE_MS, easing = decelerate),
        label = "spanColor",
    )
    // The wall keeps its colour while it leaves.
    var lastWall by remember { mutableStateOf(state) }
    if (state.wall && lastWall != state) lastWall = state
    val stands = if (lastWall == SpanState.FAILED) colors.bad else colors.warn
    // The one loop, and only while Relay is at work. Read while drawing, so a frame recomposes nothing.
    val crossing = when {
        state != SpanState.WORKING -> null
        // Standing still at the crown.
        still -> remember { mutableFloatStateOf(0.625f) }
        else -> rememberInfiniteTransition(label = "working").animateFloat(
            initialValue = 0f,
            targetValue = 1.25f,
            animationSpec = infiniteRepeatable(tween(CROSSING_MS, easing = LinearEasing)),
            label = "crossing",
        )
    }
    val measure = remember {
        PathMeasure().apply {
            setPath(Path().apply { moveTo(24f, 168f); cubicTo(24f, -20f, 296f, -20f, 296f, 168f) }, false)
        }
    }
    val mirrored = mirrored()
    Canvas(modifier) {
        val unit = size.width / BOX
        withTransform({
            if (mirrored) scale(-1f, 1f, center)
            scale(unit, unit, Offset.Zero)
            translate(top = -top)
        }) {
            fun piece(start: Float, end: Float, color: Color, width: Float = band) {
                if (end - start < 0.002f) return
                val part = Path()
                measure.getSegment(start * measure.length, end * measure.length, part, true)
                drawPath(part, color, style = Stroke(width, cap = StrokeCap.Round))
            }
            // A way that is there and carries nothing: a line around the ground itself.
            fun empty(start: Float, end: Float) {
                piece(start, end, colors.edge)
                piece(start, end, colors.ground, band - 2 * line)
            }
            if (to < 1f) {
                if (near > 0.499f) {
                    empty(0f, 1f)
                } else {
                    if (to < near) empty(0f, near)
                    empty(1f - near, 1f)
                }
            }
            piece(0f, to, lit)
            piece(again, 1f, lit)
            crossing?.value?.let { piece((it - 0.25f).coerceAtLeast(0f), it.coerceAtMost(1f), colors.accent) }
            if (height > 0f) {
                drawLine(stands, Offset(160f, 2f), Offset(160f, 2f + 50f * height), wall, StrokeCap.Round)
            }
        }
    }
}

/** The Span as it stands on the home screen, the phone under one foot and the PC under the other. */
@Composable
private fun Span(state: SpanState, width: Dp) {
    val colors = LocalColors.current
    val phone = state != SpanState.OFF && state != SpanState.WORKING && state != SpanState.BROKEN
    val pc = state == SpanState.LIVE || state == SpanState.RECONNECTING
    Column(Modifier.width(width)) {
        Arc(state, Modifier.fillMaxWidth().aspectRatio(BOX / 190f), band = 28f, line = 2f, wall = 12f, top = -4f)
        Row(
            // The middle of each picture is the middle of its foot.
            Modifier.fillMaxWidth().padding(start = width * (24f / BOX) - 12.dp, end = width * (24f / BOX) - 12.dp, top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(painterResource(R.drawable.ic_phone), null, tint = if (phone) colors.ink else colors.muted)
            Icon(painterResource(R.drawable.ic_pc), null, tint = if (pc) colors.ink else colors.muted)
        }
    }
}

/** The small one, beside the state word. Heavier, or it would be a hair. */
@Composable
internal fun SmallSpan(state: SpanState) = Arc(
    state, Modifier.size(width = 26.dp, height = 17.5.dp),
    band = 52f, line = 13f, wall = 40f, top = -20f,
    gap = if (state.wall) 0.34f else state.gap,
)

/** How wide the Span is on this screen: the content's width, up to the size it was drawn for. */
@Composable
internal fun spanWidth(low: Boolean): Dp = when {
    crowded() -> 200.dp
    else -> (LocalConfiguration.current.screenWidthDp.dp - 48.dp).coerceAtMost(if (low) 300.dp else 364.dp)
}

/** The Span with what stands inside it, which goes under it when the text is too large for that. */
@Composable
internal fun Stage(
    state: SpanState,
    /** Smaller, for under a notice. */
    low: Boolean = false,
    /** What is left under the text, down to the feet. */
    lift: Dp = 0.dp,
    inside: @Composable () -> Unit = {},
) {
    val width = spanWidth(low)
    if (crowded()) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Span(state, width)
            inside()
        }
    } else {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            Span(state, width)
            Box(Modifier.widthIn(max = width * 0.62f).padding(bottom = lift), contentAlignment = Alignment.BottomCenter) { inside() }
        }
    }
}

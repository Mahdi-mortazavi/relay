package io.relay.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter
import io.relay.app.R
import io.relay.app.ui.theme.LocalColors
import java.util.Locale

/**
 * Whether the person has turned animations off ("Remove animations").
 *
 * Read from the animator scale Android itself uses for that switch. Infinite
 * pulses are the motion most likely to bother someone who asked for none, so
 * they get an explicit branch rather than relying on a scale of zero to land
 * them on a sensible frame.
 */
@Composable
internal fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/** Keeps an embedded run (a name, an address, a number) from reordering its sentence. */
internal fun isolate(text: String): String = BidiFormatter.getInstance().unicodeWrap(text)

/** Whether the screen is read from right to left. */
@Composable
internal fun mirrored(): Boolean = LocalLayoutDirection.current == LayoutDirection.Rtl

/** The corners of a control. */
internal val Corner = 14.dp

/**
 * Something to press: its fill, the ring that a keyboard sees, and for a button the small dip
 * under the finger. The corners hold the ripple too.
 */
@Composable
internal fun Modifier.press(
    enabled: Boolean = true,
    label: String? = null,
    fill: Color = Color.Transparent,
    edge: Color = Color.Transparent,
    dips: Boolean = false,
    onClick: () -> Unit,
): Modifier {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val dip by animateFloatAsState(if (dips && pressed && !reducedMotion()) 0.98f else 1f, tween(120), label = "dip")
    val shape = RoundedCornerShape(Corner)
    return graphicsLayer { scaleX = dip; scaleY = dip }
        .ring(touch)
        .clip(shape)
        .background(fill)
        .border(1.dp, edge, shape)
        .clickable(touch, LocalIndication.current, enabled, label, Role.Button, onClick)
}

/** The accent around what has the keyboard's focus, outside of it, so that it shows on a filled button too. */
@Composable
internal fun Modifier.ring(touch: MutableInteractionSource, away: Dp = 3.dp, corner: Dp = Corner): Modifier {
    val focused by touch.collectIsFocusedAsState()
    if (!focused) return this
    val accent = LocalColors.current.accent
    return drawBehind {
        val out = away.toPx()
        drawRoundRect(
            accent,
            topLeft = Offset(-out, -out),
            size = Size(size.width + 2 * out, size.height + 2 * out),
            cornerRadius = CornerRadius(corner.toPx() + out),
            style = Stroke(2.dp.toPx()),
        )
    }
}

/**
 * A text-weight action: dismiss, show details, look again. In ink and not in the accent, so that
 * the one next step stays the only green thing to press. [expanded] is for one that folds
 * something open below it.
 */
@Composable
internal fun QuietAction(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    expanded: Boolean? = null,
    /** What a tap does, for a text that is not the name of an action. */
    clickLabel: String? = null,
    onClick: () -> Unit,
) {
    val colors = LocalColors.current
    Row(
        modifier = modifier
            .press(enabled, clickLabel, onClick = onClick)
            .then(if (expanded == null) Modifier else Modifier.folds(expanded, onClick))
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = if (enabled) colors.ink else colors.muted)
        if (expanded != null) FoldMark(expanded)
    }
}

/** Says "expanded" or "collapsed" to a screen reader, and lets it change that. */
internal fun Modifier.folds(expanded: Boolean, onClick: () -> Unit): Modifier = semantics {
    if (expanded) collapse { onClick(); true } else expand { onClick(); true }
}

/** Points down when there is more below, and up when a press puts it away. */
@Composable
internal fun FoldMark(expanded: Boolean) {
    // The picture itself is mirrored in Persian, and turning is not.
    val down = if (mirrored()) -90f else 90f
    Icon(
        painterResource(R.drawable.ic_chevron),
        contentDescription = null,
        tint = LocalColors.current.muted,
        modifier = Modifier.size(20.dp).rotate(if (expanded) -down else down),
    )
}

/** The one next step on a screen, and the only filled thing there (DESIGN.md, The One Next Step Rule). */
@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalColors.current
    // One that cannot be pressed is not a next step, so it does not look like one.
    val fill = if (enabled) colors.accent else colors.well
    Pressed(text, modifier, enabled, fill, fill, if (enabled) colors.accentInk else colors.muted, onClick)
}

@Composable
internal fun SubtleButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalColors.current
    Pressed(text, modifier, enabled, colors.panel, colors.edge, if (enabled) colors.ink else colors.muted, onClick)
}

@Composable
private fun Pressed(text: String, modifier: Modifier, enabled: Boolean, fill: Color, edge: Color, ink: Color, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .press(enabled, fill = fill, edge = edge, dips = true, onClick = onClick)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink, textAlign = TextAlign.Center)
    }
}

/** A byte count as a number in the reader's digits, and the unit it is in. */
internal fun amountOf(bytes: Long, locale: Locale): Pair<String, Int> = when {
    bytes >= 1_000_000_000 -> String.format(locale, "%.1f", bytes / 1e9) to R.string.traffic_gb
    bytes >= 1_000_000 -> String.format(locale, "%.1f", bytes / 1e6) to R.string.traffic_mb
    bytes >= 1_000 -> String.format(locale, "%.0f", bytes / 1e3) to R.string.traffic_kb
    else -> String.format(locale, "%d", bytes) to R.string.traffic_b
}

/**
 * A byte count in the reader's own language, digits too: it is something Relay measured. What
 * people compare or type (codes, addresses, ports, versions) stays in Latin digits.
 */
@Composable
internal fun formatBytes(bytes: Long): String {
    val (number, unit) = amountOf(bytes, LocalConfiguration.current.locales[0])
    return stringResource(unit, number)
}

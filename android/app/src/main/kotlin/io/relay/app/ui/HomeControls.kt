package io.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter
import io.relay.app.R
import io.relay.app.ui.theme.LocalGlass
import io.relay.app.ui.theme.glassPanel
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

/**
 * A text-weight action: dismiss, show details, look again. Secondary label
 * colour rather than the accent, so the screen's one accented thing stays the
 * one thing to do (DESIGN.md → One Accent Rule). [expanded] is for one that
 * folds something open below it.
 */
@Composable
internal fun QuietAction(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    expanded: Boolean? = null,
    /** What a tap does, for a text that is not the name of an action. */
    clickLabel: String? = null,
    /** Only shows once the text needs two lines. */
    align: TextAlign = TextAlign.Start,
    onClick: () -> Unit,
) {
    val glass = LocalGlass.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
            .then(if (expanded == null) Modifier else Modifier.folds(expanded, onClick))
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = glass.textSecondary, textAlign = align)
        if (expanded != null) FoldMark(expanded)
    }
}

/** Says "expanded" or "collapsed" to a screen reader, and lets it change that. */
internal fun Modifier.folds(expanded: Boolean, onClick: () -> Unit): Modifier = semantics {
    if (expanded) collapse { onClick(); true } else expand { onClick(); true }
}

/** Points down when open, and the way the reading goes when folded. */
@Composable
internal fun FoldMark(expanded: Boolean) {
    val down = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
    Icon(
        painterResource(R.drawable.ic_chevron),
        contentDescription = null,
        tint = LocalGlass.current.textTertiary,
        modifier = Modifier.size(20.dp).rotate(if (expanded) down else 0f),
    )
}

@Composable
internal fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val glass = LocalGlass.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (enabled) glass.accent else glass.accent.copy(alpha = 0.35f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(horizontal = 32.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) glass.onAccent else glass.onAccent.copy(alpha = 0.6f),
        )
    }
}

@Composable
internal fun SubtleButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val glass = LocalGlass.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .glassPanel(radius = 999.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = glass.textPrimary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * A byte count in the reader's own language.
 *
 * The units used to be Kotlin string literals — `"%.1f GB"` — so "GB", "MB",
 * "KB" and "B" were the four user-facing words in the app that had no Persian
 * and no way to get one: they never reached `strings.xml`, so the parity test
 * could not see them and a translator had nothing to translate. They are
 * parameterised resources now.
 *
 * The *number* is still formatted with [Locale.US] on purpose. It is set beside
 * an address and a port in a line that is already pinned LTR, and a decimal
 * separator that changes with the locale would put a Persian comma inside a run
 * of Latin digits.
 */
@Composable
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 ->
        stringResource(R.string.traffic_gb, String.format(Locale.US, "%.1f", bytes / 1e9))
    bytes >= 1_000_000 ->
        stringResource(R.string.traffic_mb, String.format(Locale.US, "%.1f", bytes / 1e6))
    bytes >= 1_000 ->
        stringResource(R.string.traffic_kb, String.format(Locale.US, "%.0f", bytes / 1e3))
    else -> stringResource(R.string.traffic_b, bytes.toString())
}

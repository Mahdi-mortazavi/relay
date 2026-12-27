package io.relay.app.ui.theme

import android.app.Activity
import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import io.relay.app.service.AppLanguage

/**
 * Liquid Glass tokens, mirrored from /shared/design-tokens.json (single source
 * of truth — change that file first). Dark-first, with a light glass set for
 * Phase 2 so the material works in both themes while keeping text legible over
 * translucency.
 */
data class GlassColors(
    val backgroundBase: Color,
    val backgroundGradientTop: Color,
    val backgroundGradientBottom: Color,
    val fill: Color,
    val fillRaised: Color,
    val stroke: Color,
    val strokeHighlight: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentPressed: Color,
    val accentSubtle: Color,
    val error: Color,
    val errorSubtle: Color,
    val warning: Color,
    val onAccent: Color,
    val isDark: Boolean,
) {
    val radiusSm = 12.dp
    val radiusMd = 16.dp
    val radiusLg = 24.dp
}

internal val DarkGlass = GlassColors(
    backgroundBase = Color(0xFF0A0C10),
    backgroundGradientTop = Color(0xFF12151C),
    backgroundGradientBottom = Color(0xFF08090C),
    fill = Color.White.copy(alpha = 0.06f),
    fillRaised = Color.White.copy(alpha = 0.09f),
    stroke = Color.White.copy(alpha = 0.12f),
    strokeHighlight = Color.White.copy(alpha = 0.22f),
    textPrimary = Color.White.copy(alpha = 0.96f),
    textSecondary = Color.White.copy(alpha = 0.62f),
    // ~3.4:1 at 0.38 over the dark glass; 0.60 reaches ~5.4:1.
    textTertiary = Color.White.copy(alpha = 0.60f),
    // #4ADFBF, not #45D6B8. The two coexisted: the token file and this theme
    // said #45D6B8 while the Windows client, the README badges, the cover art
    // and every download button shipped #4ADFBF -- so the value users have
    // actually seen for the life of the product was the one written down
    // nowhere authoritative. Resolved toward what shipped, in /shared first.
    accent = Color(0xFF4ADFBF),
    // Carried across by the same delta the old pair used (-18, -29, -28), so
    // pressed stays the same distance from rest rather than being re-picked.
    accentPressed = Color(0xFF38C2A3),
    accentSubtle = Color(0x294ADFBF),
    error = Color(0xFFF07A75),
    errorSubtle = Color(0x29F07A75),
    warning = Color(0xFFE0A458),
    onAccent = Color(0xFF0A0C10),
    isDark = true,
)

internal val LightGlass = GlassColors(
    backgroundBase = Color(0xFFEEF1F5),
    backgroundGradientTop = Color(0xFFF7F9FC),
    backgroundGradientBottom = Color(0xFFE4E8EE),
    fill = Color.White.copy(alpha = 0.55f),
    fillRaised = Color.White.copy(alpha = 0.72f),
    stroke = Color.Black.copy(alpha = 0.08f),
    strokeHighlight = Color.White.copy(alpha = 0.85f),
    textPrimary = Color(0xFF0C0E12).copy(alpha = 0.94f),
    textSecondary = Color(0xFF0C0E12).copy(alpha = 0.66f),
    // 0.36 alpha over the light glass panel composited to ~2.4:1 — below the
    // 4.5:1 AA floor for the 12sp labels this token carries (every caption,
    // hint and log line). 0.62 lands at ~5.0:1 and still reads as tertiary.
    textTertiary = Color(0xFF0C0E12).copy(alpha = 0.62f),
    // White on #17A98C is ~3.0:1 — the "Start Sharing" and "Try Again" labels
    // failed AA in light mode (the dark pairing is fine at ~10.6:1). Darkening
    // the accent to #0D7059 puts white at ~6.0:1, and the accent itself clears
    // 4.5:1 as text on the darkest light ground, while keeping the same hue.
    accent = Color(0xFF0D7059),
    accentPressed = Color(0xFF0A5A48),
    accentSubtle = Color(0x290D7059),
    error = Color(0xFFAD3833),
    errorSubtle = Color(0x29AD3833),
    warning = Color(0xFF8F5C0E),
    onAccent = Color(0xFFFFFFFF),
    isDark = false,
)

val LocalGlass = staticCompositionLocalOf { DarkGlass }

private val glassTypography = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, lineBreak = LineBreak.Heading),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, lineBreak = LineBreak.Heading),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),
    labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    // pairing codes
    headlineMedium = TextStyle(
        fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Medium, letterSpacing = 3.sp,
    ),
)

/** The typeface for Persian, which many phones have no good one for. Its licence lies beside it. */
internal const val PERSIAN_FONT = "fonts/Estedad[wght].ttf"

@Composable
private fun persianFamily(): FontFamily {
    val assets = LocalContext.current.assets
    return remember(assets) {
        // One file with every weight in it; these are the ones the styles above use.
        FontFamily(
            listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { weight ->
                Font(PERSIAN_FONT, assets, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
            },
        )
    }
}

/**
 * The same sizes for each language. The direction is said outright: left to itself, Compose takes it
 * from a line's first letter, and a Persian sentence that starts with a PC's name runs backwards.
 */
private fun typographyFor(rtl: Boolean, family: FontFamily?): Typography = with(glassTypography) {
    val direction = if (rtl) TextDirection.Rtl else TextDirection.Ltr
    fun TextStyle.set() = copy(textDirection = direction, fontFamily = family ?: fontFamily)
    Typography(
        displayLarge = displayLarge.set(),
        displayMedium = displayMedium.set(),
        displaySmall = displaySmall.set(),
        headlineLarge = headlineLarge.set(),
        headlineMedium = headlineMedium.set(),
        headlineSmall = headlineSmall.set(),
        titleLarge = titleLarge.set(),
        titleMedium = titleMedium.set(),
        titleSmall = titleSmall.set(),
        bodyLarge = bodyLarge.set(),
        bodyMedium = bodyMedium.set(),
        bodySmall = bodySmall.set(),
        labelLarge = labelLarge.set(),
        labelMedium = labelMedium.set(),
        labelSmall = labelSmall.set(),
    )
}

/** [themeMode] is "system" | "dark" | "light" (persisted in Settings). */
@Composable
fun RelayTheme(themeMode: String = "system", content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val glass = if (dark) DarkGlass else LightGlass

    // enableEdgeToEdge() resolves the system-bar icon colours once, from the
    // *system* uiMode. Relay lets the user override the theme independently, so
    // choosing Light under a dark system left white status-bar icons on a
    // near-white background: an invisible clock, battery and signal. Follow the
    // resolved theme instead.
    val view = LocalView.current
    if (!view.isInEditMode) {
        (view.context as? Activity)?.window?.let { window ->
            SideEffect {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }

    val colorScheme = if (dark) {
        darkColorScheme(
            primary = glass.accent,
            background = glass.backgroundBase,
            onBackground = glass.textPrimary,
            surface = glass.backgroundBase,
            onSurface = glass.textPrimary,
            error = glass.error,
        )
    } else {
        lightColorScheme(
            primary = glass.accent,
            background = glass.backgroundBase,
            onBackground = glass.textPrimary,
            surface = glass.backgroundBase,
            onSurface = glass.textPrimary,
            error = glass.error,
        )
    }
    val configuration = LocalConfiguration.current
    val rtl = configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    val family = if (configuration.locales[0].language == AppLanguage.PERSIAN) persianFamily() else null
    val typography = remember(rtl, family) { typographyFor(rtl, family) }
    CompositionLocalProvider(
        LocalGlass provides glass,
        // Before Android 13 Relay's language is not the window's, so the window cannot say it.
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
    }
}

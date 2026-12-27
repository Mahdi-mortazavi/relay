package io.relay.app.ui.theme

import android.app.Activity
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import io.relay.app.service.AppLanguage

/**
 * The colours of /shared/design-tokens.json, which is changed first (DesignTokensTest). DESIGN.md
 * says what each is for. All are opaque, so that a contrast ratio is true wherever it stands.
 */
data class RelayColors(
    val ground: Color,
    val panel: Color,
    val well: Color,
    val track: Color,
    val ink: Color,
    val ink2: Color,
    val muted: Color,
    val rule: Color,
    val edge: Color,
    val ready: Color,
    val accent: Color,
    val accentInk: Color,
    val warn: Color,
    val warnSoft: Color,
    val bad: Color,
    val code: Color,
    val codeInk: Color,
    val isDark: Boolean,
)

internal val DarkColors = RelayColors(
    ground = Color(0xFF091111),
    panel = Color(0xFF131D1C),
    well = Color(0xFF050909),
    track = Color(0xFF263332),
    ink = Color(0xFFEAF0EF),
    ink2 = Color(0xFFC0C9C9),
    muted = Color(0xFF9BA8A6),
    rule = Color(0xFF26302F),
    edge = Color(0xFF6A7876),
    ready = Color(0xFFC0C9C9),
    accent = Color(0xFF4ADFB0),
    accentInk = Color(0xFF05201B),
    warn = Color(0xFFEFB656),
    warnSoft = Color(0xFF31240E),
    bad = Color(0xFFF87D7C),
    code = Color(0xFFF6F9F9),
    codeInk = Color(0xFF091111),
    isDark = true,
)

internal val LightColors = RelayColors(
    ground = Color(0xFFEEF5F4),
    panel = Color(0xFFFAFDFD),
    well = Color(0xFFDFE8E8),
    track = Color(0xFFC9D8D6),
    ink = Color(0xFF101B1A),
    ink2 = Color(0xFF313D3C),
    muted = Color(0xFF4C5857),
    rule = Color(0xFFCFDAD9),
    edge = Color(0xFF768382),
    ready = Color(0xFF313D3C),
    accent = Color(0xFF0D7059),
    accentInk = Color(0xFFFAFDFD),
    warn = Color(0xFF8A5600),
    warnSoft = Color(0xFFF4E6CE),
    bad = Color(0xFFAC3031),
    code = Color(0xFFFAFDFD),
    codeInk = Color(0xFF101B1A),
    isDark = false,
)

val LocalColors = staticCompositionLocalOf { DarkColors }

private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

private fun title(size: Int, line: Int) = text(size, line, FontWeight.SemiBold).copy(lineBreak = LineBreak.Heading)

/** `typography.scale` of the token file, in the places Material has for it. */
private val scale = Typography(
    // The two digits, and the two digits under a notice.
    displayLarge = text(80, 80, FontWeight.SemiBold),
    displayMedium = text(40, 40, FontWeight.SemiBold),
    // A figure: how fast.
    displaySmall = text(40, 46, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum"),
    // The code of eight characters.
    headlineMedium = text(28, 36, FontWeight.Medium).copy(letterSpacing = 3.sp),
    // Material's own place for the name of a question.
    headlineSmall = title(19, 24),
    titleLarge = title(26, 33),
    titleMedium = title(19, 24),
    // The name of a row or an option.
    titleSmall = text(16, 24, FontWeight.SemiBold),
    bodyLarge = text(16, 24),
    bodyMedium = text(16, 24),
    bodySmall = text(14, 21),
    // What a button says.
    labelLarge = text(16, 24, FontWeight.SemiBold),
    labelMedium = text(14, 21, FontWeight.SemiBold),
    labelSmall = text(13, 20),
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
 * Persian needs taller lines, and its tabular digits stand so far apart that a number falls to pieces.
 */
private fun typographyFor(rtl: Boolean, persian: FontFamily?): Typography = with(scale) {
    val direction = if (rtl) TextDirection.Rtl else TextDirection.Ltr
    /** [line] is how tall a line is in Persian, for one em of text. Null where only digits stand. */
    fun TextStyle.set(line: Float?) = copy(
        textDirection = direction,
        fontFamily = persian ?: fontFamily,
        lineHeight = if (persian != null && line != null) fontSize * line else lineHeight,
        fontFeatureSettings = if (persian != null) null else fontFeatureSettings,
    )
    Typography(
        displayLarge = displayLarge.set(null),
        displayMedium = displayMedium.set(null),
        displaySmall = displaySmall.set(null),
        headlineLarge = headlineLarge.set(TITLE),
        headlineMedium = headlineMedium.set(null),
        headlineSmall = headlineSmall.set(TITLE),
        titleLarge = titleLarge.set(TITLE),
        titleMedium = titleMedium.set(TITLE),
        titleSmall = titleSmall.set(TEXT),
        bodyLarge = bodyLarge.set(TEXT),
        bodyMedium = bodyMedium.set(TEXT),
        bodySmall = bodySmall.set(TEXT),
        labelLarge = labelLarge.set(TEXT),
        labelMedium = labelMedium.set(TEXT),
        labelSmall = labelSmall.set(TEXT),
    )
}

private const val TITLE = 1.45f
private const val TEXT = 1.7f

/** The one ground everything stands on. */
@Composable
fun RelayGround(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(LocalColors.current.ground)) { content() }
}

/** [themeMode] is "system" | "dark" | "light" (persisted in Settings). */
@Composable
fun RelayTheme(themeMode: String = "system", content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val colors = if (dark) DarkColors else LightColors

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
            primary = colors.accent,
            onPrimary = colors.accentInk,
            background = colors.ground,
            onBackground = colors.ink,
            surface = colors.ground,
            onSurface = colors.ink,
            error = colors.bad,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.accentInk,
            background = colors.ground,
            onBackground = colors.ink,
            surface = colors.ground,
            onSurface = colors.ink,
            error = colors.bad,
        )
    }
    val configuration = LocalConfiguration.current
    val rtl = configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    val family = if (configuration.locales[0].language == AppLanguage.PERSIAN) persianFamily() else null
    val typography = remember(rtl, family) { typographyFor(rtl, family) }
    CompositionLocalProvider(
        LocalColors provides colors,
        // Before Android 13 Relay's language is not the window's, so the window cannot say it.
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
    }
}

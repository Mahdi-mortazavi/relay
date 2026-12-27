package io.relay.app

import io.relay.app.ui.theme.DarkColors
import io.relay.app.ui.theme.LightColors
import io.relay.app.ui.theme.RelayColors
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/**
 * The theme is the token file, and the token file is legible.
 *
 * DESIGN.md recorded the gap this closes: nothing asserted `/shared` against
 * either client, and the accent drifted to three values at once before anyone
 * noticed by reading. Two checks, both against `shared/design-tokens.json`:
 *
 * 1. every colour of the file is in the Compose theme, with the same value, and the theme
 *    has no colour of its own;
 * 2. every pair that is drawn clears WCAG AA: 4.5:1 for text, 3:1 for a shape that says
 *    something. The pairs are the table in DESIGN.md.
 */
class DesignTokensTest {

    private val tokens = SharedContracts.json("design-tokens.json").jsonObject
        .getValue("color").jsonObject

    @Test
    fun `the dark theme is the dark tokens`() = assertMatches("dark", DarkColors)

    @Test
    fun `the light theme is the light tokens`() = assertMatches("light", LightColors)

    @Test
    fun `every pair that is drawn can be read`() {
        val failures = mutableListOf<String>()
        for (theme in listOf("dark", "light")) {
            val t = tokens.getValue(theme).jsonObject
            fun hold(pairs: Map<String, String>, least: Double) = pairs.forEach { (front, grounds) ->
                for (ground in grounds.split(" ")) {
                    val ratio = contrast(parse(t.str(front)), parse(t.str(ground)))
                    if (ratio < least) failures += "$theme: $front on $ground = ${"%.2f".format(ratio)}:1"
                }
            }
            hold(TEXT, 4.5)
            hold(SHAPES, 3.0)
        }
        assertTrue("Too faint: " + failures.joinToString(), failures.isEmpty())
    }

    private fun assertMatches(theme: String, colors: RelayColors) {
        val t = tokens.getValue(theme).jsonObject
        val pairs = mapOf(
            "ground" to colors.ground,
            "panel" to colors.panel,
            "well" to colors.well,
            "track" to colors.track,
            "ink" to colors.ink,
            "ink2" to colors.ink2,
            "muted" to colors.muted,
            "rule" to colors.rule,
            "edge" to colors.edge,
            "ready" to colors.ready,
            "accent" to colors.accent,
            "accentInk" to colors.accentInk,
            "warn" to colors.warn,
            "warnSoft" to colors.warnSoft,
            "bad" to colors.bad,
            "code" to colors.code,
            "codeInk" to colors.codeInk,
        )
        assertEquals("the colours of the $theme theme", t.keys.filterNot { it.startsWith("$") }.toSet(), pairs.keys)
        assertTrue("A colour is see-through", pairs.values.all { it.alpha == 1f })
        val drift = pairs.mapNotNull { (name, actual) ->
            val want = parse(t.str(name))
            val got = Rgba(actual.red * 255.0, actual.green * 255.0, actual.blue * 255.0)
            val off = abs(want.r - got.r) > 1.01 || abs(want.g - got.g) > 1.01 ||
                abs(want.b - got.b) > 1.01
            if (off) "$theme.$name: token $want, theme $got" else null
        }
        assertTrue("Theme drifted from /shared:\n" + drift.joinToString("\n"), drift.isEmpty())
    }

    private data class Rgba(val r: Double, val g: Double, val b: Double)

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    private fun parse(text: String): Rgba {
        assertTrue("$text is not an opaque colour", Regex("#[0-9A-F]{6}").matches(text))
        val v = text.drop(1).toLong(16)
        return Rgba(((v shr 16) and 0xFF).toDouble(), ((v shr 8) and 0xFF).toDouble(), (v and 0xFF).toDouble())
    }

    private fun luminance(c: Rgba): Double {
        fun channel(v: Double): Double {
            val s = v / 255
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(c.r) + 0.7152 * channel(c.g) + 0.0722 * channel(c.b)
    }

    private fun contrast(a: Rgba, b: Rgba): Double {
        val (lo, hi) = listOf(luminance(a), luminance(b)).sorted()
        return (hi + 0.05) / (lo + 0.05)
    }

    private companion object {
        val TEXT = mapOf(
            "ink" to "ground panel well track warnSoft",
            "ink2" to "ground panel well",
            "muted" to "ground panel well",
            "accent" to "ground panel",
            "accentInk" to "accent",
            "warn" to "ground panel warnSoft",
            "bad" to "ground panel",
            "codeInk" to "code",
        )
        val SHAPES = mapOf(
            "edge" to "ground panel well warnSoft",
            "ready" to "ground",
            "accent" to "ground panel warnSoft",
            // The line around the chosen one of a few.
            "ink2" to "track",
        )
    }
}

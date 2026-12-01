package dev.tasky.android.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG AA for the main pairs of both color schemes: 4.5:1 for text, 3:1 for outlines. */
class ThemeContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun check(name: String, c: ColorScheme) {
        val text = listOf(
            "onBackground" to (c.onBackground to c.background),
            "onSurface" to (c.onSurface to c.surface),
            "onSurfaceVariant" to (c.onSurfaceVariant to c.surface),
            "onSurfaceVariant/surfaceContainer" to (c.onSurfaceVariant to c.surfaceContainer),
            "primary" to (c.primary to c.background),
            "onPrimary" to (c.onPrimary to c.primary),
            "onPrimaryContainer" to (c.onPrimaryContainer to c.primaryContainer),
            "secondary" to (c.secondary to c.background),
            "onSecondaryContainer" to (c.onSecondaryContainer to c.secondaryContainer),
            "tertiary" to (c.tertiary to c.background),
            "onTertiary" to (c.onTertiary to c.tertiary),
            "onTertiaryContainer" to (c.onTertiaryContainer to c.tertiaryContainer),
            "error" to (c.error to c.background),
            "onError" to (c.onError to c.error),
            "onErrorContainer" to (c.onErrorContainer to c.errorContainer),
        )
        text.forEach { (pair, colors) ->
            val r = ratio(colors.first, colors.second)
            assertTrue("$name $pair contrast $r < 4.5", r >= 4.5)
        }
        val outline = ratio(c.outline, c.background)
        assertTrue("$name outline contrast $outline < 3", outline >= 3.0)
    }

    @Test
    fun lightSchemeMeetsAa() = check("light", LightColors)

    @Test
    fun darkSchemeMeetsAa() = check("dark", DarkColors)
}

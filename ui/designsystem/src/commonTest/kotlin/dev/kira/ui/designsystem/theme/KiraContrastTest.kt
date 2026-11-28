package dev.kira.ui.designsystem.theme

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Token contrast (T-R1-UI-02 contrast unit tests; WCAG 2.x ratios). */
class KiraContrastTest {
    private fun assertContrast(palette: String, name: String, fg: Color, bg: Color, minimum: Double) {
        val ratio = KiraContrast.ratio(fg, bg)
        assertTrue(ratio >= minimum, "$palette $name contrast ${ratio.toString().take(5)} < $minimum")
    }

    @Test fun ratioMatchesKnownValues() {
        assertEquals(21.0, KiraContrast.ratio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, KiraContrast.ratio(Color(0xFF777777), Color(0xFF777777)), 0.0001)
        // #767676 on white is the classic 4.54:1 AA boundary.
        assertEquals(4.54, KiraContrast.ratio(Color(0xFF767676), Color.White), 0.01)
    }

    @Test fun bothPalettesMeetTheirTargets() {
        listOf("light" to KiraColors.Light, "dark" to KiraColors.Dark).forEach { (name, c) ->
            listOf(c.surface, c.surfaceVariant).forEach { bg ->
                assertContrast(name, "onSurface", c.onSurface, bg, 7.0)
                assertContrast(name, "onSurfaceVariant", c.onSurfaceVariant, bg, 4.5)
            }
            assertContrast(name, "onPrimary/primary", c.onPrimary, c.primary, 4.5)
            listOf("primary" to c.primary, "accent" to c.accent, "success" to c.success, "warning" to c.warning, "danger" to c.danger)
                .forEach { (role, color) -> assertContrast(name, role, color, c.surface, 4.5) }
            assertContrast(name, "outline", c.outline, c.surface, 3.0)
            // Destructive buttons draw surface-colored text on danger.
            assertContrast(name, "surface/danger", c.surface, c.danger, 4.5)
        }
    }
}

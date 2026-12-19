package dev.updraft.android

import androidx.compose.ui.graphics.Color
import dev.updraft.android.ui.colorSchemeFor
import dev.updraft.android.ui.contrastRatio
import dev.updraft.core.settings.THEMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private fun pairs(theme: String, dark: Boolean = false) = colorSchemeFor(theme, dark).let {
        listOf(
            "text on background" to (it.onBackground to it.background), "text on surface" to (it.onSurface to it.surface),
            "text on primary" to (it.onPrimary to it.primary), "text on secondary" to (it.onSecondary to it.secondary),
            "text on variant" to (it.onSurfaceVariant to it.surfaceVariant), "text on error" to (it.onError to it.error),
            "text on error container" to (it.onErrorContainer to it.errorContainer),
        )
    }

    @Test fun everyThemeMeetsWcagAaForText() {
        for (theme in THEMES) for (dark in listOf(false, true)) for ((name, p) in pairs(theme, dark)) {
            assertTrue("$theme/$dark $name = ${contrastRatio(p.first, p.second)}", contrastRatio(p.first, p.second) >= 4.5)
        }
    }

    @Test fun theContrastThemeMeetsAaaEverywhere() {
        for ((name, p) in pairs("contrast")) assertTrue("$name = ${contrastRatio(p.first, p.second)}", contrastRatio(p.first, p.second) >= 7.0)
    }

    @Test fun autoFollowsTheSystemAndTheOthersDoNot() {
        assertEquals(colorSchemeFor("dark", false), colorSchemeFor("auto", true))
        assertEquals(colorSchemeFor("light", true), colorSchemeFor("auto", false))
        assertEquals(colorSchemeFor("dark", false), colorSchemeFor("dark", true))
        assertEquals(colorSchemeFor("light", true), colorSchemeFor("light", false))
        assertNotEquals(colorSchemeFor("contrast", false), colorSchemeFor("dark", false))
        assertEquals(colorSchemeFor("auto", false), colorSchemeFor("nonsense", false))
    }

    @Test fun theContrastFunctionIsRight() {
        assertEquals(21.0, contrastRatio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, contrastRatio(Color.White, Color.White), 0.001)
    }
}

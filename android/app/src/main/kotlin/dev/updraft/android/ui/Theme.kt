package dev.updraft.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection

private val LightScheme = lightColorScheme(
    primary = Color(0xFF1B5E9E), onPrimary = Color(0xFFFFFFFF), secondary = Color(0xFF4A5B6B), onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF8FAFC), onBackground = Color(0xFF14181C), surface = Color(0xFFF8FAFC), onSurface = Color(0xFF14181C),
    surfaceVariant = Color(0xFFE3E9EF), onSurfaceVariant = Color(0xFF2F3A44), error = Color(0xFFB3261E), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF9CC9FF), onPrimary = Color(0xFF00315A), secondary = Color(0xFFB7C4D1), onSecondary = Color(0xFF22303C),
    background = Color(0xFF101418), onBackground = Color(0xFFE6EBF0), surface = Color(0xFF101418), onSurface = Color(0xFFE6EBF0),
    surfaceVariant = Color(0xFF2A333C), onSurfaceVariant = Color(0xFFC8D1DA), error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

/** The high-contrast theme: black, white and yellow, every text pair at 7:1 or better (WCAG AAA). */
private val ContrastScheme = darkColorScheme(
    primary = Color(0xFFFFEB3B), onPrimary = Color(0xFF000000), secondary = Color(0xFFFFFFFF), onSecondary = Color(0xFF000000),
    background = Color(0xFF000000), onBackground = Color(0xFFFFFFFF), surface = Color(0xFF000000), onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF1A1A1A), onSurfaceVariant = Color(0xFFFFFFFF), error = Color(0xFFFF8A80), onError = Color(0xFF000000),
    errorContainer = Color(0xFF3B0000), onErrorContainer = Color(0xFFFFFFFF),
)

/** `auto` follows the system; `dark`, `light` and `contrast` do not. */
fun colorSchemeFor(theme: String, systemDark: Boolean): ColorScheme = when (theme) {
    "dark" -> DarkScheme
    "light" -> LightScheme
    "contrast" -> ContrastScheme
    else -> if (systemDark) DarkScheme else LightScheme
}

/** The WCAG contrast ratio of two colours (1 to 21). */
fun contrastRatio(a: Color, b: Color): Double {
    val la = a.luminance().toDouble() + 0.05
    val lb = b.luminance().toDouble() + 0.05
    return if (la > lb) la / lb else lb / la
}

@Composable
fun UpdraftTheme(theme: String, rtl: Boolean, content: @Composable () -> Unit) {
    val scheme = colorSchemeFor(theme, isSystemInDarkTheme())
    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

package ledge.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

/** The colours of Ledge on Windows: neutral, with one blue. */
class Look(
    val dark: Boolean,
    val accent: Color,
    val text: Color,
    val dim: Color,
    val faint: Color,
    val window: Color,
    val glow: List<Color>,
    val card: Color,
    val edge: Color,
    val select: Color,
    val menu: Color,
    val line: Color,
    val danger: Color,
    /** Tint over the blurred files behind a bar. */
    val glass: Color,
)

private val Dark = Look(
    dark = true,
    accent = Color(0xff62a6ff),
    text = Color(0xfff2f3f5),
    dim = Color(0xffb4b8c0),
    faint = Color(0xff8b909a),
    window = Color(0xff17181b),
    glow = listOf(Color(0x2bb4b9c2), Color(0x218a8f99)),
    card = Color(0x0fffffff),
    edge = Color(0x1fffffff),
    select = Color(0x2e62a6ff),
    menu = Color(0xff26282c),
    line = Color(0x14ffffff),
    danger = Color(0xffff8792),
    glass = Color(0xb81d1e22),
)

private val Light = Look(
    dark = false,
    accent = Color(0xff1565d8),
    text = Color(0xff1b1c1f),
    dim = Color(0xff54585f),
    faint = Color(0xff6b7079),
    window = Color(0xffeceef1),
    glow = listOf(Color(0xccffffff), Color(0x99ffffff)),
    card = Color(0xb3ffffff),
    edge = Color(0x17000000),
    select = Color(0x211565d8),
    menu = Color(0xffffffff),
    line = Color(0x14000000),
    danger = Color(0xffb3202f),
    glass = Color(0xb8f7f8fa),
)

private val Current = staticCompositionLocalOf { Light }
val look: Look @Composable get() = Current.current

@Composable
fun LedgeTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val l = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val colors = base.copy(
        primary = l.accent,
        onPrimary = if (dark) Color(0xff0b1a2c) else Color.White,
        background = l.window,
        onBackground = l.text,
        surface = l.menu,
        onSurface = l.text,
        onSurfaceVariant = l.dim,
        surfaceContainerLowest = l.menu,
        surfaceContainerLow = l.menu,
        surfaceContainer = l.menu,
        surfaceContainerHigh = l.menu,
        surfaceContainerHighest = if (dark) Color(0xff393c42) else Color(0xffdfe2e7),
        outline = l.faint,
        outlineVariant = l.line,
        error = l.danger,
        secondaryContainer = l.select,
        onSecondaryContainer = l.text,
    )
    CompositionLocalProvider(Current provides l) {
        val plain = Typography()
        val type = plain.copy(
            bodyLarge = plain.bodyLarge.copy(letterSpacing = 0.sp),
            bodyMedium = plain.bodyMedium.copy(letterSpacing = 0.sp),
            labelLarge = plain.labelLarge.copy(letterSpacing = 0.sp),
        )
        MaterialTheme(colors, typography = type, content = content)
    }
}

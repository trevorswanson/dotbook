package dotbook.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dotbook.app.R

val LocalPalette = staticCompositionLocalOf { LightPalette }
val palette
    @Composable get() = LocalPalette.current

@OptIn(ExperimentalTextApi::class)
private val family =
    FontFamily(
        listOf(400, 600, 650, 700).map {
            Font(
                R.font.atkinson_hyperlegible_next,
                FontWeight(it),
                variationSettings = FontVariation.Settings(FontVariation.weight(it)),
            )
        }
    )

private fun TypeToken.style() =
    TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight))

object Type {
    val display = TypeTokens.display.style()
    val title = TypeTokens.title.style()
    val body = TypeTokens.body.style()
    val strong = TypeTokens.strong.style()
    val small = TypeTokens.small.style()
}

@Composable
fun DotbookTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) DarkPalette else LightPalette
    // Material is only used for sheets and pickers. This gives them the same colors and type.
    val scheme =
        (if (dark) darkColorScheme() else lightColorScheme()).copy(
            primary = p.pen,
            onPrimary = p.onPen,
            primaryContainer = p.penSoft,
            onPrimaryContainer = p.ink,
            secondaryContainer = p.penSoft,
            onSecondaryContainer = p.ink,
            tertiaryContainer = p.penSoft,
            onTertiaryContainer = p.ink,
            background = p.page,
            onBackground = p.ink,
            surface = p.sheet,
            onSurface = p.ink,
            surfaceVariant = p.page,
            onSurfaceVariant = p.ink2,
            surfaceContainerLow = p.sheet,
            surfaceContainer = p.sheet,
            surfaceContainerHigh = p.sheet,
            surfaceContainerHighest = p.page,
            outline = p.line,
            outlineVariant = p.line,
            error = p.red,
        )
    val type =
        Typography(
            headlineLarge = Type.display,
            headlineMedium = Type.display,
            titleLarge = Type.title,
            titleMedium = Type.title,
            titleSmall = Type.strong,
            bodyLarge = Type.body,
            bodyMedium = Type.body,
            bodySmall = Type.small,
            labelLarge = Type.strong,
            labelMedium = Type.small,
            labelSmall = Type.small,
        )
    MaterialTheme(scheme, typography = type) {
        CompositionLocalProvider(LocalPalette provides p, LocalContentColor provides p.ink, content = content)
    }
}

/** The dot grid every page is drawn on. */
@Composable
fun Modifier.paper(): Modifier {
    val p = palette
    return drawBehind {
        drawRect(p.page)
        val step = Size.grid.toPx()
        val r = 1.1.dp.toPx()
        var y = step / 2
        while (y < size.height) {
            var x = step / 2
            while (x < size.width) {
                drawCircle(p.dot, r, Offset(x, y))
                x += step
            }
            y += step
        }
    }
}

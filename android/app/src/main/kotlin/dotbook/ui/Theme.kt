package dotbook.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import dotbook.app.Look
import dotbook.app.R
import dotbook.app.TextSize
import dotbook.app.Theme
import kotlin.math.roundToInt

val LocalPalette = staticCompositionLocalOf { LightPalette }
val LocalLook = staticCompositionLocalOf { Look() }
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

/** The five styles. A line of each is one row of the grid, or two. */
class Styles internal constructor(density: Density, step: Int, face: Typeface) {
    private val style = { t: TypeToken ->
        val px = with(density) { t.size.sp.toPx() }
        val line = t.rows * step
        val natural = Paint().apply { typeface = face }.apply { textSize = px }.fontMetricsInt
        // The font would like more than a row for the larger styles. Compose only gives them less when it may trim.
        val tight = natural.descent - natural.ascent > line
        TextStyle(
            fontFamily = family,
            fontSize = t.size.sp,
            // In ems, because Android scales large text less than small text. Rounded up to a whole pixel when drawn.
            lineHeight = ((line - .5f) / px).em,
            lineHeightStyle =
                LineHeightStyle(
                    LineHeightStyle.Alignment.Center,
                    if (tight) LineHeightStyle.Trim.Both else LineHeightStyle.Trim.None,
                    if (tight) LineHeightStyle.Mode.Tight else LineHeightStyle.Mode.Fixed,
                ),
            fontWeight = FontWeight(t.weight),
        )
    }
    val display = style(TypeTokens.display)
    val title = style(TypeTokens.title)
    val body = style(TypeTokens.body)
    val strong = style(TypeTokens.strong)
    val small = style(TypeTokens.small)
}

private val LocalStyles = staticCompositionLocalOf<Styles> { error("Only inside DotbookTheme") }
private val LocalGrid = staticCompositionLocalOf<Dp> { error("Only inside DotbookTheme") }

val Type: Styles
    @Composable get() = LocalStyles.current

object Size {
    /** The distance between two dots, and the height of a line of text. A whole and even number of pixels. */
    val grid: Dp
        @Composable get() = LocalGrid.current

    /** The least height of what can be pressed. */
    val row: Dp
        @Composable get() = grid * GridTokens.control

    /** The height of one of many: a bullet, a day, a habit. When compact, that is a single line. */
    val item: Dp
        @Composable get() = if (LocalLook.current.compact) grid else row

    /** Above and below the words of an [item]. */
    val pad: Dp
        @Composable get() = (item - grid) / 2

    val column: Dp
        @Composable get() = grid * GridTokens.column
}

@Composable
fun DotbookTheme(look: Look = Look(), content: @Composable () -> Unit) {
    val dark =
        when (look.theme) {
            Theme.auto -> isSystemInDarkTheme()
            Theme.light -> false
            Theme.dark -> true
        }
    val p = if (dark) DarkPalette else LightPalette
    // Android draws the clock and the battery for its own theme, which may not be the one picked here.
    LocalActivity.current?.window?.let { w ->
        SideEffect {
            WindowCompat.getInsetsController(w, w.decorView).run {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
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
    CompositionLocalProvider(LocalPalette provides p, LocalLook provides look) {
        TextScale {
            val type =
                Typography(
                    headlineLarge = Type.display.copy(lineHeight = 1.15.em),
                    headlineMedium = Type.display.copy(lineHeight = 1.15.em),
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
                CompositionLocalProvider(LocalContentColor provides p.ink, content = content)
            }
        }
    }
}

/**
 * Applies the text size from the settings, on top of Android's own, and measures the grid by it. A sheet is a window of
 * its own, which starts again from Android's.
 */
@Composable
fun TextScale(content: @Composable () -> Unit) {
    val size = LocalLook.current.size
    val density =
        if (size == TextSize.normal) LocalDensity.current
        else Density(LocalDensity.current.density, LocalConfiguration.current.fontScale * size.scale)
    val resources = LocalResources.current
    val face = remember(resources) { resources.getFont(R.font.atkinson_hyperlegible_next) }
    // Even, so that half a step is a whole number of pixels too.
    val step = with(density) { (GridTokens.size.sp.toPx() / 2).roundToInt() * 2 }
    CompositionLocalProvider(
        LocalDensity provides density,
        LocalGrid provides with(density) { step.toDp() },
        LocalStyles provides remember(density, step, face) { Styles(density, step, face) },
        content = content,
    )
}

@Composable
fun Modifier.paper(): Modifier {
    val p = palette
    return drawBehind { drawRect(p.page) }
}

/** The least room beside a page. */
private val MARGIN = 12.dp

/** How wide a page is in a window of [width] pixels: a whole number of steps. */
private fun Density.pageWidth(width: Int, step: Int) =
    ((width - 2 * MARGIN.roundToPx()) / step).coerceIn(1, GridTokens.column) * step

/** Places a page, or something as wide, between two columns of dots in the middle of the window. */
@Composable
fun Modifier.gridColumn(): Modifier {
    val grid = Size.grid
    return layout { page, room ->
        val width = pageWidth(room.maxWidth, grid.roundToPx())
        val placed = page.measure(room.copy(minWidth = width, maxWidth = width))
        layout(room.maxWidth, placed.height) { placed.place((room.maxWidth - width) / 2, 0) }
    }
}

/** The dots, which start in the corner of the [gridColumn] and go along with the [scroll]. */
@Composable
fun Modifier.dots(scroll: ScrollState? = null): Modifier {
    if (!LocalLook.current.dots) return this
    val color = palette.dot
    val grid = Size.grid
    return drawBehind {
        val step = grid.roundToPx()
        val width = size.width.toInt()
        val left = (width - pageWidth(width, step)) / 2 % step
        val r = 1.1.dp.toPx()
        for (y in (step - (scroll?.value ?: 0) % step) % step..size.height.toInt() step step) for (x in
            left..width step step) drawCircle(color, r, Offset(x.toFloat(), y.toFloat()))
    }
}

/** As wide as it wants to be, up to the next column of dots. */
@Composable
fun Modifier.wholeSteps(): Modifier {
    val grid = Size.grid
    return layout { it, room ->
        val step = grid.roundToPx()
        val wide = (it.maxIntrinsicWidth(room.maxHeight) + step - 1) / step * step
        val placed = it.measure(room.copy(minWidth = 0).constrain(Constraints.fixedWidth(wide)))
        layout(placed.width, placed.height) { placed.place(0, 0) }
    }
}

/** For something to press beside a title: it takes one row, and reaches half a row over the ones above and below. */
@Composable
fun Modifier.onOneRow(): Modifier {
    val grid = Size.grid
    return zIndex(1f).layout { it, room ->
        val placed = it.measure(room.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val step = grid.roundToPx()
        layout(placed.width, step) { placed.place(0, (step - placed.height) / 2) }
    }
}

/** Takes [by] off the height, above and below, without moving what is inside. For a border that would add to it. */
fun Modifier.tuck(by: Dp) = layout { it, room ->
    val cut = by.roundToPx()
    val placed = it.measure(room.offset(vertical = 2 * cut))
    layout(placed.width, placed.height - 2 * cut) { placed.place(0, -cut) }
}

/** Two side by side, each a whole number of steps wide with one or two between them, and equally tall. */
@Composable
fun Pairs(modifier: Modifier = Modifier, gap: Dp = Size.grid, content: @Composable () -> Unit) {
    val grid = Size.grid
    Layout(content, modifier.fillMaxWidth()) { all, room ->
        val step = grid.roundToPx()
        val width = (room.maxWidth / step - 1) / 2 * step
        val rows =
            all.chunked(2).map { row ->
                val height = row.maxOf { it.minIntrinsicHeight(width) }
                row.map { it.measure(Constraints.fixed(width, height)) }
            }
        layout(room.maxWidth, rows.sumOf { it[0].height } + gap.roundToPx() * (rows.size - 1).coerceAtLeast(0)) {
            var y = 0
            for (row in rows) {
                row.forEachIndexed { n, it -> it.place(if (n == 0) 0 else room.maxWidth - width, y) }
                y += row[0].height + gap.roundToPx()
            }
        }
    }
}

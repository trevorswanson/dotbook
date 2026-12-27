package dotbook.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import dotbook.ui.DarkPalette
import dotbook.ui.GridTokens
import dotbook.ui.LightPalette
import kotlin.math.roundToInt

/**
 * Lays a widget out in a [look], on the same grid as the app: a line of text fits between two rows of dots, and the
 * words start at a column. The list scrolls over the dots, which stay where they are.
 */
class WidgetStyle(private val context: Context, private val look: Look) {
    private val metrics = context.resources.displayMetrics
    private val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    private fun dp(n: Int) = (n * metrics.density).roundToInt()

    private fun sp(n: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, n * look.size.scale, metrics)

    private val step = (sp(GridTokens.size.toFloat()) / 2).roundToInt() * 2

    /** The height of the title, which is the same in the layout. */
    val head = dp(48)

    val halfStep = step / 2

    /** What is above the first entry. The title and the comfortable entries stand half a step off the dots. */
    val above = if (look.compact) halfStep else 0

    /** What is above and below every entry. */
    private val around = if (look.compact) 0 else halfStep

    /** null when the colors come from the resources, which follow the phone. */
    private val palette =
        when (look.theme) {
            Theme.auto -> null
            Theme.light -> LightPalette
            Theme.dark -> DarkPalette
        }

    private fun RemoteViews.pad(id: Int, start: Int, top: Int, end: Int, bottom: Int) =
        setViewPadding(id, if (rtl) end else start, top, if (rtl) start else end, bottom)

    /** The size of a text, and room above and below it, so that one line is as high as a step. */
    private fun RemoteViews.text(id: Int, size: Float, top: Int = 0, side: Int = 0) {
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, size * look.size.scale)
        val font = Paint().apply { textSize = sp(size) }.fontMetricsInt
        val left = maxOf(0, step - (font.descent - font.ascent))
        pad(id, side, top + left / 2, side, left - left / 2)
    }

    private fun RemoteViews.ink(color: Color, vararg ids: Int) = ids.forEach { setTextColor(it, color.toArgb()) }

    private fun RemoteViews.tint(color: Color, id: Int) = setInt(id, "setColorFilter", color.toArgb())

    /** Everything but the entries. [options] say how large the widget is. */
    fun page(day: String, date: String, options: Bundle): RemoteViews {
        val views = RemoteViews(context.packageName, if (palette == null) R.layout.today else R.layout.today_fixed)
        views.setTextViewText(R.id.day, day)
        views.setTextViewText(R.id.date, date)
        views.text(R.id.day, 19f)
        views.text(R.id.date, 14f)
        views.text(R.id.message, 16f, step / 2, dp(EDGE))
        views.setViewPadding(R.id.list, 0, above, 0, 0)
        views.paper(options, dp(EDGE))
        palette?.let {
            views.ink(it.ink, R.id.day)
            views.ink(it.ink2, R.id.date, R.id.message)
            views.tint(it.pen, R.id.add)
        }
        return views
    }

    /** The background, with the first column of dots at [edge]. */
    private fun RemoteViews.paper(options: Bundle, edge: Int) {
        setViewVisibility(R.id.dots, if (look.dots) View.VISIBLE else View.GONE)
        if (look.dots) setImageViewBitmap(R.id.dots, dots(options, edge))
        palette?.let {
            val back = if (look.theme == Theme.dark) R.drawable.widget_back_dark else R.drawable.widget_back_light
            setInt(R.id.back, "setBackgroundResource", back)
            tint(it.dot, R.id.dots)
        }
    }

    /**
     * How the habits share the width: boxes for so many [days], and the margin at both sides, in pixels. [words]: there
     * is room under a name for more than two numbers.
     */
    class Columns(val days: Int, val edge: Int, val words: Boolean)

    /**
     * A whole number of steps, with what is left in the margins. The boxes and the dots are both measured from the end,
     * so they fit even where a launcher is wrong about the size, or turns the widget on its side.
     */
    fun columns(options: Bundle): Columns {
        val width = dp(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH))
        if (width <= 0) return Columns(7, dp(EDGE), true)
        val steps = maxOf(0, width - 2 * dp(LEAST_EDGE)) / step
        val days = (steps - NAME).coerceIn(1, 7)
        return Columns(days, maxOf(dp(LEAST_EDGE), (width - steps * step) / 2), steps - days > NAME)
    }

    /** The habits widget, but for the letters of the days and the habits. */
    fun habits(columns: Columns, options: Bundle): RemoteViews {
        val views = RemoteViews(context.packageName, if (palette == null) R.layout.habits else R.layout.habits_fixed)
        views.text(R.id.title, 19f)
        views.text(R.id.message, 16f, halfStep, columns.edge)
        views.pad(R.id.head, columns.edge, 0, columns.edge, 0)
        views.setViewPadding(R.id.list, columns.edge, halfStep, columns.edge, 0)
        for (id in HabitsWidget.LETTERS + HabitsWidget.LETTERS_TODAY) {
            views.text(id, 14f)
            views.setInt(id, "setWidth", step)
        }
        views.paper(options, columns.edge)
        palette?.let {
            views.ink(it.ink, R.id.title)
            views.ink(it.ink2, R.id.message, *HabitsWidget.LETTERS.toIntArray())
            views.ink(it.pen, *HabitsWidget.LETTERS_TODAY.toIntArray())
        }
        return views
    }

    /** A habit with nothing in it yet: the name and the count on two rows, or only the name when compact. */
    fun habit(): RemoteViews {
        val views =
            RemoteViews(context.packageName, if (palette == null) R.layout.habits_row else R.layout.habits_row_fixed)
        views.text(R.id.text, 16f)
        views.text(R.id.count, 14f)
        views.setViewVisibility(R.id.count, if (look.compact) View.GONE else View.VISIBLE)
        palette?.let {
            views.ink(it.ink, R.id.text)
            views.ink(it.ink2, R.id.count)
        }
        return views
    }

    /** One step in size. It takes a press on the row under it too, unless compact. [ahead]: the day is yet to come. */
    fun box(views: RemoteViews, id: Int, on: Boolean, ahead: Boolean) {
        val under = if (look.compact) 0 else step
        views.setInt(id, "setMaxWidth", step)
        views.setInt(id, "setMaxHeight", step + under)
        views.setViewPadding(id, 0, 0, 0, under)
        views.setImageViewResource(id, if (on) R.drawable.box_done else R.drawable.box)
        views.setInt(id, "setImageAlpha", if (on) 255 else if (ahead) 60 else 170)
        palette?.let { views.tint(if (on) it.pen else it.ink2, id) }
    }

    /** An entry with nothing in it yet, but for the color of its bullet. [signs]: how many stand beside the bullet. */
    fun row(signs: Int, done: Boolean): RemoteViews {
        val views =
            RemoteViews(context.packageName, if (palette == null) R.layout.today_row else R.layout.today_row_fixed)
        val icon = minOf(dp(24), step)
        val right = (step - icon) / 2
        views.setInt(R.id.glyph, "setMaxWidth", dp(EDGE) + step)
        views.setInt(R.id.glyph, "setMaxHeight", around + step)
        views.pad(R.id.nested, step, 0, 0, 0)
        views.pad(R.id.glyph, dp(EDGE) + step - icon - right, around + right, right, right)
        views.pad(R.id.signs, dp(EDGE - 12), around + maxOf(0, step - signs * dp(12)) / 2, 0, 0)
        views.pad(R.id.words, 0, around, dp(EDGE), around)
        for (id in listOf(R.id.text, R.id.text_done)) views.text(id, 16f)
        for (id in listOf(R.id.date, R.id.late)) views.text(id, 14f)
        palette?.let {
            views.ink(it.ink, R.id.text)
            views.ink(it.ink2, R.id.text_done, R.id.date)
            views.ink(it.red, R.id.late)
            views.tint(if (done) it.ink2 else it.ink, R.id.glyph)
            views.tint(it.red, R.id.star)
            views.tint(it.pen, R.id.idea)
        }
        return views
    }

    /** Only their shape. The view gives them their color, so that it can follow the phone. */
    private fun dots(options: Bundle, edge: Int): Bitmap {
        // Upright it is narrower and on its side lower, so this is enough for both. Without a size it is the screen's.
        val most = maxOf(metrics.widthPixels, metrics.heightPixels)
        fun size(key: String, screen: Int) = options.getInt(key).let { if (it > 0) minOf(dp(it), most) else screen }
        val width = size(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, metrics.widthPixels)
        val height = size(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, metrics.heightPixels)
        val bitmap = createBitmap(width, height, Bitmap.Config.ALPHA_8)
        bitmap.density = metrics.densityDpi
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = 1.1f * metrics.density
        for (y in (head + step / 2) % step until height step step) for (x in edge until width step step) canvas
            .drawCircle(x.toFloat(), y.toFloat(), r, paint)
        return bitmap
    }

    private companion object {
        /** From the side to the first column of dots, in dp. */
        const val EDGE = 16

        /** The habits widget has to give its boxes room, so its margins may be smaller. */
        const val LEAST_EDGE = 12

        /** The least room for a habit's name, in steps. */
        const val NAME = 4
    }
}

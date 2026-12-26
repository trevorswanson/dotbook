package dotbook

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.github.takahirom.roborazzi.captureRoboImage
import dotbook.app.LogWidget
import dotbook.app.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowViewGroup

/** Robolectric's own stand-in doesn't pick by size, so this one leaves Android's code as it is. */
@Implements(AppWidgetHostView::class) class RealHost : ShadowViewGroup()

/** What the widget shows at each width, before and after Android 12 began to pick by size itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    application = Application::class,
    shadows = [RealHost::class],
    sdk = [30, 36],
    qualifiers = "w411dp-h891dp-420dpi",
)
class WidgetTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val density = activity.resources.displayMetrics.density

    /** The widget as a launcher shows it, in dp. */
    private fun at(width: Int, height: Int = 90): View {
        val options = Bundle()
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        val views = LogWidget.views(activity, options)
        val home = FrameLayout(activity)
        home.setBackgroundColor(Color.rgb(0x7A, 0x8C, 0x80)) // a wallpaper
        val widget =
            if (Build.VERSION.SDK_INT < 31) views.apply(activity, home)
            else AppWidgetHostView(activity).also { it.updateAppWidget(views) }
        home.addView(widget, (width * density).toInt(), (height * density).toInt())
        activity.setContentView(home)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks() // until it is laid out
        return widget // and not home, because the host keeps the ids inside it to itself
    }

    private fun label(width: Int) = at(width).findViewById<TextView>(R.id.label)?.text?.toString()

    @Test
    fun theLabelTakesWhatFits() {
        assertNull("only the icon in one cell", label(60))
        assertNull(label(100))
        assertEquals("Log", label(130))
        assertEquals("Log a bullet", label(200))
        assertEquals("Log a bullet", label(380))
    }

    @Test
    fun theLabelIsNeverCutOff() {
        for (width in listOf(110, 176)) {
            val text = at(width).findViewById<TextView>(R.id.label)
            assertEquals("at $width", 0, text.layout.getEllipsisCount(0))
        }
    }

    @Test
    fun aTapOpensTheCaptureBarAndHasAName() {
        for (width in listOf(60, 130, 380)) {
            val widget = at(width).findViewById<View>(R.id.widget)
            assertTrue("at $width", widget.hasOnClickListeners())
            assertEquals("Log a bullet", widget.contentDescription)
        }
    }

    @Test @Config(sdk = [36]) fun pictures() = pictures("light")

    @Test @Config(sdk = [36], qualifiers = "+night") fun picturesInTheDark() = pictures("dark")

    private fun pictures(mode: String) {
        for (width in listOf(76, 160, 380)) at(width)
            .rootView
            .captureRoboImage("../../screenshots/android-$mode-widget-$width.png")
    }
}

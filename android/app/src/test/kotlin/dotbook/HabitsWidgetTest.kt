package dotbook

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.github.takahirom.roborazzi.captureRoboImage
import dotbook.app.App
import dotbook.app.HabitsWidget
import dotbook.app.Look
import dotbook.app.R
import dotbook.app.Session
import dotbook.app.TextSize
import dotbook.app.Theme
import dotbook.app.WidgetLookActivity
import dotbook.core.*
import dotbook.ui.DarkPalette
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the home screen shows of the habits, and what pressing it does. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w411dp-h891dp-420dpi")
class HabitsWidgetTest {
    private val app
        get() = RuntimeEnvironment.getApplication()

    private val today = Demo.TODAY // a Wednesday
    private lateinit var journal: Journal
    private lateinit var session: Session

    @Before
    fun start() {
        if (!androidx.work.WorkManager.isInitialized())
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        var n = 0 // so that habits added in the same millisecond still have an order
        journal = Journal(Store(Clock("test"), MemoryDisk())) { System.currentTimeMillis() + n++ }
        session = Session(app).also { it.useForTest(journal, today) }
    }

    private fun rows() = HabitsWidget.rows(journal, today)

    /** Draws the widget as a launcher would, [width] by [height] dp. */
    private fun shown(width: Int = 360, height: Int = 260, hasJournal: Boolean = true, look: Look = Look()): View {
        val options = Bundle()
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
        val rows = if (hasJournal) rows() else emptyList()
        val views = HabitsWidget.views(app, 1, today, journal.firstWeekday, rows, hasJournal, look, options)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val home = AppWidgetHostView(activity) // lists are only for one of these
        home.setBackgroundColor(0xFF7A8CA3.toInt())
        home.addView(views.apply(activity, home))
        val d = app.resources.displayMetrics.density
        home.setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        activity.setContentView(home, ViewGroup.LayoutParams(((width + 24) * d).toInt(), ((height + 24) * d).toInt()))
        shadowOf(Looper.getMainLooper()).idle()
        return home
    }

    private fun words(v: View): List<String> =
        when {
            v.visibility != View.VISIBLE -> emptyList()
            v is TextView -> listOf(v.text.toString())
            v is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
            else -> emptyList()
        }

    private fun boxes(row: View) =
        HabitsWidget.BOXES.map { row.findViewById<View>(it) }.filter { it.visibility == View.VISIBLE }

    private fun x(v: View) = IntArray(2).also(v::getLocationInWindow)[0]

    @Test
    fun theWeekOrTheLastDaysThatFit() {
        assertEquals("2027-03-08", HabitsWidget.days(today, 1, 7).first())
        assertEquals("the week starts where the journal says", "2027-03-07", HabitsWidget.days(today, 0, 7).first())
        assertEquals(listOf("2027-03-09", today), HabitsWidget.days(today, 1, 2))
        assertEquals(listOf(today), HabitsWidget.days(today, 1, 1))
    }

    @Test
    fun countsOnlyThisWeek() {
        val id = journal.addHabit("Read", 5)
        for (day in listOf("2027-03-06", "2027-03-08", today)) journal.tick(id, day, true)
        val row = rows().single()
        assertEquals(2, row.week)
        assertTrue("a narrow widget shows days of the week before", "2027-03-06" in row.ticked)
        journal.changeHabit(id, "archived" to true)
        assertEquals(0, rows().size)
    }

    @Test
    fun aBoxForEachDay() {
        Demo.fill(journal)
        val v = shown()
        val list = v.findViewById<ListView>(R.id.list)
        val row = list.getChildAt(0)
        assertTrue("Read" in words(row))
        assertTrue("2 of 7 this week" in words(row))
        assertEquals(
            listOf(
                "Read, Mon, Mar 8, done",
                "Read, Yesterday, not done",
                "Read, Today, done",
                "Read, Tomorrow",
                "Read, Fri, Mar 12",
                "Read, Sat, Mar 13",
                "Read, Sun, Mar 14",
            ),
            boxes(row).map { it.contentDescription },
        )
        val letter = v.findViewById<View>(R.id.day1)
        assertEquals("the letter stands over its box", x(letter), x(boxes(row)[0]))
        assertEquals(letter.width, boxes(row)[0].width)
    }

    @Test
    fun aNarrowOneShowsFewerDays() {
        Demo.fill(journal)
        for ((width, days) in listOf(293 to 7, 270 to 6, 180 to 2, 110 to 1)) {
            val row = shown(width).findViewById<ListView>(R.id.list).getChildAt(0)
            assertEquals("at $width", days, boxes(row).size)
            assertTrue("$width leaves room for the name", row.findViewById<View>(R.id.words).width > 0)
            assertTrue("$width leaves nothing cut off", "2 of 7" in words(row))
        }
    }

    @Test
    fun pressingTwiceIsNotUndoing() {
        val id = journal.addHabit("Read", 5)
        session.tickHabit(id, today, true)
        session.tickHabit(id, today, true)
        assertTrue(journal.ticked(id, today))
        session.tickHabit(id, today, false)
        assertFalse(journal.ticked(id, today))
    }

    @Test
    fun aStaleWidgetChangesNothing() {
        val gone = journal.addHabit("Read", 5)
        journal.changeHabit(gone, "archived" to true)
        for (id in listOf(gone, "nothing")) {
            session.tickHabit(id, today, true)
            assertFalse(journal.ticked(id, today))
        }
    }

    /** Android 8 is the oldest that runs the app, and allows a widget the least. */
    @Test
    @Config(sdk = [26, 36])
    fun theLauncherCanDrawIt() {
        journal.tick(journal.addHabit("Read", 5), today, true)
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(HabitsWidget::class.java, R.layout.habits)
        HabitsWidget.draw(app, session, today)
        assertTrue("Habits" in words(shadowOf(manager).getViewFor(id)))
        // The rows of a list are only drawn on a real home screen, but the example is made of the same ones.
        for (look in listOf(Look(), Look(Theme.dark, TextSize.large, compact = true))) {
            val into = android.widget.FrameLayout(app)
            HabitsWidget.example(into, look)
            assertTrue("Walk outside" in words(into))
        }
    }

    @Test
    fun nothingToShow() {
        assertTrue(words(shown()).any { it.startsWith("Track something") })
        assertTrue("Open Dotbook to see your habits." in words(shown(hasJournal = false)))
    }

    private fun picture(name: String, width: Int = 360, look: Look = Look()): View {
        Demo.fill(journal)
        val v = shown(width, look = look)
        assertEquals(3, v.findViewById<ListView>(R.id.list).childCount)
        v.captureRoboImage("../../screenshots/android-widget-habits-$name.png")
        return v
    }

    @Test
    fun light() {
        val list = picture("light").findViewById<ListView>(R.id.list)
        val step = 64 // 24 dp in pixels, made even
        for (n in 0 until list.childCount) assertEquals("two rows of the grid", 2 * step, list.getChildAt(n).height)
        assertEquals(step, boxes(list.getChildAt(0))[0].width)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-420dpi")
    fun dark() {
        picture("dark")
    }

    @Test
    fun narrow() {
        picture("narrow", 180)
    }

    @Test
    fun large() {
        picture("large", look = Look(size = TextSize.large))
    }

    @Test
    fun darkOnALightPhone() {
        val v = picture("compact-dark", look = Look(Theme.dark, TextSize.small, dots = false, compact = true))
        assertEquals(DarkPalette.ink.toArgb(), v.findViewById<TextView>(R.id.title).currentTextColor)
        assertEquals(View.GONE, v.findViewById<View>(R.id.dots).visibility)
    }

    /** What the widget picker shows, which has no code to lay it out. */
    @Test
    fun preview() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setContentView(R.layout.habits_preview)
        shadowOf(Looper.getMainLooper()).idle()
        activity.window.decorView.captureRoboImage("../../screenshots/android-widget-habits-preview.png")
    }

    @Test
    @Config(application = App::class)
    fun theLauncherOpensItsSettings() {
        val id = shadowOf(AppWidgetManager.getInstance(app)).createWidget(HabitsWidget::class.java, R.layout.habits)
        val intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        val settings = Robolectric.buildActivity(WidgetLookActivity::class.java, intent).setup().get()
        assertFalse(settings.isFinishing)
        shadowOf(Looper.getMainLooper()).idle()
        settings.window.decorView.captureRoboImage("../../screenshots/android-widget-habits-settings.png")
    }

    @Test
    fun theTitleOpensTheHabits() {
        assertTrue(HabitsWidget.opensHabits(HabitsWidget.open(app)))
        assertFalse(HabitsWidget.opensHabits(Intent()))
    }
}

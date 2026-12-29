package dotbook

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.github.takahirom.roborazzi.captureRoboImage
import dotbook.app.App
import dotbook.app.Look
import dotbook.app.R
import dotbook.app.Session
import dotbook.app.TextSize
import dotbook.app.Theme
import dotbook.app.TodayWidget
import dotbook.app.WidgetLookActivity
import dotbook.core.*
import dotbook.ui.DarkPalette
import dotbook.ui.LightPalette
import java.time.LocalDate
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

/** What the home screen shows of today, and what pressing it does. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w411dp-h891dp-420dpi")
class TodayWidgetTest {
    private val app
        get() = RuntimeEnvironment.getApplication()

    private val today = Demo.TODAY
    private lateinit var journal: Journal
    private lateinit var session: Session

    @Before
    fun start() {
        if (!androidx.work.WorkManager.isInitialized())
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        var n = 0 // so that entries written in the same millisecond still have an order
        journal = Journal(Store(Clock("test"), MemoryDisk())) { System.currentTimeMillis() + n++ }
        session = Session(app).also { it.useForTest(journal, today) }
    }

    private fun add(text: String, kind: Kind = Kind.task, log: String = "d/$today", vararg f: Pair<String, Any?>) =
        journal.add(Captured(text), kind, log, today).id.also { if (f.isNotEmpty()) journal.change(it, *f) }

    private fun rows() = TodayWidget.rows(journal, today, session::dayOf)

    private fun texts() = rows().map { it.item.text }

    /** Draws the widget as a launcher would. */
    private fun shown(hasJournal: Boolean = true, look: Look = Look()): View {
        val views = TodayWidget.views(app, 1, today, if (hasJournal) rows() else emptyList(), hasJournal, look)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val home = AppWidgetHostView(activity) // lists are only for one of these
        home.setBackgroundColor(0xFF7A8CA3.toInt())
        home.addView(views.apply(activity, home))
        val d = app.resources.displayMetrics.density
        home.setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        activity.setContentView(home, ViewGroup.LayoutParams((360 * d).toInt(), (380 * d).toInt()))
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

    @Test
    fun showsWhatTodayShows() {
        add("Written here")
        val late = add("Overdue", log = "c/kitchen", f = arrayOf("date" to "2027-03-08", "by" to true))
        add("Dated today", Kind.event, "c/kitchen", "date" to today, "time" to "15:00")
        add("Next week", log = "c/kitchen", f = arrayOf("date" to "2027-03-17"))
        val gone = add("Moved away")
        journal.move(gone, "m/2027-04", today)
        journal.setDropped(add("Dropped"), true)
        assertEquals(listOf("Overdue", "Dated today", "Written here"), texts())
        assertEquals(listOf("Due Mon, Mar 8", "3 PM", ""), rows().map { it.time })
        assertEquals(listOf(true, false, false), rows().map { it.late })
        assertEquals(late, rows()[0].item.id)
    }

    @Test
    fun aNestedEntryStandsUnderItsOwn() {
        val parent = add("Pack")
        journal.nest(add("Socks"), true)
        assertEquals(listOf(false, true), rows().map { it.nested })
        journal.setDropped(parent, true)
        assertEquals("without the one above, by itself", listOf(false), rows().map { it.nested })
    }

    @Test
    fun whatWasOverdueCanBeUntickedAgainToday() {
        val day = LocalDate.now().toString() // finishing is stamped with the real time
        val id = add("Overdue", log = "c/kitchen", f = arrayOf("date" to addDays(day, -2), "by" to true))
        fun rows(on: String = day) = TodayWidget.rows(journal, on, session::dayOf)
        session.setDone(id, true)
        assertEquals("not on the page in the app", 0, journal.dayPage(day, day).also.size)
        assertTrue(rows().single().done)
        assertFalse(rows().single().late)
        assertEquals("gone tomorrow", 0, rows(addDays(day, 1)).size)
        session.setDone(id, false)
        assertTrue(rows().single().late)
    }

    @Test
    fun pressingTwiceIsNotUndoing() {
        val id = add("Call")
        session.setDone(id, true)
        session.setDone(id, true)
        assertNotNull(journal.item(id)!!.done)
        session.setDone(id, false)
        assertNull(journal.item(id)!!.done)
    }

    @Test
    fun aStaleWidgetChangesNothing() {
        val event = add("Concert", Kind.event)
        val gone = add("Deleted")
        journal.remove(gone)
        for (id in listOf(event, gone, "nothing", "")) session.setDone(id, true)
        assertNull(journal.item(event)!!.done)
        assertNull(journal.item(gone))
        assertNull(journal.store.type("nothing"))
        assertNull(journal.store.type(""))
    }

    @Test
    fun nothingToShow() {
        assertTrue("Nothing yet." in words(shown()))
        assertTrue("Open Dotbook to see today." in words(shown(hasJournal = false)))
    }

    private fun picture(name: String, look: Look = Look()): View {
        Demo.fill(journal)
        val boxes = journal.addCollection("Errands")
        add("Return the library books", log = "c/$boxes", f = arrayOf("date" to "2027-03-08", "by" to true))
        val v = shown(look = look)
        val list = v.findViewById<ListView>(R.id.list)
        assertTrue("${list.childCount} of ${list.adapter?.count}", list.childCount > 3)
        assertTrue("Return the library books" in words(v))
        v.captureRoboImage("../../screenshots/android-widget-$name.png")
        return v
    }

    @Test
    fun light() {
        val v = picture("light")
        // As high as whole steps of the grid, or the entries under it would not fit between the dots.
        val step = 64 // 24 dp in pixels, made even
        val list = v.findViewById<ListView>(R.id.list)
        for (n in 0 until list.childCount - 1) assertEquals(0, list.getChildAt(n).height % step)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-420dpi")
    fun dark() {
        picture("dark")
    }

    /** What the widget picker shows, which has no code to lay it out. */
    @Test
    fun preview() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setContentView(R.layout.today_preview)
        shadowOf(Looper.getMainLooper()).idle()
        activity.window.decorView.captureRoboImage("../../screenshots/android-widget-preview.png")
    }

    private fun ink(v: View, id: Int) = v.findViewById<TextView>(id).currentTextColor

    @Test
    fun darkOnALightPhone() {
        val v = picture("compact-dark", Look(Theme.dark, TextSize.small, dots = false, compact = true))
        assertEquals(DarkPalette.ink.toArgb(), ink(v, R.id.day))
        assertEquals(View.GONE, v.findViewById<View>(R.id.dots).visibility)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-420dpi")
    fun lightOnADarkPhone() {
        val v = picture("large-light", Look(Theme.light, TextSize.large))
        assertEquals(LightPalette.ink.toArgb(), ink(v, R.id.day))
        assertEquals(View.VISIBLE, v.findViewById<View>(R.id.dots).visibility)
    }

    @Test
    fun eachWidgetHasItsOwnLook() {
        val app = Look(Theme.light, compact = true)
        val one = Look(Theme.dark, TextSize.large, dots = false)
        session.lookLike(app)
        session.widgetLooksLike(1, one)
        val again = Session(this.app)
        assertEquals(listOf(app, one, Look()), listOf(again.look, again.widgetLook(1), again.widgetLook(2)))
        session.widgetIsGone(1)
        assertEquals("Android may give its number to another one", Look(), session.widgetLook(1))
        assertEquals(app, Session(this.app).look)
    }

    /** Nothing but the settings of the widget that it was opened for. */
    @Test
    @Config(application = App::class)
    fun theLauncherOpensItsSettings() {
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(TodayWidget::class.java, R.layout.today)
        fun open(id: Int) =
            Robolectric.buildActivity(
                    WidgetLookActivity::class.java,
                    Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
                )
                .create()
                .get()
        assertTrue(open(id + 1).isFinishing)
        val settings = open(id)
        assertFalse(settings.isFinishing)
        assertEquals("going back still places it", Activity.RESULT_OK, shadowOf(settings).resultCode)
    }

    @Test
    fun placedOnAHomeScreen() {
        add("Call the bank")
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(TodayWidget::class.java, R.layout.today)
        assertTrue(id in manager.getAppWidgetIds(ComponentName(app, TodayWidget::class.java)))
        TodayWidget.draw(app, session, today)
        assertTrue("Wednesday" in words(shadowOf(manager).getViewFor(id)))
        val alarm = shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).nextScheduledAlarm!!
        assertEquals(
            "draws the next day by itself",
            addDays(LocalDate.now().toString(), 1),
            session.dayOf(alarm.triggerAtMs),
        )
    }

    @Test
    fun whatAPressMeans() {
        val open = TodayWidget.open(app, "abc")
        assertEquals("abc", TodayWidget.itemIn(open))
        assertNull(TodayWidget.doneIn(open))
        assertEquals(false, TodayWidget.doneIn(Intent().putExtra("done", false)))
        assertNull(TodayWidget.itemIn(Intent()))
    }
}

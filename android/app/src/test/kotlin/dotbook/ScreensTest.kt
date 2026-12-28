package dotbook

import android.app.Application
import android.appwidget.AppWidgetManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dotbook.app.Look
import dotbook.app.R
import dotbook.app.Session
import dotbook.app.SyncState
import dotbook.app.Theme
import dotbook.app.TodayWidget
import dotbook.app.WidgetLookActivity
import dotbook.core.*
import dotbook.ui.*
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w411dp-h891dp-420dpi")
class ScreensTest(private val mode: String) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun modes() = listOf("light", "dark")
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var session: Session
    private lateinit var journal: Journal

    private fun show(route: Route = Route.Day(null), today: String = Demo.TODAY, compact: Boolean = false) {
        journal = Journal(Store(Clock("test"), MemoryDisk())).also(Demo::fill)
        journal.store.receive(emptyList(), journal.store.outgoing(1000), Meta()) // as if it had synced
        session =
            Session(RuntimeEnvironment.getApplication()).also {
                it.useForTest(journal, today)
                it.account = Account("a1", "robin", true)
            }
        rule.setContent {
            DotbookTheme(Look(if (mode == "dark") Theme.dark else Theme.light, compact = compact)) {
                Box(Modifier.fillMaxSize().paper()) { Shell(session, journal, route) }
            }
        }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        captureScreenRoboImage("../../screenshots/android-$mode-$name.png")
    }

    @Test
    fun today() {
        show()
        shot("today")
    }

    @Test
    fun month() {
        show(Route.Month(null))
        shot("month")
        rule.onNodeWithText("Add a habit").performScrollTo()
        shot("habits")
    }

    @Test
    fun future() {
        show(Route.Future)
        shot("future")
    }

    @Test
    fun collections() {
        show(Route.Topics)
        shot("collections")
    }

    @Test
    fun collection() {
        show(Route.Topic("kitchen"))
        shot("collection")
    }

    @Test
    fun reviews() {
        show(Route.Reviews)
        shot("reviews")
    }

    @Test
    fun week() {
        show(Route.Review("w:2027-03-01"))
        shot("week")
    }

    @Test
    fun reviewed() {
        show(Route.Review("w:2027-02-22"))
        shot("reviewed")
    }

    @Test
    fun calendar() {
        show()
        rule.onNodeWithContentDescription("Calendar").performClick()
        shot("calendar")
    }

    @Test
    fun months() {
        show(Route.Month(null))
        rule.onNodeWithContentDescription("All months").performClick()
        shot("months")
    }

    @Test
    fun settings() {
        show(Route.Settings)
        shot("settings")
        rule.onNodeWithText("Sign out of this phone").performScrollTo()
        shot("settings-more")
    }

    /** Without a server there is nothing to say about one. */
    @Test
    fun settingsAlone() {
        show(Route.Settings)
        rule.runOnUiThread { session.useForTest(journal, Demo.TODAY, SyncState.alone) }
        rule.onNodeWithText("Off. Your journal is only on this phone.").assertExists()
        for (gone in listOf("Sync now", "Account", "Encryption", "Devices", "Sign out of this phone")) rule
            .onNodeWithText(gone)
            .assertDoesNotExist()
        shot("settings-alone")
        rule.onNodeWithText("Turn on").performClick()
        rule.onNodeWithText("Turn on sync").assertExists()
        rule.onNodeWithText("Use only this phone").assertDoesNotExist()
        shot("turn-on-sync")
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithText("Export").performScrollTo()
        shot("settings-backup")
        rule.onNodeWithText("Erase this journal").performScrollTo().performClick()
        rule.onNodeWithText("This phone has the only copy", substring = true).assertExists()
        shot("erase")
    }

    @Test
    fun deleteAccount() {
        show(Route.Settings)
        rule.onNodeWithText("your account can't be deleted", substring = true).assertExists()
        rule.runOnUiThread { session.account = Account("a2", "dana", false) }
        rule.onNodeWithText("Delete account").performScrollTo().performClick()
        shot("delete-account")
        rule.onNodeWithText("Erase it").performClick()
        rule.onNodeWithText("Nothing stays here.", substring = true).assertExists()
    }

    @Test
    fun aDeletedAccount() {
        session = Session(RuntimeEnvironment.getApplication()).also { it.today = Demo.TODAY }
        rule.setContent {
            DotbookTheme(Look(if (mode == "dark") Theme.dark else Theme.light)) {
                Box(Modifier.fillMaxSize().paper().padding(24.dp)) {
                    val until = java.time.LocalDate.parse(Demo.TODAY).plusDays(14)
                    val ms = until.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    Left(session, "", Leaving("a2", "x", ms), rememberTrying(), "", "Phone") {}
                }
            }
        }
        shot("deleted-account")
        rule.onNodeWithText("Erase it now").performClick()
        rule.onNodeWithText("can't be undone", substring = true).assertExists()
        shot("deleted-account-erase")
    }

    @Test
    fun settingsWithoutAWidget() {
        show(Route.Settings)
        rule.onNodeWithText("Change look").assertDoesNotExist()
    }

    @Test
    fun settingsWithAWidget() {
        shadowOf(AppWidgetManager.getInstance(RuntimeEnvironment.getApplication()))
            .createWidget(TodayWidget::class.java, R.layout.today)
        show(Route.Settings)
        rule.onNodeWithText("Change look").performScrollTo()
        shot("settings-widget")
        rule.onNodeWithText("Change look").performClick()
        val opened = shadowOf(rule.activity).nextStartedActivity
        assertEquals(WidgetLookActivity::class.java.name, opened.component!!.className)
        assertTrue(opened.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0) in TodayWidget.ids(rule.activity))
    }

    /** The widget has its own look, here the other one than the app's. */
    @Test
    fun widgetLook() {
        session = Session(RuntimeEnvironment.getApplication())
        session.lookLike(Look(if (mode == "dark") Theme.dark else Theme.light))
        rule.setContent { WidgetLook(session, 7, false) {} }
        shot("widget-look")
        rule.onNodeWithText(if (mode == "dark") "Light" else "Dark").performClick()
        rule.onNodeWithText("Compact").performClick()
        rule.onNodeWithText("Plain").performClick()
        shot("widget-look-changed")
        val theme = if (mode == "dark") Theme.light else Theme.dark
        assertEquals(Look(theme, dots = false, compact = true), session.widgetLook(7))
        assertEquals("not the app's", Look(session.look.theme), session.look)
    }

    /** The longest titles, on a narrow phone with larger text. */
    @Test
    @Config(qualifiers = "w360dp-h740dp-420dpi", fontScale = 1.15f)
    fun narrowDay() {
        show(Route.Day("2027-09-29"))
        shot("narrow-day")
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-420dpi", fontScale = 1.15f)
    fun narrowMonth() {
        show(Route.Month("2027-09"))
        shot("narrow-month")
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-420dpi", fontScale = 1.15f)
    fun narrowReview() {
        show(Route.Review("w:2027-02-22"))
        shot("narrow-review")
    }

    /** Where each of these is: lines of text between two rows of dots, and boxes from dot to dot. */
    private fun assertOnGrid(texts: List<String>, boxes: List<String>) {
        rule.waitForIdle()
        val density = rule.density
        val grid = with(density) { (24.sp.toPx() / 2).roundToInt() * 2 }
        val width = rule.onRoot().fetchSemanticsNode().size.width
        val margin = with(density) { 24.dp.roundToPx() }
        val left = (width - (width - margin) / grid * grid) / 2
        for ((what, isBox) in texts.map { it to false } + boxes.map { it to true }) {
            val nodes = rule.onAllNodes(hasText(what) or hasContentDescription(what), useUnmergedTree = !isBox)
            val node = nodes.fetchSemanticsNodes().first()
            val at = node.positionInRoot
            assertEquals("$what: top", 0, at.y.roundToInt() % grid)
            assertEquals("$what: height", 0, node.size.height % grid)
            if (!isBox) continue
            assertEquals("$what: left", 0, (at.x.roundToInt() - left) % grid)
            assertEquals("$what: width", 0, node.size.width % grid)
        }
    }

    private fun checkGrid(compact: Boolean = false) {
        show(compact = compact)
        assertOnGrid(
            listOf("Wednesday", "March 10", "Call the plumber about the sink", "Standup", "Pay the water bill"),
            listOf("Migrate", "Next day", "Calendar"),
        )
        // When compact, the box is drawn a little smaller than its two rows.
        if (!compact) assertOnGrid(listOf(), listOf("Read", "Walk outside"))
        rule.onNode(hasText("Future") and hasClickAction()).performClick()
        if (compact) shot("compact-future")
        assertOnGrid(listOf("April 2027", "School concert", "Thu, Apr 22, 6:30 PM", "June 2027"), listOf())
        rule.onNode(hasText("Collections") and hasClickAction()).performClick()
        if (compact) shot("compact-collections")
        assertOnGrid(listOf("Kitchen remodel"), listOf("Search", "New collection", "Add"))
        rule.onNode(hasText("Review") and hasClickAction()).performClick()
        assertOnGrid(listOf("2027"), listOf("Migrate", "Remind me"))
    }

    @Test fun onTheGrid() = checkGrid()

    @Test @Config(qualifiers = "w360dp-h740dp-440dpi", fontScale = 1.3f) fun onTheGridWithLargeText() = checkGrid()

    @Test @Config(qualifiers = "w393dp-h852dp-440dpi", fontScale = .85f) fun onTheGridWithSmallText() = checkGrid()

    @Test fun compactIsOnTheGrid() = checkGrid(compact = true)

    @Test
    @Config(qualifiers = "w360dp-h740dp-440dpi", fontScale = 1.3f)
    fun compactIsOnTheGridWithLargeText() = checkGrid(compact = true)

    @Test
    fun compact() {
        show(compact = true)
        shot("compact-today")
        val top = { text: String ->
            rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        }
        val grid = with(rule.density) { (24.sp.toPx() / 2).roundToInt() * 2 }
        assertEquals("one row each", grid, (top("Standup") - top("Call the plumber about the sink")).roundToInt())
        val card = { habit: String -> rule.onNode(hasText(habit)).fetchSemanticsNode().positionInRoot.y }
        assertEquals("no blank row between", 2 * grid, (card("No phone after ten") - card("Read")).roundToInt())
        rule.onNode(hasText("Month") and hasClickAction()).performClick()
        shot("compact-month")
        rule.onNodeWithText("Add a habit").performScrollTo()
        shot("compact-habits")
        val box = { habit: String -> rule.onNodeWithContentDescription("$habit, Today").fetchSemanticsNode() }
        assertEquals(grid, box("Read").size.height)
        assertEquals(grid, (box("Walk outside").positionInRoot.y - box("Read").positionInRoot.y).roundToInt())
    }

    @Test
    fun habitBoxesFitBetweenTheDots() {
        show(Route.Month(null))
        val box = rule.onNodeWithContentDescription("Read, Today").performScrollTo()
        val grid = with(rule.density) { (24.sp.toPx() / 2).roundToInt() * 2 }
        val before = rule.onNodeWithContentDescription("Read, Yesterday").fetchSemanticsNode()
        val node = box.fetchSemanticsNode()
        assertEquals(grid, node.size.width)
        assertEquals(grid, (node.positionInRoot.x - before.positionInRoot.x).roundToInt())
    }

    @Test
    fun anyDayCanStartTheWeek() {
        show(Route.Settings)
        rule.onNodeWithContentDescription("Week starts on").performScrollTo().performClick()
        rule.onNodeWithText("Wednesday").performClick()
        assertEquals(3, journal.firstWeekday)
        rule.onNodeWithText("Wednesday").assertExists()
    }

    @Test
    fun theLastSyncIsShown() {
        show(Route.Settings)
        rule.runOnUiThread { session.syncedAt = System.currentTimeMillis() - 3 * 60_000 }
        rule.onNodeWithText("Up to date").assertIsDisplayed()
        rule.onNodeWithText("Last synced 3 minutes ago").assertIsDisplayed()
        shot("settings-synced")
        rule.runOnUiThread {
            journal.setFirstWeekday(3)
            session.useForTest(journal, Demo.TODAY, SyncState.offline)
        }
        rule.onNodeWithText("Up to date").assertDoesNotExist()
        rule.onNodeWithText("1 change waiting").assertIsDisplayed()
        rule.onNodeWithText("Last synced 3 minutes ago").assertIsDisplayed()
        shot("settings-waiting")
    }

    @Test
    fun backFromReview() {
        show()
        rule.onNode(hasText("Review") and hasClickAction()).performClick()
        rule.onNodeWithText("Not reviewed").assertIsDisplayed()
        rule.runOnUiThread {
            val back = rule.activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(500f, 900f, .7f, BackEventCompat.EDGE_LEFT))
        }
        rule.onNodeWithText("Call the plumber about the sink").assertExists()
        shot("back")
        rule.runOnUiThread {
            val back = rule.activity.onBackPressedDispatcher
            back.dispatchOnBackCancelled()
            back.dispatchOnBackStarted(BackEventCompat(1080f, 900f, 0f, BackEventCompat.EDGE_RIGHT))
            back.dispatchOnBackProgressed(BackEventCompat(580f, 900f, .7f, BackEventCompat.EDGE_RIGHT))
        }
        shot("back-from-the-right")
    }

    /** Late in a month, today is far below the first screen. */
    @Test
    fun monthOpensAtToday() {
        show(Route.Month(null), today = "2027-03-26")
        rule.onNodeWithContentDescription("Friday, March 26").assertIsDisplayed()
        rule.onNodeWithContentDescription("Monday, March 1").assertIsNotDisplayed()
        rule.onNodeWithContentDescription("Previous month").assertIsDisplayed()
        shot("month-late")
        // Scrolled away, a day opened, and back: as it was left.
        rule.onNodeWithContentDescription("Monday, March 1").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Previous day").assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithContentDescription("Monday, March 1").assertIsDisplayed()
        // Another month starts at its first day.
        rule.onNodeWithContentDescription("Previous month").performClick()
        rule.onNodeWithContentDescription("Monday, February 1").assertIsDisplayed()
        rule.onNodeWithText("Back to this month").performClick()
        rule.onNodeWithContentDescription("Friday, March 26").assertIsDisplayed()
    }

    @Test
    fun swipingTurnsTheDays() {
        show()
        fun on(day: String) = rule.onNodeWithContentDescription(day).assertIsDisplayed()
        rule.onRoot().performTouchInput { swipeLeft() }
        on("Thursday, March 11")
        rule.onNodeWithText("Log to Tomorrow").assertExists()
        rule.onRoot().performTouchInput { swipeLeft() }
        on("Friday, March 12")
        rule.onRoot().performTouchInput {
            swipe(center, center - androidx.compose.ui.geometry.Offset(width / 8f, 0f), 600)
        } // not far enough
        on("Friday, March 12")
        // Back leads to today, however many days were turned.
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        on("Wednesday, March 10")
        rule.onNodeWithText("Log to Today").assertExists()
        rule.onRoot().performTouchInput { swipeRight() }
        on("Tuesday, March 9")
        rule.runOnUiThread { session.today = "2027-03-11" }
        rule.onNodeWithText("Back to today").performClick()
        on("Thursday, March 11")
        rule.runOnUiThread { session.today = "2027-03-12" } // midnight
        on("Friday, March 12")
        rule.onNodeWithText("Log to Today").assertExists()
    }

    /** Whatever the time between them, also when the next finger is down while a day settles. */
    @Test
    fun quickSwipesAllCount() {
        show()
        val clock = rule.mainClock
        fun title() = rule.onNodeWithContentDescription(longDay(session.today))
        fun flick(way: Int) {
            rule.onRoot().performTouchInput { down(center) }
            repeat(4) {
                clock.advanceTimeBy(16)
                rule.onRoot().performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(-way * width / 14f, 0f)) }
            }
            rule.onRoot().performTouchInput { up() }
        }
        for (gap in 0L..640L step 32) for (way in listOf(1, -1)) {
            clock.autoAdvance = false
            repeat(4) {
                flick(way)
                clock.advanceTimeBy(gap)
            }
            clock.autoAdvance = true
            // The page before stays around, off the screen.
            fun seen(m: SemanticsMatcher) =
                rule.onAllNodes(m).fetchSemanticsNodes().count {
                    it.boundsInRoot.width > 0 && it.boundsInRoot.left >= 0
                }
            assertEquals("$way every $gap ms", 1, seen(hasContentDescription(longDay(addDays(Demo.TODAY, 4 * way)))))
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            title().assertIsDisplayed()
        }
    }

    @Test
    fun todayStaysAsItWasScrolled() {
        show()
        rule.runOnUiThread { repeat(20) { journal.addHabit("Habit $it", 1) } }
        val title = hasContentDescription(longDay(Demo.TODAY))
        rule.onRoot().performTouchInput { swipe(center, center - androidx.compose.ui.geometry.Offset(0f, height / 4f)) }
        val top = rule.onNode(title).fetchSemanticsNode().positionInRoot.y
        assertTrue("scrolled", top < 0)
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.onNodeWithContentDescription("Thursday, March 11").assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(top, rule.onNode(title).fetchSemanticsNode().positionInRoot.y)
    }

    @Test
    fun bullet() {
        show()
        rule.onNodeWithText("Call the plumber about the sink").performClick()
        rule.onNodeWithText("Move from Today").assertExists()
        shot("bullet")
    }

    @Test
    fun captureTaskEventNote() {
        show()
        for ((text, pen) in
            listOf("Order the paint" to "Task", "Neighbors came by" to "Event", "Paint is NCS 2050" to "Note")) {
            rule.onNodeWithContentDescription("New bullet").performTextInput(text)
            rule.onNodeWithText(pen).performClick()
        }
        assertEquals(
            listOf(Kind.task, Kind.event, Kind.note),
            journal.page("d/${Demo.TODAY}").takeLast(3).map { it.item.kind },
        )
        rule.onNodeWithText("Paint is NCS 2050").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun captureWithADate() {
        show()
        rule.onNodeWithContentDescription("New bullet").performTextInput("Dentist April 14 3pm")
        rule.onNodeWithText("Goes to Future log, April 2027", substring = true).assertIsDisplayed()
        shot("capture")
        rule.onNodeWithText("Event").performClick()
        val saved = journal.items().single { it.text == "Dentist" }
        assertEquals("f/2027-04", saved.log)
        assertEquals(Sign.scheduled, journal.page("d/${Demo.TODAY}").last().sign)
        rule.onNodeWithText("Undo").performClick()
        assertTrue(journal.items().none { it.text == "Dentist" })
    }

    @Test
    fun theBoxGrowsToThreeLines() {
        show(Route.Review("m:2027-02"))
        val box = rule.onNodeWithContentDescription("New bullet")
        fun height() = rule.waitForIdle().let { box.fetchSemanticsNode().size.height }
        val one = height()
        box.performTextInput("Ask the plumber whether the old pipe")
        val two = height()
        box.performTextInput(" under the kitchen sink can stay where it is")
        val three = height()
        shot("long")
        box.performTextInput(" or has to be replaced before the new cabinets are put in, and what that would cost")
        assertTrue("$one, $two, $three", one < two && two < three)
        assertEquals(three, height())
        rule.onNodeWithText("Goes to March 2027 tasks").assertIsDisplayed()
    }

    @Test
    fun theNoticeSitsOnTheLoggingBox() {
        show(Route.Review("w:2027-03-01"))
        rule.onNodeWithText("Finish review").performScrollTo().performClick()
        val gap =
            rule.onNodeWithContentDescription("New bullet").getUnclippedBoundsInRoot().top -
                rule.onNodeWithText("Review done").getUnclippedBoundsInRoot().bottom
        assertTrue("$gap", gap.value in 0f..48f)
        shot("notice")
    }

    @Test
    fun keepADateOnToday() {
        show()
        rule.onNodeWithContentDescription("New bullet").performTextInput("Plan the April 14 party")
        rule.onNodeWithText("· change", substring = true).performClick()
        rule.onNodeWithText("Stays on Today", substring = true).assertExists()
        rule.onNodeWithContentDescription("Not a date").performClick()
        rule.onNodeWithText("Task").performClick()
        assertEquals("d/${Demo.TODAY}", journal.items().single { it.text == "Plan the April 14 party" }.log)
    }

    @Test
    fun migrateADay() {
        show()
        rule.onNodeWithText("Migrate").performClick()
        rule.onNodeWithText("Moved 3 times. Still worth writing down again?").assertIsDisplayed()
        shot("migrate")
        rule.onNodeWithText("March tasks").performClick()
        rule.onNodeWithText("Send Dana the agenda").assertIsDisplayed()
        rule.onNodeWithText("Drop").performClick()
        rule.onNodeWithText("Earlier days are settled. 2 decisions made.").assertIsDisplayed()
        rule.onNodeWithText("Undo").performClick()
        rule.onNodeWithText("Send Dana the agenda").assertIsDisplayed()
        assertEquals("m/2027-03", journal.items().single { it.text == "Compare boiler quotes" }.log)
    }

    @Test
    fun finishAndTick() {
        show()
        rule.onNodeWithContentDescription("Done: Call the plumber about the sink").performClick()
        assertNotNull(journal.item("plumber")?.done)
        assertTrue(journal.ticked("h1", Demo.TODAY))
        rule.onNodeWithText("Read").performScrollTo().performClick()
        assertFalse(journal.ticked("h1", Demo.TODAY))
    }

    @Test
    fun signIn() {
        session = Session(RuntimeEnvironment.getApplication())
        rule.setContent { Root(session) }
        shot("signin")
        // The server says what to ask for next.
        for ((answer, next) in listOf("true" to "Password", "false" to "Set up your account")) {
            val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/api/server") { x ->
                """{"claimed":$answer,"open":true}""".toByteArray().let {
                    x.sendResponseHeaders(200, it.size.toLong())
                    x.responseBody.use { b -> b.write(it) }
                }
            }
            server.start()
            rule
                .onNodeWithContentDescription("Server address")
                .performTextReplacement("http://127.0.0.1:${server.address.port}")
            rule.onNodeWithText("Continue").performClick()
            rule.waitUntil(10_000) { rule.onAllNodesWithText(next).fetchSemanticsNodes().isNotEmpty() }
            server.stop(0)
            shot(if (answer == "true") "signin-account" else "claim")
            rule.onNodeWithText("Change address").performClick()
        }
    }

    @Test
    fun signInAtTheProvider() {
        session = Session(RuntimeEnvironment.getApplication())
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, answer) in
            listOf(
                "/api/server" to
                    """{"claimed":true,"open":false,"provider":"Homelab","passkeys":"https://journal.example.com"}""",
                "/api/provider/start" to """{"url":"https://id.example.com/"}""",
                "/api/provider/finish" to """{"new":true,"username":"dana"}""",
            )) server.createContext(path) { x ->
            answer.toByteArray().let {
                x.sendResponseHeaders(200, it.size.toLong())
                x.responseBody.use { b -> b.write(it) }
            }
        }
        server.start()
        rule.setContent { Root(session) }
        rule
            .onNodeWithContentDescription("Server address")
            .performTextReplacement("http://127.0.0.1:${server.address.port}")
        rule.onNodeWithText("Continue").performClick()
        val waitFor = { text: String ->
            rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        waitFor("Sign in with Homelab")
        shot("signin-provider")
        rule.onNodeWithText("Sign in with Homelab").performScrollTo().performClick()
        rule.waitUntil(10_000) { session.backFor.isNotEmpty() }
        val link = "${RuntimeEnvironment.getApplication().packageName}:/provider?"
        session.cameBack(android.net.Uri.parse(link + "error=denied"))
        waitFor("The sign-in service did not let you in.")
        session.cameBack(android.net.Uri.parse(link + "ticket=t"))
        waitFor("Create your account")
        shot("join-provider")
        rule.onNodeWithText("Back").performClick()
        waitFor("Server address")
        server.stop(0)
    }

    @Test
    fun changePassword() {
        show(Route.Settings)
        rule.onNodeWithText("Signed in as robin.").performScrollTo()
        shot("settings-account")
        rule.onNodeWithText("Change password").performClick()
        rule.onNodeWithContentDescription("Current password").performTextInput("my own password")
        rule.onNodeWithContentDescription("New password").performTextInput("a second password")
        rule.onNodeWithContentDescription("New password again").performTextInput("a second pasword")
        rule
            .onAllNodesWithText("Change password")
            .filterToOne(hasClickAction() and hasAnyAncestor(isDialog()))
            .performScrollTo()
            .performClick()
        rule.onNodeWithText("The two new passwords are not the same.").assertExists()
        shot("password")
    }

    /** A server that always says the same, for the screens that ask it something. */
    private fun <T> answering(vararg answers: Pair<String, String>, use: () -> T): T {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, answer) in answers) server.createContext(path) { x ->
            answer.toByteArray().let {
                x.sendResponseHeaders(200, it.size.toLong())
                x.responseBody.use { b -> b.write(it) }
            }
        }
        server.start()
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("session", 0)
        prefs.edit().putString("address", "http://127.0.0.1:${server.address.port}").commit()
        return try {
            use()
        } finally {
            server.stop(0)
        }
    }

    private fun waitFor(text: String) =
        rule.waitUntil(20_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private val kdf = """{"kdf":{"alg":"argon2id","m":19456,"t":2,"p":1,"salt":"${"ab".repeat(16)}"},"own":true}"""

    @Test
    fun encrypt() =
        answering("/api/kdf" to kdf, "/api/password/check" to """{"ok":true}""") {
            show(Route.Settings)
            rule.onNodeWithText("Encrypt").performScrollTo()
            shot("settings-encryption")
            rule.onNodeWithText("Encrypt").performClick()
            val go = { rule.onNodeWithText("Continue").performScrollTo().performClick() }
            rule.onNodeWithContentDescription("Your password").performScrollTo().performTextInput("too short")
            go()
            waitFor("too easy to guess")
            shot("encrypt")
            rule.onNodeWithContentDescription("Your password").performTextReplacement("violet kettle harbor sunrise")
            go()
            waitFor("Your recovery code")
            shot("recovery-code")
            rule.onNodeWithText("I have saved it").performScrollTo().performClick()
            rule.onNodeWithContentDescription("The last 8", substring = true).performTextInput("12345678")
            rule.onNodeWithText("Encrypt my journal").performClick()
            waitFor("not the end of your code")
            shot("recovery-check")
        }

    @Test
    fun unlock() =
        answering("/api/key" to kdf, "/api/server" to """{"claimed":true,"passkeys":"https://x.example"}""") {
            show()
            rule.runOnUiThread { session.useForTest(journal, Demo.TODAY, SyncState.locked) }
            rule.onNodeWithText("Locked").performClick()
            waitFor("Password from before")
            waitFor("Use a passkey")
            shot("unlock")
            rule.onNodeWithText("Use your recovery code instead").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Recovery code").performTextInput("1234")
            rule
                .onNodeWithContentDescription("The password you sign in with now")
                .performTextInput("violet kettle harbor sunrise")
            rule.onNodeWithText("Unlock").performScrollTo().performClick()
            waitFor("28 letters and digits")
        }

    @Test
    fun turnedOff() {
        show()
        rule.runOnUiThread { session.useForTest(journal, Demo.TODAY, SyncState.opened) }
        rule.onNodeWithText("Encryption is off").performClick()
        shot("turned-off")
        rule.onNodeWithText("Go on without encryption").performClick()
    }

    @Test
    fun startAgain() =
        answering("/api/key" to kdf) {
            show()
            rule.runOnUiThread { session.useForTest(journal, Demo.TODAY, SyncState.locked) }
            rule.onNodeWithText("Locked").performClick()
            rule.onNodeWithText("I have neither").performScrollTo().performClick()
            rule.onNodeWithText("Start an empty journal").performScrollTo().performClick()
            waitFor("Fill in your password")
            shot("start-again")
        }

    @Test
    fun oldJournal() {
        show(Route.Settings)
        rule.runOnUiThread { session.account = Account("a1", "robin", true, shelved = 1_800_000_000_000) }
        rule.onNodeWithText("Open it").performScrollTo()
        shot("settings-old-journal")
        rule.onNodeWithText("Open it").performClick()
        rule.onNodeWithContentDescription("Recovery code").performTextInput("1234")
        shot("old-journal")
    }
}

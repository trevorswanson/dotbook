package dotbook

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dotbook.app.Look
import dotbook.app.Remind
import dotbook.app.Reminders
import dotbook.app.Session
import dotbook.app.SyncState
import dotbook.app.TextSize
import dotbook.app.Theme
import dotbook.core.*
import dotbook.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Every feature by hand. The rules themselves are tested in :core; this checks that the screens follow them. */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    sdk = [36],
    qualifiers = "w411dp-h2400dp-420dpi",
) // tall, so that nothing hides below the fold
class FlowsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var session: Session
    private lateinit var journal: Journal
    private val today = Demo.TODAY // a Wednesday

    private fun show(route: Route = Route.Day(null), today: String = this.today, fill: Journal.() -> Unit = {}) {
        journal = Journal(Store(Clock("test"), MemoryDisk())).also(fill)
        session = Session(RuntimeEnvironment.getApplication()).also { it.useForTest(journal, today) }
        rule.setContent { DotbookTheme(session.look) { Shell(session, journal, route) } }
    }

    private fun item(text: String) = journal.items().single { it.text == text }

    private fun log(text: String, pen: String) {
        rule.onNodeWithContentDescription("New bullet").performTextInput(text)
        rule.onNodeWithText(pen).performClick()
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)

    private val isButton =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button)

    private fun press(text: String) {
        reach(rule.onNode(hasText(text) and hasClickAction() and !isTab)).performClick()
        rule.waitForIdle()
    }

    /** Scrolls to it, unless it is on a part of the screen that doesn't scroll. */
    private fun reach(node: SemanticsNodeInteraction) = node.also {
        if (
            node.fetchSemanticsNode().let { n ->
                generateSequence(n.parent) { it.parent }
                    .any { androidx.compose.ui.semantics.SemanticsActions.ScrollBy in it.config }
            }
        )
            node.performScrollTo()
    }

    private fun icon(label: String) = reach(rule.onNodeWithContentDescription(label)).performClick()

    private fun tab(name: String) = rule.onNode(hasText(name) and isTab).performClick()

    private fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun pickDay(long: String) {
        rule.onNode(hasText(long, substring = true) and hasClickAction()).performClick()
        press("Choose")
    }

    @Test
    fun aDatedEntryIsOnItsDayAndNowhereElse() {
        show(Route.Month(null))
        for (pen in listOf("Task", "Event", "Note")) {
            log("Later $pen", pen)
            assertEquals("m/2027-03", item("Later $pen").log)
            assertEquals(1, shown("Later $pen"))
            press("Later $pen")
            press("Add a date")
            pickDay("March 20, 2027")
            press("Close")
            assertEquals("d/2027-03-20", item("Later $pen").log)
            assertEquals("on the month page once", 1, shown("Later $pen"))
            log("First $pen Mar 20", pen)
            assertEquals("d/2027-03-20", item("First $pen").log)
            assertEquals("on the month page once", 1, shown("First $pen"))
        }
        assertTrue(journal.monthPage("2027-03").list.isEmpty())
        icon("Saturday, March 20")
        for (pen in listOf("Task", "Event", "Note")) {
            assertEquals(1, shown("Later $pen"))
            assertEquals(1, shown("First $pen"))
        }
        press("Later Event")
        press("Clear")
        press("Close")
        assertEquals(0, shown("Later Event"))
        assertEquals("m/2027-03", item("Later Event").log)
        press("Undo")
        assertEquals(1, shown("Later Event"))
    }

    @Test
    fun datingAnEntryOfToday() {
        show()
        log("Service the boiler", "Task")
        press("Service the boiler")
        press("Add a date")
        pickDay("March 25, 2027")
        press("Close")
        assertEquals(Sign.migrated, journal.page("d/$today").single().sign)
        rule.onNodeWithText("Thu, Mar 25").assertExists()
        press("Service the boiler")
        press("Today")
        assertNull(journal.page("d/$today").single().sign)
        assertEquals(today, item("Service the boiler").date)
    }

    @Test
    fun aDeadlineStaysPut() {
        show()
        log("Send the tax forms by Mar 24", "Task")
        rule.onNodeWithText("Due Wed, Mar 24").assertExists()
        tab("Month")
        press("Send the tax forms")
        press("Deadline")
        press("Close")
        assertEquals("d/2027-03-24", item("Send the tax forms").log)
        assertEquals(1, shown("Send the tax forms"))
    }

    @Test
    fun aTimeOnTodayAndAnotherKind() {
        show()
        log("Cal Ana", "Task")
        press("Cal Ana")
        rule.onNodeWithContentDescription("Text").performTextReplacement("Call Ana")
        rule.onNodeWithContentDescription("Details").performTextReplacement("About the tiles")
        press("Add a time")
        press("Choose")
        rule.onAllNodes(hasText("Event") and hasClickAction()).onLast().performClick()
        press("Star")
        press("Close")
        val i = item("Call Ana")
        assertEquals(
            listOf(Kind.event, "09:00", today, "About the tiles", true),
            listOf(i.kind, i.time, i.date, i.body, i.star),
        )
        rule.onNodeWithText("9 AM").assertExists()
        rule.onNodeWithText("Has details").assertExists()
    }

    @Test
    fun dropPickUpDeleteUndo() {
        show()
        log("Try the new cafe", "Task")
        press("Try the new cafe")
        press("Drop")
        assertTrue(item("Try the new cafe").dropped)
        press("Try the new cafe")
        press("Pick up again")
        assertFalse(item("Try the new cafe").dropped)
        press("Try the new cafe")
        press("Delete")
        assertEquals(0, shown("Try the new cafe"))
        press("Undo")
        assertEquals(1, shown("Try the new cafe"))
    }

    @Test
    fun orderAndNesting() {
        show()
        for (t in listOf("List", "Socks", "Maps")) log(t, "Task")
        press("Maps")
        press("Move up")
        press("Close")
        assertEquals(listOf("List", "Maps", "Socks"), journal.page("d/$today").map { it.item.text })
        press("Maps")
        press("Nest under the one above")
        press("Close")
        press("List")
        press("Tomorrow")
        assertEquals(listOf("Maps"), journal.page("d/2027-03-11").single().children.map { it.item.text })
        assertEquals(listOf("Socks"), journal.page("d/$today").filter { it.sign == null }.map { it.item.text })
    }

    @Test
    fun habits() {
        show(Route.Month(null))
        press("Add a habit")
        rule.onNodeWithContentDescription("Name").performTextInput("Stretch")
        press("Save")
        icon("Stretch, Yesterday")
        tab("Today")
        rule.onNodeWithText("1 of 7 this week").assertExists()
        press("Stretch")
        rule.onNodeWithText("2 of 7 this week").assertExists()
        tab("Month")
        press("Stretch")
        press("Remove")
        assertEquals(0, shown("Stretch"))
        press("Undo")
        assertEquals(1, shown("Stretch"))
    }

    @Test
    fun collections() {
        show(Route.Topics)
        rule.onNodeWithContentDescription("New collection").performTextInput("Garden plans")
        press("Add")
        log("Order tulip bulbs", "Task")
        log("Prune the apple tree Mar 22", "Task")
        assertTrue(item("Prune the apple tree").log.startsWith("c/"))
        press("Order tulip bulbs")
        press("Today")
        tab("Today")
        icon("Done: Order tulip bulbs")
        tab("Month")
        icon("Monday, March 22")
        assertEquals(1, shown("Prune the apple tree"))
        rule.onNodeWithText("Garden plans").assertExists()
        tab("Collections")
        press("Garden plans")
        icon("Edit")
        press("Put away")
        tab("Collections")
        rule.onNode(hasText("Put away") and isHeading()).assertExists()
        rule.onNodeWithContentDescription("Search").performTextInput("apple prune")
        assertEquals(1, shown("Prune the apple tree"))
        assertEquals(0, shown("Order tulip bulbs"))
    }

    @Test
    fun futureLog() {
        show(Route.Future)
        icon("Add to August 2027")
        rule
            .onNode(hasContentDescription("New bullet") and hasAnyAncestor(isDialog()))
            .performTextInput("Book the ferry")
        rule.onNode(hasText("Task") and hasAnyAncestor(isDialog())).performClick()
        press("Close")
        assertEquals("f/2027-08", item("Book the ferry").log)
        press("Book the ferry")
        press("Schedule…")
        press("Someday")
        assertEquals("f/someday", item("Book the ferry").log)
        assertEquals(1, shown("Book the ferry"))
    }

    @Test
    fun settingUpAMonth() {
        show(Route.Month(null)) {
            add(Captured("Winter clothes"), Kind.task, "f/2027-03", "2027-01-10")
            add(Captured("Fair", date = "2027-03-20", time = "15:00"), Kind.event, "f/2027-03", "2027-01-10")
        }
        assertEquals(1, shown("Winter clothes"))
        tab("Future")
        press("2 waiting for March")
        assertEquals("a dated one goes to its day, not to the list", 0, shown("March tasks"))
        press("Sat, Mar 20")
        press("March tasks")
        rule.onNodeWithText("March is set up. 2 decisions made.").assertExists()
        assertEquals(
            listOf("d/2027-03-20", "2027-03-20", "15:00"),
            item("Fair").let { listOf(it.log, it.date, it.time) },
        )
        tab("Month")
        assertEquals(1, shown("Winter clothes"))
        assertEquals(1, shown("Fair"))
    }

    @Test
    fun aWeeklyReview() {
        show(Route.Review("w:2027-03-01"), fill = Demo::fill)
        rule.onNodeWithText("Dinner at Lena and Jo").assertExists()
        rule
            .onNodeWithContentDescription("What went well?")
            .performScrollTo()
            .performTextInput("The kitchen moved along")
        press("Finish review")
        assertEquals("The kitchen moved along", journal.review("w:2027-03-01").answers[0])
        assertNotNull(journal.review("w:2027-03-01").done)
        assertEquals("back on today", 1, shown("Wednesday"))
    }

    @Test
    fun aReviewOnTheLastDayIncludesThatDay() {
        show(Route.Review("w:2027-03-08"), "2027-03-14") {
            add(Captured("From Friday"), Kind.task, "d/2027-03-12", "2027-03-12")
            add(Captured("From Sunday"), Kind.task, "d/2027-03-14", "2027-03-14")
        }
        for (text in listOf("From Friday", "From Sunday")) {
            rule.onNodeWithText(text).assertExists()
            // The task's card and the rows under Look ahead name days too, but aren't buttons.
            rule.onNode(hasText("Today") and isButton).assertDoesNotExist()
            reach(rule.onNode(hasText("Tomorrow") and isButton)).performClick()
            rule.waitForIdle()
            assertEquals("d/2027-03-15", item(text).log)
        }
        rule.onNodeWithText("No open tasks left behind. 2 decisions made.").assertExists()
    }

    @Test
    fun aReviewBeforeTheLastDayLeavesTodayAlone() {
        show(Route.Review("w:2027-03-08"), "2027-03-13") {
            add(Captured("From Friday"), Kind.task, "d/2027-03-12", "2027-03-12")
            add(Captured("From Saturday"), Kind.task, "d/2027-03-13", "2027-03-13")
        }
        press("Today")
        assertEquals("d/2027-03-13", item("From Friday").log)
        rule.onNodeWithText("No open tasks left behind. One decision made.").assertExists()
    }

    @Test
    fun aMonthlyReviewOnTheLastDayIncludesThatDay() {
        show(Route.Review("m:2027-03"), "2027-03-31") {
            add(Captured("From the last day"), Kind.task, "d/2027-03-31", "2027-03-31")
        }
        rule.onNodeWithText("From the last day").assertExists()
        press("April tasks")
        assertEquals("m/2027-04", item("From the last day").log)
        rule.onNodeWithText("No open tasks left behind. One decision made.").assertExists()
    }

    @Test
    fun theLoggingBoxIsOnEveryPageAndFollowsIt() {
        show {
            store.edit(listOf(Edit("trip", "collection", mapOf("title" to v("Trip"), "order" to v(1)))))
            add(Captured("Long ago"), Kind.note, "d/2027-02-10", "2027-02-10")
        }
        fun logs(text: String, page: String, says: String? = null) {
            log(text, "Task")
            assertEquals(page, item(text).log)
            says?.let { rule.onNodeWithText("Task put on $it").assertExists() }
        }
        logs("On today", "d/$today")
        tab("Month")
        logs("On the month", "m/2027-03")
        tab("Future")
        logs("Seed potatoes", "f/2027-04", "Future log, April 2027")
        tab("Collections")
        logs("From the list", "d/$today", "Today")
        press("Trip")
        logs("In the collection", "c/trip")
        tab("Review")
        logs("From the reviews", "d/$today", "Today")
        icon("Week of March 8, not reviewed")
        logs("Call the florist", "d/2027-03-15", "Mon, Mar 15")
        tab("Review")
        icon("Week of March 1, not reviewed")
        logs("The week that has begun", "d/2027-03-11", "Tomorrow")
        tab("Review")
        icon("March 2027, not reviewed")
        logs("Ahead", "m/2027-04", "April 2027 tasks")
        tab("Review")
        icon("February 2027, not reviewed")
        logs("The month that has begun", "m/2027-03", "March 2027 tasks")
        assertEquals("2027-03-15", item("Call the florist").date)
        rule.onNodeWithContentDescription("Settings. Synced").performClick()
        rule.onNodeWithContentDescription("New bullet").assertDoesNotExist()
    }

    @Test
    fun whatIsTypedStaysOnTheWayToAnotherPage() {
        show()
        rule.onNodeWithContentDescription("New bullet").performTextInput("Half a thought")
        tab("Review")
        rule.onNodeWithText("Goes to Today").assertExists()
        rule.onNodeWithContentDescription("Settings. Synced").performClick()
        tab("Month")
        rule.onNodeWithText("Task").performClick()
        assertEquals("m/2027-03", item("Half a thought").log)
    }

    @Test
    fun theCalendar() {
        show(fill = Demo::fill)
        icon("Calendar")
        rule.onNodeWithContentDescription("Wednesday, March 10, now, open, has entries").assertExists()
        rule.onNodeWithContentDescription("Sunday, March 7, empty").assertExists()
        icon("Saturday, March 6, has entries")
        rule.onNodeWithContentDescription("Saturday, March 6").assertExists()
        assertEquals(1, shown("Dinner at Lena and Jo"))
        icon("Saturday, March 6") // the title does the same
        press("March 2027")
        icon("April 2027, has entries")
        icon("Thursday, April 22, has entries")
        assertEquals(1, shown("School concert"))
        icon("Calendar")
        icon("Later month")
        press("Go to today")
        rule.onNodeWithText("Wednesday").assertExists()
    }

    @Test
    fun allMonths() {
        show(Route.Month(null), fill = Demo::fill)
        icon("All months")
        rule.onNodeWithContentDescription("March 2027, now, open, has entries").assertExists()
        icon("Later year")
        rule.onNodeWithText("2028").assertExists()
        icon("Earlier year")
        icon("July 2027, has entries")
        rule.onNodeWithContentDescription("July 2027").assertExists()
        assertEquals(1, shown("Lake trip"))
        press("Back to this month")
        rule.onNodeWithContentDescription("March 2027").assertExists()
    }

    @Test
    fun pastReviews() {
        show(Route.Reviews, fill = Demo::fill)
        rule.onNodeWithContentDescription("Week of February 15, not reviewed").assertExists()
        rule.onNodeWithContentDescription("Week of March 15, not reviewed").assertDoesNotExist()
        icon("Previous year")
        icon("December 2026, reviewed")
        assertEquals("at the top and in its field", 2, shown("Two weeks with everyone in one house"))
        press("All reviews")
        icon("Week of February 22, reviewed")
        icon("Next week")
        icon("Next week")
        rule.onNodeWithContentDescription("Week of March 8").assertExists()
        rule.onNodeWithContentDescription("Next week").assertDoesNotExist()
    }

    @Test
    fun reviewsShowWhatIsDueAndNothingElse() {
        show(Route.Reviews) { add(Captured("Left over"), Kind.task, "d/2027-03-02", "2027-03-02") }
        press("1 open task from earlier days")
        press("Drop")
        tab("Review")
        assertEquals(0, shown("1 open task from earlier days"))
        press("Last week is ready to look back on")
        press("Finish review")
        tab("Review")
        assertEquals(0, shown("Last week is ready to look back on"))
        rule.onNodeWithContentDescription("Week of March 1, reviewed").assertExists()
    }

    @Test
    fun twoVersions() {
        show {
            val id = add(Captured("Call the landlord"), Kind.task, "d/$today", today).id
            store.edit(
                listOf(
                    Edit(
                        "clash",
                        "conflict",
                        mapOf(
                            "item" to v(id),
                            "field" to v("text"),
                            "value" to v("Write to the landlord"),
                            "at" to v(1),
                        ),
                    )
                )
            )
        }
        rule.onNodeWithText("Two versions").assertExists()
        press("Call the landlord")
        press("Use the other")
        press("Close")
        assertEquals("Write to the landlord", journal.items().single().text)
        assertEquals(0, shown("Two versions"))
    }

    /** Swipes back as far as [progress], and lets go when [release] says to. */
    private fun swipeBack(progress: Float, release: Boolean? = null) = rule.runOnUiThread {
        val back = rule.activity.onBackPressedDispatcher
        back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
        back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, progress, BackEventCompat.EDGE_LEFT))
        if (release == true) back.onBackPressed() else if (release == false) back.dispatchOnBackCancelled()
    }

    @Test
    fun swipingBackShowsWhereItLeads() {
        show()
        log("Water the plants", "Task")
        for ((name, title) in
            listOf(
                "Month" to "Tasks for the month",
                "Future" to "Future log",
                "Collections" to "Put away",
                "Review" to "Not reviewed",
            )) {
            if (name == "Collections")
                rule.runOnUiThread { journal.changeCollection(journal.addCollection("Old"), "archived" to true) }
            tab(name)
            rule.onNodeWithText(title).assertExists()
            assertEquals(0, shown("Wednesday"))
            swipeBack(.6f)
            assertEquals("today shows under $name", 1, shown("Wednesday"))
            assertEquals(1, shown(title))
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
            assertEquals("letting go early stays", 0, shown("Wednesday"))
            assertEquals(1, shown(title))
            swipeBack(.6f, release = true)
            assertEquals(1, shown("Wednesday"))
            assertEquals(0, shown(title))
        }
        rule.runOnUiThread {
            assertFalse("then Android takes over", rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        }
    }

    @Test
    fun backGoesThroughEveryPageOpened() {
        show { addCollection("Trip") }
        tab("Collections")
        press("Trip")
        rule.onNodeWithContentDescription("Settings. Synced").performClick()
        rule.onNodeWithText("Week starts on").assertExists()
        swipeBack(.5f)
        rule.onNodeWithText("Nothing here yet", substring = true).assertExists()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(0, shown("Week starts on"))
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() } // the button, without a swipe
        rule.onNodeWithContentDescription("Search").assertExists()
    }

    @Test
    fun aWarningOnlyWhenSyncNeedsSomething() {
        show()
        rule.onNodeWithContentDescription("Settings. Synced").assertExists()
        assertEquals(0, shown("Synced"))
        rule.runOnUiThread { session.useForTest(journal, today, SyncState.offline) }
        rule.onNodeWithContentDescription("Settings. Offline").assertExists()
        assertEquals(0, shown("Offline"))
        rule.runOnUiThread { session.useForTest(journal, today, SyncState.refused) }
        press("Sync problem")
        rule.onNodeWithText("The server refused a change. Update the server, then try again.").assertExists()
    }

    @Test
    fun midnight() {
        show()
        log("Left over", "Task")
        rule.runOnUiThread { session.today = "2027-03-11" }
        rule.onNodeWithContentDescription("Thursday, March 11").assertExists()
        assertEquals(0, shown("Left over"))
        press("1 open task from earlier days")
        press("Today")
        assertEquals("d/2027-03-11", item("Left over").log)
    }

    @Test
    fun remindersAreOfferedOnceAndChangedInSettings() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Reminders.PERMISSION)
        if (!androidx.work.WorkManager.isInitialized())
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        show(Route.Reviews)
        press("Remind me")
        assertEquals(Remind.morning, session.remind)
        assertEquals(0, shown("Remind me"))
        rule.onNodeWithContentDescription("Settings. Synced").performClick()
        press("Last evening")
        assertEquals(Remind.evening, session.remind)
        assertEquals(Remind.evening, Session(app).remind)
        press("Off")
        assertEquals(Remind.off, session.remind)
    }

    @Test
    fun howItLooksAndHowTimesRead() {
        show(Route.Settings, fill = Demo::fill)
        press("Dark")
        press("Large")
        press("Compact")
        press("Plain")
        press("15:30")
        val bars =
            androidx.core.view.WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
        assertFalse("Android's clock is light on the dark page", bars.isAppearanceLightStatusBars)
        assertEquals(
            "kept on the phone",
            Look(Theme.dark, TextSize.large, dots = false, compact = true),
            Session(RuntimeEnvironment.getApplication()).look,
        )
        tab("Today")
        assertEquals(1, shown("09:30"))
        rule.onNodeWithContentDescription("Settings. Synced").performClick()
        press("3:30 PM")
        tab("Today")
        assertEquals(1, shown("9:30 AM"))
    }

    @Test
    fun thePensComeOutWhenWritingStarts() {
        show()
        assertEquals(0, shown("Event"))
        rule.onNodeWithContentDescription("New bullet").performClick()
        assertEquals(1, shown("Event"))
        rule.onNodeWithContentDescription("New bullet").performTextInput("Half a thought")
        tab("Month")
        assertEquals("still there with something typed", 1, shown("Event"))
    }

    @Test
    fun aTappedReminderOpensItsReview() {
        show(Route.Month(null))
        session.goTo = "w:2027-03-01"
        rule.waitForIdle()
        assertEquals(1, shown("Week of Mar 1"))
        assertNull(session.goTo)
    }

    @Test
    fun anEntryFromTheHomeScreenOpensOverToday() {
        show(Route.Month(null)) {
            add(Captured("Call the plumber"), Kind.task, "d/$today", today)
            add(Captured("Standup"), Kind.event, "d/$today", today)
        }
        session.goToItem = item("Call the plumber").id
        rule.waitForIdle()
        assertEquals(1, shown("Schedule…"))
        press("Close")
        assertEquals(1, shown("Standup"))
        assertNull(session.goToItem)
    }

    @Test
    fun theHabitsWidgetOpensTheHabits() {
        show(Route.Day(null)) { repeat(3) { addHabit("Habit $it", 1) } }
        session.goToHabits = true
        rule.waitForIdle()
        rule.onNodeWithText("Habits").assertIsDisplayed()
        assertFalse(session.goToHabits)
        // Again, from the same page.
        rule.onNodeWithText("Tasks for the month").performScrollTo()
        session.goToHabits = true
        rule.waitForIdle()
        rule.onNodeWithText("Habits").assertIsDisplayed()
    }
}

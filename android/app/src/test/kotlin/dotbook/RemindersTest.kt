package dotbook

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import dotbook.app.MainActivity
import dotbook.app.Remind
import dotbook.app.Reminders
import dotbook.app.Session
import dotbook.core.*
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which reminders come, when, and how often. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class RemindersTest {
    private val app
        get() = RuntimeEnvironment.getApplication()

    private val manager
        get() = app.getSystemService(NotificationManager::class.java)

    private val shown
        get() = manager.activeNotifications.map { it.tag }.sorted()

    private lateinit var journal: Journal
    private lateinit var session: Session

    @Before
    fun start() {
        if (!androidx.work.WorkManager.isInitialized())
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
        shadowOf(app).grantPermissions(Reminders.PERMISSION)
        journal = Journal(Store(Clock("test"), MemoryDisk()))
        session = Session(app).also { it.useForTest(journal, "2027-01-04") }
        journal.add(Captured("Snow"), Kind.note, "d/2026-12-30", "2026-12-30")
    }

    private fun at(s: String) = session.remindOnce(LocalDateTime.parse(s))

    @Test
    fun theMorningAfterAndOnlyOnce() {
        at("2027-01-04T09:00")
        assertEquals("nothing until it is turned on", emptyList<String>(), shown)
        session.remindAt(Remind.morning)
        at("2027-01-04T06:00")
        assertEquals("not before the hour", emptyList<String>(), shown)
        at("2027-01-04T09:00")
        assertEquals(listOf("w:2026-12-28"), shown)
        manager.cancelAll()
        at("2027-01-05T09:00")
        assertEquals("not twice", emptyList<String>(), shown)
    }

    @Test
    fun theLastEvening() {
        session.remindAt(Remind.evening)
        at("2026-12-31T19:00")
        assertEquals(listOf("m:2026-12"), shown)
        at("2027-01-03T19:05")
        assertEquals(listOf("m:2026-12", "w:2026-12-28"), shown)
        journal.finishReview("m:2026-12")
        session.tidyReminders()
        assertEquals("a finished one goes away", listOf("w:2026-12-28"), shown)
    }

    @Test
    fun nextTime() {
        val morning = LocalDateTime.parse("2027-01-04T09:00")
        assertEquals(morning, Remind.morning.next(morning.minusMinutes(1)))
        assertEquals(morning.plusDays(1), Remind.morning.next(morning))
    }

    @Test
    fun onlyRealReviewsAreOpened() {
        fun read(s: String) = Reminders.reviewIn(Intent(app, MainActivity::class.java).putExtra("review", s))
        assertEquals("w:2026-12-28", read("w:2026-12-28"))
        assertEquals("m:2026-12", read("m:2026-12"))
        for (bad in listOf("", "w:", "m:2026-13", "w:2026-12", "x:2026-12-28", "settings")) assertNull(bad, read(bad))
    }
}

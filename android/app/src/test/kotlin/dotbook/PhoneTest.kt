package dotbook

import android.app.Application
import android.os.Looper
import dotbook.app.OtherAccount
import dotbook.app.Session
import dotbook.app.SqlDisk
import dotbook.app.SyncState
import dotbook.core.*
import java.io.File
import java.net.URI
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app's own database and sign-in, against the real server. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PhoneTest {
    private val address = "http://127.0.0.1:18451"
    private val app
        get() = RuntimeEnvironment.getApplication()

    private lateinit var server: Process
    private val dir = kotlin.io.path.createTempDirectory("dotbook").toFile()

    @Before
    fun start() {
        val bin = File("../../build/dotbook")
        check(bin.exists()) { "build the server first: (cd server && go build -o ../build/dotbook .)" }
        server =
            ProcessBuilder(bin.path)
                .apply {
                    environment() +=
                        mapOf(
                            "DOTBOOK_DATA" to dir.path,
                            "DOTBOOK_PASSWORD" to "a long password",
                            "DOTBOOK_ADDR" to "127.0.0.1:18451",
                        )
                    redirectErrorStream(true).redirectOutput(File(dir, "log"))
                }
                .start()
        until("server") { runCatching { URI("$address/healthz").toURL().readText() }.isSuccess }
        if (!androidx.work.WorkManager.isInitialized())
            androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build())
    }

    @After
    fun stop() {
        server.destroy()
        server.waitFor()
        dir.deleteRecursively()
    }

    private fun until(what: String, ok: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ok()) return
            Thread.sleep(30)
        }
        fail("still waiting for $what")
    }

    @Test
    fun databaseKeepsEverything() {
        val first = Journal(Store(Clock("one"), SqlDisk(app, "a.db"))).also(Demo::fill)
        val again = Journal(Store(Clock("one"), SqlDisk(app, "a.db")))
        assertEquals(first.items().toSet(), again.items().toSet())
        assertEquals(first.store.waiting, again.store.waiting)
        val before = first.store.clock.next().take(9) // read first, or the next millisecond may begin in between
        assertTrue(again.store.clock.next() > before)
    }

    @Test
    fun aLateSyncDoesNotBringTheJournalBackAfterSignOut() {
        val disk = SqlDisk(app, "b.db")
        val journal = Journal(Store(Clock("one"), disk))
        disk.close()
        app.deleteDatabase("b.db")
        journal.also(Demo::fill)
        assertFalse(app.getDatabasePath("b.db").exists())
    }

    @Test
    fun signInLogOfflineAndCatchUp() {
        val phone = Session(app)
        phone.shown()
        phone.signIn(address, null, "a long password", "Test phone")
        until("the journal") { phone.journal != null && phone.state == SyncState.synced }
        val page = "d/" + phone.today
        phone.journal!!.add(Captured("From the phone"), Kind.task, page, phone.today)
        until("the push") { phone.journal!!.store.waiting == 0 }

        val laptop = Http(address, Http(address).signInWithServerPassword("a long password", "Laptop").token)
        val other = Journal(Store(Clock("laptop"), MemoryDisk()))
        exchange(other.store, laptop)
        assertEquals(listOf("From the phone"), other.items().map { it.text })
        other.setDone(other.items()[0].id, true)
        exchange(other.store, laptop)
        until("the news from the laptop") { phone.journal!!.items()[0].done != null }

        phone.hidden()
        phone.journal!!.add(Captured("Written with the app closed to the network"), Kind.note, page, phone.today)
        assertEquals(1, phone.journal!!.store.waiting)
        assertTrue(phone.syncOnce()) // what the background job does
        exchange(other.store, laptop)
        assertEquals(2, other.items().size)
        phone.signOut()
        until("sign-out") { !phone.signedIn && phone.journal == null }
    }

    @Test
    fun accountOnThePhone() {
        val phone = Session(app)
        phone.shown()
        phone.signIn(address, null, "a long password", "Test phone")
        until("the account") { phone.account?.username == "" && phone.state == SyncState.synced }
        val page = "d/" + phone.today
        phone.journal!!.add(Captured("Written before the account had a name"), Kind.task, page, phone.today)
        until("the push") { phone.journal!!.store.waiting == 0 }

        // Setting it up keeps this phone and the others signed in.
        val laptop = Http(address, Http(address).signInWithServerPassword("a long password", "Laptop").token)
        assertThrows(SignInNeeded::class.java) {
            phone.claim(address, "not it", "Robin", "my own password", "Test phone")
        }
        assertEquals(
            "bad_login",
            assertThrows(Refused::class.java) {
                    phone.claim(address, "a long password", "no spaces", "my own password", "Test phone")
                }
                .reason,
        )
        phone.claim(address, "a long password", "Robin", "my own password", "Test phone")
        until("the name") { phone.account?.username == "robin" }
        assertEquals("robin", laptop.whoAmI()?.username)
        assertEquals(
            "username_needed",
            assertThrows(SignInNeeded::class.java) {
                    Http(address).signInWithServerPassword("a long password", "Old app")
                }
                .reason,
        )

        // A new password signs this phone out when another device sets it. What it writes waits for the next sign-in.
        assertEquals(
            "wrong_password",
            assertThrows(SignInNeeded::class.java) {
                    laptop.changePassword("robin", "not it", "a second password", false)
                }
                .reason,
        )
        laptop.changePassword("robin", "my own password", "a second password", false)
        phone.journal!!.add(Captured("Written while signed out"), Kind.task, page, phone.today)
        until("being signed out") { phone.state == SyncState.signin }
        assertThrows(SignInNeeded::class.java) { phone.signIn(address, "robin", "my own password", "Test phone") }

        // The phone has robin's journal, which must not end up in another account.
        val robin = phone.account!!
        phone.account = Account("someone", "dana", false)
        assertEquals(
            "dana",
            assertThrows(OtherAccount::class.java) { phone.signIn(address, "robin", "a second password", "Test phone") }
                .username,
        )
        phone.account = robin
        phone.signIn(address, "robin", "a second password", "Test phone")
        until("the catch-up") { phone.state == SyncState.synced && phone.journal!!.store.waiting == 0 }
        val other = Journal(Store(Clock("laptop"), MemoryDisk()))
        exchange(other.store, laptop)
        assertEquals(2, other.items().size)
        assertEquals(robin, Session(app).account)
        phone.signOut()
        assertNull(phone.account)
        assertNull(Session(app).account)
    }
}

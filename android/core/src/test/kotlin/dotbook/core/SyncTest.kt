package dotbook.core

import java.io.File
import java.net.URI
import kotlin.concurrent.thread
import kotlinx.serialization.json.*
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Two phones against the real server, with a plain journal and with an encrypted one. */
@RunWith(Parameterized::class)
class SyncTest(private val sealed: Boolean) {
    companion object {
        private const val PASS = "a long password"
        private val servers = ArrayList<Process>()
        private val dir = kotlin.io.path.createTempDirectory("dotbook").toFile()
        private const val OWN = "my own long password"
        private val kdf = Kdf("argon2id", 19456, 2, 1, "ab".repeat(16))
        private val secret = signInSecret(OWN, kdf)
        private val key = NewKey(newJournalKey(), OWN, newRecoveryCode(), kdf)

        /** Signs in to the encrypted server's account, which the first test finds set up. */
        private fun enter(name: String): JsonObject =
            Http("http://127.0.0.1:${port(true)}")
                .call(
                    "POST",
                    "/api/login",
                    buildJsonObject {
                        put("username", "robin")
                        put("secret", secret)
                        put("device", name)
                    },
                )

        private fun encrypt() {
            val at = "http://127.0.0.1:${port(true)}"
            val o =
                Http(at)
                    .call(
                        "POST",
                        "/api/claim",
                        buildJsonObject {
                            put("password", PASS)
                            put("username", "robin")
                            put("kdf", kdf.toJson())
                            put("secret", secret)
                        },
                    )
            val http = Http(at, o.text("token"))
            http.move(Store(Clock("first"), MemoryDisk()), http, secret, key)
        }

        @JvmStatic @Parameterized.Parameters(name = "encrypted: {0}") fun kinds() = listOf(false, true)

        private fun port(sealed: Boolean) = if (sealed) 18442 else 18441

        @BeforeClass
        @JvmStatic
        fun start() {
            val bin = File(System.getProperty("repo"), "build/dotbook")
            check(bin.exists()) { "build the server first: (cd server && go build -o ../build/dotbook .)" }
            for (kind in kinds()) servers +=
                ProcessBuilder(bin.path)
                    .apply {
                        environment() +=
                            mapOf(
                                "DOTBOOK_DATA" to File(dir, "$kind").path,
                                "DOTBOOK_PASSWORD" to PASS,
                                "DOTBOOK_ADDR" to "127.0.0.1:${port(kind)}",
                            )
                        redirectErrorStream(true).redirectOutput(File(dir, "$kind.log"))
                    }
                    .start()
            for (kind in kinds()) check(
                (1..100).any {
                    Thread.sleep(50)
                    runCatching { URI("http://127.0.0.1:${port(kind)}/healthz").toURL().readText() }.isSuccess
                }
            ) {
                "server did not start"
            }
            encrypt()
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            servers.forEach(Process::destroy)
            servers.forEach(Process::waitFor)
            dir.deleteRecursively()
        }
    }

    private val address = "http://127.0.0.1:${port(sealed)}"
    private val today = "2026-12-25"
    private val page = "d/$today"

    private inner class Phone(name: String, val wall: () -> Long = System::currentTimeMillis) {
        val signedIn =
            if (!sealed) Http(address).signInWithServerPassword(PASS, name)
            else enter(name).let { SignedIn(it["device"]!!.jsonObject.text("id"), it.text("token"), null) }
        val http = Http(address, signedIn.token).also { if (sealed) it.prove(key.key) }
        val link: Link = if (sealed) SealedLink(http, Seal(key.key)) else http
        val disk = MemoryDisk()
        var journal: Journal = open()

        fun open(): Journal = Journal(Store(Clock(signedIn.device, wall), disk), wall)

        val store
            get() = journal.store

        fun sync() = exchange(store, link, wall)

        fun log(text: String, kind: Kind = Kind.task) = journal.add(capture(text, today), kind, page, today).id

        fun texts(log: String = page) =
            journal.page(log).map {
                (when (it.sign) {
                    Sign.migrated -> "> "
                    Sign.scheduled -> "< "
                    null -> ""
                }) + it.item.text
            }
    }

    private fun pair(test: (a: Phone, b: Phone, both: () -> Unit) -> Unit) {
        val a = Phone("A")
        val b = Phone("B")
        test(a, b) {
            a.sync()
            b.sync()
            a.sync()
        }
    }

    private fun dump(p: Phone) = p.store.read { r -> r.toSortedMap().mapValues { it.value.f.toSortedMap().toString() } }

    @Test
    fun randomEditsAgree() = pair { a, b, both ->
        a.journal.addCollection("Fuzz")
        for (round in 1..40) {
            val r = java.util.Random(round.toLong())
            for (p in listOf(a, b)) repeat(8) { Rules.edit(p.journal, today, r, "$round-$it") }
            both()
            assertEquals("round $round", dump(a), dump(b))
            for (p in listOf(a, b)) assertEquals(
                "round $round",
                emptyList<String>(),
                Rules.broken(p.journal, today, merged = true),
            )
        }
    }

    @Test
    fun finishedHereMovedThere() = pair { a, b, both ->
        val id = a.log("Water the ficus")
        both()
        a.journal.setDone(id, true)
        b.journal.move(id, "d/2026-12-26", today)
        both()
        for (p in listOf(a, b)) {
            assertEquals("d/2026-12-26", p.journal.item(id)?.log)
            assertNotNull(p.journal.item(id)?.done)
            assertEquals(1, p.journal.items().count { it.text == "Water the ficus" })
            assertTrue("> Water the ficus" in p.texts())
        }
        assertEquals(dump(a), dump(b))
    }

    @Test
    fun rewordedOnBoth() = pair { a, b, both ->
        val id = a.log("Call plumber")
        both()
        a.journal.change(id, "text" to "Call plumber re boiler")
        Thread.sleep(80)
        b.journal.change(id, "text" to "Email plumber")
        both()
        for (p in listOf(a, b)) {
            assertEquals("Email plumber", p.journal.item(id)?.text)
            assertEquals(listOf("Call plumber re boiler"), p.journal.conflicts(id).map { it.value })
        }
        b.journal.settle(b.journal.conflicts(id)[0], true)
        both()
        assertEquals("Call plumber re boiler", a.journal.item(id)?.text)
        assertTrue(a.journal.conflicts(id).isEmpty())
    }

    @Test
    fun futureDatesLeaveAMark() = pair { a, b, both ->
        a.log("Dentist Jan 14 3pm", Kind.event)
        both()
        assertTrue("Dentist" in b.texts("f/2027-01"))
        assertTrue("< Dentist" in b.texts())
    }

    @Test
    fun lostReplyThenRestart() = pair { a, b, _ ->
        val id = a.log("Sent but not confirmed")
        a.link.sync(a.store.meta, a.store.outgoing(500))
        a.journal = a.open()
        assertTrue(a.store.waiting > 0)
        b.sync()
        b.journal.change(id, "text" to "Edited after")
        b.sync()
        a.sync()
        assertEquals("Edited after", a.journal.item(id)?.text)
        assertTrue(a.journal.conflicts(id).isEmpty())
        assertEquals(0, a.store.waiting)
    }

    @Test
    fun clockAYearAhead() {
        val fast = Phone("Fast") { System.currentTimeMillis() + 365 * 86400_000L }
        val b = Phone("B")
        val id = fast.log("Written in the future")
        fast.sync()
        b.sync()
        assertNotNull(b.journal.item(id))
        Thread.sleep(30)
        b.journal.change(id, "text" to "Edited in the present")
        b.sync()
        fast.sync()
        assertEquals("Edited in the present", fast.journal.item(id)?.text)
    }

    @Test
    fun manyThreadsAtOnce() = pair { a, b, both ->
        val writers = (1..4).map { t -> thread { repeat(60) { a.log("T$t-$it") } } }
        repeat(20) { a.sync() }
        writers.forEach { it.join() }
        both()
        assertEquals(240, b.journal.items().count { it.text.matches(Regex("T\\d-\\d+")) })
    }

    @Test
    fun theServerHasNothingToRead() {
        if (!sealed) return
        val a = Phone("A")
        val id = a.log("Only for my own eyes")
        a.sync()
        val seen = a.http.call("GET", "/api/export").toString()
        for (word in listOf("Only for my", today, id)) assertFalse(word, word in seen)
        assertEquals("sealed", assertThrows(Refused::class.java) { exchange(a.store, a.http) }.reason)
    }

    @Test
    fun waitWakesUp() = pair { a, b, both ->
        both()
        var woke = 0L
        val t = thread { woke = b.link.wait(b.store.meta) }
        Thread.sleep(100)
        a.log("Wake up")
        a.sync()
        t.join(3000)
        assertTrue(woke > b.store.meta.cursor)
    }

    @Test
    fun aDeviceEmptiesWhatWasDeletedLongAgo() {
        var now = System.currentTimeMillis()
        val month = 30 * 86_400_000L
        val j = Journal(Store(Clock("solo") { now }, MemoryDisk())) { now }
        fun log(text: String) = j.add(Captured(text), Kind.note, page, today).id
        val (old, kept, back) = listOf("Old secret", "Kept", "Brought back").map(::log)
        j.remove(old)
        j.remove(back)()
        now += month + 86_400_000L
        val recent = log("Deleted lately")
        j.remove(recent)
        assertEquals(1, j.erase(now - month))
        assertEquals(
            listOf("", "Kept", "Brought back", "Deleted lately"),
            listOf(old, kept, back, recent).map { j.store.get(it, "text").string },
        )
        assertEquals(0, j.erase(now - month))
    }

    @Test
    fun wrongPasswordAndWrongAddress() {
        assertThrows(SignInNeeded::class.java) { Http(address).signInWithServerPassword("nope", "X") }
        assertThrows(java.io.IOException::class.java) { Http("http://127.0.0.1:1").signInWithServerPassword(PASS, "X") }
        assertEquals("https://journal.example.com", Http.cleanAddress(" journal.example.com/ "))
    }

    @Test
    fun remindersOnlyInTheFirstDays() {
        val j = Journal(Store(Clock("solo"), MemoryDisk()))
        j.add(Captured("Snow"), Kind.note, "d/2026-12-30", "2026-12-30")
        assertEquals(listOf("m:2026-12"), j.reviewsToRemind("2027-01-01")) // a Friday
        assertEquals(emptyList<String>(), j.reviewsToRemind("2026-12-31"))
        assertEquals(listOf("w:2026-12-28"), j.reviewsToRemind("2027-01-04"))
        assertEquals(emptyList<String>(), j.reviewsToRemind("2027-01-07"))
        j.setFirstWeekday(0)
        assertEquals(listOf("w:2026-12-27", "m:2026-12"), j.reviewsToRemind("2027-01-03"))
        j.finishReview("m:2026-12")
        assertEquals(listOf("w:2026-12-27"), j.reviewsToRemind("2027-01-03"))
    }

    @Test
    fun migrationAndReviews() {
        val p = Phone("Solo")
        val j = Journal(Store(Clock("solo"), MemoryDisk()))
        assertNull(j.nudge(today))
        val old = j.add(Captured("Old"), Kind.task, "d/2026-12-22", "2026-12-22").id
        val kid = j.add(Captured("Part of it"), Kind.note, "d/2026-12-22", "2026-12-22", parent = old).id
        assertEquals(Nudge(Nudge.What.day, 1), j.nudge(today))
        assertEquals(listOf("Part of it"), j.page("d/2026-12-22")[0].children.map { it.item.text })
        val undo = j.move(old, page, today)
        assertEquals(page, j.item(kid)?.log)
        assertEquals(1, j.timesMoved(old))
        undo()
        assertEquals("d/2026-12-22", j.item(old)?.log)
        assertEquals(0, j.timesMoved(old))
        j.schedule(old, "2027-01-03", today)
        assertEquals("f/2027-01", j.item(old)?.log)
        assertEquals(1, j.waitingFor("2027-01").size) // the note goes with its task
        assertEquals("Old", j.dayPage("2027-01-03", "2027-01-03").also.single().text)
        assertEquals(Nudge.What.review, j.nudge("2026-12-29")?.kind ?: Nudge.What.review)
        p.http.letGo()
    }

    /** Opening a whole journal on a slow phone takes long, and nothing takes as long before the request. */
    @Test
    fun clockComesFromTheRequestAlone() {
        val phone = Phone("Slow")
        val slow =
            object : Link by phone.link {
                override fun sync(meta: Meta, changes: List<Pending>, proof: String) =
                    phone.link.sync(meta, changes, proof).also { Thread.sleep(400) }
            }
        exchange(phone.store, slow, phone.wall)
        assertTrue("${phone.store.clock.offset}", kotlin.math.abs(phone.store.clock.offset) < 100)
    }

    @Test
    fun anotherKey() {
        if (!sealed) return
        val phone = Phone("Phone")
        val id = phone.log("Water the ficus")
        phone.sync()
        // The server takes nothing that is encrypted with a key from before, not even from a device that has this one.
        val other = Seal(newJournalKey())
        val store = Store(Clock("other"), MemoryDisk())
        Journal(store).add(capture("Lost", today), Kind.task, page, today)
        assertEquals(
            "sealed",
            assertThrows(Refused::class.java) { exchange(store, SealedLink(phone.http, other)) }.reason,
        )
        // Older apps don't say which key they use, so there may be something that nothing can read.
        val change = other.seal(store.outgoing(1).single())
        phone.http.call(
            "POST",
            "/api/sync",
            buildJsonObject {
                put("sealed", true)
                putJsonArray("changes") { add(change.toJson()) }
            },
        )
        phone.sync()
        val fresh = Phone("Fresh")
        fresh.sync()
        assertEquals("Water the ficus", fresh.journal.item(id)?.text)
        assertEquals(dump(phone), dump(fresh))
    }

    /** A file from a phone without a server goes into a journal that syncs, and the server takes all of it. */
    @Test
    fun importedFileSyncs() = pair { a, b, both ->
        val mine = a.log("Reworded here since")
        val before = readExport(export(a.journal.store))
        a.journal.change(mine, "text" to "The later words")
        both()
        val alone = Journal(Store(Clock("alone"), MemoryDisk(), alone = true))
        val id = alone.add(Captured("From the file"), Kind.note, page, today).id
        assertEquals("nothing waits for a server", 0, alone.store.waiting)
        val file = before + readExport(export(alone.store))
        assertEquals("only what is new", 1, a.journal.store.bring(file))
        assertEquals(1, a.journal.store.waiting)
        both()
        assertEquals("From the file", b.journal.item(id)!!.text)
        assertEquals("The later words", b.journal.item(mine)!!.text)
        assertEquals(dump(a), dump(b))
    }

    /** The server's own export has the same format. */
    @Test
    fun theServersExportCanBeRead() = pair { a, _, both ->
        if (sealed) return@pair // the server has nothing to export
        val id = a.log("On the server")
        both()
        val alone = Store(Clock("alone"), MemoryDisk(), alone = true)
        alone.bring(readExport(a.http.call("GET", "/api/export").toString()))
        assertEquals("On the server", Journal(alone).item(id)!!.text)
        assertEquals(0, alone.waiting)
    }
}

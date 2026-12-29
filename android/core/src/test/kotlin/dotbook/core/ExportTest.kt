package dotbook.core

import org.junit.Assert.*
import org.junit.Test

class ExportTest {
    private val page = "d/2026-12-25"

    private fun refused(file: String) = assertThrows(file, NotAnExport::class.java) { readExport(file) }

    private fun file(id: String = "a1", ts: String = "0mj000000-000-abcd", value: String = "\"x\"") =
        """{"format":1,"records":[{"id":"$id","type":"item","f":{"text":{"v":$value,"ts":"$ts","seen":[]}}}]}"""

    @Test
    fun comesBackTheSame() {
        val j = Journal(Store(Clock("alone"), MemoryDisk(), alone = true))
        val id = j.add(Captured("Pay rent"), Kind.task, page, "2026-12-25").id
        j.setDone(id, true)
        j.tick(j.addHabit("Walk", 3), "2026-12-25", true)
        val other = Store(Clock("other"), MemoryDisk(), alone = true)
        other.bring(readExport(export(j.store)))
        fun all(s: Store) = s.read { r -> r.mapValues { it.value.f.toMap() } }
        assertEquals(all(j.store), all(other))
        assertEquals("a second time", 0, other.bring(readExport(export(j.store))))
    }

    @Test
    fun refusesWhatTheServerWould() {
        assertEquals(1, readExport(file()).size)
        for (bad in listOf("", "[]", "{}", "a picture", """{"format":2,"records":[]}""", """{"format":1}""")) refused(
            bad
        )
        refused(file(id = "no spaces"))
        refused(file(ts = "yesterday"))
        refused(file(value = "\"" + "x".repeat(300_000) + "\""))
    }

    /** A phone whose clock was years ahead must not leave entries that can't be edited until then. */
    @Test
    fun stampsFromTheFutureBecomeNow() {
        val s = Store(Clock("alone"), MemoryDisk(), alone = true)
        s.bring(readExport(file(ts = "zzzzzzzzz-000-abcd")))
        s.edit(listOf(Edit("a1", "item", mapOf("text" to v("after")))))
        assertEquals("after", s.get("a1", "text").string)
        assertTrue(Clock.stampMs(s.read { it["a1"]!!.f["text"]!!.ts }) < System.currentTimeMillis() + 1000)
    }
}

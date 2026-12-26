package dotbook.core

import java.io.File
import java.util.Random
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/**
 * Where entries show: the cases shared with the browser app, then thousands of random edits that must never break the
 * rules.
 */
class PagesTest {
    private class Book {
        var wall = 1798200000000L // 2026-12-25, noon
        var today = "2026-12-25"
        val journal = Journal(Store(Clock("test") { ++wall }, MemoryDisk())) { ++wall }
        private var undo: Undo = {}

        private fun log(l: String) =
            if (l.startsWith("c/")) "c/" + journal.collections().single { it.title == l.drop(2) }.id else l

        fun item(text: String) = journal.items().single { it.text == text }

        private fun JsonObject.opt(k: String) = this[k]?.jsonPrimitive?.contentOrNull

        fun run(step: JsonArray) {
            fun s(n: Int) = step[n].jsonPrimitive.content
            fun yes() = step[2].jsonPrimitive.boolean
            fun id() = item(s(1)).id
            val j = journal
            undo =
                when (s(0)) {
                    "add" ->
                        j.add(
                                capture(s(3), today),
                                Kind.valueOf(s(2)),
                                log(s(1)),
                                today,
                                step.getOrNull(4)?.jsonObject?.get("keep")?.jsonPrimitive?.boolean,
                            )
                            .undo
                    "raw" ->
                        j.store.edit(
                            listOf(
                                Edit(
                                    s(1),
                                    "item",
                                    mapOf(
                                        "text" to v(s(1)),
                                        "kind" to v(s(2)),
                                        "log" to v(s(3)),
                                        "date" to v(s(4)),
                                        "order" to v(1),
                                        "created" to v(1),
                                    ),
                                )
                            )
                        )
                    "when" ->
                        step[2].jsonObject.let {
                            j.setWhen(id(), When(it.opt("date"), it.opt("time"), it.opt("by") == "true"), today)
                        }
                    "move" -> j.move(id(), log(s(2)), today)
                    "schedule" ->
                        if (s(2).length == 10) j.schedule(id(), s(2), today) else j.scheduleMonth(id(), s(2), today)
                    "kind" -> j.setKind(id(), Kind.valueOf(s(2)), today)
                    "done" -> j.setDone(id(), yes())
                    "drop" -> j.setDropped(id(), yes())
                    "remove" -> j.remove(id())
                    "nest" -> j.nest(id(), yes())
                    "shift" -> j.shift(id(), s(2).toInt())
                    "collection" -> {
                        j.addCollection(s(1));
                        {}
                    }
                    "review" -> j.finishReview(s(1))
                    "today" -> {
                        today = s(1);
                        {}
                    }
                    "undo" -> {
                        undo();
                        {}
                    }
                    else -> error(s(0))
                }
        }

        private fun words(i: Item) = (if (i.done != null) "x " else if (i.dropped) "~ " else "") + i.text

        private fun lines(ls: List<Line>, indent: String = ""): List<String> = ls.flatMap {
            listOf(
                indent +
                    (when (it.sign) {
                        Sign.migrated -> "> "
                        Sign.scheduled -> "< "
                        null -> ""
                    }) +
                    words(it.item)
            ) + lines(it.children, "  ")
        }

        private fun arr(l: List<String>) = JsonArray(l.map(::JsonPrimitive))

        fun see(what: String): JsonElement {
            val w = what.split(" ")
            val j = journal
            fun also(l: List<Item>) = l.map { "@ " + words(it) }
            return when (w[0]) {
                "day" -> j.dayPage(w[1], today).let { arr(also(it.also) + lines(it.lines)) }
                "month" ->
                    j.monthPage(w[1]).let { p ->
                        JsonObject(
                            p.days
                                .filterValues { it.isNotEmpty() }
                                .map { (d, l) -> d.drop(8).toInt().toString() to arr(l.map(::words)) }
                                .toMap() + if (p.list.isEmpty()) emptyMap() else mapOf("list" to arr(lines(p.list)))
                        )
                    }
                "future" ->
                    JsonObject(
                        j.futurePage(today)
                            .associate { it.month to arr(lines(it.lines) + also(it.also)) }
                            .filterValues { it.isNotEmpty() }
                    )
                "left" -> arr(j.leftOpen(today).map(::words))
                "waiting" -> arr(j.waitingFor(monthOf(today)).map(::words))
                "nudge" -> j.nudge(today)?.let { JsonPrimitive("${it.kind} ${it.count}") } ?: JsonNull
                "due" -> arr(j.dueReviews(today))
                "events" -> arr(j.written(Kind.event, w[1], w[2]).map(::words))
                "ahead" -> arr(j.comingUp(w[1], w[2]).map(::words))
                else -> arr(lines(j.page(log(what))))
            }
        }

        fun state() = journal.items().sortedBy { it.id }.toString()
    }

    @Test
    fun sharedCases() {
        val spec = Json.parseToJsonElement(File(System.getProperty("repo"), "spec/journal.json").readText()).jsonObject
        val wrong = ArrayList<String>()
        for (c in spec["cases"]!!.jsonArray.map { it.jsonObject }) {
            val b = Book()
            for (step in c["do"]!!.jsonArray) b.run(step.jsonArray)
            for ((what, want) in c["see"]!!.jsonObject) {
                if (what.startsWith("item ")) {
                    val i = b.item(what.drop(5))
                    val has =
                        mapOf(
                            "log" to i.log,
                            "date" to i.date,
                            "time" to i.time,
                            "by" to i.by.toString(),
                            "kind" to i.kind.name,
                        )
                    for ((k, v) in want.jsonObject) {
                        val w = v.jsonPrimitive.contentOrNull
                        if (if (w?.startsWith("c/") == true) has[k]?.startsWith("c/") != true else has[k] != w)
                            wrong += "${c.text("name")}\n  $what $k: wanted $w, got ${has[k]}"
                    }
                } else b.see(what).let { if (it != want) wrong += "${c.text("name")}\n  $what: wanted $want, got $it" }
            }
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test
    fun lookingBack() {
        fun journal(first: Int = 1) = Book().journal.also { it.setFirstWeekday(first) }
        val j = journal()
        assertEquals(
            listOf(ReviewMonth("2026-12", listOf("2026-12-07", "2026-12-14", "2026-12-21"))),
            j.reviewMonths("2026-12-25"),
        )
        j.add(Captured("Older"), Kind.note, "d/2026-11-20", "2026-11-20")
        assertEquals(listOf("2026-12", "2026-11"), j.reviewMonths("2026-12-25").map { it.month })
        assertEquals(
            "the week that began last month",
            listOf(
                ReviewMonth("2027-01", emptyList()),
                ReviewMonth("2026-12", listOf("2026-12-07", "2026-12-14", "2026-12-21", "2026-12-28")),
            ),
            journal().reviewMonths("2027-01-02"),
        )
        val sundays = journal(0)
        sundays.finishReview("w:2026-12-07")
        sundays.answer("w:2026-12-13", 0, "Well")
        sundays.answer("w:2026-12-14", 0, "")
        assertEquals(
            listOf("2026-12-06", "2026-12-07", "2026-12-13", "2026-12-20"),
            sundays.reviewMonths("2026-12-25")[0].weeks,
        )
        assertEquals(
            listOf(Stage.done, Stage.begun, null),
            listOf("w:2026-12-07", "w:2026-12-13", "w:2026-12-14").map(sundays::reviewStage),
        )
    }

    @Test
    fun aMonthInWeeks() {
        assertEquals(4, monthWeeks("2027-02", 1).size)
        assertEquals(
            listOf(null, "2027-03-01", "2027-03-02", "2027-03-03", "2027-03-04", "2027-03-05", "2027-03-06"),
            monthWeeks("2027-03", 0)[0],
        )
        assertEquals("28–3", weekRange("2026-12-28"))
    }

    @Test
    fun whateverYouDo() {
        for (seed in 1L..150L) {
            val b = Book()
            val r = Random(seed)
            b.journal.addCollection("One")
            b.journal.addCollection("Two")
            repeat(60) { n ->
                val before = b.state()
                val undo = Rules.edit(b.journal, b.today, r, "$n")
                if (r.nextInt(3) == 0) {
                    undo()
                    assertEquals("seed $seed, step $n, undone", before, b.state())
                } else if (r.nextInt(20) == 0) b.today = addDays(b.today, listOf(1, 1, 7, 35)[r.nextInt(4)])
                val wrong = Rules.broken(b.journal, b.today)
                if (wrong.isNotEmpty())
                    fail("seed $seed, step $n: ${wrong.take(3).joinToString("\n")}\nbefore: $before")
            }
        }
    }
}

package dotbook.core

import java.util.Random

/**
 * What always holds for the pages, and random edits to try to break it. The browser app's test/rules.ts has the same.
 */
object Rules {
    private fun List<Line>.flat() = flatMap { listOf(it) + it.children }

    private fun List<Line>.live() = flat().filter { it.sign == null }.map { it.item.id }

    /** [merged] is after two devices changed the same things, when only what shows is certain. */
    fun broken(j: Journal, today: String, merged: Boolean = false): List<String> {
        val out = ArrayList<String>()
        fun say(ok: Boolean, i: Item, what: String) {
            if (!ok) out += "$what: $i"
        }
        fun once(ids: List<String>, where: String) {
            if (ids.toSet().size != ids.size) out += "twice $where"
        }
        val items = j.items()
        val now = monthOf(today)
        val future = j.futurePage(today)
        for (s in future) once(s.lines.flat().map { it.item.id } + s.also.map { it.id }, "in future ${s.month}")
        val ahead = future.flatMap { s -> s.lines.live() + s.also.map { it.id } }.groupingBy { it }.eachCount()
        for (s in future) for (l in s.lines.flat()) if (l.sign != null && l.item.id in ahead && !l.item.dropped)
            out += "a mark in ${s.month} for what is still in the future log"
        val months =
            items
                .flatMap { listOf(it.date?.take(7), it.log.drop(2)) }
                .filterNotNull()
                .filter { Regex("\\d{4}-\\d\\d").matches(it) }
                .distinct()
                .associateWith(j::monthPage)
        for ((m, p) in months) once(
            p.days.values.flatten().map { it.id } + p.list.flat().map { it.item.id },
            "in month $m",
        )
        val days =
            (listOf(today) + items.flatMap { listOf(it.date, dayOfLog(it.log)) }.filterNotNull())
                .distinct()
                .associateWith { j.dayPage(it, today) }
        for ((d, p) in days) once(p.also.map { it.id } + p.lines.flat().map { it.item.id }, "on day $d")
        fun onDay(day: String, id: String) = days[day]!!.let { p -> p.also.any { it.id == id } || id in p.lines.live() }
        val filled = j.filled()
        for ((d, p) in days) if (d != today && (d in filled.days) != (p.also.isNotEmpty() || p.lines.isNotEmpty()))
            out += "the picker is wrong about $d"
        for ((m, p) in months) if (
            m !in filled.months && (p.list.isNotEmpty() || p.days.values.any { it.isNotEmpty() })
        )
            out += "the picker misses $m"
        for (i in items) {
            val page = i.log.drop(2)
            when (i.log[0]) {
                'd' -> say(onDay(page, i.id), i, "missing from its day")
                'm' ->
                    say(
                        i.dropped ||
                            months[page]!!.let { p ->
                                i.id in p.list.live() || p.days.values.any { l -> l.any { it.id == i.id } }
                            },
                        i,
                        "missing from its month",
                    )
                'c' -> say(i.id in j.page(i.log).live(), i, "missing from its collection")
                'f' -> if (page > now && !i.dropped) say(ahead[i.id] == 1, i, "not in the future log once")
            }
            if (i.date != null && !i.dropped) {
                val m = months[monthOf(i.date)]!!
                say(onDay(i.date, i.id), i, "not on the day it is dated")
                say(m.days[i.date]!!.any { it.id == i.id }, i, "not in the calendar")
                say(m.list.flat().none { it.item.id == i.id }, i, "in the calendar and in the list")
                if (monthOf(i.date) > now) say(ahead[i.id] == 1, i, "dated ahead but not in the future log once")
            }
            say((ahead[i.id] ?: 0) <= 1, i, "more than once in the future log")
            if (merged) continue
            if (i.by) say(i.date != null && i.kind == Kind.task, i, "due without a date")
            if (i.log[0] == 'm' && i.date != null) say(i.by, i, "dated but still in a month list")
        }
        return out
    }

    private fun <T> Random.pick(vararg l: T): T = l[nextInt(l.size)]

    fun edit(j: Journal, today: String, r: Random, n: String): Undo {
        fun day() = addDays(today, r.pick(-40, -7, -2, -1, 0, 0, 1, 2, 5, 9, 30, 70, 400))
        val collections = j.collections().map { "c/${it.id}" }.toTypedArray()
        val kind = Kind.entries[r.nextInt(3)]
        val items = j.items()
        if (items.isEmpty() || r.nextInt(4) == 0) {
            val date = if (r.nextBoolean()) day() else null
            val from =
                r.pick(
                    "d/$today",
                    "d/$today",
                    "d/" + day(),
                    "m/" + monthOf(day()),
                    "f/" + monthOf(addDays(today, r.pick(32, 63, 400))),
                    "f/someday",
                    *collections,
                )
            return j.add(
                    Captured(
                        "Entry $n",
                        null,
                        date,
                        null,
                        if (r.nextInt(3) == 0) "09:00" else null,
                        date != null && r.nextInt(3) == 0,
                    ),
                    kind,
                    from,
                    today,
                    r.pick(null, null, true, false),
                )
                .undo
        }
        val id = items[r.nextInt(items.size)].id
        return when (r.nextInt(11)) {
            0,
            1 ->
                j.setWhen(
                    id,
                    When(if (r.nextInt(4) == 0) null else day(), r.pick(null, "10:30"), r.nextInt(3) == 0),
                    today,
                )
            2 -> j.move(id, r.pick("d/$today", "d/" + addDays(today, 1), "m/" + monthOf(today), *collections), today)
            3 -> j.schedule(id, addDays(today, r.pick(0, 1, 5, 40)), today)
            4 -> j.scheduleMonth(id, r.pick(monthOf(today), monthOf(addDays(today, 32)), "someday"), today)
            5 -> j.setKind(id, kind, today)
            6 -> j.setDone(id, r.nextInt(5) < 3)
            7 -> j.setDropped(id, r.nextBoolean())
            8 -> j.nest(id, r.nextInt(3) > 0)
            9 -> j.shift(id, r.pick(-1, 1))
            else -> j.remove(id)
        }
    }
}

package dotbook.core

// What the pages show and what the buttons do, on top of the store. The browser app's journal.ts has the same rules.

data class Item(
    val id: String,
    val kind: Kind,
    val text: String,
    val body: String,
    val log: String,
    val order: Double,
    val date: String?,
    val time: String?,
    val by: Boolean,
    val parent: String?,
    val done: Long?,
    val dropped: Boolean,
    val star: Boolean,
    val idea: Boolean,
    val created: Long,
) {
    val isOpen
        get() = kind == Kind.task && done == null && !dropped

    /** The day a bullet stands on: the one it is dated, or the daily page an undated one was written on. */
    val dayOn: String?
        get() = date?.takeIf { !by } ?: dayOfLog(log)
}

data class When(val date: String?, val time: String?, val by: Boolean = false)

/** also is what belongs on a page by its date but lives on another one. */
data class DayView(val also: List<Item>, val lines: List<Line>)

data class MonthView(val days: Map<String, List<Item>>, val list: List<Line>)

data class FutureSection(val month: String, val lines: List<Line>, val also: List<Item>)

enum class Sign {
    migrated,
    scheduled,
}

/** A bullet as it stands on one page. [sign] is what it left behind when it moved on. */
data class Line(val item: Item, val order: Double, val sign: Sign? = null, val children: List<Line> = emptyList())

data class Collection(val id: String, val title: String, val order: Double, val archived: Boolean)

data class Habit(val id: String, val name: String, val goal: Int, val order: Double, val archived: Boolean)

data class Conflict(val id: String, val item: String, val field: String, val value: String)

/** The days and months that have something on their page. */
data class Filled(val days: Set<String>, val months: Set<String>)

data class ReviewMonth(val month: String, val weeks: List<String>)

enum class Stage {
    done,
    begun,
}

data class ReviewState(val answers: List<String>, val done: Long?)

data class Nudge(val kind: What, val count: Int, val id: String? = null) {
    enum class What {
        day,
        month,
        conflict,
        review,
    }
}

data class Added(val id: String, val at: Place, val undo: Undo)

typealias Undo = () -> Unit

fun isFuture(log: String) = log.startsWith("f/")

private val byOrder = compareBy<Item>({ it.order }, { it.id })
private val byDate = compareBy<Item>({ it.date ?: "z" }, { it.time ?: "" }, { it.order }, { it.id })

private fun List<Line>.flat() = flatMap { listOf(it) + it.children }

/** The same lines with every bullet once: none that the page shows elsewhere, and no mark next to the bullet itself. */
private fun once(lines: List<Line>, elsewhere: Set<String>): List<Line> {
    val live = lines.flat().filter { it.sign == null }.map { it.item.id }.toSet()
    val seen = HashSet<String>()
    fun keep(l: Line) = l.item.id !in elsewhere && !(l.sign != null && l.item.id in live) && seen.add(l.item.id)
    return lines.flatMap { l ->
        val kept = keep(l)
        val children = l.children.filter(::keep)
        if (kept) listOf(l.copy(children = children)) else children
    }
}

private fun liveOnly(lines: List<Line>) = lines.flatMap { l ->
    val children = l.children.filter { it.sign == null }
    if (l.sign != null) children else listOf(l.copy(children = children))
}

class Journal(val store: Store, private val now: () -> Long = System::currentTimeMillis) {
    /** Called on every read, so that whatever is drawing knows to draw again when the journal changes. */
    @Volatile var onRead: () -> Unit = {}
    @Volatile private var cache: List<Item>? = null

    init {
        store.subscribe { cache = null }
    }

    // ---- reading ----

    private fun <T> all(type: String, fn: (Rec) -> T): List<T> = read { recs ->
        recs.values.filter { it.type == type && !it.f["deleted"]?.v.truthy }.map(fn)
    }

    private fun <T> read(fn: (Map<String, Rec>) -> T): T {
        onRead()
        return store.read(fn)
    }

    private fun get(id: String, field: String) = read { it[id]?.f?.get(field)?.v }

    private fun Rec.s(k: String) = f[k]?.v.string

    private fun Rec.b(k: String) = f[k]?.v.truthy

    private fun Rec.n(k: String) = f[k]?.v.number

    private fun toItem(r: Rec) =
        Item(
            r.id,
            Kind.entries.find { it.name == r.s("kind") } ?: Kind.task,
            r.s("text"),
            r.s("body"),
            r.s("log"),
            r.n("order"),
            r.s("date").ifEmpty { null },
            r.s("time").ifEmpty { null },
            r.b("by"),
            r.s("parent").ifEmpty { null },
            r.n("done").toLong().takeIf { it != 0L },
            r.b("dropped"),
            r.b("star"),
            r.b("idea"),
            r.n("created").toLong(),
        )

    fun items(): List<Item> {
        onRead()
        return cache ?: all("item", ::toItem).also { cache = it }
    }

    fun item(id: String): Item? = read { it[id] }?.takeIf { it.type == "item" && !it.b("deleted") }?.let(::toItem)

    private class Mark(val id: String, val item: String, val log: String, val order: Double, val to: String)

    private fun marks() = all("mark") { Mark(it.id, it.s("item"), it.s("log"), it.n("order"), it.s("to")) }

    fun page(log: String): List<Line> {
        val items = items()
        val byId = items.associateBy { it.id }
        val lines =
            (items.filter { it.log == log }.map { Line(it, it.order) } +
                    marks()
                        .filter { it.log == log }
                        .mapNotNull { m ->
                            byId[m.item]
                                ?.takeIf { it.log != log }
                                ?.let { Line(it, m.order, if (isFuture(m.to)) Sign.scheduled else Sign.migrated) }
                        })
                .sortedWith(compareBy({ it.order }, { it.item.id }))
        val here = lines.associateBy { it.item.id }
        // Only one level deep. A bullet whose parent is on another page, or is itself nested, stands on its own.
        fun above(l: Line) = l.item.parent?.let { here[it] }?.takeIf { it !== l && it.item.parent !in here.keys }
        val nested = lines.filter { above(it) != null }.groupBy { it.item.parent }
        return lines.filter { above(it) == null }.map { it.copy(children = nested[it.item.id].orEmpty()) }
    }

    /**
     * A day: what was written there, and also what is dated that day but lives on another page. Today adds what is
     * overdue.
     */
    fun dayPage(day: String, today: String) = dayPage(day, today) { it.isOpen }

    /**
     * Today without what has left the page, for the home screen. What was overdue and got finished today stays, because
     * there is no Undo there: it can be pressed again.
     */
    fun homePage(today: String, dayOf: (Long) -> String): DayView {
        val view = dayPage(today, today) { it.isOpen || (it.kind == Kind.task && it.done?.let(dayOf) == today) }
        return view.copy(lines = liveOnly(view.lines))
    }

    private fun dayPage(day: String, today: String, late: (Item) -> Boolean): DayView {
        val log = "d/$day"
        val also =
            items()
                .filter { i ->
                    i.date != null &&
                        !i.dropped &&
                        i.log != log &&
                        (i.date == day || (day == today && i.date < today && late(i) && dayOfLog(i.log) == null))
                }
                .sortedWith(byDate)
        return DayView(also, once(page(log), also.map { it.id }.toSet()))
    }

    /** A month: every dated bullet on its day, and the rest in the list. Nothing is in both. */
    fun monthPage(month: String): MonthView {
        val days = calendar(month)
        return MonthView(
            days,
            once(page("m/$month") + liveOnly(page("f/$month")), days.values.flatten().map { it.id }.toSet()),
        )
    }

    /** The months ahead, then someday. */
    fun futurePage(today: String): List<FutureSection> {
        val now = monthOf(today)
        fun section(i: Item): String? {
            if (i.date != null && monthOf(i.date) > now) return monthOf(i.date)
            if (i.log.startsWith("c/")) return null
            return (if (i.log == "f/someday") "someday" else i.log.drop(2).take(7)).takeIf { it > now }
        }
        val by = items().filter { !it.dropped }.groupBy(::section)
        val ahead =
            by.filterKeys { it != null }
                .values
                .flatten()
                .map { it.id }
                .toSet() // a mark is only for what has left the future log
        return ((1..12).map { addMonths(now, it) } + by.keys.filterNotNull() + "someday").distinct().sorted().map {
            month ->
            val here = by[month].orEmpty()
            val own = page("f/$month") + liveOnly(page("m/$month"))
            val live = own.flat().filter { it.sign == null }.map { it.item.id }.toSet()
            val elsewhere =
                own.flat()
                    .filter { l ->
                        if (l.sign != null) l.item.id !in live && l.item.id in ahead
                        else !l.item.dropped && section(l.item) != month
                    }
                    .map { it.item.id }
                    .toSet()
            FutureSection(month, once(own, elsewhere), here.filter { it.id !in live }.sortedWith(byDate))
        }
    }

    /** A nested task goes with its open parent, so it isn't asked about by itself. */
    private fun parentMovesToo(i: Item) = i.parent?.let(::item)?.let { it.log == i.log && it.isOpen } ?: false

    /** Open tasks left on earlier days, oldest first: what a daily migration goes through. */
    fun leftOpen(before: String) =
        items()
            .filter { it.isOpen && it.log.startsWith("d/") && it.log.drop(2) < before && !parentMovesToo(it) }
            .sortedWith(compareBy<Item> { it.log }.then(byOrder))

    /** Open tasks on the task pages of earlier months. */
    fun leftInMonths(before: String) =
        items()
            .filter { it.isOpen && it.log.startsWith("m/") && it.log.drop(2) < before && !parentMovesToo(it) }
            .sortedWith(byOrder)

    /** Bullets the future log holds for this month or an earlier one. */
    fun waitingFor(month: String) =
        items()
            .filter {
                isFuture(it.log) &&
                    it.log != "f/someday" &&
                    it.log.drop(2) <= month &&
                    it.done == null &&
                    !it.dropped &&
                    !parentMovesToo(it)
            }
            .sortedWith(byDate)

    /** The calendar: everything with a date, and the events of each daily page. */
    fun calendar(month: String): Map<String, List<Item>> {
        val on =
            items()
                .filter { !it.dropped }
                .groupBy { it.date ?: dayOfLog(it.log)?.takeIf { _ -> it.kind == Kind.event } }
        return daysIn(month).associateWith { d ->
            on[d].orEmpty().sortedWith(compareBy<Item> { it.time ?: "" }.then(byOrder))
        }
    }

    /** The days and months that have something on their page, for the pickers. */
    fun filled(): Filled {
        val items = items()
        val ids = items.map { it.id }.toSet()
        val logs = items.map { it.log } + marks().filter { it.item in ids }.map { it.log }
        val days = (logs.mapNotNull(::dayOfLog) + items.filter { !it.dropped }.mapNotNull { it.date }).toSet()
        val lists =
            logs.filter { it.startsWith("m/") } + items.map { it.log }.filter { isFuture(it) && it != "f/someday" }
        return Filled(days, days.map(::monthOf).toSet() + lists.map { it.drop(2) })
    }

    fun comingUp(from: String, to: String) =
        items().filter { it.date != null && it.date in from..to && !it.dropped && it.done == null }.sortedWith(byDate)

    fun finished(from: String, to: String, dayOf: (Long) -> String) =
        items().filter { it.done != null && it.kind == Kind.task && dayOf(it.done) in from..to }.sortedBy { it.done }

    fun written(kind: Kind, from: String, to: String) =
        items()
            .filter { i -> i.kind == kind && i.dayOn?.let { it in from..to } == true && !i.dropped }
            .sortedWith(compareBy<Item> { it.dayOn }.then(byOrder))

    fun timesMoved(id: String): Int {
        val log = item(id)?.log
        return marks().count { it.item == id && it.log != log && (it.log.startsWith("d/") || it.log.startsWith("m/")) }
    }

    /** The collection a bullet came from, to offer it back. */
    fun cameFrom(id: String): Collection? {
        val log = item(id)?.log
        return marks()
            .firstOrNull { it.item == id && it.log.startsWith("c/") && it.log != log }
            ?.let { collection(it.log.drop(2)) }
    }

    private fun toCollection(r: Rec) = Collection(r.id, r.s("title"), r.n("order"), r.b("archived"))

    fun collections(archived: Boolean = false) =
        all("collection", ::toCollection)
            .filter { it.archived == archived }
            .sortedWith(compareBy({ it.order }, { it.id }))

    fun collection(id: String) = all("collection", ::toCollection).find { it.id == id }

    fun habits() =
        all("habit") {
                Habit(
                    it.id,
                    it.s("name"),
                    it.n("goal").toInt().takeIf { g -> g > 0 } ?: 7,
                    it.n("order"),
                    it.b("archived"),
                )
            }
            .filter { !it.archived }
            .sortedWith(compareBy({ it.order }, { it.id }))

    fun ticked(habit: String, day: String) = get("tick:$habit:$day", "on").truthy

    fun ticks(habit: String, days: List<String>) = days.count { ticked(habit, it) }

    fun conflicts(item: String? = null) =
        all("conflict") { r ->
                Conflict(r.id, r.s("item"), r.s("field"), r.s("value")).takeIf {
                    !r.b("resolved") && (item == null || it.item == item)
                }
            }
            .filterNotNull()
            // The server can't compare the words of an encrypted journal, so they may be the same.
            .filter {
                store.type(it.item) != null &&
                    !get(it.item, "deleted").truthy &&
                    it.value.isNotBlank() &&
                    it.value != get(it.item, it.field).string
            }

    fun review(id: String) =
        ReviewState((1..4).map { get(id, "a$it").string }, get(id, "done").number.toLong().takeIf { it != 0L })

    fun reviews() =
        all("review") { it.id to it.n("done").toLong().takeIf { d -> d != 0L } }.sortedByDescending { it.first.drop(2) }

    /** How far a review has come: finished, begun or not touched. */
    fun reviewStage(id: String): Stage? =
        review(id).let { r ->
            if (r.done != null) Stage.done else if (r.answers.any { it.isNotBlank() }) Stage.begun else null
        }

    /**
     * The months that can be looked back on, newest first, each with the weeks that start in it. It goes back to the
     * first page or review.
     */
    fun reviewMonths(today: String): List<ReviewMonth> {
        val kept = reviews().map { it.first }.filter { reviewStage(it) != null }
        val weeks =
            kept.filter { it.startsWith("w:") }.map { it.drop(2) } // also those from when weeks began on another day
        val now = weekStart(today, firstWeekday)
        val first = (filled().months + kept.map { it.drop(2).take(7) } + monthOf(now)).min()
        return generateSequence(monthOf(today)) { addMonths(it, -1) }
            .takeWhile { it >= first }
            .map { month ->
                val own = daysIn(month).filter { weekday(it) == firstWeekday && it <= now }
                ReviewMonth(month, (own + weeks.filter { monthOf(it) == month }).distinct().sorted())
            }
            .toList()
    }

    val firstWeekday: Int
        get() = get("settings", "weekStart")?.number?.toInt() ?: 1

    /** Whether times read 15:00 instead of 3 PM. */
    val hours24: Boolean
        get() = get("settings", "hours24").truthy

    /** A time as the person wants to read it. */
    fun clock(time: String) = timeLabel(time, hours24)

    /** The one thing worth a nudge now, most basic first. */
    fun nudge(today: String): Nudge? {
        val month = monthOf(today)
        leftOpen(today).size.let { if (it > 0) return Nudge(Nudge.What.day, it) }
        (waitingFor(month).size + leftInMonths(month).size).let { if (it > 0) return Nudge(Nudge.What.month, it) }
        conflicts().let { if (it.isNotEmpty()) return Nudge(Nudge.What.conflict, it.size, it[0].item) }
        return dueReviews(today).firstOrNull()?.let { Nudge(Nudge.What.review, 0, it) }
    }

    /** Last week and last month, if something was logged on their days and they haven't been reviewed. */
    fun dueReviews(today: String): List<String> {
        val week = weekStart(today, firstWeekday)
        val month = monthOf(today)
        return listOf(
                Triple("w:" + addDays(week, -7), addDays(week, -7), week),
                Triple("m:" + addMonths(month, -1), addMonths(month, -1) + "-01", "$month-01"),
            )
            .filter { (id, from, next) ->
                review(id).done == null && items().any { it.log >= "d/$from" && it.log < "d/$next" }
            }
            .map { it.first }
    }

    /** The due reviews to remind about: only for the first three days, in case the phone was off on the first. */
    fun reviewsToRemind(today: String): List<String> =
        dueReviews(today).filter {
            daysBetween(if (it[0] == 'w') weekStart(today, firstWeekday) else monthOf(today) + "-01", today) < 3
        }

    fun search(query: String): List<Item> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return items()
            .filter { i -> (i.text + " " + i.body).lowercase().let { t -> words.all { it in t } } }
            .sortedByDescending { it.created }
            .take(100)
    }

    fun pageName(log: String, today: String): String {
        val rest = log.drop(2)
        return when (log.take(1)) {
            "d" -> dayLabel(rest, today)
            "m" -> monthName(rest) + " tasks"
            "f" -> if (rest == "someday") "Someday" else "Future log, " + monthName(rest)
            else -> collection(rest)?.title ?: "a collection"
        }
    }

    // ---- writing ----

    private fun put(id: String, type: String, vararg f: Pair<String, Any?>): Undo =
        store.edit(listOf(Edit(id, type, f.associate { it.first to v(it.second) })))

    private fun mark(item: String, log: String, order: Double, to: String, at: Long) =
        Edit(
            "mark:$item:${log.replaceFirst('/', ':')}",
            "mark",
            mapOf("item" to v(item), "log" to v(log), "order" to v(order), "to" to v(to), "at" to v(at)),
        )

    fun add(
        c: Captured,
        kind: Kind,
        from: String,
        today: String,
        keep: Boolean? = null,
        star: Boolean = false,
        idea: Boolean = false,
        parent: String? = null,
    ): Added {
        val at = place(if (kind == Kind.task) c else c.copy(by = false), from, today, keep) // only a task can be due
        val id = randomId()
        val now = now()
        val f = LinkedHashMap<String, Value>()
        f["kind"] = v(kind.name)
        f["text"] = v(c.text)
        f["log"] = v(at.log)
        f["order"] = v(now)
        f["created"] = v(now)
        at.date?.let { f["date"] = v(it) }
        at.time?.let { f["time"] = v(it) }
        if (at.by) f["by"] = v(true)
        if (star) f["star"] = v(true)
        if (idea) f["idea"] = v(true)
        parent?.let { f["parent"] = v(it) }
        val edits = mutableListOf(Edit(id, "item", f))
        at.leaves?.let { edits += mark(id, it, now.toDouble(), at.log, now) }
        return Added(id, at, store.edit(edits))
    }

    /** Puts a bullet, and whatever is nested under it, on another page. A trace is the mark that the old page keeps. */
    private fun relocate(item: Item, log: String, f: Map<String, Value>, today: String, trace: Boolean): Undo {
        if (item.log == log) return store.edit(listOf(Edit(item.id, "item", f)))
        val now = now()
        val kids = items().filter { it.parent == item.id && it.log == item.log }.sortedWith(byOrder)
        val marks = marks()
        val edits = ArrayList<Edit>()
        (listOf(item) + kids).forEachIndexed { n, i ->
            val own =
                when {
                    n == 0 -> if (i.parent != null) f + ("parent" to v(null)) else f
                    i.date != null || i.time != null -> datesOn(i, log, today)
                    else -> emptyMap()
                }
            edits += Edit(i.id, "item", own + mapOf("log" to v(log), "order" to v(now + n)))
            if (trace) edits += mark(i.id, i.log, i.order, log, now)
            // Without a trace the move is a correction, so the marks that led here lead on.
            else
                for (m in marks) if (m.item == i.id && m.to == i.log) edits += Edit(m.id, "mark", mapOf("to" to v(log)))
        }
        return store.edit(edits)
    }

    private val noDate = mapOf("date" to v(null), "time" to v(null))

    /**
     * What becomes of a bullet's date on another page. A plan goes along with the page. A deadline stays what it is.
     */
    private fun datesOn(i: Item, log: String, today: String): Map<String, Value> {
        if (i.by || log.startsWith("c/")) return emptyMap()
        val day = dayOfLog(log)
        val apart =
            i.date != null &&
                dayOfLog(i.log) != null &&
                i.log != "d/${i.date}" // kept on the page it was written on, with a date of its own
        return when {
            apart && day != null && i.date >= day -> emptyMap()
            apart -> noDate
            day != null -> if (i.date != null || i.time != null || day > today) mapOf("date" to v(day)) else emptyMap()
            else -> if (i.date != null) noDate else emptyMap()
        }
    }

    /** A day still to come holds only plans, so moving one from there is a change of plan and leaves no trace. */
    private fun traces(log: String, today: String) = dayOfLog(log)?.let { it <= today } ?: true

    /** Migrates a bullet to another page. */
    fun move(id: String, log: String, today: String): Undo {
        val i = item(id)?.takeIf { it.log != log } ?: return {}
        return relocate(i, log, datesOn(i, log, today), today, traces(i.log, today))
    }

    /** Puts a bullet on a date: this month's go to that day, later ones to the future log. */
    fun schedule(id: String, date: String, today: String): Undo {
        val i = item(id) ?: return {}
        if (i.by) return move(id, "d/$date", today) // work on it that day; it is still due when it was
        return relocate(
            i,
            place(Captured("", date = date), "m/" + monthOf(today), today).log,
            mapOf("date" to v(date)),
            today,
            traces(i.log, today),
        )
    }

    fun scheduleMonth(id: String, month: String, today: String): Undo {
        val i = item(id) ?: return {}
        return relocate(
            i,
            (if (month == monthOf(today)) "m/" else "f/") + month,
            if (i.by) emptyMap() else noDate,
            today,
            traces(i.log, today),
        )
    }

    /** The page a bullet is on once it has this date: the same one that a new bullet with that date goes to. */
    fun pageWhen(i: Item, w: When, today: String): String {
        val (date, _, by) = settled(i, w)
        if ((date == i.date && by == i.by) || i.log.startsWith("c/")) return i.log
        if (date != null) return if (by) i.log else place(Captured("", date = date), i.log, today, false).log
        return dayOfLog(i.log)?.takeIf { it > today }?.let { "m/" + monthOf(it) } ?: i.log
    }

    private fun settled(i: Item, w: When): When {
        val date = w.date ?: w.time?.let { dayOfLog(i.log) } // a time on a daily page is a time that day
        return When(date, w.time, w.by && date != null && i.kind == Kind.task)
    }

    /** Gives a bullet a date or a time, changes them or takes them away. */
    fun setWhen(id: String, w: When, today: String): Undo {
        val i = item(id) ?: return {}
        val log = pageWhen(i, w, today)
        val was = dayOfLog(i.log)
        val trace =
            if (was != null) was <= today && !(dayOfLog(log)?.let { it <= today } ?: false)
            else i.log.startsWith("m/") && !log.drop(2).startsWith(i.log.drop(2))
        val s = settled(i, w)
        return relocate(i, log, mapOf("date" to v(s.date), "time" to v(s.time), "by" to v(s.by)), today, trace)
    }

    /** Only a task can have a deadline. As an event or a note it goes to the day itself. */
    fun setKind(id: String, kind: Kind, today: String): Undo {
        val i = item(id) ?: return {}
        if (!i.by || kind == Kind.task) return put(id, "item", "kind" to kind.name)
        return relocate(
            i,
            pageWhen(i, When(i.date, i.time), today),
            mapOf("kind" to v(kind.name), "by" to v(false)),
            today,
            traces(i.log, today),
        )
    }

    fun setDone(id: String, done: Boolean) =
        if (done) put(id, "item", "done" to now(), "dropped" to false) else put(id, "item", "done" to null)

    fun setDropped(id: String, dropped: Boolean) =
        if (dropped) put(id, "item", "dropped" to true, "done" to null) else put(id, "item", "dropped" to false)

    fun change(id: String, vararg f: Pair<String, Any?>) = put(id, "item", *f)

    fun remove(id: String): Undo =
        store.edit(
            items().filter { it.parent == id }.map { Edit(it.id, "item", mapOf("parent" to v(null))) } +
                Edit(id, "item", mapOf("deleted" to v(true)))
        )

    /** Moves a bullet one place up (-1) or down (1) among its neighbors on the page. */
    fun shift(id: String, by: Int): Undo {
        val page = page(item(id)?.log ?: return {})
        val row =
            if (page.any { it.item.id == id }) page
            else page.find { l -> l.children.any { it.item.id == id } }?.children ?: return {}
        val at = row.indexOfFirst { it.item.id == id }
        val over = row.getOrNull(at + by) ?: return {}
        val beyond = row.getOrNull(at + 2 * by)
        return put(
            id,
            "item",
            "order" to if (beyond != null) (over.order + beyond.order) / 2 else over.order + by * 1000,
        )
    }

    fun canNest(i: Item) = i.parent == null && page(i.log).indexOfFirst { it.item.id == i.id } > 0

    /** Nests a bullet under the one above it, or takes it out again. */
    fun nest(id: String, under: Boolean): Undo {
        if (!under) return put(id, "item", "parent" to null)
        val page = page(item(id)?.log ?: return {})
        val above = page.getOrNull(page.indexOfFirst { it.item.id == id } - 1) ?: return {}
        val kids = items().filter { it.parent == id }.map { it.id }
        return store.edit((listOf(id) + kids).map { Edit(it, "item", mapOf("parent" to v(above.item.id))) })
    }

    fun addCollection(title: String) = randomId().also { put(it, "collection", "title" to title, "order" to now()) }

    fun changeCollection(id: String, vararg f: Pair<String, Any?>) = put(id, "collection", *f)

    fun addHabit(name: String, goal: Int) =
        randomId().also { put(it, "habit", "name" to name, "goal" to goal, "order" to now(), "created" to now()) }

    fun changeHabit(id: String, vararg f: Pair<String, Any?>) = put(id, "habit", *f)

    fun tick(habit: String, day: String, on: Boolean) =
        put("tick:$habit:$day", "tick", "habit" to habit, "date" to day, "on" to on)

    fun answer(review: String, n: Int, text: String) = put(review, "review", "a${n + 1}" to text)

    fun finishReview(id: String, done: Boolean = true) = put(id, "review", "done" to if (done) now() else null)

    fun setHours24(on: Boolean) = put("settings", "settings", "hours24" to on)

    fun setFirstWeekday(day: Int) = put("settings", "settings", "weekStart" to day)

    /**
     * Empties the words of what was deleted before a time, and of conflicts that were settled before it. The server
     * does this for a journal that it can read. Returns how many entries it changed.
     */
    fun erase(before: Long): Int {
        val edits = store.read { recs ->
            fun long(r: Rec, field: String) = r.f[field]?.let { it.v.truthy && Clock.stampMs(it.ts) < before } == true
            val gone = recs.values.filter { long(it, "deleted") }.mapTo(HashSet()) { it.id }
            recs.values.mapNotNull { r ->
                val lost = r.type == "conflict" && r.f["item"]?.v.string in gone
                if (r.id !in gone && !lost && !(r.type == "conflict" && long(r, "resolved"))) return@mapNotNull null
                val f = LinkedHashMap<String, Value>()
                if (lost && r.f["resolved"]?.v?.truthy != true) f["resolved"] = v(true)
                // Words from a device that was offline may be newer than the deletion. The server empties its own
                // conflicts, some time after they were settled.
                if (!isServers(r.id))
                    for (k in WORDS[r.type].orEmpty()) r.f[k]?.let {
                        if (it.v.string.isNotEmpty() && Clock.stampMs(it.ts) < before) f[k] = v("")
                    }
                if (f.isEmpty()) null else Edit(r.id, r.type, f)
            }
        }
        if (edits.isNotEmpty()) store.edit(edits)
        return edits.size
    }

    fun settle(c: Conflict, useOther: Boolean): Undo {
        val type = store.type(c.item)
        val edits = ArrayList<Edit>()
        if (useOther && type != null) edits += Edit(c.item, type, mapOf(c.field to v(c.value)))
        edits += Edit(c.id, "conflict", mapOf("resolved" to v(true)))
        return store.edit(edits)
    }
}

/** The fields with a person's words. */
private val WORDS =
    mapOf(
        "item" to listOf("text", "body"),
        "collection" to listOf("title"),
        "habit" to listOf("name"),
        "conflict" to listOf("value"),
    )

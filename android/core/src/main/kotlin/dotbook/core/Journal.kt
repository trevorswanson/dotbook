package dotbook.core

// What the pages show and what the buttons do, on top of the store. The browser app's journal.ts has the same rules.

data class Item(
    val id: String, val kind: Kind, val text: String, val body: String, val log: String, val order: Double,
    val date: String?, val time: String?, val by: Boolean, val parent: String?,
    val done: Long?, val dropped: Boolean, val star: Boolean, val idea: Boolean, val created: Long,
) {
    val isOpen get() = kind == Kind.task && done == null && !dropped
}
enum class Sign { migrated, scheduled }
/** A bullet as it stands on one page. [sign] is what it left behind when it moved on. */
data class Line(val item: Item, val order: Double, val sign: Sign? = null, val children: List<Line> = emptyList())
data class Collection(val id: String, val title: String, val order: Double, val archived: Boolean)
data class Habit(val id: String, val name: String, val goal: Int, val order: Double, val archived: Boolean)
data class Conflict(val id: String, val item: String, val field: String, val value: String)
data class ReviewState(val answers: List<String>, val done: Long?)
data class Nudge(val kind: What, val count: Int, val id: String? = null) { enum class What { day, month, conflict, week } }
data class Added(val id: String, val at: Place, val undo: Undo)
typealias Undo = () -> Unit

fun isFuture(log: String) = log.startsWith("f/")
private val byOrder = compareBy<Item>({ it.order }, { it.id })
private val byDate = compareBy<Item>({ it.date ?: "z" }, { it.time ?: "" }, { it.order }, { it.id })

class Journal(val store: Store, private val now: () -> Long = System::currentTimeMillis) {
    /** Called on every read, so that whatever is drawing knows to draw again when the journal changes. */
    @Volatile var onRead: () -> Unit = {}
    @Volatile private var cache: List<Item>? = null
    init { store.subscribe { cache = null } }

    // ---- reading ----

    private fun <T> all(type: String, fn: (Rec) -> T): List<T> =
        read { recs -> recs.values.filter { it.type == type && !it.f["deleted"]?.v.truthy }.map(fn) }
    private fun <T> read(fn: (Map<String, Rec>) -> T): T { onRead(); return store.read(fn) }
    private fun get(id: String, field: String) = read { it[id]?.f?.get(field)?.v }
    private fun Rec.s(k: String) = f[k]?.v.string
    private fun Rec.b(k: String) = f[k]?.v.truthy
    private fun Rec.n(k: String) = f[k]?.v.number

    private fun toItem(r: Rec) = Item(
        r.id, Kind.entries.find { it.name == r.s("kind") } ?: Kind.task, r.s("text"), r.s("body"), r.s("log"), r.n("order"),
        r.s("date").ifEmpty { null }, r.s("time").ifEmpty { null }, r.b("by"), r.s("parent").ifEmpty { null },
        r.n("done").toLong().takeIf { it != 0L }, r.b("dropped"), r.b("star"), r.b("idea"), r.n("created").toLong(),
    )
    fun items(): List<Item> { onRead(); return cache ?: all("item", ::toItem).also { cache = it } }
    fun item(id: String): Item? = read { it[id] }?.takeIf { it.type == "item" && !it.b("deleted") }?.let(::toItem)

    private class Mark(val item: String, val log: String, val order: Double, val to: String)
    private fun marks() = all("mark") { Mark(it.s("item"), it.s("log"), it.n("order"), it.s("to")) }

    fun page(log: String): List<Line> {
        val items = items()
        val byId = items.associateBy { it.id }
        val lines = (items.filter { it.log == log }.map { Line(it, it.order) } + marks().filter { it.log == log }.mapNotNull { m ->
            byId[m.item]?.takeIf { it.log != log }?.let { Line(it, m.order, if (isFuture(m.to)) Sign.scheduled else Sign.migrated) }
        }).sortedWith(compareBy({ it.order }, { it.item.id }))
        val here = lines.associateBy { it.item.id }
        // Only one level deep. A bullet whose parent is on another page, or is itself nested, stands on its own.
        fun above(l: Line) = l.item.parent?.let { here[it] }?.takeIf { it !== l && it.item.parent !in here.keys }
        val nested = lines.filter { above(it) != null }.groupBy { it.item.parent }
        return lines.filter { above(it) == null }.map { it.copy(children = nested[it.item.id].orEmpty()) }
    }

    /** Dated today, or due by now, but living on another page. */
    fun alsoToday(today: String) = items().filter { i ->
        when {
            i.date == null || i.log == "d/$today" || i.dropped -> false
            i.date == today -> true
            else -> i.date < today && i.isOpen && (i.log.startsWith("c/") || isFuture(i.log))
        }
    }.sortedWith(byDate)

    /** A nested task goes with its open parent, so it isn't asked about by itself. */
    private fun parentMovesToo(i: Item) = i.parent?.let(::item)?.let { it.log == i.log && it.isOpen } ?: false

    /** Open tasks left on earlier days, oldest first: what a daily migration goes through. */
    fun leftOpen(before: String) = items().filter { it.isOpen && it.log.startsWith("d/") && it.log.drop(2) < before && !parentMovesToo(it) }
        .sortedWith(compareBy<Item> { it.log }.then(byOrder))
    /** Open tasks on the task pages of earlier months. */
    fun leftInMonths(before: String) = items().filter { it.isOpen && it.log.startsWith("m/") && it.log.drop(2) < before && !parentMovesToo(it) }.sortedWith(byOrder)
    /** Bullets the future log holds for this month or an earlier one. */
    fun waitingFor(month: String) = items().filter {
        isFuture(it.log) && it.log != "f/someday" && it.log.drop(2) <= month && it.done == null && !it.dropped && !parentMovesToo(it)
    }.sortedWith(byDate)
    /** The calendar page: events by day, and tasks that have a date. */
    fun calendar(month: String): Map<String, List<Item>> {
        val on = items().filter { !it.dropped && it.kind != Kind.note }
            .groupBy { it.date ?: it.log.drop(2).takeIf { _ -> it.kind == Kind.event && it.log.startsWith("d/") } }
        return daysIn(month).associateWith { d -> on[d].orEmpty().sortedWith(compareBy<Item> { it.time ?: "" }.then(byOrder)) }
    }
    fun comingUp(from: String, to: String) = items().filter { it.date != null && it.date in from..to && !it.dropped && it.done == null }.sortedWith(byDate)
    fun finished(from: String, to: String, dayOf: (Long) -> String) =
        items().filter { it.done != null && it.kind == Kind.task && dayOf(it.done) in from..to }.sortedBy { it.done }
    fun written(kind: Kind, from: String, to: String) =
        items().filter { it.kind == kind && it.log in "d/$from".."d/$to" && !it.dropped }.sortedWith(compareBy<Item> { it.log }.then(byOrder))
    fun timesMoved(id: String): Int {
        val log = item(id)?.log
        return marks().count { it.item == id && it.log != log && (it.log.startsWith("d/") || it.log.startsWith("m/")) }
    }
    /** The collection a bullet came from, to offer it back. */
    fun cameFrom(id: String): Collection? {
        val log = item(id)?.log
        return marks().firstOrNull { it.item == id && it.log.startsWith("c/") && it.log != log }?.let { collection(it.log.drop(2)) }
    }
    private fun toCollection(r: Rec) = Collection(r.id, r.s("title"), r.n("order"), r.b("archived"))
    fun collections(archived: Boolean = false) = all("collection", ::toCollection).filter { it.archived == archived }.sortedWith(compareBy({ it.order }, { it.id }))
    fun collection(id: String) = all("collection", ::toCollection).find { it.id == id }
    fun habits() = all("habit") { Habit(it.id, it.s("name"), it.n("goal").toInt().takeIf { g -> g > 0 } ?: 7, it.n("order"), it.b("archived")) }
        .filter { !it.archived }.sortedWith(compareBy({ it.order }, { it.id }))
    fun ticked(habit: String, day: String) = get("tick:$habit:$day", "on").truthy
    fun ticks(habit: String, days: List<String>) = days.count { ticked(habit, it) }
    fun conflicts(item: String? = null) = all("conflict") { r ->
        Conflict(r.id, r.s("item"), r.s("field"), r.s("value")).takeIf { !r.b("resolved") && (item == null || it.item == item) }
    }.filterNotNull().filter { store.type(it.item) != null && !get(it.item, "deleted").truthy }
    fun review(id: String) = ReviewState((1..4).map { get(id, "a$it").string }, get(id, "done").number.toLong().takeIf { it != 0L })
    fun reviews() = all("review") { it.id to it.n("done").toLong().takeIf { d -> d != 0L } }.sortedByDescending { it.first.drop(2) }
    val firstWeekday: Int get() = get("settings", "weekStart")?.number?.toInt() ?: 1

    /** The one thing worth a nudge now, most basic first. */
    fun nudge(today: String): Nudge? {
        val month = monthOf(today)
        leftOpen(today).size.let { if (it > 0) return Nudge(Nudge.What.day, it) }
        (waitingFor(month).size + leftInMonths(month).size).let { if (it > 0) return Nudge(Nudge.What.month, it) }
        conflicts().let { if (it.isNotEmpty()) return Nudge(Nudge.What.conflict, it.size, it[0].item) }
        val last = addDays(weekStart(today, firstWeekday), -7)
        val wrote = items().any { it.log >= "d/$last" && it.log < "d/" + addDays(last, 7) }
        return if (wrote && review("w:$last").done == null) Nudge(Nudge.What.week, 0, "w:$last") else null
    }
    fun search(query: String): List<Item> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return items().filter { i -> (i.text + " " + i.body).lowercase().let { t -> words.all { it in t } } }.sortedByDescending { it.created }.take(100)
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

    private fun put(id: String, type: String, vararg f: Pair<String, Any?>): Undo = store.edit(listOf(Edit(id, type, f.associate { it.first to v(it.second) })))
    private fun mark(item: String, log: String, order: Double, to: String, at: Long) =
        Edit("mark:$item:${log.replaceFirst('/', ':')}", "mark", mapOf("item" to v(item), "log" to v(log), "order" to v(order), "to" to v(to), "at" to v(at)))

    fun add(c: Captured, kind: Kind, from: String, today: String, keep: Boolean? = null, star: Boolean = false, idea: Boolean = false, parent: String? = null): Added {
        val at = place(c, from, today, keep)
        val id = randomId()
        val now = now()
        val f = LinkedHashMap<String, Value>()
        f["kind"] = v(kind.name); f["text"] = v(c.text); f["log"] = v(at.log); f["order"] = v(now); f["created"] = v(now)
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

    private val same = Any()
    fun move(id: String, log: String): Undo = move(id, log, same)
    /** Migrates a bullet, and whatever is nested under it, to another page. [date] sets or clears its date. */
    private fun move(id: String, log: String, date: Any?): Undo {
        val item = item(id) ?: return {}
        val now = now()
        val kids = items().filter { it.parent == id && it.log == item.log }.sortedWith(byOrder)
        val edits = ArrayList<Edit>()
        (listOf(item) + kids).forEachIndexed { n, i ->
            val f = LinkedHashMap<String, Value>()
            if (i.log != log) {
                f["log"] = v(log)
                f["order"] = v(now + n)
                edits += mark(i.id, i.log, i.order, log, now)
            }
            if (n == 0) {
                if (date !== same) f["date"] = v(date)
                // A plan for a day that has gone by means nothing on a new page. A deadline still does.
                else if (i.date != null && !i.by && log.startsWith("d/") && i.date != log.drop(2)) f["date"] = v(null)
                if (f["date"] == v(null)) f["time"] = v(null)
                if (i.parent != null && i.log != log) f["parent"] = v(null)
            }
            edits += Edit(i.id, "item", f)
        }
        return store.edit(edits)
    }
    /** Puts a bullet on a date: this month's go to that day, later ones to the future log. */
    fun schedule(id: String, date: String, today: String): Undo =
        move(id, place(Captured("", date = date), "m/" + monthOf(today), today, false).log, if (date == today) null else date)
    fun scheduleMonth(id: String, month: String, today: String): Undo = move(id, (if (month == monthOf(today)) "m/" else "f/") + month, null)

    fun setDone(id: String, done: Boolean) = if (done) put(id, "item", "done" to now(), "dropped" to false) else put(id, "item", "done" to null)
    fun setDropped(id: String, dropped: Boolean) = if (dropped) put(id, "item", "dropped" to true, "done" to null) else put(id, "item", "dropped" to false)
    fun change(id: String, vararg f: Pair<String, Any?>) = put(id, "item", *f)
    fun remove(id: String): Undo = store.edit(items().filter { it.parent == id }.map { Edit(it.id, "item", mapOf("parent" to v(null))) } + Edit(id, "item", mapOf("deleted" to v(true))))

    /** Moves a bullet one place up (-1) or down (1) among its neighbors on the page. */
    fun shift(id: String, by: Int): Undo {
        val page = page(item(id)?.log ?: return {})
        val row = if (page.any { it.item.id == id }) page else page.find { l -> l.children.any { it.item.id == id } }?.children ?: return {}
        val at = row.indexOfFirst { it.item.id == id }
        val over = row.getOrNull(at + by) ?: return {}
        val beyond = row.getOrNull(at + 2 * by)
        return put(id, "item", "order" to if (beyond != null) (over.order + beyond.order) / 2 else over.order + by * 1000)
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
    fun addHabit(name: String, goal: Int) = randomId().also { put(it, "habit", "name" to name, "goal" to goal, "order" to now(), "created" to now()) }
    fun changeHabit(id: String, vararg f: Pair<String, Any?>) = put(id, "habit", *f)
    fun tick(habit: String, day: String, on: Boolean) = put("tick:$habit:$day", "tick", "habit" to habit, "date" to day, "on" to on)
    fun answer(review: String, n: Int, text: String) = put(review, "review", "a${n + 1}" to text)
    fun finishReview(id: String, done: Boolean = true) = put(id, "review", "done" to if (done) now() else null)
    fun setFirstWeekday(day: Int) = put("settings", "settings", "weekStart" to day)
    fun settle(c: Conflict, useOther: Boolean): Undo {
        val type = store.type(c.item)
        val edits = ArrayList<Edit>()
        if (useOther && type != null) edits += Edit(c.item, type, mapOf(c.field to v(c.value)))
        edits += Edit(c.id, "conflict", mapOf("resolved" to v(true)))
        return store.edit(edits)
    }
}

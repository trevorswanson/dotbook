package dotbook.core

import kotlinx.serialization.json.*

typealias Value = JsonPrimitive

data class Cell(val v: Value, val ts: String)

data class Change(val v: Value, val ts: String, val base: String)

class Rec(val id: String, val type: String, val f: MutableMap<String, Cell>)

class Pending(val id: String, val type: String, val f: MutableMap<String, Change>)

data class Meta(val epoch: String = "", val cursor: Long = 0)

class Edit(val id: String, val type: String, val f: Map<String, Value>)

fun v(x: Any?): Value =
    when (x) {
        null -> JsonNull
        is String -> JsonPrimitive(x)
        is Number -> JsonPrimitive(x)
        is Boolean -> JsonPrimitive(x)
        else -> error("not a value: $x")
    }

val Value?.string: String
    get() = if (this != null && isString) content else ""
val Value?.number: Double
    get() = if (this == null || isString) 0.0 else doubleOrNull ?: 0.0
val Value?.truthy: Boolean
    get() =
        this != null &&
            this !is JsonNull &&
            (if (isString) content.isNotEmpty() else booleanOrNull ?: ((doubleOrNull ?: 0.0) != 0.0))

private fun same(a: Value, b: Value) =
    a == b || (!a.isString && !b.isString && a.doubleOrNull != null && a.doubleOrNull == b.doubleOrNull)

fun Rec.toJson() = buildJsonObject {
    put("id", id)
    put("type", type)
    putJsonObject("f") {
        for ((k, c) in f) putJsonArray(k) {
            add(c.v)
            add(c.ts)
        }
    }
}

fun Pending.toJson() = buildJsonObject {
    put("id", id)
    put("type", type)
    putJsonObject("f") {
        for ((k, c) in f) putJsonObject(k) {
            put("v", c.v)
            put("ts", c.ts)
            put("base", c.base)
        }
    }
}

fun recFrom(o: JsonObject) =
    Rec(
        o.text("id"),
        o.text("type"),
        o["f"]!!.jsonObject.entries.associateTo(LinkedHashMap()) { (k, c) ->
            // A field may hold more than a plain value one day. This version keeps what it can't read out of its own
            // way.
            k to Cell(c.jsonArray[0] as? JsonPrimitive ?: JsonNull, c.jsonArray[1].jsonPrimitive.content)
        },
    )

fun pendingFrom(o: JsonObject) =
    Pending(
        o.text("id"),
        o.text("type"),
        o["f"]!!.jsonObject.entries.associateTo(LinkedHashMap()) { (k, c) ->
            k to c.jsonObject.let { Change(it["v"]!!.jsonPrimitive, it.text("ts"), it.text("base")) }
        },
    )

fun JsonObject.text(k: String) = this[k]!!.jsonPrimitive.content

/** Where the local copy is saved. [save] must write all of it or none. */
interface Disk {
    class Saved(val recs: List<Rec>, val pending: List<Pending>, val meta: Meta?)

    fun load(): Saved

    fun save(recs: List<Rec>, pending: List<Pending>, settled: List<String>, meta: Meta)
}

/**
 * The local copy of the journal, and the list of changes the server hasn't confirmed. Safe to use from any thread. When
 * it is [alone] there is no server, so it keeps no such list.
 */
class Store(val clock: Clock, private val disk: Disk, alone: Boolean = false) {
    private var alone = alone

    private val recs = LinkedHashMap<String, Rec>()
    private val pending = LinkedHashMap<String, Pending>()
    var meta = Meta()
        private set

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(mine: Boolean) -> Unit>()

    init {
        val saved = disk.load()
        for (r in saved.recs) {
            recs[r.id] = r
            for (c in r.f.values) clock.saw(c.ts)
        }
        for (p in saved.pending) pending[p.id] = p
        saved.meta?.let { meta = it }
    }

    /** The listener hears true for an edit made here and false for news from the server. */
    fun subscribe(fn: (mine: Boolean) -> Unit): () -> Unit {
        listeners += fn
        return { listeners -= fn }
    }

    private fun tell(mine: Boolean) = listeners.forEach { it(mine) }

    private fun persist(ids: Iterable<String>, settled: List<String> = emptyList()) =
        disk.save(ids.mapNotNull { recs[it] }, ids.mapNotNull { pending[it] }, settled, meta)

    @Synchronized fun get(id: String, field: String): Value? = recs[id]?.f?.get(field)?.v

    @Synchronized fun type(id: String): String? = recs[id]?.type

    @Synchronized fun <T> read(fn: (Map<String, Rec>) -> T): T = fn(recs)

    val waiting: Int
        @Synchronized get() = pending.size

    /** Makes edits that belong together under one stamp. Returns a function that takes them back. */
    fun edit(edits: List<Edit>): () -> Unit {
        val undo = ArrayList<Edit>()
        synchronized(this) {
            val ts = clock.next()
            val touched = LinkedHashSet<String>()
            for (e in edits) {
                val isNew = e.id !in recs
                val back = HashMap<String, Value>()
                for ((k, value) in e.f) {
                    val cur = recs[e.id]?.f?.get(k)
                    if (same(cur?.v ?: JsonNull, value)) continue
                    back[k] = cur?.v ?: JsonNull
                    send(e.id, e.type, k, Cell(value, ts), cur)
                    recs.getOrPut(e.id) { Rec(e.id, e.type, LinkedHashMap()) }.f[k] = Cell(value, ts)
                    touched += e.id
                }
                if (e.id in touched) undo.add(0, Edit(e.id, e.type, if (isNew) mapOf("deleted" to v(true)) else back))
            }
            if (touched.isEmpty()) return {}
            persist(touched)
        }
        tell(true)
        return { edit(undo) }
    }

    /** Puts a value that takes the place of [cur] on the list for the server. */
    private fun send(id: String, type: String, field: String, new: Cell, cur: Cell?) {
        if (alone) return
        val p = pending.getOrPut(id) { Pending(id, type, LinkedHashMap()) }
        p.f[field] = Change(new.v, new.ts, p.f[field]?.base ?: cur?.ts ?: "")
    }

    /**
     * Adds entries from a file. For what is here too, the later edit wins, as in a sync. Returns how many entries are
     * new or changed.
     */
    fun bring(from: List<Rec>): Int {
        val touched = LinkedHashSet<String>()
        synchronized(this) {
            val latest = clock.now()
            for (r in from) {
                val mine = recs[r.id]
                if (mine != null && mine.type != r.type) continue
                // Only the server makes conflicts, and refuses them from anyone else.
                if (r.type == "conflict" && !alone) continue
                for ((k, c) in r.f) {
                    val cur = recs[r.id]?.f?.get(k)
                    if (cur != null && cur.ts >= c.ts) continue
                    // Written while the clock was ahead: as it is, nothing here could change it for that long.
                    val new = if (Clock.stampMs(c.ts) > latest) Cell(c.v, clock.next()) else c
                    clock.saw(new.ts)
                    send(r.id, r.type, k, new, cur)
                    recs.getOrPut(r.id) { Rec(r.id, r.type, LinkedHashMap()) }.f[k] = new
                    touched += r.id
                }
            }
            if (touched.isEmpty()) return 0
            persist(touched)
        }
        tell(true)
        return touched.size
    }

    /** What to send: a snapshot, so edits made while it travels aren't mistaken for delivered ones. */
    @Synchronized
    fun outgoing(limit: Int) = pending.values.take(limit).map { Pending(it.id, it.type, LinkedHashMap(it.f)) }

    /** Takes in a reply. [sent] is what the server now has. */
    fun receive(incoming: List<Rec>, sent: List<Pending>, next: Meta) {
        var news = false
        synchronized(this) {
            val touched = LinkedHashSet<String>()
            val settled = ArrayList<String>()
            for (s in sent) {
                val p = pending[s.id] ?: continue
                for ((k, c) in s.f) {
                    val now = p.f[k] ?: continue
                    if (now.ts == c.ts) p.f -= k
                    else p.f[k] = now.copy(base = c.ts) // edited again meanwhile, on top of what was sent
                }
                if (p.f.isEmpty()) {
                    pending -= s.id
                    settled += s.id
                } else touched += s.id
            }
            for (r in incoming) if (merge(r)) {
                touched += r.id
                news = true
            }
            val moved = next != meta
            meta = next
            if (touched.isNotEmpty() || settled.isNotEmpty() || moved) persist(touched, settled)
            news = news || settled.isNotEmpty()
        }
        if (news) tell(false)
    }

    private fun merge(r: Rec): Boolean {
        for (c in r.f.values) clock.saw(c.ts)
        val mine =
            recs[r.id]
                ?: run {
                    recs[r.id] = r
                    return true
                }
        var changed = false
        for ((k, c) in r.f) {
            val cur = mine.f[k]
            if (cur != null && cur.ts >= c.ts) continue
            mine.f[k] = c
            changed = true
        }
        return changed
    }

    /** The server has another history (a restored backup): send it everything and read it from the start. */
    @Synchronized
    fun startOver(epoch: String) {
        for (r in recs.values) {
            if (r.type == "conflict" && "resolved" !in r.f) continue
            val p = pending.getOrPut(r.id) { Pending(r.id, r.type, LinkedHashMap()) }
            for ((k, c) in r.f) if ((r.type != "conflict" || k == "resolved") && k !in p.f)
                p.f[k] = Change(c.v, c.ts, "*")
        }
        meta = Meta(epoch, 0)
        persist(pending.keys.toList())
    }

    /**
     * There is a server from now on, which may have a journal already. It gets everything from here. Unlike in
     * [startOver], the two were never one, so where both have words for the same review, both are kept.
     */
    @Synchronized
    fun join() {
        alone = false
        pending.clear() // what is left of an earlier try
        for (r in recs.values) {
            val f = if (r.type == "conflict") r.f.filterKeys { it == "resolved" } else r.f
            if (f.isEmpty()) continue
            pending[r.id] = Pending(r.id, r.type, f.mapValuesTo(LinkedHashMap()) { (_, c) -> Change(c.v, c.ts, "") })
        }
        meta = Meta()
        persist(pending.keys.toList())
    }

    /** There is no server any more. */
    @Synchronized
    fun part() {
        alone = true
        val waited = pending.keys.toList()
        pending.clear()
        meta = Meta()
        persist(emptyList(), waited)
    }

    /** This device's clock was ahead: stamp what hasn't been delivered again, in the same order. */
    @Synchronized
    fun restamp(serverNow: Long) {
        clock.reset(serverNow)
        val late =
            pending.values
                .flatMap { p -> p.f.map { (k, c) -> Triple(p, k, c.ts) } }
                .filter { Clock.stampMs(it.third) > serverNow }
                .sortedBy { it.third }
        var was = ""
        var now = ""
        for ((p, k, ts) in late) {
            if (ts != was) {
                was = ts
                now = clock.next()
            }
            recs[p.id]?.f?.let { f -> if (f[k]?.ts == ts) f[k] = f[k]!!.copy(ts = now) }
            p.f[k] = p.f[k]!!.copy(ts = now)
        }
        persist(late.map { it.first.id }.distinct())
    }
}

class MemoryDisk : Disk {
    private val recs = LinkedHashMap<String, String>()
    private val pending = LinkedHashMap<String, String>()
    private var meta: Meta? = null

    override fun load() =
        Disk.Saved(
            recs.values.map { recFrom(Json.parseToJsonElement(it).jsonObject) },
            pending.values.map { pendingFrom(Json.parseToJsonElement(it).jsonObject) },
            meta,
        )

    override fun save(recs: List<Rec>, pending: List<Pending>, settled: List<String>, meta: Meta) {
        for (r in recs) this.recs[r.id] = r.toJson().toString()
        for (p in pending) this.pending[p.id] = p.toJson().toString()
        this.pending -= settled.toSet()
        this.meta = meta
    }
}

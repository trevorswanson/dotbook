package dotbook.core

// Reads dates and times out of what was typed. The browser app has the same rules; spec/capture.json holds both to
// them.

enum class Kind(val label: String) {
    task("Task"),
    event("Event"),
    note("Note"),
}

data class Captured(
    val text: String,
    val kind: Kind? = null,
    val date: String? = null,
    val month: String? = null,
    val time: String? = null,
    val by: Boolean = false,
)

data class Place(
    val log: String,
    val date: String? = null,
    val time: String? = null,
    val by: Boolean = false,
    val leaves: String? = null,
)

private const val MONTHS =
    "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
private const val DAYS = "sunday|monday|tuesday|wednesday|thursday|friday|saturday"
private const val SHORT = "sun|mon|tues?|wed|thu(?:rs?)?|fri|sat"
private const val PRE = "(?:(on|by|before|due(?:\\s+(?:on|by))?)\\s+(?:the\\s+)?)?"

private fun monthNo(s: String) = "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(s.take(3).lowercase()) / 3 + 1

private fun dayNo(s: String) = "sunmontuewedthufrisat".indexOf(s.take(3).lowercase()) / 3

private fun rx(s: String) = Regex("(?:^|\\s)$s(?=$|[\\s,.;!?)])", RegexOption.IGNORE_CASE)

private data class Found(
    val date: String? = null,
    val month: String? = null,
    val time: String? = null,
    val by: Boolean = false,
)

private class Rule(val regex: Regex, val read: (g: List<String?>, today: String, atEnd: Boolean) -> Found?)

/** Groups that did not take part are null, as in the browser. */
private fun MatchResult.parts(): List<String?> = groups.map { it?.value }

private fun ok(day: String?, pre: String? = null) = day?.let {
    Found(date = it, by = !pre.isNullOrEmpty() && !pre.equals("on", ignoreCase = true))
}

private fun coming(today: String, month: Int, day: Int, year: String? = null): String? {
    if (year != null) return makeDay(if (year.length == 2) 2000 + year.toInt() else year.toInt(), month, day)
    val y = today.take(4).toInt()
    return makeDay(y, month, day)?.takeIf { it >= today } ?: makeDay(y + 1, month, day)
}

private fun dayFor(today: String, day: Int, which: String?): String =
    if (which.equals("next", ignoreCase = true)) addDays(weekStart(today), 7 + (day + 6) % 7)
    else addDays(today, ((day - weekday(today) + 7) % 7).let { if (it == 0) 7 else it })

private val rules =
    listOf(
        Rule(rx("$PRE(today|tonight|tomorrow|yesterday)")) { g, t, _ ->
            ok(
                addDays(
                    t,
                    when (g[2]!!.lowercase()) {
                        "tomorrow" -> 1
                        "yesterday" -> -1
                        else -> 0
                    },
                ),
                g[1],
            )
        },
        Rule(rx("$PRE(?:(this|next)\\s+)?($DAYS)")) { g, t, _ -> ok(dayFor(t, dayNo(g[3]!!), g[2]), g[1]) },
        Rule(rx("(?:(on|by|before|due(?:\\s+(?:on|by))?)\\s+(?:(this|next)\\s+)?|(this|next)\\s+)($SHORT)")) { g, t, _
            ->
            ok(dayFor(t, dayNo(g[4]!!), g[2] ?: g[3]), g[1])
        },
        Rule(rx("$PRE($MONTHS)\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?")) { g, t, _ ->
            ok(coming(t, monthNo(g[2]!!), g[3]!!.toInt(), g[4]), g[1])
        },
        Rule(rx("$PRE(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?($MONTHS)(?:,?\\s+(\\d{4}))?")) { g, t, _ ->
            ok(coming(t, monthNo(g[3]!!), g[2]!!.toInt(), g[4]), g[1])
        },
        Rule(rx("$PRE(\\d{4})-(\\d\\d)-(\\d\\d)")) { g, _, _ ->
            ok(makeDay(g[2]!!.toInt(), g[3]!!.toInt(), g[4]!!.toInt()), g[1])
        },
        // 1/2 can be half a gallon, so a bare one only counts at the end.
        Rule(rx("$PRE(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d\\d))?")) { g, t, end ->
            if (g[1] != null || g[4] != null || end) ok(coming(t, g[2]!!.toInt(), g[3]!!.toInt(), g[4]), g[1]) else null
        },
        Rule(rx("(on|by|before|due(?:\\s+(?:on|by))?)\\s+the\\s+(\\d{1,2})(?:st|nd|rd|th)")) { g, t, _ ->
            val d = g[2]!!.toInt()
            val next = addMonths(monthOf(t), 1)
            ok(
                makeDay(t.take(4).toInt(), t.substring(5, 7).toInt(), d)?.takeIf { it >= t }
                    ?: makeDay(next.take(4).toInt(), next.drop(5).toInt(), d),
                g[1],
            )
        },
        Rule(rx("in\\s+(\\d{1,3}|an?)\\s+(day|week|month)s?")) { g, t, _ ->
            val n = g[1]!!.toIntOrNull() ?: 1
            when (g[2]!!.first().lowercaseChar()) {
                'm' -> Found(month = addMonths(monthOf(t), n))
                'w' -> Found(date = addDays(t, n * 7))
                else -> Found(date = addDays(t, n))
            }
        },
        Rule(rx("next\\s+week")) { _, t, _ -> Found(date = addDays(weekStart(t), 7)) },
        Rule(rx("next\\s+month")) { _, t, _ -> Found(month = addMonths(monthOf(t), 1)) },
        Rule(rx("(?:in|by)\\s+($MONTHS)(?:\\s+(\\d{4}))?")) { g, t, _ ->
            val month = "%s-%02d".format(g[2] ?: t.take(4), monthNo(g[1]!!))
            Found(month = if (g[2] == null && month < monthOf(t)) addMonths(month, 12) else month)
        },
        Rule(rx("someday")) { _, _, end -> if (end) Found(month = "someday") else null },
    )

private val timeRules =
    listOf(
        Rule(rx("(?:(by|before)\\s+|at\\s+|@\\s*)?(\\d{1,2})(?::([0-5]\\d))?\\s*(am|pm)")) { g, _, _ ->
            val h = g[2]!!.toInt()
            if (h !in 1..12) null
            else
                Found(
                    time = "%02d:%s".format(h % 12 + (if (g[4].equals("pm", true)) 12 else 0), g[3] ?: "00"),
                    by = g[1] != null,
                )
        },
        Rule(rx("(?:(by|before)\\s+|at\\s+|@\\s*)?([01]?\\d|2[0-3]):([0-5]\\d)")) { g, _, _ ->
            Found(time = "%02d:%s".format(g[2]!!.toInt(), g[3]), by = g[1] != null)
        },
        Rule(rx("(at|by)\\s+(noon|midnight)")) { g, _, _ ->
            Found(time = if (g[2].equals("noon", true)) "12:00" else "00:00", by = g[1].equals("by", true))
        },
    )

private class Best(val found: Found, val range: IntRange)

/** The last match wins: people put the date at the end. */
private fun last(text: String, rules: List<Rule>, today: String): Best? {
    var best: Best? = null
    for (rule in rules) for (m in rule.regex.findAll(text)) {
        val found = rule.read(m.parts(), today, text.substring(m.range.last + 1).isBlank()) ?: continue
        val b = best
        if (b == null || m.range.last > b.range.last || (m.range.last == b.range.last && m.range.first < b.range.first))
            best = Best(found, m.range)
    }
    return best
}

private val SPACES = Regex("\\s+")
private val SIGN = Regex("^([-–—]|o|[.•*])\\s+(?=\\S)")

private fun cut(s: String, r: IntRange) =
    (s.substring(0, r.first) + " " + s.substring(r.last + 1)).replace(SPACES, " ").trim()

fun capture(typed: String, today: String, readDates: Boolean = true): Captured {
    var text = typed.replace(SPACES, " ").trim()
    var out = Captured(text)
    SIGN.find(text)?.let {
        out =
            out.copy(
                kind =
                    when (it.groupValues[1]) {
                        "o" -> Kind.event
                        ".",
                        "•",
                        "*" -> Kind.task
                        else -> Kind.note
                    }
            )
        text = text.substring(it.value.length)
    }
    if (readDates) {
        last(text, rules, today)
            ?.takeIf { cut(text, it.range).isNotEmpty() }
            ?.let {
                out = out.copy(date = it.found.date, month = it.found.month, by = it.found.by)
                text = cut(text, it.range)
            }
        if (out.month == null)
            last(text, timeRules, today)
                ?.takeIf { cut(text, it.range).isNotEmpty() }
                ?.let {
                    out = out.copy(time = it.found.time, by = out.by || it.found.by)
                    text = cut(text, it.range)
                    if (out.kind == null && !out.by) out = out.copy(kind = Kind.event)
                }
        if (out.date != null || out.month != null || out.time != null)
            text = text.replaceFirstChar { it.uppercaseChar() }
    }
    return out.copy(text = text)
}

/**
 * Which page a bullet with this date belongs on, and so where a new one goes. A date puts it on that day, or in the
 * future log when the month is still to come. A deadline doesn't move it, and a collection keeps what is written in it.
 * [keep] decides that for a day or a collection.
 */
fun place(c: Captured, from: String, today: String, keep: Boolean? = null): Place {
    val onDay = dayOfLog(from)
    val inCollection = from.startsWith("c/")
    // Written on a day to come, or with a time, it is meant for the day of that page.
    val day = c.date ?: onDay?.takeIf { c.time != null || it > today }
    fun leaving(log: String) = from.takeIf { log != from && (if (onDay != null) onDay <= today else inCollection) }
    if (c.month != null) {
        if (keep == true) return Place(from)
        val log = (if (c.month == monthOf(today)) "m/" else "f/") + c.month
        return Place(log, leaves = leaving(log))
    }
    if (day == null) return Place(from, time = c.time)
    val stays = c.by || inCollection
    if (if (onDay != null || inCollection) keep ?: stays else stays) return Place(from, day, c.time, c.by)
    if (day <= today) return Place("d/$day", day, c.time, c.by)
    val log = if (monthOf(day) == monthOf(today)) "d/$day" else "f/" + monthOf(day)
    return Place(log, day, c.time, c.by, leaving(log))
}

fun dayOfLog(log: String): String? = if (log.startsWith("d/")) log.drop(2) else null

/**
 * The page to write on while reviewing: the time that the review looks ahead to. For a month that is the next month's
 * list. A week has no page of its own, so it is the first day of the next week. Neither is ever over: a review done
 * late writes on this month, or on tomorrow.
 */
fun reviewTarget(id: String, today: String): String =
    id.drop(2).let { period ->
        if (id[0] == 'm') "m/" + maxOf(addMonths(period, 1), monthOf(today))
        else "d/" + maxOf(addDays(period, 7), addDays(today, 1))
    }

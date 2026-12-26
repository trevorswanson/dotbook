package dotbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dotbook.app.Remind
import dotbook.app.Session
import dotbook.core.*

private val PROMPTS = mapOf(
    'w' to listOf("What went well?", "What got in the way?", "What matters most next week?", "Anything else"),
    'm' to listOf("What am I glad I did?", "What do I want to stop carrying?", "What matters most next month?", "Anything else"),
)
fun reviewName(id: String): String = id.drop(2).let { if (id[0] == 'm') monthName(it) else "Week of " + longDay(it).substringAfter(", ") }
fun reviewReady(id: String): String = (if (id[0] == 'm') monthName(id.drop(2)).substringBefore(' ') else "Last week") + " is ready to look back on"

@Composable
fun ReviewHome(session: Session, journal: Journal, nav: Nav) {
    val today = session.today
    val setReminders = rememberReminders(session)
    val week = weekStart(today, journal.firstWeekday)
    val offer = listOf("w:$week", "w:" + addDays(week, -7), "m:" + monthOf(today), "m:" + addMonths(monthOf(today), -1))
    PageFrame(session, journal) {
        Title("Review") { Btn("Settings") { nav.go(Route.Settings) } }
        Heading("Daily migration", Modifier.offset(y = (-8).dp))
        val open = journal.leftOpen(today).size
        ListLink(if (open > 0) "$open open ${if (open == 1) "task" else "tasks"} from earlier days" else "Earlier days are settled") { nav.go(Route.Migrate(false)) }
        Heading("Look back and ahead")
        offer.zip(listOf("This week", "Last week", "This month", "Last month")).forEach { (id, title) ->
            ListLink(reviewName(id), journal.review(id).done?.let { "Done " + dayLabel(session.dayOf(it), today) }.orEmpty(), title) { nav.go(Route.Review(id)) }
        }
        if (session.remind == null) {
            Quiet("Get a notification when a week or month is ready to review?", Modifier.padding(top = Space.l, bottom = Space.s))
            Chips { Btn("Remind me") { setReminders(Remind.morning) }; Btn("No thanks", quiet = true) { setReminders(Remind.off) } }
        }
        val past = journal.reviews().filter { it.first !in offer }
        if (past.isNotEmpty()) { Heading("Earlier reviews"); for ((id, _) in past) ListLink(reviewName(id)) { nav.go(Route.Review(id)) } }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Column(Modifier.padding(top = Space.xl, bottom = Space.s)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.line))
        Row(Modifier.padding(top = Space.l), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).border(2.dp, palette.ink, CircleShape), Alignment.Center) { Text("$n", style = Type.small.copy(fontWeight = Type.strong.fontWeight)) }
            Text(text, Modifier.semantics { heading() }, style = Type.title)
        }
    }
}

@Composable
private fun Group(session: Session, journal: Journal, title: String, items: List<Item>, nav: Nav, hint: (Item) -> String?) {
    if (items.isEmpty()) return
    var all by remember { mutableStateOf(false) }
    SubHeading("$title (${items.size})")
    Column(Modifier.offset(x = (-12).dp)) { for (i in if (all) items else items.take(8)) key(i.id) { Bullet(session, journal, plain(i), loose = true, hint = hint(i), onOpen = nav.open) } }
    if (!all && items.size > 8) Btn("Show all ${items.size}") { all = true }
}

@Composable
fun ReviewPage(session: Session, journal: Journal, id: String, nav: Nav) {
    val today = session.today
    val week = id[0] == 'w'
    val period = id.drop(2)
    val days = remember(id) { if (week) (0..6).map { addDays(period, it) } else daysIn(period) }
    val next = addDays(days.last(), 1)
    val target = if (week) null else addMonths(period, 1)
    val cutoff = minOf(next, today)
    val review = journal.review(id)
    val focus = LocalFocusManager.current
    PageFrame(session, journal) {
        Title(reviewName(id), review.done?.let { "Reviewed " + dayLabel(session.dayOf(it), today) } ?: "All reviews", if (review.done == null) ({ nav.go(Route.Reviews) }) else null)

        var n = 1
        Step(n++, "Look back")
        val finished = journal.finished(days.first(), days.last(), session::dayOf)
        val events = journal.written(Kind.event, days.first(), days.last())
        val ideas = journal.written(Kind.note, days.first(), days.last()).filter { it.idea || it.star }
        if (finished.isEmpty() && events.isEmpty() && ideas.isEmpty()) Quiet("Nothing was finished or logged in this time.")
        Group(session, journal, "Finished", finished, nav) { null }
        Group(session, journal, "Events", events, nav) { dayLabel(it.dayOn!!, today) }
        Group(session, journal, "Ideas and starred notes", ideas, nav) { dayLabel(it.dayOn!!, today) }

        Step(n++, if (target == null) "Decide what comes along" else "Set up " + monthName(target).substringBefore(' '))
        key(id) {
            Sorter(session, journal, target, "No open tasks left behind.", nav.open) {
                if (target == null) journal.leftOpen(cutoff) else journal.leftOpen(cutoff) + journal.leftInMonths(target) + journal.waitingFor(target)
            }
        }

        val habits = journal.habits()
        if (habits.isNotEmpty()) {
            Step(n++, "Habits")
            for (h in habits) Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
                Text(h.name, Modifier.weight(1f), style = Type.body)
                if (week) Row { for (d in days) GlyphIcon(if (journal.ticked(h.id, d)) Glyph.done else Glyph.task, color = palette.ink2, size = 20.dp) }
                val goal = if (week) h.goal else Math.round(h.goal * days.size / 7f)
                Quiet("${journal.ticks(h.id, days)} of $goal days")
            }
        }

        Step(n++, "Look ahead")
        val until = if (week) addDays(next, 6) else daysIn(target!!).last()
        val ahead = journal.comingUp(maxOf(next, today), until)
        if (ahead.isEmpty()) Quiet("Nothing dated ${if (week) "in the next week" else "next month"} yet.")
        Column(Modifier.offset(x = (-12).dp)) { for (i in ahead) key(i.id) { Bullet(session, journal, plain(i), loose = true, onOpen = nav.open) } }

        Step(n, "Reflect")
        PROMPTS[id[0]]!!.forEachIndexed { q, prompt ->
            key(id, q) { Answer(journal, id, q, prompt, review.answers[q]) }
        }
        Btn(if (review.done == null) "Finish review" else "Open this review again", Modifier.padding(top = Space.l).fillMaxWidth(), primary = true) {
            if (review.done != null) journal.finishReview(id, false)
            else { focus.clearFocus(); session.say("Review done", journal.finishReview(id)); nav.go(Route.Day(null)) }
        }
    }
}

@Composable
private fun Answer(journal: Journal, id: String, n: Int, prompt: String, saved: String) {
    var text by remember { mutableStateOf(saved) }
    // Saved when typing pauses, and once more when leaving the page.
    LaunchedEffect(text) { if (text != saved) { kotlinx.coroutines.delay(800); journal.answer(id, n, text) } }
    LaunchedEffect(saved) { if (saved != text && text.isEmpty()) text = saved }
    val latest by rememberUpdatedState(text)
    val was by rememberUpdatedState(saved)
    DisposableEffect(Unit) { onDispose { if (latest != was) journal.answer(id, n, latest) } }
    Text(prompt, Modifier.padding(top = Space.m, bottom = Space.xs), style = Type.body)
    Field(text, { text = it }, prompt, single = false, lines = 2, options = KeyboardOptions(KeyboardCapitalization.Sentences))
    for (c in journal.conflicts(id).filter { it.field == "a${n + 1}" }) {
        Quiet("Written on another device: “${c.value}”", Modifier.padding(top = Space.s), palette.red)
        Chips { Btn("Use it") { journal.settle(c, true); text = c.value }; Btn("Leave it") { journal.settle(c, false) } }
    }
}

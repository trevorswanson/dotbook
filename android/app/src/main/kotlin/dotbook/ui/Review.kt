package dotbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

private val PROMPTS =
    mapOf(
        'w' to listOf("What went well?", "What got in the way?", "What matters most next week?", "Anything else"),
        'm' to
            listOf(
                "What am I glad I did?",
                "What do I want to stop carrying?",
                "What matters most next month?",
                "Anything else",
            ),
    )

fun reviewName(id: String): String =
    id.drop(2).let { if (id[0] == 'm') monthName(it) else "Week of " + longDay(it).substringAfter(", ") }

fun reviewReady(id: String): String =
    (if (id[0] == 'm') monthName(id.drop(2)).substringBefore(' ') else "Last week") + " is ready to look back on"

/** What still has to be done, if anything, and then every review there is. */
@Composable
fun ReviewHome(session: Session, journal: Journal, nav: Nav) {
    val today = session.today
    val setReminders = rememberReminders(session)
    PageFrame(session, journal) {
        Title("Review")
        val open = journal.leftOpen(today).size
        if (open > 0)
            Banner("$open open ${if (open == 1) "task" else "tasks"} from earlier days", "Migrate") {
                nav.go(Route.Migrate(false))
            }
        for (id in journal.dueReviews(today)) Banner(reviewReady(id), "Review") { nav.go(Route.Review(id)) }
        if (session.remind == null) {
            Quiet("Get a notification when a week or month is ready to review?")
            Row(Modifier.padding(bottom = Size.grid), Arrangement.spacedBy(Size.grid)) {
                Btn("Remind me", Modifier.wholeSteps()) { setReminders(Remind.morning) }
                Btn("No thanks", Modifier.wholeSteps(), quiet = true) { setReminders(Remind.off) }
            }
        }
        AllReviews(session, journal, nav)
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Column(Modifier.padding(vertical = Size.grid)) {
        Hairline()
        Row(Modifier.padding(top = Size.grid), Arrangement.spacedBy(Size.grid / 2), Alignment.CenterVertically) {
            Box(Modifier.size(Size.grid).border(2.dp, palette.ink, CircleShape), Alignment.Center) {
                Text("$n", style = Type.small.copy(fontWeight = Type.strong.fontWeight))
            }
            Text(text, Modifier.semantics { heading() }, style = Type.title)
        }
    }
}

@Composable
private fun Group(
    session: Session,
    journal: Journal,
    title: String,
    items: List<Item>,
    nav: Nav,
    first: Boolean,
    hint: (Item) -> String?,
) {
    if (items.isEmpty()) return
    var all by remember { mutableStateOf(false) }
    Text(
        "$title (${items.size})",
        Modifier.padding(top = if (first) 0.dp else Size.grid).semantics { heading() },
        style = Type.strong,
    )
    Column(Modifier.bullets()) {
        for (i in if (all) items else items.take(8)) key(i.id) {
            Bullet(session, journal, plain(i), loose = true, hint = hint(i), onOpen = nav.open)
        }
    }
    if (!all && items.size > 8) Btn("Show all ${items.size}", Modifier.wholeSteps()) { all = true }
}

/** What a finished review says, at the top, for whoever comes back to read it. */
@Composable
private fun Wrote(answers: List<Pair<String, String>>) {
    if (answers.isEmpty()) return
    val shape = RoundedCornerShape(Radius.sheet)
    Column(
        Modifier.fillMaxWidth()
            .background(palette.sheet, shape)
            .border(1.dp, palette.line, shape)
            .padding(Space.l, Size.grid / 2),
        Arrangement.spacedBy(Size.grid),
    ) {
        for ((prompt, answer) in answers) Column {
            Quiet(prompt)
            Text(answer, style = Type.body)
        }
    }
}

@Composable
fun ReviewPage(session: Session, journal: Journal, id: String, nav: Nav) {
    val today = session.today
    val week = id[0] == 'w'
    val period = id.drop(2)
    val days = remember(id) { if (week) (0..6).map { addDays(period, it) } else daysIn(period) }
    val next = addDays(days.last(), 1)
    val target = if (week) null else addMonths(period, 1)
    // On its last day the period is as good as over: what is still open then has to be decided on too.
    val closing = today == days.last()
    val cutoff = if (today < days.last()) today else next
    val review = journal.review(id)
    val focus = LocalFocusManager.current
    PageFrame(session, journal) {
        Title(
            if (week) weekTitle(period) else monthName(period),
            review.done?.let { "Reviewed " + dayLabel(session.dayOf(it), today) }.orEmpty(),
            "All reviews",
            { nav.go(Route.Reviews) },
            reviewName(id),
            oneLine = true,
        ) {
            fun shift(n: Int) =
                nav.go(Route.Review(if (week) "w:" + addDays(period, 7 * n) else "m:" + addMonths(period, n)))
            val name = if (week) "week" else "month"
            IconBtn(Icons.back, "Previous $name") { shift(-1) }
            if (days.last() < today) IconBtn(Icons.next, "Next $name") { shift(1) }
            else Spacer(Modifier.width(Size.row))
        }
        if (review.done != null)
            Wrote(PROMPTS[id[0]]!!.zip(review.answers.map { it.trim() }).filter { it.second.isNotEmpty() })

        var n = 1
        Step(n++, "Look back")
        val finished = journal.finished(days.first(), days.last(), session::dayOf)
        val events = journal.written(Kind.event, days.first(), days.last())
        val ideas = journal.written(Kind.note, days.first(), days.last()).filter { it.idea || it.star }
        if (finished.isEmpty() && events.isEmpty() && ideas.isEmpty())
            Quiet("Nothing was finished or logged in this time.")
        Group(session, journal, "Finished", finished, nav, true) { null }
        Group(session, journal, "Events", events, nav, finished.isEmpty()) { dayLabel(it.dayOn!!, today) }
        Group(session, journal, "Ideas and starred notes", ideas, nav, finished.isEmpty() && events.isEmpty()) {
            dayLabel(it.dayOn!!, today)
        }

        Step(n++, if (target == null) "Decide what comes along" else "Set up " + monthName(target).substringBefore(' '))
        key(id) {
            Sorter(session, journal, target, "No open tasks left behind.", nav.open, if (closing) next else today) {
                if (target == null) journal.leftOpen(cutoff)
                else journal.leftOpen(cutoff) + journal.leftInMonths(target) + journal.waitingFor(target)
            }
        }

        val habits = journal.habits()
        if (habits.isNotEmpty()) {
            Step(n++, "Habits")
            for (h in habits) Column(Modifier.padding(bottom = Size.grid)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Text(h.name, Modifier.weight(1f), style = Type.body)
                    val goal = if (week) h.goal else Math.round(h.goal * days.size / 7f)
                    Quiet("${journal.ticks(h.id, days)} of $goal days")
                }
                if (week)
                    Row {
                        for (d in days) GlyphIcon(
                            if (journal.ticked(h.id, d)) Glyph.done else Glyph.task,
                            color = palette.ink2,
                        )
                    }
            }
        }

        Step(n++, "Look ahead")
        val until = if (week) addDays(next, 6) else daysIn(target!!).last()
        val ahead = journal.comingUp(maxOf(next, today), until)
        if (ahead.isEmpty()) Quiet("Nothing dated ${if (week) "in the next week" else "next month"} yet.")
        Column(Modifier.bullets()) {
            for (i in ahead) key(i.id) { Bullet(session, journal, plain(i), loose = true, onOpen = nav.open) }
        }

        Step(n, "Reflect")
        PROMPTS[id[0]]!!.forEachIndexed { q, prompt ->
            key(id, q) { Answer(journal, id, q, prompt, review.answers[q]) }
        }
        Btn(
            if (review.done == null) "Finish review" else "Open this review again",
            Modifier.padding(top = Size.grid).fillMaxWidth(),
            primary = true,
        ) {
            if (review.done != null) journal.finishReview(id, false)
            else {
                focus.clearFocus()
                session.say("Review done", journal.finishReview(id))
                nav.go(Route.Day(null))
            }
        }
    }
}

@Composable
private fun Answer(journal: Journal, id: String, n: Int, prompt: String, saved: String) {
    var text by remember { mutableStateOf(saved) }
    // Saved when typing pauses, and once more when leaving the page.
    LaunchedEffect(text) {
        if (text != saved) {
            kotlinx.coroutines.delay(800)
            journal.answer(id, n, text)
        }
    }
    LaunchedEffect(saved) { if (saved != text && text.isEmpty()) text = saved }
    val latest by rememberUpdatedState(text)
    val was by rememberUpdatedState(saved)
    DisposableEffect(Unit) { onDispose { if (latest != was) journal.answer(id, n, latest) } }
    Text(prompt, Modifier.padding(top = Size.grid), style = Type.body)
    Field(
        text,
        { text = it },
        prompt,
        single = false,
        lines = 2,
        options = KeyboardOptions(KeyboardCapitalization.Sentences),
    )
    for (c in journal.conflicts(id).filter { it.field == "a${n + 1}" }) {
        Quiet("Written on another device: “${c.value}”", color = palette.red)
        Chips {
            Btn("Use it") {
                journal.settle(c, true)
                text = c.value
            }
            Btn("Leave it") { journal.settle(c, false) }
        }
    }
}

package dotbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dotbook.app.Session
import dotbook.core.*

private class Option(val name: String, val run: () -> Unit)

/**
 * Migration: one bullet at a time, one decision each. Every decision can be undone. [onto] is the day that bullets are
 * carried to: today, or tomorrow when today is what is being closed.
 */
@Composable
fun Sorter(
    session: Session,
    journal: Journal,
    month: String? = null,
    done: String,
    onOpen: (String) -> Unit,
    onto: String = session.today,
    find: () -> List<Item>,
) {
    val p = palette
    val today = session.today
    val target = month ?: monthOf(onto)
    var skipped by rememberSaveable { mutableStateOf(listOf<String>()) }
    var count by rememberSaveable { mutableIntStateOf(0) }
    var later by remember { mutableStateOf(false) }
    var collections by remember { mutableStateOf(false) }
    val queue = find().filter { it.id !in skipped }
    val item = queue.firstOrNull()

    fun act(what: String, run: () -> Undo) {
        val undo = run()
        count++
        later = false
        collections = false
        session.say(what) {
            undo()
            count--
        }
    }
    if (item == null) {
        Column(verticalArrangement = Arrangement.spacedBy(Size.grid)) {
            Text(
                done +
                    when (count) {
                        0 -> ""
                        1 -> " One decision made."
                        else -> " $count decisions made."
                    },
                style = Type.body,
            )
            if (skipped.isNotEmpty())
                Btn("Go back to the ${skipped.size} you skipped", Modifier.wholeSteps()) { skipped = emptyList() }
        }
        return
    }
    fun moveTo(log: String) = act("Moved to ${journal.pageName(log, today)}") { journal.move(item.id, log, today) }
    val options = buildList {
        if (target == monthOf(onto)) {
            val day = dayLabel(onto, today)
            add(Option(day) { act("Moved to ${day.lowercase()}") { journal.move(item.id, "d/$onto", today) } })
        }
        item.date
            ?.takeIf { !item.by && item.log != "d/$it" && it != onto }
            ?.takeIf { it > today || (it < today && item.kind != Kind.task) }
            ?.let { d ->
                add(
                    Option(dayLabel(d, today)) {
                        act("Put on ${dayLabel(d, today)}") { journal.move(item.id, "d/$d", today) }
                    }
                )
            }
        if (item.log != "m/$target" && (item.by || item.date?.let(::monthOf) != target))
            add(
                Option(monthName(target).substringBefore(' ') + " tasks") {
                    moveTo("m/$target")
                }
            )
        add(Option("Schedule…") { later = true })
        add(Option("Collection…") { collections = true })
        if (item.kind == Kind.task) add(Option("Already done") { act("Done") { journal.setDone(item.id, true) } })
        add(Option("Drop") { act("Dropped") { journal.setDropped(item.id, true) } })
        journal.cameFrom(item.id)?.let { c ->
            add(Option("Back to ${c.title}") { moveTo("c/${c.id}") })
        }
    }
    Column {
        Quiet(if (queue.size == 1) "Last one" else "${queue.size} to go")
        val shape = RoundedCornerShape(Radius.sheet)
        Row(
            Modifier.padding(bottom = Size.grid)
                .fillMaxWidth()
                .clip(shape)
                .background(p.sheet)
                .border(1.dp, p.line, shape)
                .clickable(onClickLabel = "Open") { onOpen(item.id) }
                .padding(Space.m, Size.grid / 2),
            Arrangement.spacedBy(Space.s),
        ) {
            GlyphIcon(item.kind.glyph)
            Column {
                Text(item.text, style = Type.title)
                Quiet(
                    listOf(journal.pageName(item.log, today), journal.whenLabel(item, today))
                        .filter { it.isNotEmpty() }
                        .joinToString(" · ")
                )
                val moved = journal.timesMoved(item.id)
                if (moved >= 2) Text("Moved $moved times. Still worth writing down again?", style = Type.body)
            }
        }
        Pairs { for (o in options) Btn(o.name, onClick = o.run) }
        Btn("Skip for now", Modifier.padding(top = Size.grid).fillMaxWidth(), quiet = true) {
            skipped = skipped + item.id
        }
    }
    if (later) ScheduleSheet(journal, item.id, today, { later = false }, ::act)
    if (collections) CollectionSheet(journal, { collections = false }) { moveTo("c/$it") }
}

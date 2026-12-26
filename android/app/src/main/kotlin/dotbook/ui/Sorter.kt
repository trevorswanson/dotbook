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

/** Migration: one bullet at a time, one decision each. Every decision can be undone. */
@Composable
fun Sorter(
    session: Session,
    journal: Journal,
    month: String? = null,
    done: String,
    onOpen: (String) -> Unit,
    find: () -> List<Item>,
) {
    val p = palette
    val today = session.today
    val now = monthOf(today)
    val target = month ?: now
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
        Column(Modifier.padding(vertical = Space.m), Arrangement.spacedBy(Space.m)) {
            Text(
                done +
                    when (count) {
                        0 -> ""
                        1 -> " One decision made."
                        else -> " $count decisions made."
                    },
                style = Type.body,
            )
            if (skipped.isNotEmpty()) Btn("Go back to the ${skipped.size} you skipped") { skipped = emptyList() }
        }
        return
    }
    val options = buildList {
        if (target == now) add(Option("Today") { act("Moved to today") { journal.move(item.id, "d/$today", today) } })
        item.date
            ?.takeIf { !item.by && item.log != "d/$it" && (it > today || (it < today && item.kind != Kind.task)) }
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
                    act("Moved to ${journal.pageName("m/$target", today)}") {
                        journal.move(item.id, "m/$target", today)
                    }
                }
            )
        add(Option("Schedule…") { later = true })
        add(Option("Collection…") { collections = true })
        if (item.kind == Kind.task) add(Option("Already done") { act("Done") { journal.setDone(item.id, true) } })
        add(Option("Drop") { act("Dropped") { journal.setDropped(item.id, true) } })
        journal.cameFrom(item.id)?.let { c ->
            add(
                Option("Back to ${c.title}") {
                    act("Moved to ${c.title}") { journal.move(item.id, "c/${c.id}", today) }
                }
            )
        }
    }
    Column(Modifier.padding(vertical = Space.m), Arrangement.spacedBy(Space.s)) {
        Quiet(if (queue.size == 1) "Last one" else "${queue.size} to go")
        val shape = RoundedCornerShape(Radius.sheet)
        Row(
            Modifier.padding(bottom = Space.xs)
                .fillMaxWidth()
                .clip(shape)
                .background(p.sheet)
                .border(1.dp, p.line, shape)
                .clickable(onClickLabel = "Open") { onOpen(item.id) }
                .padding(Space.l),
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
                if (moved >= 2)
                    Text(
                        "Moved $moved times. Still worth writing down again?",
                        Modifier.padding(top = Space.s),
                        style = Type.body,
                    )
            }
        }
        for (pair in options.chunked(2)) Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(Space.s)) {
            for (o in pair) Btn(o.name, Modifier.weight(1f).fillMaxHeight(), minHeight = 52.dp, onClick = o.run)
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
        Btn("Skip for now", Modifier.fillMaxWidth(), quiet = true) { skipped = skipped + item.id }
    }
    if (later)
        LaterSheet("Schedule", today, onClose = { later = false }) { d, m ->
            act("Moved to ${if (d != null) dayLabel(d, today) else journal.pageName("f/$m", today)}") {
                if (d != null) journal.schedule(item.id, d, today) else journal.scheduleMonth(item.id, m!!, today)
            }
        }
    if (collections)
        CollectionSheet(journal, { collections = false }) {
            act("Moved to ${journal.pageName("c/$it", today)}") { journal.move(item.id, "c/$it", today) }
        }
}

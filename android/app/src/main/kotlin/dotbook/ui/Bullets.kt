package dotbook.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dotbook.app.Session
import dotbook.core.*

fun Journal.whenLabel(i: Item, today: String): String {
    val parts = listOfNotNull(i.date?.let { dayLabel(it, today) }, i.time?.let(::clock)).joinToString(", ")
    return if (parts.isNotEmpty() && i.by) "Due $parts" else parts
}

fun plain(i: Item) = Line(i, 0.0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Bullet(
    session: Session,
    journal: Journal,
    line: Line,
    nested: Boolean = false,
    loose: Boolean = false,
    hint: String? = null,
    onOpen: (String) -> Unit,
) {
    val p = palette
    val i = line.item
    val today = session.today
    val finished = i.done != null && i.kind == Kind.task
    val gone = line.sign != null
    val glyph =
        when {
            finished -> Glyph.done
            line.sign == Sign.migrated -> Glyph.migrated
            line.sign == Sign.scheduled -> Glyph.scheduled
            else -> i.kind.glyph
        }
    var fresh by remember(i.id) { mutableStateOf(false) }
    val quiet = finished || gone || i.dropped
    Row(Modifier.fillMaxWidth().padding(start = if (nested) Size.grid else 0.dp)) {
        // In the margin, beside the bullet's place to press.
        val sign = if (i.star && i.idea && LocalLook.current.compact) 12.dp else 16.dp
        val top = if (sign < 16.dp) Size.item / 2 - sign else Size.item / 2 - 8.dp
        Column(Modifier.width(0.dp).wrapContentWidth(Alignment.Start, true).offset((-3).dp, top)) {
            if (i.star) GlyphIcon(Glyph.star, Modifier.semantics { contentDescription = "Starred" }, p.red, sign)
            if (i.idea) GlyphIcon(Glyph.idea, Modifier.semantics { contentDescription = "Idea" }, p.pen, sign)
        }
        val toggles = i.kind == Kind.task && !i.dropped && (!gone || finished)
        Box(
            Modifier.size(Size.grid * 1.5f, Size.item)
                .clip(RoundedCornerShape(Radius.control))
                .then(
                    if (toggles)
                        Modifier.clickable(role = Role.Checkbox) {
                                fresh = true
                                val undo = journal.setDone(i.id, !finished)
                                if (!finished) session.say("Done", undo)
                            }
                            .semantics {
                                contentDescription = "Done: ${i.text}"
                                toggleableState = androidx.compose.ui.state.ToggleableState(finished)
                            }
                    else Modifier
                ),
            Alignment.CenterEnd,
        ) {
            key(glyph) { GlyphIcon(glyph, color = if (gone) p.pen else if (quiet) p.ink2 else p.ink, draw = fresh) }
        }
        Column(
            Modifier.weight(1f)
                .clip(RoundedCornerShape(Radius.control))
                .clickable(onClickLabel = "Open") { onOpen(i.id) }
                .heightIn(min = Size.item)
                .padding(end = Space.xs)
                .padding(vertical = Size.pad),
            Arrangement.Center,
        ) {
            Text(
                i.text.ifEmpty { "Empty" },
                color = if (quiet) p.ink2 else p.ink,
                style = Type.body,
                textDecoration = if (i.dropped) TextDecoration.LineThrough else null,
            )
            val here = i.log == "d/${i.date}" && !i.by && !loose // the page already says which day
            val shown = if (here) i.time?.let(journal::clock).orEmpty() else journal.whenLabel(i, today)
            val clash = !gone && journal.conflicts(i.id).isNotEmpty()
            if (shown.isNotEmpty() || gone || hint != null || clash || i.body.isNotEmpty())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    if (shown.isNotEmpty())
                        Quiet(shown, color = if (i.by && i.date.orEmpty() < today && i.isOpen) p.red else p.ink2)
                    if (gone) Quiet(journal.pageName(i.log, today))
                    hint?.let { Quiet(it) }
                    if (i.body.isNotEmpty() && !gone) Quiet("Has details")
                    if (clash) Quiet("Two versions", color = p.red)
                }
        }
    }
    for (c in line.children) Bullet(session, journal, c, nested = true, onOpen = onOpen)
}

/**
 * For a column of bullets. Each is two rows to press, with the words in the middle. Half a row up puts those between
 * two rows of dots, and leaves one free under them. Half a step to the left puts the bullet itself in the first column,
 * and its signs in the margin as on paper. When compact, each is a single row and nothing is moved up.
 */
@Composable fun Modifier.bullets() = offset(-Size.grid / 2, -Size.pad)

@Composable
fun Bullets(session: Session, journal: Journal, lines: List<Line>, empty: String? = null, onOpen: (String) -> Unit) {
    if (lines.isEmpty()) empty?.let { Quiet(it, Modifier.padding(bottom = Size.grid)) }
    Column(Modifier.bullets()) {
        for (l in lines) key(l.item.id, l.sign) { Bullet(session, journal, l, onOpen = onOpen) }
    }
}

private enum class Ask {
    later,
    collection,
    date,
    time,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemSheet(session: Session, journal: Journal, id: String, onClose: () -> Unit) {
    val i = journal.item(id)
    if (i == null) {
        LaunchedEffect(id) { onClose() }
        return
    }
    val today = session.today
    var text by remember(id) { mutableStateOf(i.text) }
    var body by remember(id) { mutableStateOf(i.body) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    fun save() {
        val t = text.replace(Regex("\\s+"), " ").trim()
        val f = buildList {
            if (t.isNotEmpty() && t != i.text) add("text" to t)
            if (body.trim() != i.body) add("body" to body.trim())
        }
        if (f.isNotEmpty()) journal.change(id, *f.toTypedArray())
    }
    fun close() {
        save()
        onClose()
    }
    fun act(what: String, run: () -> Undo) {
        save()
        val undo = run()
        onClose()
        session.say(what, undo)
    }
    fun moveTo(log: String) = act("Moved to ${journal.pageName(log, today)}") { journal.move(id, log, today) }

    /** The bullet goes where a new one with this date would go. */
    fun date(w: When) {
        val log = journal.pageWhen(i, w, today)
        val undo = journal.setWhen(id, w, today)
        if (log != i.log) session.say("Moved to ${journal.pageName(log, today)}", undo)
    }

    Sheet(::close) {
        Field(
            text,
            { text = it },
            "Text",
            style = Type.title,
            single = false,
            options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
        )
        for (c in journal.conflicts(id)) Column(
            Modifier.padding(top = Space.m)
                .fillMaxWidth()
                .border(1.dp, palette.red, RoundedCornerShape(Radius.control))
                .padding(Space.m),
            Arrangement.spacedBy(Space.s),
        ) {
            Text(
                "This ${if (c.field == "body") "text in the details" else "wording"} was changed on two devices. The other version:",
                style = Type.body,
            )
            Text(c.value, style = Type.strong)
            Chips {
                Btn("Keep this one") { session.say("Kept this version", journal.settle(c, false)) }
                Btn("Use the other") {
                    journal.settle(c, true)
                    if (c.field == "text") text = c.value else body = c.value
                    session.say("Switched to the other version")
                }
            }
        }
        Choice(i.kind, Kind.entries.map { Triple(it, it.label, it.glyph) }) { journal.setKind(id, it, today) }
        Chips {
            Btn("Star", glyph = Glyph.star, on = i.star) { journal.change(id, "star" to !i.star) }
            Btn("Idea", glyph = Glyph.idea, on = i.idea) { journal.change(id, "idea" to !i.idea) }
            if (i.kind == Kind.task && !i.dropped)
                Btn("Done", glyph = Glyph.done, on = i.done != null) { journal.setDone(id, i.done == null) }
        }
        SubHeading("Move from ${journal.pageName(i.log, today)}")
        Chips {
            val tomorrow = addDays(today, 1)
            val month = "m/" + monthOf(today)
            if (i.log != "d/$today") Btn("Today") { moveTo("d/$today") }
            if (i.log != "d/$tomorrow") Btn("Tomorrow") { moveTo("d/$tomorrow") }
            if (i.log != month) Btn("This month") { moveTo(month) }
            Btn("Schedule…") {
                save()
                ask = Ask.later
            }
            Btn("Collection…") {
                save()
                ask = Ask.collection
            }
        }
        SubHeading("Date")
        Chips {
            Btn(i.date?.let { dayLabel(it, today) } ?: "Add a date") { ask = Ask.date }
            Btn(i.time?.let(journal::clock) ?: "Add a time") { ask = Ask.time }
            if (i.date != null || i.time != null) Btn("Clear", quiet = true) { date(When(null, null)) }
        }
        if (i.date != null && i.kind == Kind.task)
            Row(
                Modifier.clickable(role = Role.Checkbox) { date(When(i.date, i.time, !i.by)) }
                    .heightIn(min = Size.row)
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(i.by, null, Modifier.padding(end = Space.s))
                Text("Deadline", style = Type.body)
            }
        SubHeading("Details")
        Field(
            body,
            { body = it },
            "Details",
            hint = "Anything longer than a line",
            single = false,
            lines = 3,
            options = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        SubHeading("On the page")
        Chips {
            Btn("Move up") { journal.shift(id, -1) }
            Btn("Move down") { journal.shift(id, 1) }
            if (i.parent != null) Btn("Take out") { journal.nest(id, false) }
            else if (journal.canNest(i)) Btn("Nest under the one above") { journal.nest(id, true) }
        }
        Row(Modifier.padding(top = Space.xl).fillMaxWidth(), Arrangement.spacedBy(Space.s)) {
            if (i.dropped) Btn("Pick up again") { act("Picked up again") { journal.setDropped(id, false) } }
            else Btn("Drop") { act("Dropped") { journal.setDropped(id, true) } }
            Btn("Delete", danger = true) { act("Deleted") { journal.remove(id) } }
            Spacer(Modifier.weight(1f))
            Btn("Close", primary = true, onClick = ::close)
        }
    }
    when (ask) {
        Ask.later -> ScheduleSheet(journal, id, today, { ask = null }, ::act)
        Ask.collection -> CollectionSheet(journal, { ask = null }) { moveTo("c/$it") }
        Ask.date -> DayDialog(i.date ?: today, { ask = null }) { date(When(it, i.time, i.by)) }
        Ask.time -> {
            val state =
                rememberTimePickerState(i.time?.take(2)?.toInt() ?: 9, i.time?.drop(3)?.toInt() ?: 0, journal.hours24)
            TimePickerDialog(
                onDismissRequest = { ask = null },
                title = {},
                confirmButton = {
                    Btn("Choose", primary = true) {
                        date(When(i.date, "%02d:%02d".format(state.hour, state.minute), i.by))
                        ask = null
                    }
                },
                dismissButton = { Btn("Cancel") { ask = null } },
            ) {
                TimePicker(state)
            }
        }
        null -> {}
    }
}

@Composable
fun ScheduleSheet(journal: Journal, id: String, today: String, onClose: () -> Unit, act: (String, () -> Undo) -> Unit) =
    LaterSheet("Schedule", today, onClose = onClose) { d, m ->
        act("Moved to ${journal.pageName(if (d != null) "d/$d" else "f/$m", today)}") {
            if (d != null) journal.schedule(id, d, today) else journal.scheduleMonth(id, m!!, today)
        }
    }

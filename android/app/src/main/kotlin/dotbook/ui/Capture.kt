package dotbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dotbook.app.Session
import dotbook.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val LINE_ENDS = Regex("[\\r\\n]+")

val Kind.glyph
    get() =
        when (this) {
            Kind.task -> Glyph.task
            Kind.event -> Glyph.event
            Kind.note -> Glyph.note
        }

/** What is typed and picked but not logged yet. */
class Draft(start: String) {
    var text by mutableStateOf(start)
    var plain by mutableStateOf(false) // the date in the text is only text
    var date by mutableStateOf<String?>(null)
    var month by mutableStateOf<String?>(null)
    var keep by mutableStateOf<Boolean?>(null)
    var star by mutableStateOf(false)
    var idea by mutableStateOf(false)

    fun reset() {
        text = ""
        plain = false
        date = null
        month = null
        keep = null
        star = false
        idea = false
    }

    companion object {
        val saver =
            listSaver<Draft, Any?>({ listOf(it.text, it.plain, it.date, it.month, it.keep, it.star, it.idea) }) { l ->
                Draft(l[0] as String).apply {
                    plain = l[1] as Boolean
                    date = l[2] as String?
                    month = l[3] as String?
                    keep = l[4] as Boolean?
                    star = l[5] as Boolean
                    idea = l[6] as Boolean
                }
            }
    }
}

@Composable fun rememberDraft(start: String = ""): Draft = rememberSaveable(saver = Draft.saver) { Draft(start) }

/**
 * Type, then press one of three pens. Dates are read from the text and shown before anything is saved. [away]: [from]
 * is not the page on screen, so say where the bullet goes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CaptureBar(
    session: Session,
    journal: Journal,
    from: String,
    draft: Draft = rememberDraft(),
    away: Boolean = false,
    focus: Boolean = false,
    onDone: () -> Unit = {},
) =
    with(draft) {
        val p = palette
        val today = session.today
        var picking by remember { mutableStateOf(false) }
        val focuser = remember { FocusRequester() }
        LaunchedEffect(Unit) { if (focus) focuser.requestFocus() }
        var page by rememberSaveable { mutableStateOf(from) }
        LaunchedEffect(from) {
            if (page != from) {
                page = from
                keep = null
            }
        } // that was a choice about the page before

        val picked = date != null || month != null
        // The pens come out when writing starts, and leave the room to the page before that. Putting the keyboard away
        // counts as stopping.
        var focused by remember { mutableStateOf(false) }
        var writing by remember { mutableStateOf(false) }
        val keyboard = WindowInsets.isImeVisible
        var hadKeyboard by remember { mutableStateOf(keyboard) }
        LaunchedEffect(keyboard) {
            if (keyboard != hadKeyboard) {
                hadKeyboard = keyboard
                writing = keyboard && focused
            }
        }
        val open = focus || writing || text.isNotEmpty() || picked || star || idea
        val c = capture(text, today, !plain && !picked).let { if (picked) it.copy(date = date, month = month) else it }
        val suggested = c.kind ?: Kind.task
        val at = place(c, from, today, keep)
        val dated = c.date != null || c.month != null || c.time != null

        fun log(kind: Kind) {
            if (c.text.isEmpty()) {
                focuser.requestFocus()
                return
            }
            val added = journal.add(c, kind, from, today, keep, star, idea)
            if (added.at.log != from || away)
                session.say(
                    "${kind.label} put on ${journal.pageName(if (dated) added.at.log else from, today)}",
                    added.undo,
                )
            reset()
            onDone()
        }

        Column(Modifier.fillMaxWidth()) {
            if (!dated && away && c.text.isNotEmpty()) {
                Quiet(
                    "Goes to ${journal.pageName(from, today)}",
                    Modifier.padding(bottom = Space.s)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.control))
                        .background(p.penSoft)
                        .padding(Space.m, Space.s)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (dated && text.isNotBlank()) {
                val whenText =
                    listOfNotNull(
                            c.date?.let { (if (c.by) "Due " else "") + dayLabel(it, today) },
                            c.month?.let(::monthName),
                            c.time?.let { (if (c.by && c.date == null) "by " else "") + journal.clock(it) },
                        )
                        .joinToString(", ")
                Row(
                    Modifier.padding(bottom = Space.s)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.control))
                        .background(p.penSoft)
                        .padding(start = Space.m)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = Space.s)) {
                        Text(whenText, style = Type.small.copy(fontWeight = Type.strong.fontWeight))
                        val moves = at.log != from
                        val canKeep =
                            from[0] in "dc" &&
                                (moves || keep != null || at.by) &&
                                c.date.let { it == null || it > today }
                        if (canKeep) {
                            Text(
                                (if (moves) "Goes to ${journal.pageName(at.log, today)}"
                                else "Stays on ${journal.pageName(from, today)}") + " · change",
                                Modifier.clickable(role = Role.Button) { keep = moves }.padding(vertical = Space.xs),
                                color = p.pen,
                                style = Type.small,
                            )
                        } else if (moves || away) Quiet("Goes to ${journal.pageName(at.log, today)}")
                    }
                    IconBtn(Icons.close, "Not a date") {
                        date = null
                        month = null
                        plain = true
                        keep = null
                    }
                }
            }
            val shape = RoundedCornerShape(Radius.control)
            Column(Modifier.fillMaxWidth().clip(shape).background(p.sheet).border(1.dp, p.line, shape)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Field(
                        text,
                        {
                            text = it.replace(LINE_ENDS, " ")
                            if (it.isEmpty()) {
                                plain = false
                                keep = null
                            }
                        },
                        "New bullet",
                        Modifier.weight(1f)
                            .focusRequester(focuser)
                            .onFocusChanged {
                                focused = it.isFocused
                                writing = it.isFocused
                            }
                            .onPreviewKeyEvent {
                                val enter = it.key == Key.Enter || it.key == Key.NumPadEnter
                                if (enter && it.type == KeyEventType.KeyDown) log(suggested)
                                enter
                            },
                        "Log to ${journal.pageName(from, today)}",
                        single = false,
                        most = 3,
                        bare = true,
                        options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                        actions = KeyboardActions(onSend = { log(suggested) }),
                    )
                    IconBtn(
                        Glyph.star.path,
                        if (star) "Starred" else "Star",
                        color = if (star) p.red else p.ink2,
                        width = 40.dp,
                    ) {
                        star = !star
                    }
                    IconBtn(
                        Glyph.idea.path,
                        if (idea) "Marked as an idea" else "Idea",
                        color = if (idea) p.pen else p.ink2,
                        width = 40.dp,
                    ) {
                        idea = !idea
                    }
                    IconBtn(Icons.calendar, "Pick a date", width = 40.dp) { picking = true }
                }
                if (open) Hairline()
                if (open)
                    Row(Modifier.padding(Space.xs), Arrangement.spacedBy(Space.xs)) {
                        for (kind in Kind.entries) {
                            val lit = kind == suggested && c.text.isNotEmpty()
                            Btn(
                                kind.label,
                                Modifier.weight(1f),
                                kind.glyph,
                                primary = lit,
                                quiet = !lit,
                                pad = Space.xs,
                            ) {
                                log(kind)
                            }
                        }
                    }
            }
        }
        if (picking)
            LaterSheet("When?", today, withToday = true, onClose = { picking = false }) { d, m ->
                date = d
                month = m
                keep = null
                picking = false
            }
    }

/** Picks a day, a month or someday. */
@Composable
fun LaterSheet(
    title: String,
    today: String,
    withToday: Boolean = false,
    onClose: () -> Unit,
    onPick: (date: String?, month: String?) -> Unit,
) {
    var calendar by remember { mutableStateOf(false) }
    val monday = addDays(weekStart(today), 7)
    Sheet(onClose) {
        Text(title, Modifier.padding(bottom = Space.m), style = Type.title)
        Chips {
            for (d in
                listOfNotNull(
                    today.takeIf { withToday },
                    addDays(today, 1),
                    addDays(today, 2),
                    monday.takeIf { it > addDays(today, 2) },
                )) Btn(dayLabel(d, today)) { onPick(d, null) }
            Btn("Pick a day…") { calendar = true }
        }
        SubHeading("Or a month in the future log")
        Chips {
            for (i in 1..12) addMonths(monthOf(today), i).let { m -> Btn(monthName(m)) { onPick(null, m) } }
            Btn("Someday") { onPick(null, "someday") }
        }
        Btn("Cancel", Modifier.padding(top = Space.l).fillMaxWidth(), onClick = onClose)
    }
    if (calendar) DayDialog(today, { calendar = false }) { onPick(it, null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayDialog(start: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    val state = rememberDatePickerState(LocalDate.parse(start).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
    DatePickerDialog(
        onClose,
        confirmButton = {
            Btn("Choose", Modifier.padding(end = Space.m, bottom = Space.m), primary = true) {
                state.selectedDateMillis?.let {
                    onPick(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate().toString())
                }
                onClose()
            }
        },
        dismissButton = { Btn("Cancel", Modifier.padding(bottom = Space.m), onClick = onClose) },
    ) {
        DatePicker(state)
    }
}

@Composable
fun CollectionSheet(journal: Journal, onClose: () -> Unit, onPick: (String) -> Unit) {
    Sheet(onClose) {
        Text("Move to a collection", Modifier.padding(bottom = Space.s), style = Type.title)
        for (c in journal.collections()) ListLink(c.title) { onPick(c.id) }
        NewCollection(journal, onAdd = onPick)
        Btn("Cancel", Modifier.padding(top = Space.l).fillMaxWidth(), onClick = onClose)
    }
}

/** [ruled]: on a page, where everything keeps to the dots. */
@Composable
fun NewCollection(journal: Journal, ruled: Boolean = false, onAdd: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    fun add() {
        if (name.isBlank()) return
        val id = journal.addCollection(name.trim())
        name = ""
        onAdd(id)
    }
    Row(
        Modifier.padding(top = if (ruled) Size.grid else Space.m),
        Arrangement.spacedBy(if (ruled) Size.grid else Space.s),
    ) {
        Field(
            name,
            { name = it.take(120) },
            "New collection",
            Modifier.weight(1f),
            "New collection",
            options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            actions = KeyboardActions(onDone = { add() }),
        )
        Btn("Add", if (ruled) Modifier.wholeSteps() else Modifier, onClick = ::add)
    }
}

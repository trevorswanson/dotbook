package dotbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dotbook.app.Session
import dotbook.core.*

/**
 * One place on a zoomed-out page: shaded when something is there, solid when it is now, ringed when it is the page
 * behind.
 */
@Composable
fun Cell(
    text: String,
    name: String,
    modifier: Modifier = Modifier,
    now: Boolean = false,
    here: Boolean = false,
    filled: Boolean = false,
    lined: Boolean = false,
    small: Boolean = false,
    onClick: () -> Unit,
) {
    val p = palette
    val shape = RoundedCornerShape(Radius.control)
    val back = if (now) p.pen else if (filled) p.penSoft else p.sheet
    Box(
        modifier
            .then(
                if (here) Modifier.border(2.dp, p.ink, RoundedCornerShape(Radius.control + 2.dp)).padding(4.dp)
                else if (lined) Modifier else Modifier.padding(2.dp)
            )
            .clip(shape)
            .background(back)
            .then(if (lined) Modifier.border(1.dp, if (filled) p.pen else p.line, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = if (here) 40.dp else 44.dp)
            .clearAndSetSemantics {
                contentDescription = name
                role = Role.Button
            },
        Alignment.Center,
    ) {
        Text(
            text,
            color = if (now) p.onPen else if (filled) p.ink else p.ink2,
            maxLines = 1,
            softWrap = false,
            style =
                (if (now || filled) Type.strong else Type.body).let { if (small) it.copy(fontSize = 13.sp) else it },
        )
    }
}

/** What the shades mean. */
@Composable
fun CellKey(vararg what: Triple<String, Boolean, Boolean>, lined: Boolean = false) {
    val p = palette
    val shape = RoundedCornerShape(4.dp)
    Row(Modifier.padding(top = Size.grid), Arrangement.spacedBy(Size.grid)) {
        for ((text, filled, now) in what) Row(
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(Size.grid)
                    .padding(2.dp)
                    .background(if (now) p.pen else if (filled) p.penSoft else p.sheet, shape)
                    .then(if (lined) Modifier.border(1.dp, if (filled) p.pen else p.line, shape) else Modifier)
            )
            Quiet(text)
        }
    }
}

/**
 * The journal from further away: a month of days and, one step further out, a year of months. Without [onDay] it starts
 * with the year.
 */
@Composable
fun Picker(
    session: Session,
    journal: Journal,
    month: String,
    day: String? = null,
    onDay: ((String) -> Unit)? = null,
    onMonth: (String) -> Unit = {},
    onClose: () -> Unit,
) {
    val today = session.today
    var at by rememberSaveable { mutableStateOf(month) }
    var far by rememberSaveable { mutableStateOf(onDay == null) }
    val filled = journal.filled()
    val year = at.take(4)
    fun name(vararg parts: String?) = parts.filterNotNull().joinToString(", ")
    Sheet(onClose) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (far) year else monthName(at),
                Modifier.weight(1f)
                    .then(
                        if (far) Modifier
                        else Modifier.clickable(role = Role.Button, onClickLabel = "Show the year") { far = true }
                    )
                    .padding(vertical = Space.s)
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                color = if (far) palette.ink else palette.pen,
                style = Type.title,
            )
            IconBtn(Icons.back, if (far) "Earlier year" else "Earlier month") {
                at = addMonths(at, if (far) -12 else -1)
            }
            IconBtn(Icons.next, if (far) "Later year" else "Later month") { at = addMonths(at, if (far) 12 else 1) }
        }
        if (far) {
            for (row in (1..12).map { "$year-" + "$it".padStart(2, '0') }.chunked(3)) Row(
                Modifier.fillMaxWidth().padding(top = Space.xs),
                Arrangement.spacedBy(Space.xs),
            ) {
                for (m in row) Cell(
                    monthName(m).take(3),
                    name(
                        monthName(m),
                        "now".takeIf { m == monthOf(today) },
                        "open".takeIf { m == month },
                        if (m in filled.months) "has entries" else "empty",
                    ),
                    Modifier.weight(1f),
                    now = m == monthOf(today),
                    here = m == month,
                    filled = m in filled.months,
                ) {
                    if (onDay != null) {
                        at = m
                        far = false
                    } else onMonth(m)
                }
            }
        } else {
            val first = weekStart(today, journal.firstWeekday)
            Row(Modifier.fillMaxWidth().padding(top = Space.s).clearAndSetSemantics {}) {
                for (i in 0..6) Text(
                    weekdayLetter(addDays(first, i)),
                    Modifier.weight(1f),
                    color = palette.ink2,
                    textAlign = TextAlign.Center,
                    style = Type.small,
                )
            }
            val weeks = monthWeeks(at, journal.firstWeekday)
            // Always room for six weeks, so that the arrows stay under the thumb from month to month.
            for (week in weeks + List(6 - weeks.size) { List(7) { null } }) Row(Modifier.fillMaxWidth()) {
                for (d in week) if (d == null) Spacer(Modifier.weight(1f).height(ROOM))
                else
                    Cell(
                        d.drop(8).trimStart('0'),
                        name(
                            longDay(d),
                            "now".takeIf { d == today },
                            "open".takeIf { d == day },
                            if (d in filled.days) "has entries" else "empty",
                        ),
                        Modifier.weight(1f),
                        now = d == today,
                        here = d == day,
                        filled = d in filled.days,
                    ) {
                        onDay!!(d)
                    }
            }
        }
        CellKey(Triple("Has entries", true, false), Triple(if (far) "This month" else "Today", false, true))
        Row(Modifier.fillMaxWidth().padding(top = Space.l), Arrangement.spacedBy(Space.s, Alignment.End)) {
            if (onDay != null) Btn("Go to today") { onDay(today) }
            else Btn("Go to this month") { onMonth(monthOf(today)) }
            Btn("Close", onClick = onClose)
        }
    }
}

private val ROOM = 48.dp

/** A year of reviews at a time, newest month first: the month itself, then the weeks that start in it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AllReviews(session: Session, journal: Journal, nav: Nav) {
    val months = journal.reviewMonths(session.today)
    val first = months.last().month.take(4).toInt()
    val last = months.first().month.take(4).toInt()
    var picked by rememberSaveable { mutableStateOf<Int?>(null) }
    val year = (picked ?: last).coerceIn(first, last)
    @Composable
    fun Period(id: String, text: String, modifier: Modifier) {
        val stage = journal.reviewStage(id)
        val state =
            when (stage) {
                Stage.done -> "reviewed"
                Stage.begun -> "begun"
                null -> "not reviewed"
            }
        Cell(
            text,
            "${reviewName(id)}, $state",
            modifier,
            filled = stage == Stage.done,
            lined = true,
            small = id[0] == 'w',
        ) {
            nav.go(Route.Review(id))
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text(
            "$year",
            Modifier.weight(1f).semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            style = Type.title,
        )
        if (first < last) {
            if (year > first) IconBtn(Icons.back, "Previous year", Modifier.onOneRow()) { picked = year - 1 }
            else Spacer(Modifier.width(Size.row))
            if (year < last) IconBtn(Icons.next, "Next year", Modifier.onOneRow()) { picked = year + 1 }
            else Spacer(Modifier.width(Size.row))
        }
    }
    // Boxes between the dots, like the habits.
    val row = Size.row
    BoxWithConstraints {
        val gap = if (maxWidth > row * 6.9f) Size.grid else 0.dp // where the month, five weeks and the gap fit
        Column {
            for ((month, weeks) in months.filter { it.month.startsWith("$year") }) key(month) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Period("m:$month", monthName(month).take(3), Modifier.size(row * 1.5f, row).padding(2.dp))
                    FlowRow(maxItemsInEachRow = 5) {
                        for (w in weeks) Period("w:$w", weekRange(w), Modifier.size(row).padding(2.dp))
                    }
                }
            }
        }
    }
    CellKey(Triple("Reviewed", true, false), Triple("Not reviewed", false, false), lined = true)
}

package dotbook.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dotbook.app.Session
import dotbook.core.*
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** What a page can do besides reading and writing the journal. */
class Nav(val go: (Route) -> Unit, val open: (String) -> Unit)

/**
 * A page that scrolls. The logging box under it belongs to the [Shell].
 *
 * [head] stays in place while the [content] scrolls. The content can wait, not [shown], until it has been scrolled to
 * its place.
 */
@Composable
fun PageFrame(
    session: Session,
    journal: Journal,
    scroll: ScrollState = rememberScrollState(),
    head: (@Composable () -> Unit)? = null,
    shown: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (head != null)
            Box(Modifier.fillMaxWidth().dots().gridColumn()) {
                head()
            }
        Column(
            Modifier.weight(1f)
                .alpha(if (shown) 1f else 0f)
                .fillMaxWidth()
                .dots(scroll)
                .verticalScroll(scroll)
                .gridColumn()
                .padding(bottom = Size.grid),
            content = content,
        )
    }
}

/** What every title ends with: the way to the settings. */
val LocalPageEnd = staticCompositionLocalOf<@Composable () -> Unit> { {} }

/**
 * The title and its buttons on one line. What says more about the page has the whole line under it: [under], and a way
 * to somewhere else. [name] is what the title says in full, when it is short for something.
 */
@Composable
fun Title(
    text: String,
    under: String = "",
    link: String = "",
    onLink: () -> Unit = {},
    name: String = text,
    big: Boolean = false,
    onZoom: (() -> Unit)? = null,
    oneLine: Boolean = false,
    gap: Dp = Size.grid,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(Modifier.padding(bottom = gap).fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            val head =
                Modifier.weight(1f)
                    .then(
                        if (onZoom == null) Modifier
                        else Modifier.clickable(role = Role.Button, onClickLabel = "Zoom out", onClick = onZoom)
                    )
                    .then(if (oneLine) Modifier.height(Size.row) else Modifier.heightIn(min = Size.row))
                    .wrapContentHeight()
                    .semantics {
                        heading()
                        if (name != text) contentDescription = name
                    }
            if (oneLine)
                Text(
                    text,
                    head,
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(18.sp, Type.display.fontSize, 1.sp),
                    style = Type.display,
                )
            else Text(text, head, style = Type.display)
            actions()
            LocalPageEnd.current()
        }
        if (under.isNotEmpty() || link.isNotEmpty())
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.l),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (under.isNotEmpty()) Text(under, color = palette.ink2, style = if (big) Type.body else Type.small)
                if (link.isNotEmpty())
                    Text(
                        link,
                        Modifier.clickable(role = Role.Button, onClick = onLink),
                        color = palette.pen,
                        style = Type.small,
                    )
            }
    }
}

private val FIRST_DAY = date("1900-01-01")
private val DAYS = daysBetween("1900-01-01", "2200-01-01")

private val FLICK = 400.dp // in a second

/**
 * Turns one day for every flick. One that comes before the last has settled counts from the day that was on its way,
 * not from the one that is still mostly on screen.
 */
private class DayFling(private val pager: PagerState, private val flick: Float) : TargetedFlingBehavior {
    private var headed: Int? = null

    fun forget() {
        headed = null
    }

    override suspend fun ScrollScope.performFling(
        initialVelocity: Float,
        onRemainingDistanceUpdated: (Float) -> Unit,
    ): Float {
        val size = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
        val at = pager.currentPage + pager.currentPageOffsetFraction
        val to =
            when {
                initialVelocity > flick -> maxOf(floor(at).toInt(), headed ?: 0) + 1
                initialVelocity < -flick -> minOf(ceil(at).toInt(), headed ?: DAYS) - 1
                else -> at.roundToInt()
            }.coerceIn(0, DAYS - 1)
        headed = to // and it stays that when a finger stops this halfway
        val way = (to - at) * size
        var gone = 0f
        onRemainingDistanceUpdated(way)
        AnimationState(0f, initialVelocity).animateTo(way, spring(stiffness = Spring.StiffnessMediumLow)) {
            scrollBy(value - gone)
            gone = value
            onRemainingDistanceUpdated(way - gone)
        }
        headed = null
        return 0f
    }
}

/**
 * The days side by side, to swipe through. The arrows and the calendar lead to the same pages. [scroll] is how far down
 * today is.
 */
@Composable
fun DayPages(session: Session, journal: Journal, day: String, nav: Nav, scroll: ScrollState) {
    val at = daysBetween(FIRST_DAY.toString(), day)
    if (at !in 0 until DAYS) return DayPage(session, journal, day, nav)
    // Not saved: whoever comes back to this page expects its own day, not the one that a swipe led to.
    val pager = remember { PagerState(at) { DAYS } }
    val flick = with(LocalDensity.current) { FLICK.toPx() }
    val fling = remember(pager, flick) { DayFling(pager, flick) }
    var here by remember { mutableIntStateOf(at) } // what the pager and the route last agreed on
    // An arrow, the calendar or midnight. A day that was swiped to is here already, and the finger may be past it.
    LaunchedEffect(at) {
        if (at == here) return@LaunchedEffect
        here = at
        fling.forget()
        pager.scrollToPage(at)
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }
            .drop(1)
            .collect { p ->
                if (p == here) return@collect
                here = p
                nav.go(Route.Day(FIRST_DAY.plusDays(p.toLong()).toString().takeIf { it != session.today }))
            }
    }
    HorizontalPager(pager, Modifier.fillMaxSize(), flingBehavior = fling, key = { it }) { p ->
        val shown = FIRST_DAY.plusDays(p.toLong()).toString()
        DayPage(session, journal, shown, nav, if (shown == session.today) scroll else rememberScrollState())
    }
}

@Composable
fun DayPage(
    session: Session,
    journal: Journal,
    day: String,
    nav: Nav,
    scroll: ScrollState = rememberScrollState(),
) {
    val today = session.today
    val isToday = day == today
    var far by rememberSaveable { mutableStateOf(false) }
    fun to(d: String) = nav.go(Route.Day(d.takeIf { it != today }))
    if (far)
        Picker(
            session,
            journal,
            monthOf(day),
            day,
            onDay = {
                far = false
                to(it)
            },
        ) {
            far = false
        }
    PageFrame(session, journal, scroll) {
        Title(
            weekdayName(day),
            dateLine(day, today),
            if (isToday) "" else "Back to today",
            { nav.go(Route.Day(null)) },
            longDay(day),
            big = true,
            onZoom = { far = true },
            oneLine = true,
        ) {
            IconBtn(Icons.back, "Previous day") { to(addDays(day, -1)) }
            IconBtn(Icons.calendar, "Calendar") { far = true }
            IconBtn(Icons.next, "Next day") { to(addDays(day, 1)) }
        }
        if (isToday) NudgeBanner(session, journal, nav)
        val (also, lines) = journal.dayPage(day, today)
        if (also.isNotEmpty()) {
            Heading(
                if (!isToday) "Dated this day"
                else if (also.any { it.date!! < today }) "Dated today or due" else "Dated today"
            )
            Elsewhere(session, journal, also, nav)
            if (lines.isNotEmpty()) Heading("Log")
        }
        Bullets(
            session,
            journal,
            lines,
            if (also.isNotEmpty()) null
            else if (isToday) "Nothing yet. Write a line below and press Task, Event or Note."
            else "Nothing on this page.",
            nav.open,
        )
        if (day <= today) HabitsOn(journal, day)
    }
}

/** Bullets that belong here by their date but live on another page, which the hint names. */
@Composable
private fun Elsewhere(session: Session, journal: Journal, items: List<Item>, nav: Nav) =
    Column(Modifier.bullets()) {
        for (i in items) key(i.id) {
            Bullet(
                session,
                journal,
                plain(i),
                loose = true,
                hint = journal.pageName(i.log, session.today),
                onOpen = nav.open,
            )
        }
    }

@Composable
private fun NudgeBanner(session: Session, journal: Journal, nav: Nav) {
    val n = journal.nudge(session.today) ?: return
    val month = monthName(monthOf(session.today)).substringBefore(' ')
    when (n.kind) {
        Nudge.What.day ->
            Banner("${n.count} open ${if (n.count == 1) "task" else "tasks"} from earlier days", "Migrate") {
                nav.go(Route.Migrate(false))
            }
        Nudge.What.month -> Banner("${n.count} waiting for $month", "Set up $month") { nav.go(Route.Migrate(true)) }
        Nudge.What.conflict ->
            Banner(
                if (n.count == 1) "A bullet was changed on two devices"
                else "${n.count} bullets were changed on two devices",
                "Look",
            ) {
                if (journal.item(n.id!!) != null) nav.open(n.id!!) else nav.go(Route.Review(n.id!!))
            }
        Nudge.What.review -> Banner(reviewReady(n.id!!), "Review") { nav.go(Route.Review(n.id!!)) }
    }
}

@Composable
private fun HabitsOn(journal: Journal, day: String) {
    val habits = journal.habits()
    if (habits.isEmpty()) return
    val p = palette
    val week = weekStart(day, journal.firstWeekday).let { s -> (0..6).map { addDays(s, it) } }
    Heading("Habits")
    // When compact, a name and a count on two rows. The box is drawn a little smaller, so that two of them don't touch.
    val compact = LocalLook.current.compact
    Pairs(Modifier.padding(top = if (compact) 0.dp else Size.grid), if (compact) 0.dp else Size.grid) {
        for (h in habits) key(h.id) {
            val on = journal.ticked(h.id, day)
            val shape = RoundedCornerShape(Radius.control)
            Row(
                Modifier.padding(vertical = if (compact) 2.dp else 0.dp)
                    .clip(shape)
                    .background(if (on) p.penSoft else p.sheet)
                    .border(1.dp, if (on) p.pen else p.line, shape)
                    .clickable(role = Role.Checkbox) { journal.tick(h.id, day, !on) }
                    .semantics(mergeDescendants = true) { toggleableState = ToggleableState(on) }
                    .then(if (compact) Modifier.tuck(2.dp) else Modifier.padding(vertical = Size.grid / 2))
                    .padding(horizontal = Space.m),
                Arrangement.spacedBy(Space.s),
            ) {
                val closer = if (compact) 2.dp else 0.dp // the lines to each other, away from the edge
                key(on) { GlyphIcon(if (on) Glyph.done else Glyph.task, Modifier.offset(y = closer), draw = on) }
                Column {
                    Text(h.name, Modifier.offset(y = closer), style = Type.body)
                    Quiet("${journal.ticks(h.id, week)} of ${h.goal} this week", Modifier.offset(y = -closer))
                }
            }
        }
    }
}

@Composable
fun MonthPage(session: Session, journal: Journal, month: String, nav: Nav) {
    val p = palette
    val today = session.today
    val isNow = month == monthOf(today)
    var far by rememberSaveable { mutableStateOf(false) }
    if (far)
        Picker(
            session,
            journal,
            month,
            onMonth = { m ->
                far = false
                nav.go(Route.Month(m.takeIf { it != monthOf(today) }))
            },
        ) {
            far = false
        }
    // This month opens with today a third of the way down. After that it stays where it was scrolled to.
    val scroll = rememberScrollState()
    var placed by rememberSaveable { mutableStateOf(!isNow) }
    var todayAt by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(Unit) {
        if (placed) return@LaunchedEffect
        val y = snapshotFlow { todayAt }.filterNotNull().first()
        scroll.scrollTo((y - scroll.viewportSize / 3).toInt())
        placed = true
    }
    PageFrame(
        session,
        journal,
        scroll,
        {
            Title(
                monthName(month).substringBefore(' '),
                month.take(4),
                if (isNow) "" else "Back to this month",
                { nav.go(Route.Month(null)) },
                monthName(month),
                big = true,
                onZoom = { far = true },
                oneLine = true,
                gap = 0.dp, // scrolls with the days
            ) {
                IconBtn(Icons.back, "Previous month") { nav.go(Route.Month(addMonths(month, -1))) }
                IconBtn(Icons.calendar, "All months") { far = true }
                IconBtn(Icons.next, "Next month") { nav.go(Route.Month(addMonths(month, 1))) }
            }
        },
        placed,
    ) {
        val (days, list) = journal.monthPage(month)
        val half = Size.pad
        // Two rows to press for each day, or one, with the words between two rows of dots, as in [Bullets].
        Column(Modifier.padding(top = Size.grid).offset(y = -half)) {
            for ((day, items) in days) {
                val now = day == today
                val newWeek = weekday(day) == journal.firstWeekday
                Row(
                    Modifier.drawBehind {
                            val y = half.toPx()
                            if (newWeek) drawLine(p.line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                        }
                        .then(if (now) Modifier.onPlaced { todayAt = it.positionInParent().y } else Modifier),
                    Arrangement.spacedBy(Space.s),
                ) {
                    Row(
                        Modifier.width(Size.row)
                            .clickable(role = Role.Button) { nav.go(Route.Day(day.takeIf { it != today })) }
                            .padding(vertical = half)
                            .background(if (now) p.pen else Color.Transparent, RoundedCornerShape(4.dp))
                            .padding(horizontal = Space.xs)
                            .clearAndSetSemantics {
                                contentDescription = longDay(day)
                                role = Role.Button
                            },
                        Arrangement.SpaceBetween,
                    ) {
                        val ink = if (now) p.onPen else p.ink2
                        Text(day.drop(8).trimStart('0'), color = ink, style = Type.body)
                        Text(weekdayLetter(day), color = ink, style = Type.body)
                    }
                    Column(Modifier.weight(1f)) {
                        for (i in items) Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(Radius.control))
                                .clickable(onClickLabel = "Open") { nav.open(i.id) }
                                .padding(vertical = half)
                                .padding(end = Space.xs)
                        ) {
                            val finished = i.done != null && i.kind == Kind.task
                            val ink = if (finished) p.ink2 else p.ink
                            GlyphIcon(if (finished) Glyph.done else i.kind.glyph, color = ink)
                            Text(i.text, Modifier.weight(1f, fill = false), color = ink, style = Type.body)
                            i.time?.let { Quiet(journal.clock(it), Modifier.padding(start = Space.xs)) }
                        }
                    }
                }
            }
        }
        Heading("Tasks for the month")
        Bullets(session, journal, list, "What do you want to get done this month?", nav.open)
        HabitGrid(session, journal, month)
    }
}

@Composable
private fun HabitGrid(session: Session, journal: Journal, month: String) {
    val p = palette
    val today = session.today
    var editing by remember { mutableStateOf<Habit?>(null) }
    var adding by remember { mutableStateOf(false) }
    val habits = journal.habits()
    Heading("Habits")
    if (habits.isEmpty())
        Quiet("Track something you want to do often, like reading or a walk.", Modifier.padding(bottom = Size.grid))
    val days = daysIn(month)
    val scroll = rememberScrollState()
    val grid = Size.grid
    val density = LocalDensity.current
    LaunchedEffect(month) {
        val step = with(density) { grid.roundToPx() }
        // Opens at today too, with the last days before it.
        val room = snapshotFlow { scroll.viewportSize }.first { it > 0 } / step
        days.indexOf(today).takeIf { it >= room }?.let { scroll.scrollTo((it - room * 7 / 10) * step) }
        // Comes to rest with the boxes between the dots.
        snapshotFlow { scroll.isScrollInProgress }
            .filter { !it }
            .collect {
                val rest = (scroll.value + step / 2) / step * step
                if (rest != scroll.value) scroll.animateScrollTo(rest)
            }
    }
    // A box fits between four dots, and takes a press on the row under it too, unless compact.
    if (habits.isNotEmpty())
        Row(Modifier.padding(bottom = grid)) {
            Column(Modifier.width(grid * 5)) {
                Spacer(Modifier.height(grid))
                for (h in habits) Box(
                    Modifier.height(Size.item).fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Change") {
                        editing = h
                    }
                ) {
                    Text(
                        h.name,
                        Modifier.padding(end = Space.s),
                        color = p.pen,
                        maxLines = if (LocalLook.current.compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                        style = Type.small,
                    )
                }
            }
            Column(Modifier.horizontalScroll(scroll)) {
                Row {
                    for (d in days) Text(
                        d.drop(8).trimStart('0'),
                        Modifier.width(grid),
                        color = if (d == today) p.pen else p.ink2,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        style = Type.small,
                    )
                }
                for (h in habits) Row {
                    for (d in days) {
                        val on = journal.ticked(h.id, d)
                        val shape = RoundedCornerShape(4.dp)
                        Box(
                            Modifier.size(grid, Size.item)
                                .clickable(enabled = d <= today, role = Role.Checkbox) { journal.tick(h.id, d, !on) }
                                .semantics {
                                    contentDescription = "${h.name}, ${dayLabel(d, today)}"
                                    toggleableState = ToggleableState(on)
                                }
                        ) {
                            Box(
                                Modifier.size(grid)
                                    .padding(2.dp)
                                    .background(if (d > today) p.page else p.sheet, shape)
                                    .border(1.dp, if (on) p.pen else p.line, shape)
                            )
                            if (on) GlyphIcon(Glyph.done, color = p.pen)
                        }
                    }
                }
            }
        }
    Btn("Add a habit", Modifier.wholeSteps()) { adding = true }
    if (adding || editing != null)
        HabitSheet(session, journal, editing) {
            adding = false
            editing = null
        }
}

@Composable
private fun HabitSheet(session: Session, journal: Journal, habit: Habit?, onClose: () -> Unit) {
    var name by remember { mutableStateOf(habit?.name.orEmpty()) }
    var goal by remember { mutableIntStateOf(habit?.goal ?: 7) }
    Sheet(onClose) {
        Text(
            if (habit == null) "Add a habit" else "Change habit",
            Modifier.padding(bottom = Space.m),
            style = Type.title,
        )
        Field(
            name,
            { name = it.take(60) },
            "Name",
            hint = "Name",
            options = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        SubHeading("Days a week")
        Choice(goal, (1..7).map { Triple(it, "$it", null) }) { goal = it }
        Row(Modifier.fillMaxWidth().padding(top = Space.m), Arrangement.spacedBy(Space.s)) {
            if (habit != null)
                Btn("Remove", danger = true) {
                    session.say(
                        "Habit removed. Its past ticks are kept.",
                        journal.changeHabit(habit.id, "archived" to true),
                    )
                    onClose()
                }
            Spacer(Modifier.weight(1f))
            Btn("Cancel", onClick = onClose)
            Btn("Save", primary = true, enabled = name.isNotBlank()) {
                if (habit == null) journal.addHabit(name.trim(), goal)
                else journal.changeHabit(habit.id, "name" to name.trim(), "goal" to goal)
                onClose()
            }
        }
    }
}

@Composable
fun FuturePage(session: Session, journal: Journal, nav: Nav) {
    val today = session.today
    var adding by remember { mutableStateOf<String?>(null) }
    PageFrame(session, journal) {
        Title("Future log")
        val early = journal.waitingFor(monthOf(today)).size
        if (early > 0)
            Banner("$early waiting for ${monthName(monthOf(today)).substringBefore(' ')}", "Bring in") {
                nav.go(Route.Migrate(true))
            }
        for ((m, lines, also) in journal.futurePage(today)) {
            Hairline()
            Row(Modifier.padding(top = Size.grid)) {
                Text(monthName(m), Modifier.weight(1f).semantics { heading() }, style = Type.title)
                IconBtn(Icons.add, "Add to ${monthName(m)}", Modifier.onOneRow()) { adding = m }
            }
            Bullets(session, journal, lines, onOpen = nav.open)
            if (also.isNotEmpty()) Elsewhere(session, journal, also, nav)
            if (LocalLook.current.compact || lines.isEmpty() && also.isEmpty()) Spacer(Modifier.height(Size.grid))
        }
    }
    adding?.let { m ->
        Sheet({ adding = null }) {
            Text(monthName(m), Modifier.padding(bottom = Space.m), style = Type.title)
            CaptureBar(session, journal, "f/$m", focus = true)
            Btn("Close", Modifier.padding(top = Space.l).fillMaxWidth()) { adding = null }
        }
    }
}

@Composable
fun CollectionsPage(session: Session, journal: Journal, nav: Nav) {
    val today = session.today
    var query by rememberSaveable { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    fun add() {
        if (name.isNotBlank()) {
            val id = journal.addCollection(name.trim())
            name = ""
            nav.go(Route.Topic(id))
        }
    }
    PageFrame(session, journal) {
        Title("Collections")
        Field(
            query,
            { query = it },
            "Search",
            hint = "Search the whole journal",
            options = KeyboardOptions(imeAction = ImeAction.Search),
        )
        if (query.isNotBlank()) {
            val found = journal.search(query)
            Spacer(Modifier.height(Size.grid))
            if (found.isEmpty()) Quiet("Nothing with those words.")
            Column(Modifier.bullets()) {
                for (i in found) key(i.id) {
                    Bullet(
                        session,
                        journal,
                        plain(i),
                        loose = true,
                        hint = journal.pageName(i.log, today),
                        onOpen = nav.open,
                    )
                }
            }
            return@PageFrame
        }
        val list = journal.collections()
        val compact = LocalLook.current.compact
        if (compact) Spacer(Modifier.height(Size.grid))
        for (c in list) {
            val open = journal.items().count { it.log == "c/${c.id}" && it.isOpen }
            ListLink(c.title, if (open > 0) "$open open" else "", above = if (compact) 0.dp else Size.grid) {
                nav.go(Route.Topic(c.id))
            }
        }
        if (list.isEmpty())
            Quiet(
                "A page for anything that isn't one day: a project, a trip, books to read.",
                Modifier.padding(top = Size.grid),
            )
        Row(Modifier.padding(top = Size.grid), Arrangement.spacedBy(Size.grid)) {
            Field(
                name,
                { name = it.take(120) },
                "New collection",
                Modifier.weight(1f),
                "New collection",
                options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                actions = KeyboardActions(onDone = { add() }),
            )
            Btn("Add", Modifier.wholeSteps(), onClick = ::add)
        }
        val old = journal.collections(archived = true)
        if (old.isNotEmpty()) {
            Heading("Put away")
            for (c in old) ListLink(c.title, above = if (compact) 0.dp else Size.grid) { nav.go(Route.Topic(c.id)) }
        }
    }
}

@Composable
fun TopicPage(session: Session, journal: Journal, id: String, nav: Nav) {
    val c = journal.collection(id)
    var editing by remember { mutableStateOf(false) }
    if (c == null) {
        PageFrame(session, journal) { Title("Not found", link = "All collections", onLink = { nav.go(Route.Topics) }) }
        return
    }
    PageFrame(session, journal) {
        Title(c.title, if (c.archived) "Put away" else "") { IconBtn(Icons.edit, "Edit") { editing = true } }
        Bullets(
            session,
            journal,
            journal.page("c/$id"),
            "Nothing here yet. Tasks you move to a day stay listed here, and get an X when they're done.",
            nav.open,
        )
    }
    if (editing) {
        var name by remember { mutableStateOf(c.title) }
        Sheet({ editing = false }) {
            Text("Edit collection", Modifier.padding(bottom = Space.m), style = Type.title)
            Field(name, { name = it.take(120) }, "Name", options = KeyboardOptions(KeyboardCapitalization.Sentences))
            Row(Modifier.fillMaxWidth().padding(top = Space.xl), Arrangement.spacedBy(Space.s)) {
                Btn(if (c.archived) "Bring back" else "Put away") {
                    session.say(
                        if (c.archived) "Brought back" else "Put away",
                        journal.changeCollection(id, "archived" to !c.archived),
                    )
                    editing = false
                }
                Spacer(Modifier.weight(1f))
                Btn("Cancel") { editing = false }
                Btn("Save", primary = true, enabled = name.isNotBlank()) {
                    journal.changeCollection(id, "title" to name.trim())
                    editing = false
                }
            }
        }
    }
}

@Composable
fun MigratePage(session: Session, journal: Journal, month: Boolean, nav: Nav) {
    val today = session.today
    val m = monthOf(today)
    val name = monthName(m).substringBefore(' ')
    PageFrame(session, journal) {
        if (month) {
            Title("Set up $name", "From the future log and earlier months")
            Sorter(session, journal, done = "$name is set up.", onOpen = nav.open) {
                journal.waitingFor(m) + journal.leftInMonths(m)
            }
        } else {
            Title("Migrate", "Open tasks from earlier days")
            Sorter(session, journal, done = "Earlier days are settled.", onOpen = nav.open) { journal.leftOpen(today) }
        }
        Btn("Go to today", Modifier.padding(top = Size.grid).wholeSteps()) { nav.go(Route.Day(null)) }
    }
}

package dotbook.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import androidx.core.widget.RemoteViewsCompat
import dotbook.core.*

/** The habits on the home screen, with a box for each day of this week. */
class HabitsWidget : HomeWidget() {
    override val page = HabitsWidget

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TICK) return super.onReceive(context, intent)
        val habit = intent.getStringExtra(HABIT) ?: return // a day that is yet to come
        val day = intent.getStringExtra(DAY) ?: return
        val on = intent.getBooleanExtra(ON, false)
        work { context.session.tickHabit(habit, day, on) }
    }

    /** A habit in the list. [ticked] are days, and [week] is how many of this week's are among them. */
    data class Row(val id: String, val name: String, val goal: Int, val week: Int, val ticked: Set<String>)

    companion object : HomePage(HabitsWidget::class.java) {
        private const val TICK = "tick"
        private const val HABIT = "habit"
        private const val DAY = "day"
        private const val ON = "on"
        private const val OPEN = "habits"

        /** This week, or the last few days when there is no room for all of it. */
        fun days(today: String, first: Int, room: Int): List<String> =
            if (room < 7) (room - 1 downTo 0).map { addDays(today, -it) }
            else weekStart(today, first).let { start -> (0..6).map { addDays(start, it) } }

        fun rows(journal: Journal, today: String): List<Row> {
            val week = days(today, journal.firstWeekday, 7)
            // A narrow widget reaches back into the week before.
            val shown = (week + days(today, journal.firstWeekday, 6)).distinct()
            return journal.habits().map { h ->
                val ticked = shown.filter { journal.ticked(h.id, it) }.toSet()
                Row(h.id, h.name, h.goal, week.count { it in ticked }, ticked)
            }
        }

        override fun draw(
            context: Context,
            session: Session,
            today: String,
            manager: AppWidgetManager,
            ids: IntArray,
        ) {
            val journal = session.journalNow()
            val rows = journal?.let { rows(it, today) }.orEmpty()
            val first = journal?.firstWeekday ?: 1
            for (id in ids) manager.updateAppWidget(
                id,
                views(
                    context,
                    id,
                    today,
                    first,
                    rows,
                    journal != null,
                    session.widgetLook(id),
                    manager.getAppWidgetOptions(id),
                ),
            )
        }

        internal fun views(
            context: Context,
            id: Int,
            today: String,
            first: Int,
            rows: List<Row>,
            hasJournal: Boolean,
            look: Look = Look(),
            options: Bundle = Bundle.EMPTY,
        ): RemoteViews {
            val style = WidgetStyle(context, look)
            val columns = style.columns(options)
            val days = days(today, first, columns.days)
            val message =
                when {
                    !hasJournal -> "Open Dotbook to see your habits."
                    rows.isEmpty() -> context.getString(R.string.habits_empty)
                    else -> null
                }
            val views = page(style, columns, if (message == null) days else emptyList(), today, options)
            val open = PendingIntent.getActivity(context, 0, open(context), KEEP or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.head, open)
            views.setOnClickPendingIntent(R.id.message, open)
            views.setTextViewText(R.id.message, message.orEmpty())
            views.setViewVisibility(R.id.message, if (message != null) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.list, if (message == null) View.VISIBLE else View.GONE)

            // Also when it is hidden: the list from before must not stay behind.
            val items = RemoteViewsCompat.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            if (message == null)
                rows.take(MOST).forEach {
                    items.addItem(it.id.hashCode().toLong(), line(style, columns, it, days, today))
                }
            RemoteViewsCompat.setRemoteAdapter(context, views, id, R.id.list, items.build())
            // The launcher fills in which box was pressed, so this one has to be mutable.
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val tick = Intent(context, HabitsWidget::class.java).setAction(TICK)
            views.setPendingIntentTemplate(R.id.list, PendingIntent.getBroadcast(context, 0, tick, KEEP or mutable))
            return views
        }

        /** Everything but the habits. The letters of the days stand over the boxes. */
        private fun page(
            style: WidgetStyle,
            columns: WidgetStyle.Columns,
            days: List<String>,
            today: String,
            options: Bundle,
        ): RemoteViews {
            val views = style.habits(columns, options)
            for (n in BOXES.indices) {
                val day = days.getOrNull(n)
                fun write(id: Int, on: Boolean) {
                    views.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
                    views.setTextViewText(id, if (on) weekdayLetter(day!!) else "")
                }
                write(LETTERS[n], day != null && day != today)
                write(LETTERS_TODAY[n], day == today)
            }
            return views
        }

        private fun line(
            style: WidgetStyle,
            columns: WidgetStyle.Columns,
            row: Row,
            days: List<String>,
            today: String,
        ): RemoteViews {
            val views = style.habit()
            val name = row.name.take(60)
            val count = "${row.week} of ${row.goal}"
            views.setTextViewText(R.id.text, name)
            views.setTextViewText(R.id.count, if (columns.words) "$count this week" else count)
            fun tick(day: String) = Intent().putExtra(HABIT, row.id).putExtra(DAY, day).putExtra(ON, day !in row.ticked)
            // A box is small, so the name ticks today too.
            val now = if (today in row.ticked) "done today" else "not done today"
            views.setContentDescription(R.id.words, "$name, $now, $count this week")
            views.setOnClickFillInIntent(R.id.words, tick(today))
            BOXES.forEachIndexed { n, id ->
                val day = days.getOrNull(n)
                views.setViewVisibility(id, if (day != null) View.VISIBLE else View.GONE)
                if (day == null) return@forEachIndexed
                val on = day in row.ticked
                val ahead = day > today
                style.box(views, id, on, ahead)
                views.setContentDescription(
                    id,
                    "$name, ${dayLabel(day, today)}" + if (ahead) "" else if (on) ", done" else ", not done",
                )
                views.setOnClickFillInIntent(id, if (ahead) Intent() else tick(day))
            }
            return views
        }

        /** Puts the widget with made-up habits in [into]. Not the list itself: that is only for a home screen. */
        fun example(into: FrameLayout, look: Look) {
            val context = into.context
            val style = WidgetStyle(context, look)
            val columns = style.columns(Bundle.EMPTY)
            val today = "2027-03-10"
            val days = days(today, 1, 7)
            into.addView(page(style, columns, days, today, Bundle.EMPTY).apply(context, into))
            val list = LinearLayout(context)
            list.orientation = LinearLayout.VERTICAL
            list.setPadding(columns.edge, style.head + style.halfStep, columns.edge, 0)
            fun row(name: Int, goal: Int, vararg ticked: Int) =
                Row("", context.getString(name), goal, ticked.size, ticked.map { days[it] }.toSet())
            for (row in
                listOf(
                    row(R.string.habits_read, 7, 0, 1, 2),
                    row(R.string.habits_walk, 5, 0, 2),
                    row(R.string.habits_stretch, 3, 1),
                )) list.addView(line(style, columns, row, days, today).apply(context, list))
            into.addView(list)
        }

        /** Opens the app where habits are added and changed. */
        fun open(context: Context): Intent =
            Intent(context, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun opensHabits(intent: Intent) = intent.action == OPEN

        internal val BOXES = listOf(R.id.box1, R.id.box2, R.id.box3, R.id.box4, R.id.box5, R.id.box6, R.id.box7)

        /** Two of each, because only Android 12 and later can change a color that follows dark mode. */
        internal val LETTERS = listOf(R.id.day1, R.id.day2, R.id.day3, R.id.day4, R.id.day5, R.id.day6, R.id.day7)
        internal val LETTERS_TODAY = listOf(R.id.now1, R.id.now2, R.id.now3, R.id.now4, R.id.now5, R.id.now6, R.id.now7)
    }
}

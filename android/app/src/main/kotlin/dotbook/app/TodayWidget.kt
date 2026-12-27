package dotbook.app

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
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
import dotbook.ui.whenLabel
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Today's page on the home screen, with tasks to tick off. */
class TodayWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_DELETED)
            return context.session.widgetIsGone(intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        if (intent.action !in DRAW_ON) return
        val waiting = goAsync()
        worker.execute {
            try {
                draw(context, context.session)
            } finally {
                waiting?.finish() // null in a test
            }
        }
    }

    /** An entry in the list. [time] is what stands under it. */
    data class Row(val item: Item, val nested: Boolean, val time: String, val late: Boolean) {
        val done
            get() = item.kind == Kind.task && item.done != null
    }

    companion object {
        private const val NEW_DAY = "new day"

        /** Android asks for an update when the widget is placed, and after a restart or a new version. */
        private val DRAW_ON =
            setOf(
                AppWidgetManager.ACTION_APPWIDGET_UPDATE,
                AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED, // another size needs more or fewer dots
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                NEW_DAY,
            )
        private const val ITEM = "item"
        private const val DONE = "done"

        /** What a widget holds has a limit. Nobody scrolls this far on a home screen. */
        private const val MOST = 50
        private val worker = Executors.newSingleThreadExecutor()
        private val queued = AtomicBoolean()

        /** Draws it soon, in the background. Many calls in a row draw it once. */
        fun refresh(context: Context, session: Session) {
            if (queued.compareAndSet(false, true))
                worker.execute {
                    queued.set(false)
                    draw(context, session)
                }
        }

        /** The ones on the home screen. */
        fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))
                ?: IntArray(0) // a device without widgets has no manager

        fun rows(journal: Journal, today: String, dayOf: (Long) -> String): List<Row> {
            fun row(i: Item, nested: Boolean = false) =
                Row(
                    i,
                    nested,
                    if (i.date == today && !i.by) i.time?.let(journal::clock).orEmpty()
                    else journal.whenLabel(i, today),
                    i.isOpen && i.date != null && i.date!! < today,
                )
            val page = journal.homePage(today, dayOf)
            return page.also.map(::row) +
                page.lines.flatMap { l ->
                    val alone = l.item.dropped
                    val children = l.children.filter { !it.item.dropped }.map { row(it.item, !alone) }
                    if (alone) children else listOf(row(l.item)) + children
                }
        }

        /** Runs in the background, and one at a time, so that the last one to be asked for is what stays. */
        internal fun draw(context: Context, session: Session, today: String = LocalDate.now().toString()) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = ids(context)
            if (ids.isEmpty()) return
            val journal = session.journalNow()
            val rows = journal?.let { rows(it, today, session::dayOf) }.orEmpty()
            for (id in ids) manager.updateAppWidget(
                id,
                views(
                    context,
                    id,
                    today,
                    rows,
                    journal != null,
                    session.widgetLook(id),
                    manager.getAppWidgetOptions(id),
                ),
            )
            atMidnight(context)
        }

        internal fun views(
            context: Context,
            id: Int,
            today: String,
            rows: List<Row>,
            signedIn: Boolean,
            look: Look = Look(),
            options: Bundle = Bundle.EMPTY,
        ): RemoteViews {
            val style = WidgetStyle(context, look)
            val views = style.page(weekdayName(today), dateLine(today, today), options)
            val open = PendingIntent.getActivity(context, 0, open(context, ""), KEEP or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.head, open)
            views.setOnClickPendingIntent(R.id.message, open)
            views.setOnClickPendingIntent(R.id.add, CaptureActivity.pending(context))

            val message =
                when {
                    !signedIn -> "Sign in to see today."
                    rows.isEmpty() -> context.getString(R.string.today_empty)
                    else -> null
                }
            views.setTextViewText(R.id.message, message.orEmpty())
            views.setViewVisibility(R.id.message, if (message != null) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.list, if (message == null) View.VISIBLE else View.GONE)

            // Also when it is hidden: the list from before must not stay behind.
            val items = RemoteViewsCompat.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            if (message == null) {
                rows.take(MOST).forEach { items.addItem(it.item.id.hashCode().toLong(), line(style, it)) }
                if (rows.size > MOST) items.addItem(0, rest(style, rows.size - MOST))
            }
            RemoteViewsCompat.setRemoteAdapter(context, views, id, R.id.list, items.build())
            // The launcher fills in which entry was pressed, so this one has to be mutable.
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val tap = Intent(context, TodayTapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setPendingIntentTemplate(R.id.list, PendingIntent.getActivity(context, 0, tap, KEEP or mutable))
            return views
        }

        private const val KEEP = PendingIntent.FLAG_UPDATE_CURRENT

        /** Puts the widget with made-up entries in [into]. Not the list itself: that is only for a home screen. */
        fun example(into: FrameLayout, look: Look) {
            val context = into.context
            val style = WidgetStyle(context, look)
            fun text(id: Int) = context.getString(id)
            fun row(kind: Kind, words: Int, time: Int? = null, done: Long? = null, star: Boolean = false) =
                line(
                    style,
                    Row(
                        Item(
                            id = "",
                            kind = kind,
                            text = text(words),
                            body = "",
                            log = "",
                            order = 0.0,
                            date = null,
                            time = null,
                            by = false,
                            parent = null,
                            done = done,
                            dropped = false,
                            star = star,
                            idea = false,
                            created = 0,
                        ),
                        false,
                        time?.let(::text).orEmpty(),
                        false,
                    ),
                )
            into.addView(
                style.page(text(R.string.today_day), text(R.string.today_date), Bundle.EMPTY).apply(context, into)
            )
            val list = LinearLayout(context)
            list.orientation = LinearLayout.VERTICAL
            list.setPadding(0, style.head + style.above, 0, 0)
            for (views in
                listOf(
                    row(Kind.task, R.string.today_task, star = true),
                    row(Kind.event, R.string.today_event, R.string.today_when),
                    row(Kind.task, R.string.today_done, done = 0),
                )) list.addView(views.apply(context, list))
            into.addView(list)
        }

        private fun line(style: WidgetStyle, row: Row): RemoteViews {
            val i = row.item
            val views = style.row(listOf(i.star, i.idea).count { it }, row.done)
            fun show(id: Int, on: Boolean) = views.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
            fun write(id: Int, text: String, on: Boolean) {
                show(id, on && text.isNotEmpty())
                views.setTextViewText(id, if (on) text else "")
            }
            show(R.id.nested, row.nested)
            show(R.id.star, i.star)
            show(R.id.idea, i.idea)
            views.setImageViewResource(
                R.id.glyph,
                when {
                    row.done -> R.drawable.glyph_done
                    i.kind == Kind.task -> R.drawable.glyph_task
                    i.kind == Kind.event -> R.drawable.glyph_event
                    else -> R.drawable.glyph_note
                },
            )
            val text = i.text.ifEmpty { "Empty" }.take(200)
            write(R.id.text, text, !row.done)
            write(R.id.text_done, text, row.done)
            write(R.id.date, row.time, !row.late)
            write(R.id.late, row.time, row.late)
            val open = Intent().putExtra(ITEM, i.id)
            views.setOnClickFillInIntent(R.id.row, open)
            // Rows are used again for other entries, so each says what its bullet does, also when that is nothing
            // special.
            val ticks = i.kind == Kind.task
            views.setContentDescription(
                R.id.tick,
                if (!ticks) i.kind.label else if (row.done) "Not done: $text" else "Done: $text",
            )
            views.setOnClickFillInIntent(
                R.id.tick,
                if (ticks) Intent().putExtra(ITEM, i.id).putExtra(DONE, !row.done) else open,
            )
            return views
        }

        private fun rest(style: WidgetStyle, n: Int): RemoteViews {
            val views = style.row(0, false)
            for (id in listOf(R.id.nested, R.id.star, R.id.idea, R.id.text, R.id.date, R.id.late)) views
                .setViewVisibility(id, View.GONE)
            views.setViewVisibility(R.id.text_done, View.VISIBLE)
            views.setTextViewText(R.id.text_done, "$n more")
            views.setImageViewResource(R.id.glyph, 0)
            views.setContentDescription(R.id.tick, null)
            val open = Intent().putExtra(ITEM, "")
            views.setOnClickFillInIntent(R.id.row, open)
            views.setOnClickFillInIntent(R.id.tick, open)
            return views
        }

        /** Opens the app on today's page, and on an entry if there is one. */
        fun open(context: Context, item: String): Intent =
            Intent(context, MainActivity::class.java)
                .setAction("today")
                .putExtra(ITEM, item)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Any app can start the main screen. An entry that doesn't exist opens nothing. */
        fun itemIn(intent: Intent): String? = intent.getStringExtra(ITEM)

        /** What a press in the list means: null to open the entry, or whether it is done now. */
        fun doneIn(intent: Intent): Boolean? = if (intent.hasExtra(DONE)) intent.getBooleanExtra(DONE, false) else null

        /** Doesn't wake the phone: it comes at midnight, or once the phone is next in use. */
        private fun atMidnight(context: Context) {
            val at = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val again = Intent(context, TodayWidget::class.java).setAction(NEW_DAY)
            context
                .getSystemService(AlarmManager::class.java)
                .set(
                    AlarmManager.RTC,
                    at,
                    PendingIntent.getBroadcast(context, 0, again, KEEP or PendingIntent.FLAG_IMMUTABLE),
                )
        }

        /** Ticks an entry off, or takes that back. */
        fun tick(session: Session, id: String, done: Boolean) = worker.execute { session.setDone(id, done) }
    }
}

/**
 * Takes what is pressed in the list, does it and is gone. A list in a widget has one intent for all of its rows, and
 * only an activity may open another one.
 */
class TodayTapActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val item = TodayWidget.itemIn(intent).orEmpty()
        val done = TodayWidget.doneIn(intent)
        if (done == null) startActivity(TodayWidget.open(this, item)) else TodayWidget.tick(session, item, done)
        finish()
    }
}

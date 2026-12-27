package dotbook.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Draws the widgets one at a time, so that the last drawing to be asked for is what stays. */
private val worker = Executors.newSingleThreadExecutor()

/** Something from the journal on the home screen. [page] draws it. */
abstract class HomeWidget : AppWidgetProvider() {
    protected abstract val page: HomePage

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_DELETED)
            return context.session.widgetIsGone(intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        if (intent.action in HomePage.DRAW_ON) work { page.draw(context, context.session) }
    }

    /** Runs in the background. Android keeps the app alive until that is over, and what it asked to be drawn too. */
    protected fun work(what: () -> Unit) {
        val waiting = goAsync()
        worker.execute {
            try {
                what()
            } finally {
                worker.execute { waiting?.finish() } // null in a test
            }
        }
    }
}

/** What all widgets of one [kind] share. */
abstract class HomePage(private val kind: Class<out HomeWidget>) {
    private val queued = AtomicBoolean()

    /** The ones on the home screen. */
    fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, kind))
            ?: IntArray(0) // a device without widgets has no manager

    /** Draws them soon, in the background. Many calls in a row draw them once. */
    fun refresh(context: Context, session: Session) {
        if (queued.compareAndSet(false, true))
            worker.execute {
                queued.set(false)
                draw(context, session)
            }
    }

    /** Runs in the background. */
    internal fun draw(context: Context, session: Session, today: String = LocalDate.now().toString()) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = ids(context)
        if (ids.isEmpty()) return
        draw(context, session, today, manager, ids)
        atMidnight(context)
    }

    protected abstract fun draw(
        context: Context,
        session: Session,
        today: String,
        manager: AppWidgetManager,
        ids: IntArray,
    )

    /** Doesn't wake the phone: it comes at midnight, or once the phone is next in use. */
    private fun atMidnight(context: Context) {
        val at = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val again = Intent(context, kind).setAction(NEW_DAY)
        context
            .getSystemService(AlarmManager::class.java)
            .set(
                AlarmManager.RTC,
                at,
                PendingIntent.getBroadcast(context, 0, again, KEEP or PendingIntent.FLAG_IMMUTABLE),
            )
    }

    protected fun inBackground(what: () -> Unit) = worker.execute(what)

    companion object {
        private const val NEW_DAY = "new day"

        /** Android asks for an update when a widget is placed, and after a restart or a new version. */
        internal val DRAW_ON =
            setOf(
                AppWidgetManager.ACTION_APPWIDGET_UPDATE,
                AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED, // another size needs more or fewer dots
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                NEW_DAY,
            )
        const val KEEP = PendingIntent.FLAG_UPDATE_CURRENT

        /** What a widget holds has a limit. Nobody scrolls this far on a home screen. */
        const val MOST = 50

        /** Every widget that shows something from the journal. */
        fun refreshAll(context: Context, session: Session) {
            TodayWidget.refresh(context, session)
            HabitsWidget.refresh(context, session)
        }
    }
}

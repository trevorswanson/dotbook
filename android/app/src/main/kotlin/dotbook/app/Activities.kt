package dotbook.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.util.SizeF
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dotbook.ui.QuickCapture
import dotbook.ui.Root
import dotbook.ui.WidgetLook

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Not again when the screen turns, or when it is opened from the recent apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0)
            follow(intent)
        setContent { Root(session) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        Reminders.reviewIn(intent)?.let { session.goTo = it }
        TodayWidget.itemIn(intent)?.let { session.goToItem = it }
        if (HabitsWidget.opensHabits(intent)) session.goToHabits = true
        intent.data?.let(session::cameBack)
    }

    override fun onStart() {
        super.onStart()
        session.shown()
    }

    override fun onStop() {
        super.onStop()
        session.hidden()
    }
}

/**
 * Only the capture bar, over whatever was on screen: from the tile, the widget, the shortcut or another app's Share.
 */
class CaptureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!session.hasJournal) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        val text =
            listOfNotNull(
                intent.getStringExtra(Intent.EXTRA_SUBJECT),
                intent.getStringExtra(Intent.EXTRA_TEXT),
                intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString(),
            )
        setContent { QuickCapture(session, text.distinct().joinToString(" ").take(2000), ::finish) }
    }

    override fun onStart() {
        super.onStart()
        session.shown()
    }

    override fun onStop() {
        super.onStop()
        session.hidden()
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun pending(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context,
                0,
                intent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}

/**
 * The settings of one widget with a look of its own. The launcher opens it for a widget that is there or being placed.
 */
class WidgetLookActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val habits = id in HabitsWidget.ids(this)
        if (!habits && id !in TodayWidget.ids(this)) return finish()
        // Also for someone who only goes back: without this, Android before 12 doesn't place the widget. It also leaves
        // the first drawing to this screen.
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        HomePage.refreshAll(this, session)
        setContent { WidgetLook(session, id, habits, ::finish) }
    }

    companion object {
        fun intent(context: Context, id: Int): Intent =
            Intent(context, WidgetLookActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
    }
}

class LogTile : TileService() {
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() = unlockAndRun {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(CaptureActivity.pending(this))
        else @Suppress("DEPRECATION") startActivityAndCollapse(CaptureActivity.intent(this))
    }
}

/** Only the icon in one cell, and the label beside it when there is room. */
class LogWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ids.forEach {
        manager.updateAppWidget(it, views(context, manager.getAppWidgetOptions(it)))
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        if (Build.VERSION.SDK_INT < 31) manager.updateAppWidget(id, views(context, options)) // later ones pick by size
    }

    companion object {
        /** The least width, in dp, for "Log" and for "Log a bullet". */
        private const val SHORT = 110
        private const val FULL = 176

        fun views(context: Context, options: Bundle): RemoteViews {
            if (Build.VERSION.SDK_INT >= 31)
                return RemoteViews(listOf(40, SHORT, FULL).associate { SizeF(it.toFloat(), 40f) to at(context, it) })
            // A launcher that doesn't say how wide it is gets the whole label.
            fun wide(key: String) = at(context, options.getInt(key).takeIf { it > 0 } ?: FULL)
            return RemoteViews(
                wide(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), // on its side
                wide(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), // upright
            )
        }

        private fun at(context: Context, width: Int): RemoteViews {
            val views = RemoteViews(context.packageName, if (width < SHORT) R.layout.widget_icon else R.layout.widget)
            if (width in SHORT until FULL) views.setTextViewText(R.id.label, context.getString(R.string.log_short))
            views.setOnClickPendingIntent(R.id.widget, CaptureActivity.pending(context))
            return views
        }
    }
}

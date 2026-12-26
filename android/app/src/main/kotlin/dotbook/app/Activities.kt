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
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dotbook.ui.QuickCapture
import dotbook.ui.Root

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
        if (!session.signedIn) {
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

class LogTile : TileService() {
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() = unlockAndRun {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(CaptureActivity.pending(this))
        else @Suppress("DEPRECATION") startActivityAndCollapse(CaptureActivity.intent(this))
    }
}

class LogWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget)
        views.setOnClickPendingIntent(R.id.widget, CaptureActivity.pending(context))
        manager.updateAppWidget(ids, views)
    }
}

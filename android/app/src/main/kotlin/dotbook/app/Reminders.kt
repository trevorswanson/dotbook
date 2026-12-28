package dotbook.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.work.*
import dotbook.core.date
import dotbook.ui.reviewName
import dotbook.ui.reviewReady
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** When reminders for reviews come: on the last evening of the week or month, or the morning after. */
enum class Remind(val hour: Int) {
    off(0),
    evening(19),
    morning(9);

    fun next(now: LocalDateTime): LocalDateTime =
        now.toLocalDate().atTime(hour, 0).let { if (it > now) it else it.plusDays(1) }

    /** False when the check runs early, as after a flight to another time zone. */
    fun isTime(now: LocalDateTime) = this != off && now.hour >= hour

    /** The day to look from. On the last evening, that is already tomorrow. */
    fun dayFor(now: LocalDateTime): String = now.toLocalDate().plusDays(if (this == evening) 1 else 0).toString()
}

/** Notifications that a week or month is ready to review. The phone plans them itself, so they need no server. */
object Reminders {
    @SuppressLint("InlinedApi") // Only a name, and only asked for from Android 13.
    const val PERMISSION = Manifest.permission.POST_NOTIFICATIONS
    private const val CHANNEL = "reviews"
    private const val WORK = "reviews"
    private const val REVIEW = "review"
    private const val ID = 1

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    fun allowed(context: Context) =
        manager(context).let {
            it.areNotificationsEnabled() &&
                it.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }

    fun openSettings(context: Context) =
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )

    /**
     * Checks once a day at the chosen hour. Each check plans the next, so that the hour stays right when the clocks
     * change.
     */
    fun plan(context: Context, choice: Remind) {
        val work = WorkManager.getInstance(context)
        if (choice == Remind.off) {
            work.cancelUniqueWork(WORK)
            return
        }
        val at = choice.next(LocalDateTime.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // UPDATE leaves a check that is running alone, and this may be called from one.
        work.enqueueUniquePeriodicWork(
            WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequest.Builder(ReminderWork::class.java, 1, TimeUnit.DAYS)
                .setNextScheduleTimeOverride(at)
                .build(),
        )
    }

    fun show(context: Context, review: String) {
        manager(context)
            .createNotificationChannel(
                NotificationChannel(CHANNEL, "Review reminders", NotificationManager.IMPORTANCE_DEFAULT)
            )
        val open =
            Intent(context, MainActivity::class.java)
                .setAction("review $review")
                .putExtra(REVIEW, review)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        manager(context)
            .notify(
                review,
                ID,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_tile)
                    .setColor(context.getColor(R.color.pen))
                    .setContentTitle(
                        if (review[0] == 'w') "Your week is ready to look back on" else reviewReady(review)
                    )
                    .setContentText(reviewName(review))
                    .setContentIntent(
                        PendingIntent.getActivity(
                            context,
                            0,
                            open,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                    )
                    .setAutoCancel(true)
                    .build(),
            )
    }

    fun clear(context: Context, done: (String) -> Boolean) {
        for (n in manager(context).activeNotifications) n.tag?.let {
            if (isReview(it) && done(it)) manager(context).cancel(it, n.id)
        }
    }

    /** Any app can start the main screen, so this may be anything. */
    fun reviewIn(intent: Intent): String? = intent.getStringExtra(REVIEW)?.takeIf(::isReview)

    private fun isReview(id: String) =
        when {
            id.length == 12 && id.startsWith("w:") -> runCatching { date(id.drop(2)) }.isSuccess
            id.length == 9 && id.startsWith("m:") -> runCatching { date(id.drop(2) + "-01") }.isSuccess
            else -> false
        }
}

class ReminderWork(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val session = applicationContext.session
        // Another device may have done the review. Without the server, what is known here has to do.
        session.syncOnce()
        session.tidyReminders()
        session.remindOnce(LocalDateTime.now())
        session.remind?.let { if (session.hasJournal) Reminders.plan(applicationContext, it) }
        return Result.success()
    }
}

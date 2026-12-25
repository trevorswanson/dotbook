package dotbook.app

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

/** Syncs when the app isn't open: right after closing it with changes waiting, and every two hours. */
class SyncWork(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = if (applicationContext.session.syncOnce()) Result.success() else Result.retry()

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun soon(context: Context, onlyIf: Boolean) {
            if (!onlyIf) return
            val work = OneTimeWorkRequest.Builder(SyncWork::class.java).setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sync-soon", ExistingWorkPolicy.REPLACE, work)
        }
        fun regularly(context: Context) {
            val work = PeriodicWorkRequest.Builder(SyncWork::class.java, 2, TimeUnit.HOURS).setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, work)
        }
        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("sync"); WorkManager.getInstance(context).cancelUniqueWork("sync-soon") }
    }
}

package com.simpletodo.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.simpletodo.AppGraph
import java.util.concurrent.TimeUnit

private const val TAG = "CloudSyncWorker"

/**
 * When sync runs, for a signed-in phone:
 *  - shortly after every edit made here (a widget tap included), whether or not the app is open;
 *  - every 15 minutes in the background, the shortest period Android allows, to bring in what was
 *    changed on the PC while the app was closed;
 *  - continuously while the app is on screen (see [SyncEngine.startListening]).
 *
 * Every job waits for a network, so nothing is attempted offline; edits simply wait on the phone.
 */
object SyncScheduler {

    private const val NOW = "cloud_sync_now"
    private const val PERIODIC = "cloud_sync_periodic"

    /** Debounced: a burst of edits — five tasks added in a row — becomes one run. */
    private const val SETTLE_MS = 1_500L

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun requestSoon(context: Context) {
        val request = OneTimeWorkRequestBuilder<CloudSyncWorker>()
            .setInitialDelay(SETTLE_MS, TimeUnit.MILLISECONDS)
            .setConstraints(online)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // REPLACE is the debounce: each edit pushes the run back until the edits stop. A run that
        // is cancelled half way is harmless; see SyncEngine.
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
        }.onFailure { Log.w(TAG, "Could not schedule sync", it) }
    }

    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<CloudSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(online)
            .build()
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }.onFailure { Log.w(TAG, "Could not schedule periodic sync", it) }
    }

    fun cancelAll(context: Context) {
        val work = WorkManager.getInstance(context.applicationContext)
        work.cancelUniqueWork(NOW)
        work.cancelUniqueWork(PERIODIC)
    }
}

class CloudSyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val cloud = AppGraph.get(applicationContext).cloud
        if (!cloud.isSignedIn) return Result.success()
        return when (cloud.engine.sync()) {
            SyncOutcome.DONE, SyncOutcome.SKIPPED -> Result.success()
            // Lost the network between the constraint check and the request: try again shortly.
            SyncOutcome.OFFLINE -> Result.retry()
            // Refused by the server; retrying in a tight loop would not change its mind. The next
            // edit or periodic run tries again.
            SyncOutcome.FAILED -> if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }
}

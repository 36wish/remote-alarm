package com.remotealarm

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Sends local alarms to the server, takes back remote changes, and re-arms the next alarm. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        if (!AlarmStore.isRemoteConfigured(ctx)) return@withContext Result.success()
        try {
            val client = ApiClient(AlarmStore.serverUrl(ctx), AlarmStore.token(ctx))
            val server = client.sync(AlarmStore.allIncludingDeleted(ctx))
            AlarmStore.mergeFromServer(ctx, server)
            AlarmStore.recordSync(ctx, null)
            AlarmScheduler.reschedule(ctx)
            Result.success()
        } catch (e: ApiClient.HttpException) {
            AlarmStore.recordSync(ctx, e.message ?: "HTTP ${e.code}")
            // A wrong token or address won't fix itself by retrying soon.
            if (e.code in 400..499) Result.failure() else Result.retry()
        } catch (e: Exception) {
            AlarmStore.recordSync(ctx, e.message ?: e.javaClass.simpleName)
            Result.retry()
        }
    }
}

object SyncScheduler {
    private const val PERIODIC = "alarm-sync-periodic"
    private const val NOW = "alarm-sync-now"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Every 15 minutes (Android's shortest interval for background work). */
    fun ensurePeriodic(context: Context) {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** A sync as soon as there's a network. Runs after any sync already under way. */
    fun syncNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }
}

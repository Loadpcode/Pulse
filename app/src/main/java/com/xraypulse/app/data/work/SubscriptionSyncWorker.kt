package com.xraypulse.app.data.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.xraypulse.app.XrayPulseApp
import com.xraypulse.app.model.AppSettings
import com.xraypulse.app.vpn.VpnSessionManager
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Background subscription auto-update: runs even when the app UI is closed.
 * Uses the same ProfileRepository as manual sync, including the route through
 * the local proxy while the VPN is connected.
 */
class SubscriptionSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // WorkManager can start this worker in a fresh main process where the
        // session state is still empty: ask the running service for its
        // current status and give it a moment to answer before syncing.
        runCatching { VpnSessionManager.syncFromRunningService(applicationContext) }
        runCatching { delay(STATUS_SYNC_WAIT_MS) }
        val container = (applicationContext as? XrayPulseApp)?.container ?: return Result.success()
        val settings = container.settingsRepository.getSettingsOnce()
        if (!settings.autoUpdateSubscriptions) return Result.success()
        container.profileRepository.syncDueSubscriptions(settings.autoUpdateIntervalHours)
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "subscription_auto_sync"

        // WorkManager does not allow periodic work more often than 15 minutes.
        const val MIN_INTERVAL_MINUTES = 15L

        private const val STATUS_SYNC_WAIT_MS = 500L
    }
}

object SubscriptionSyncScheduler {

    /**
     * (Re)schedules the periodic sync from the current settings; cancels it
     * when auto-update is disabled. Called whenever the relevant settings
     * change and on app start.
     */
    fun scheduleFromSettings(context: Context, settings: AppSettings) {
        val appCtx = context.applicationContext
        val workManager = runCatching { WorkManager.getInstance(appCtx) }.getOrNull() ?: return
        if (!settings.autoUpdateSubscriptions || !settings.autoUpdateBySchedule) {
            workManager.cancelUniqueWork(SubscriptionSyncWorker.UNIQUE_WORK_NAME)
            return
        }
        val intervalMinutes = (settings.autoUpdateIntervalHours * 60L)
            .coerceAtLeast(SubscriptionSyncWorker.MIN_INTERVAL_MINUTES)
        val request = PeriodicWorkRequestBuilder<SubscriptionSyncWorker>(
            intervalMinutes, TimeUnit.MINUTES
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            SubscriptionSyncWorker.UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }
}

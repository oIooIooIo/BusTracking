package com.fushan.bustracking.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.fushan.bustracking.BuildConfig
import java.util.UUID
import java.util.concurrent.TimeUnit

object SyncScheduler {
    private val networkConstraint = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    private val syncConstraint: Constraints
        get() = if (BuildConfig.API_BASE_URL.startsWith("http://127.0.0.1") ||
            BuildConfig.API_BASE_URL.startsWith("http://localhost")
        ) {
            Constraints.Builder().build()
        } else {
            networkConstraint
        }

    fun schedulePeriodic(context: Context) {
        val uploadRequest = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(syncConstraint)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                MIN_BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "bus-periodic-sync",
            ExistingPeriodicWorkPolicy.UPDATE,
            uploadRequest,
        )

        val permissionRequest =
            PeriodicWorkRequestBuilder<PermissionSyncWorker>(
                PermissionSyncWorker.REFRESH_INTERVAL_MINUTES,
                TimeUnit.MINUTES,
            )
                .setConstraints(syncConstraint)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    MIN_BACKOFF_SECONDS,
                    TimeUnit.SECONDS,
                )
                .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "bus-periodic-permission-sync",
            ExistingPeriodicWorkPolicy.UPDATE,
            permissionRequest,
        )
    }

    fun enqueueNow(context: Context) {
        enqueueNow(context, manual = false)
    }

    fun enqueuePermissionIfDue(context: Context, force: Boolean = false) {
        val request = permissionRequest(manual = false, force = force)
        WorkManager.getInstance(context).enqueueUniqueWork(
            "bus-permission-sync-now",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun enqueueManualNow(context: Context): List<UUID> {
        val permissionRequest = permissionRequest(manual = true, force = true)
        val uploadRequest = uploadRequest(manual = true)
        val manager = WorkManager.getInstance(context)
        manager.enqueueUniqueWork(
            "bus-manual-permissions", ExistingWorkPolicy.REPLACE, permissionRequest,
        )
        manager.enqueueUniqueWork(
            "bus-manual-upload", ExistingWorkPolicy.REPLACE, uploadRequest,
        )
        return listOf(permissionRequest.id, uploadRequest.id)
    }

    private fun enqueueNow(context: Context, manual: Boolean): UUID {
        val request = uploadRequest(manual)
        WorkManager.getInstance(context).enqueueUniqueWork(
            "bus-sync-now",
            ExistingWorkPolicy.KEEP,
            request,
        )
        return request.id
    }

    private fun uploadRequest(manual: Boolean) =
        OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(SyncWorker.INPUT_MANUAL_SYNC to manual))
            .setConstraints(syncConstraint)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                MIN_BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .build()

    private fun permissionRequest(manual: Boolean, force: Boolean) =
        OneTimeWorkRequestBuilder<PermissionSyncWorker>()
            .setInputData(
                workDataOf(
                    PermissionSyncWorker.INPUT_MANUAL_SYNC to manual,
                    PermissionSyncWorker.INPUT_FORCE_SYNC to force,
                ),
            )
            .setConstraints(syncConstraint)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                MIN_BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .build()

    private const val MIN_BACKOFF_SECONDS = 30L
}

package com.fushan.bustracking.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.fushan.bustracking.data.BusDatabase
import com.fushan.bustracking.data.LocalStore
import com.fushan.bustracking.device.DeviceIdentity
import com.fushan.bustracking.network.DeviceApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PermissionSyncWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    private val database = BusDatabase.get(appContext)
    private val localStore = LocalStore(database)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val force = inputData.getBoolean(INPUT_FORCE_SYNC, false)
        val lastSyncedAt = database.deviceState().get()?.permissionSyncedAt
        if (!force && !isRefreshDue(lastSyncedAt, System.currentTimeMillis())) {
            return@withContext Result.success()
        }

        val hardwareSerial = DeviceIdentity.value(applicationContext)
            ?: return@withContext failureResult()
        val api = DeviceApiClient(hardwareSerial = hardwareSerial)
        try {
            val snapshot = api.permissionSnapshot()
            localStore.replacePermissions(snapshot)
            api.acknowledgeConfiguration(snapshot.version)
            Result.success()
        } catch (exception: Exception) {
            failureResult()
        }
    }

    private fun failureResult(): Result =
        if (inputData.getBoolean(INPUT_MANUAL_SYNC, false)) {
            Result.failure()
        } else {
            Result.retry()
        }

    companion object {
        const val INPUT_MANUAL_SYNC = "manual-sync"
        const val INPUT_FORCE_SYNC = "force-sync"
        const val REFRESH_INTERVAL_HOURS = 4L
        private const val REFRESH_INTERVAL_MS = REFRESH_INTERVAL_HOURS * 60 * 60 * 1000

        internal fun isRefreshDue(lastSyncedAt: Long?, now: Long): Boolean =
            lastSyncedAt == null ||
                now < lastSyncedAt ||
                now - lastSyncedAt >= REFRESH_INTERVAL_MS
    }
}

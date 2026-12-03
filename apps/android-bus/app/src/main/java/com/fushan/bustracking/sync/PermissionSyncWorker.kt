package com.fushan.bustracking.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.fushan.bustracking.data.BusDatabase
import com.fushan.bustracking.data.LocalStore
import com.fushan.bustracking.device.DeviceIdentity
import com.fushan.bustracking.network.DeviceApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import kotlinx.coroutines.withContext

class PermissionSyncWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    private val database = BusDatabase.get(appContext)
    private val localStore = LocalStore(database)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        syncLock.withLock {
            val state = database.deviceState().get()
            val force = inputData.getBoolean(INPUT_FORCE_SYNC, false)
            val tag = state?.roster?.let { JSONObject(it).optString("etag") }
                ?.takeIf(String::isNotBlank)
            if (!force && runAttemptCount == 0 && tag != null &&
                !isRefreshDue(state?.permissionSyncedAt, System.currentTimeMillis())
            ) {
                return@withLock Result.success()
            }

            val serial = DeviceIdentity.value(applicationContext) ?: return@withLock failureResult()
            val api = DeviceApiClient(hardwareSerial = serial)
            try {
                when (val response = api.offlineRoster(tag)) {
                    is DeviceApiClient.OfflineRosterResponse.Updated -> {
                        localStore.replacePermissions(response.snapshot)
                        api.acknowledgeConfiguration(response.snapshot.version)
                    }
                    DeviceApiClient.OfflineRosterResponse.Unchanged -> {
                        val version = checkNotNull(state?.permissionVersion)
                        database.deviceState().markSynced(System.currentTimeMillis())
                        api.acknowledgeConfiguration(version)
                    }
                    DeviceApiClient.OfflineRosterResponse.Unsupported -> {
                        if (tag != null) return@withLock failureResult()
                        val legacy = api.permissionSnapshot()
                        localStore.replacePermissions(legacy)
                        api.acknowledgeConfiguration(legacy.version)
                    }
                }
                Result.success()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                failureResult()
            }
        }
    }

    private fun failureResult(): Result =
        if (inputData.getBoolean(INPUT_MANUAL_SYNC, false)) {
            Result.failure()
        } else {
            Result.retry()
        }

    companion object {
        private val syncLock = Mutex()
        const val INPUT_MANUAL_SYNC = "manual-sync"
        const val INPUT_FORCE_SYNC = "force-sync"
        const val REFRESH_INTERVAL_MINUTES = 15L
        private const val REFRESH_INTERVAL_MS = REFRESH_INTERVAL_MINUTES * 60 * 1000

        internal fun isRefreshDue(lastSyncedAt: Long?, now: Long): Boolean =
            lastSyncedAt == null ||
                now < lastSyncedAt ||
                now - lastSyncedAt >= REFRESH_INTERVAL_MS
    }
}

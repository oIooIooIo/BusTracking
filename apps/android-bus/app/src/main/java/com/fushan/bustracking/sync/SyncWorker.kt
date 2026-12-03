package com.fushan.bustracking.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.fushan.bustracking.data.BusDatabase
import com.fushan.bustracking.device.DeviceIdentity
import com.fushan.bustracking.network.DeviceApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SyncWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    private val database = BusDatabase.get(appContext)
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        uploadLock.withLock {
            val hardwareSerial = DeviceIdentity.value(applicationContext)
                ?: return@withLock failureResult()
            val api = DeviceApiClient(hardwareSerial = hardwareSerial)
            val eventsUploaded = tryUpload { uploadEventQueue(api) }
            val gpsUploaded = tryUpload { uploadGpsQueue(api) }
            if (eventsUploaded && gpsUploaded) Result.success() else failureResult()
        }
    }

    private suspend fun tryUpload(upload: suspend () -> Unit): Boolean = try {
        upload()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (exception: Exception) {
        false
    }

    private fun failureResult(): Result =
        if (inputData.getBoolean(INPUT_MANUAL_SYNC, false)) {
            Result.failure()
        } else {
            Result.retry()
        }

    private suspend fun uploadGpsQueue(api: DeviceApiClient) {
        while (true) {
            val batch = database.gps().pending(GPS_BATCH_SIZE)
            if (batch.isEmpty()) return
            val attemptedAt = System.currentTimeMillis()
            database.gps().markAttempt(batch.map { it.sequenceNo }, attemptedAt)
            val response = api.uploadGps(batch)
            if (response.accepted.isNotEmpty()) {
                database.gps().deleteAccepted(response.accepted)
            }
            response.rejected.forEach { rejected ->
                if (rejected.retryable) {
                    throw RetryableRowException(rejected.code)
                }
                database.gps().markDead(rejected.sequenceNo, rejected.code, attemptedAt)
            }
            ensureComplete(
                sent = batch.map { it.sequenceNo }.toSet(),
                handled = (response.accepted + response.rejected.map { it.sequenceNo }).toSet(),
            )
        }
    }

    private suspend fun uploadEventQueue(api: DeviceApiClient) {
        while (true) {
            val batch = database.boardingEvents().pending(EVENT_BATCH_SIZE)
            if (batch.isEmpty()) return
            val attemptedAt = System.currentTimeMillis()
            database.boardingEvents().markAttempt(batch.map { it.id }, attemptedAt)
            val response = api.uploadEvents(batch)
            if (response.accepted.isNotEmpty()) {
                database.boardingEvents().deleteAccepted(response.accepted)
            }
            response.rejected.forEach { rejected ->
                if (rejected.retryable) {
                    throw RetryableRowException(rejected.code)
                }
                database.boardingEvents().markDead(rejected.id, rejected.code, attemptedAt)
            }
            ensureComplete(
                sent = batch.map { it.id }.toSet(),
                handled = (response.accepted + response.rejected.map { it.id }).toSet(),
            )
        }
    }

    private fun <T> ensureComplete(sent: Set<T>, handled: Set<T>) {
        if (sent != handled) {
            throw IllegalStateException("Server acknowledgement did not cover the complete batch")
        }
    }

    private class RetryableRowException(code: String) : Exception(code)

    companion object {
        private val uploadLock = Mutex()
        const val INPUT_MANUAL_SYNC = "manual-sync"
        private const val GPS_BATCH_SIZE = 500
        private const val EVENT_BATCH_SIZE = 200
    }
}

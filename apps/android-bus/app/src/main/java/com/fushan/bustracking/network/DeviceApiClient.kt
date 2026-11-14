package com.fushan.bustracking.network

import com.fushan.bustracking.BuildConfig
import com.fushan.bustracking.data.LocalStore
import com.fushan.bustracking.data.PendingBoardingEventEntity
import com.fushan.bustracking.data.PendingGpsEntity
import com.fushan.bustracking.data.PermissionEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

class DeviceApiClient(
    private val apiBaseUrl: String = BuildConfig.API_BASE_URL,
    private val deviceApiKey: String = BuildConfig.DEVICE_API_KEY,
    private val hardwareSerial: String,
) {
    fun permissionSnapshot(): LocalStore.PermissionSnapshotData {
        val json = request("permissions", "GET")
        val bus = json.getJSONObject("bus")
        val routes = json.getJSONArray("routes")
        val employees = json.getJSONArray("employees")
        return LocalStore.PermissionSnapshotData(
            roster = json.optJSONObject("roster")?.toString(),
            version = json.getLong("version"),
            busId = bus.getString("id"),
            busCode = bus.getString("code"),
            busName = bus.getString("name"),
            routes = List(routes.length()) { index ->
                val route = routes.getJSONObject(index)
                LocalStore.RouteData(route.getString("id"), route.getString("code"), route.getString("name"))
            },
            employees = List(employees.length()) { index ->
                val employee = employees.getJSONObject(index)
                PermissionEntity(
                    cardSn = employee.getString("cardSn").trim(),
                    employeeId = employee.getString("id"),
                    employeeNo = employee.getString("employeeNo"),
                    employeeName = employee.getString("name"),
                    department = employee.getString("department"),
                    routeIds = employee.getJSONArray("routeIds").stringValues().joinToString(","),
                )
            },
        )
    }

    fun acknowledgeConfiguration(version: Long) {
        request("configuration-ack", "POST", JSONObject().put("version", version))
    }

    fun uploadGps(points: List<PendingGpsEntity>): GpsUploadResponse {
        val array = JSONArray()
        points.forEach { point ->
            array.put(
                JSONObject()
                    .put("sequenceNo", point.sequenceNo)
                    .put("recordedAt", Instant.ofEpochMilli(point.recordedAt).toString())
                    .put("latitude", point.latitude)
                    .put("longitude", point.longitude)
                    .put("accuracyMeters", point.accuracyMeters ?: JSONObject.NULL),
            )
        }
        val json = request(
            path = "gps-points/batch",
            method = "POST",
            body = JSONObject().put("points", array),
        )
        return GpsUploadResponse(
            accepted = json.getJSONArray("acceptedSequenceNos").longValues(),
            rejected = json.getJSONArray("rejected").objectValues().map {
                RejectedGps(
                    sequenceNo = it.getLong("sequenceNo"),
                    code = it.getString("code"),
                    retryable = it.getBoolean("retryable"),
                )
            },
        )
    }

    fun uploadEvents(events: List<PendingBoardingEventEntity>): EventUploadResponse {
        val array = JSONArray()
        events.forEach { event ->
            array.put(
                JSONObject()
                    .put("id", event.id)
                    .put("cardSn", event.cardSn)
                    .put("employeeId", event.employeeId ?: JSONObject.NULL)
                    .put("result", event.result)
                    .put("shiftId", event.shiftId ?: JSONObject.NULL)
                    .put("rosterResult", event.rosterResult ?: JSONObject.NULL)
                    .put("scannedAt", Instant.ofEpochMilli(event.scannedAt).toString())
                    .put("permissionVersion", event.permissionVersion ?: JSONObject.NULL)
                    .put("eventType", event.eventType)
                    .put("employeeNo", event.employeeNoSnapshot ?: JSONObject.NULL)
                    .put("employeeName", event.employeeNameSnapshot ?: JSONObject.NULL)
                    .put("employeeDepartment", event.employeeDepartmentSnapshot ?: JSONObject.NULL)
                    .put("latitude", event.latitude ?: JSONObject.NULL)
                    .put("longitude", event.longitude ?: JSONObject.NULL)
                    .put("locationRecordedAt", event.locationRecordedAt?.let { Instant.ofEpochMilli(it).toString() } ?: JSONObject.NULL)
                    .put("locationSource", event.locationSource)
                    .put("accuracyMeters", event.accuracyMeters ?: JSONObject.NULL)
                    .put("routeIds", JSONArray(event.routeIds.split(',').filter(String::isNotBlank))),
            )
        }
        val json = request(
            path = "boarding-events/batch",
            method = "POST",
            body = JSONObject().put("events", array),
        )
        return EventUploadResponse(
            accepted = json.getJSONArray("acceptedIds").stringValues(),
            rejected = json.getJSONArray("rejected").objectValues().map {
                RejectedEvent(
                    id = it.getString("id"),
                    code = it.getString("code"),
                    retryable = it.getBoolean("retryable"),
                )
            },
        )
    }

    private fun request(path: String, method: String, body: JSONObject? = null): JSONObject {
        val connection = (URL(apiBaseUrl + path).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Authorization", "Bearer $deviceApiKey")
            connection.setRequestProperty(
                HARDWARE_SERIAL_HEADER,
                hardwareSerial,
            )
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_PAYLOAD_BYTES) { "Upload payload exceeds 1 MB" }
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw IOException("Server returned HTTP $status: $responseBody")
            }
            return if (responseBody.isBlank()) JSONObject() else JSONObject(responseBody)
        } finally {
            connection.disconnect()
        }
    }

    data class GpsUploadResponse(
        val accepted: List<Long>,
        val rejected: List<RejectedGps>,
    )

    data class RejectedGps(
        val sequenceNo: Long,
        val code: String,
        val retryable: Boolean,
    )

    data class EventUploadResponse(
        val accepted: List<String>,
        val rejected: List<RejectedEvent>,
    )

    data class RejectedEvent(
        val id: String,
        val code: String,
        val retryable: Boolean,
    )

    companion object {
        private const val MAX_PAYLOAD_BYTES = 1024 * 1024
        private const val HARDWARE_SERIAL_HEADER = "X-Device-Hardware-Serial"
    }
}

private fun JSONArray.longValues(): List<Long> =
    List(length()) { index -> getLong(index) }

private fun JSONArray.stringValues(): List<String> =
    List(length()) { index -> getString(index) }

private fun JSONArray.objectValues(): List<JSONObject> =
    List(length()) { index -> getJSONObject(index) }

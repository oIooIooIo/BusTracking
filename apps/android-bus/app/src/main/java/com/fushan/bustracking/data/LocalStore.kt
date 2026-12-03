package com.fushan.bustracking.data

import android.location.Location
import androidx.room.withTransaction
import java.util.UUID

class LocalStore(private val database: BusDatabase) {
    @Volatile private var parsedRoster: Pair<String, OfflineRoster>? = null
    suspend fun recordLocation(location: Location): Long {
        return database.withTransaction {
            val current = database.deviceState().get() ?: DeviceStateEntity()
            val next = current.sequenceCounter + 1
            database.deviceState().put(current.copy(sequenceCounter = next))
            database.gps().insert(
                PendingGpsEntity(
                    sequenceNo = next,
                    recordedAt = location.time,
                    snapshotBusId = current.busId,
                    latitude = location.latitude,
                    longitude = location.longitude,
                    accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                ),
            )
            next
        }
    }

    suspend fun checkCard(cardSn: String, scannedAt: Long = System.currentTimeMillis()): CardDecision {
        val state = database.deviceState().get()
        state?.roster?.let { raw ->
            parsedRoster?.takeIf { it.first == raw }?.let { return it.second.check(cardSn, scannedAt, state) }
            val roster = org.json.JSONObject(raw)
            if (roster.has("etag")) {
                val offline = OfflineRoster(roster)
                parsedRoster = raw to offline
                return offline.check(cardSn, scannedAt, state)
            }
            if (roster.getBoolean("scheduled")) {
                val now = java.time.Instant.ofEpochMilli(scannedAt).atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
                // A roster is a daily snapshot; never reuse yesterday's authorization offline.
                if (now.toLocalDate().toString() != roster.getString("date")) {
                    return CardDecision("AUTH_DATA_NOT_READY", null, state.permissionVersion, "", rosterResult = "STALE")
                }
                val shifts = roster.getJSONArray("shifts")
                for (index in 0 until shifts.length()) {
                    val shift = shifts.getJSONObject(index)
                    val time = now.toLocalTime()
                    if (time < java.time.LocalTime.parse(shift.getString("starts_at")) ||
                        time >= java.time.LocalTime.parse(shift.getString("ends_at"))) continue
                    val cards = shift.getJSONArray("cards")
                    val route = shift.getString("route_id")
                    val id = shift.getString("id")
                    val description = describeShift(shift)
                    for (i in 0 until cards.length()) {
                        val card = cards.getJSONObject(i)
                        if (!ReaderCardNumber.matches(cardSn,card.getString("card_sn"),card.optString("card_sn_format","HEX"))) continue
                        val employee = PermissionEntity(cardSn, card.getString("id"), card.getString("employee_no"),
                            card.getString("name"), card.getString("department"), route)
                        return CardDecision("ALLOWED", employee, state.permissionVersion, route, id, card.getString("status"), description)
                    }
                    return CardDecision("DENIED_NO_PERMISSION", null, state.permissionVersion, route, id, "NO_PERMISSION", description)
                }
                return CardDecision("AUTH_DATA_NOT_READY", null, state.permissionVersion, "", rosterResult = "NO_SHIFT")
            }
        }
        if (state?.permissionVersion == null || state.routeIds.isBlank()) {
            return CardDecision(
                result = "AUTH_DATA_NOT_READY",
                employee = null,
                permissionVersion = null,
                routeIds = "",
            )
        }
        val employee = database.permissions().find(cardSn)
        return if (employee == null) {
            CardDecision("DENIED_NO_PERMISSION", null, state.permissionVersion, state.routeIds)
        } else {
            CardDecision("ALLOWED", employee, state.permissionVersion, employee.routeIds)
        }
    }

    suspend fun recordBoarding(
        cardSn: String,
        decision: CardDecision,
        scannedAt: Long,
        capture: com.fushan.bustracking.tracking.ScanLocationProvider.Capture,
    ): String {
        val id = UUID.randomUUID().toString()
        val location = capture.location
        database.boardingEvents().insert(
            PendingBoardingEventEntity(
                id = id,
                cardSn = cardSn,
                employeeId = decision.employee?.employeeId,
                result = decision.result,
                scannedAt = scannedAt,
                permissionVersion = decision.permissionVersion,
                employeeNoSnapshot = decision.employee?.employeeNo,
                employeeNameSnapshot = decision.employee?.employeeName,
                employeeDepartmentSnapshot = decision.employee?.department,
                latitude = location?.latitude,
                longitude = location?.longitude,
                locationRecordedAt = location?.time,
                locationSource = capture.source,
                accuracyMeters = location?.takeIf { it.hasAccuracy() }?.accuracy,
                shiftId = decision.shiftId,
                rosterResult = decision.rosterResult,
                rosterRevision = decision.rosterRevision,
                snapshotBusId = decision.snapshotBusId,
                routeIds = decision.routeIds,
            ),
        )
        return id
    }

    suspend fun replacePermissions(snapshot: PermissionSnapshotData) {
        val roster = snapshot.roster?.let { org.json.JSONObject(it) }
        val offline = roster?.takeIf { it.has("etag") }?.let(::OfflineRoster)
        // Commit roster, identity data and version together so a scan sees one snapshot.
        database.withTransaction {
            database.permissions().clear()
            database.permissions().insertAll(snapshot.employees)
            val current = database.deviceState().get() ?: DeviceStateEntity()
            database.deviceState().put(
                current.copy(
                    roster = snapshot.roster,
                    permissionVersion = snapshot.version,
                    busId = snapshot.busId,
                    busCode = snapshot.busCode,
                    busName = snapshot.busName,
                    routeIds = snapshot.routes.joinToString(",") { it.id },
                    routeNames = offline?.shiftDescriptions ?: roster?.let { json ->
                        val shifts = json.getJSONArray("shifts")
                        (0 until shifts.length()).joinToString("\n") { describeShift(shifts.getJSONObject(it)) }
                    } ?: snapshot.routes.joinToString(", ") { it.name },
                    permissionSyncedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun recordSkippedGps() {
        database.withTransaction {
            val state = database.deviceState().get() ?: DeviceStateEntity()
            database.deviceState().put(state.copy(droppedGpsCount = state.droppedGpsCount + 1))
        }
    }

    data class CardDecision(
        val result: String,
        val employee: PermissionEntity?,
        val permissionVersion: Long?,
        val routeIds: String,
        val shiftId: String? = null,
        val rosterResult: String? = null,
        val shiftDescription: String? = null,
        val rosterRevision: String? = null,
        val snapshotBusId: String? = null,
    )

    data class PermissionSnapshotData(
        val version: Long,
        val busId: String,
        val busCode: String,
        val busName: String,
        val routes: List<RouteData>,
        val employees: List<PermissionEntity>,
        val roster: String? = null,
    )

    data class RouteData(val id: String, val code: String, val name: String)

}

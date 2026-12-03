package com.fushan.bustracking.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal class OfflineRoster(data: JSONObject) {
    val etag = data.getString("etag")
    private val snapshotDate = LocalDate.parse(data.getString("date"))
    private val employees = data.getJSONObject("employees").let { index ->
        index.keys().asSequence().associateWith { id ->
            val row = index.getJSONObject(id)
            require(row.getString("id") == id)
            Employee(row.getString("card_sn"), row.getString("card_sn_format"),
                id, row.getString("employee_no"), row.getString("name"), row.getString("department"))
        }
    }
    private val shifts = data.getJSONArray("shifts").objects().map { row ->
        Shift(
            row.getString("id"), row.getString("route_id"),
            period(row), LocalTime.parse(row.getString("starts_at")),
            LocalTime.parse(row.getString("ends_at")), row.getString("direction"),
            describeShift(row),
            row.getJSONArray("grants").objects().groupBy(
                { employeeId(it) }, { period(it) },
            ),
            row.getJSONArray("daily").objects().associate {
                employeeId(it) to it.getString("status")
            },
        ).also { require(it.startsAt < it.endsAt) }
    }

    val shiftDescriptions: String = shifts.filter { snapshotDate in it.period }
        .map { it.description }.distinct().joinToString("\n")

    fun check(card: String, scannedAt: Long, state: DeviceStateEntity): LocalStore.CardDecision {
        val now = Instant.ofEpochMilli(scannedAt).atZone(SERVICE_ZONE)
        val date = now.toLocalDate()
        if (date < snapshotDate) return decision(state, "AUTH_DATA_NOT_READY", "CLOCK_BEFORE_SYNC")

        val time = now.toLocalTime()
        val active = shifts.filter { date in it.period && time >= it.startsAt && time < it.endsAt }
            .distinctBy { it.id }
        if (active.isEmpty()) return decision(state, "AUTH_DATA_NOT_READY", "NO_SHIFT")

        val people = employees.values.filter { ReaderCardNumber.matches(card, it.card, it.format) }
        val recurring = active.flatMap { shift ->
            people.filter { person -> shift.grants[person.id].orEmpty().any { date in it } }
                .map { Match(shift, it, "MATCH") }
        }
        val daily = if (date == snapshotDate) active.flatMap { shift ->
            people.mapNotNull { person -> shift.daily[person.id]?.let { Match(shift, person, it) } }
        } else emptyList()

        val matches = (recurring + daily.filter { it.status == "MATCH" })
            .distinctBy { it.shift.id to it.employee.id }
        matches.singleOrNull()?.let { return decision(state, "ALLOWED", it.status, it.shift, it.employee, card) }
        if (matches.size > 1) return decision(state, "AUTH_DATA_NOT_READY", "AMBIGUOUS_SHIFT")

        daily.singleOrNull()?.let { return decision(state, "ALLOWED", it.status, it.shift, it.employee, card) }
        if (daily.size > 1) return decision(state, "AUTH_DATA_NOT_READY", "AMBIGUOUS_SHIFT")

        if (date != snapshotDate && active.any { it.direction == "OUTBOUND" }) {
            return decision(state, "AUTH_DATA_NOT_READY", "DAILY_NOT_SYNCED", active.singleOrNull())
        }
        return decision(state, "DENIED_NO_PERMISSION", "NO_PERMISSION", active.singleOrNull())
    }

    private fun employeeId(row: JSONObject): String =
        row.getString("employee_id").also { require(it in employees) }

    private fun decision(
        state: DeviceStateEntity,
        result: String,
        reason: String,
        shift: Shift? = null,
        employee: Employee? = null,
        card: String = "",
    ) = LocalStore.CardDecision(
        result, employee?.let {
            PermissionEntity(card, it.id, it.number, it.name, it.department, shift?.route.orEmpty())
        }, state.permissionVersion, shift?.route.orEmpty(), shift?.id, reason, shift?.description, etag.trim('"'), state.busId,
    )

    private data class Employee(
        val card: String, val format: String, val id: String, val number: String,
        val name: String, val department: String,
    )

    private data class Shift(
        val id: String, val route: String, val period: ClosedRange<LocalDate>, val startsAt: LocalTime,
        val endsAt: LocalTime, val direction: String, val description: String,
        val grants: Map<String, List<ClosedRange<LocalDate>>>, val daily: Map<String, String>,
    )

    private data class Match(val shift: Shift, val employee: Employee, val status: String)

    companion object {
        private val SERVICE_ZONE = ZoneId.of("Asia/Ho_Chi_Minh")

        private fun period(row: JSONObject): ClosedRange<LocalDate> {
            val start = LocalDate.parse(row.getString("valid_from"))
            val end = LocalDate.parse(row.getString("valid_until"))
            require(start <= end)
            return start..end
        }

        private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
    }
}

internal fun describeShift(shift: JSONObject): String {
    val departure = shift.optString("departure").take(5)
    val stops = shift.optJSONArray("stops")
    val itinerary = if (stops == null) "" else (0 until stops.length()).joinToString(" → ") {
        stops.getJSONObject(it).getString("stop_name")
    }
    return listOf(departure, shift.optString("name"), itinerary).filter { it.isNotBlank() }.joinToString(" | ")
}

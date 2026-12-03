package com.fushan.bustracking.data

import android.content.Context
import android.app.Application
import android.location.Location
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fushan.bustracking.tracking.ScanLocationProvider
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LocalStoreTest {
    private lateinit var database: BusDatabase
    private lateinit var store: LocalStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, BusDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(database)
    }

    @Test
    fun dailyRosterSeparatesPermissionFromRegistrationAndExpiresOffline() = runBlocking {
        val roster = """{"date":"2026-11-10","scheduled":true,"shifts":[{
          "id":"shift","name":"Evening","departure":"17:20","stops":[{"stop_name":"Company"},{"stop_name":"Hotel A"}],"route_id":"route","starts_at":"17:00","ends_at":"17:30","cards":[
            {"card_sn":"A","id":"e1","employee_no":"1","name":"A","department":"D","status":"MATCH"},
            {"card_sn":"B","id":"e2","employee_no":"2","name":"B","department":"D","status":"UNREGISTERED"}]}]}"""
        store.replacePermissions(snapshot().copy(roster = roster))
        val scan = java.time.Instant.parse("2026-11-10T10:20:00Z").toEpochMilli()
        assertEquals("MATCH", store.checkCard("A",scan).rosterResult)
        assertEquals("17:20 | Evening | Company → Hotel A",store.checkCard("A",scan).shiftDescription)
        val unregistered = store.checkCard("B",scan)
        assertEquals("ALLOWED", unregistered.result)
        assertEquals("UNREGISTERED", unregistered.rosterResult)
        assertEquals("DENIED_NO_PERMISSION", store.checkCard("X",scan).result)
        assertEquals("NO_SHIFT", store.checkCard("A",scan+600_000).rosterResult)
        assertEquals("STALE", store.checkCard("A",scan+86_400_000).rosterResult)
    }

    @Test
    fun decimalExcelCardFindsEmployeeFromRawReaderUid() = runBlocking {
        val roster = """{"date":"2026-11-10","scheduled":true,"shifts":[{
          "id":"shift","route_id":"route","starts_at":"17:00","ends_at":"18:10","cards":[
            {"card_sn":"1307535794","card_sn_format":"DECIMAL","id":"employee-503824",
             "employee_no":"503824","name":"Cliff","department":"SEC","status":"MATCH"}]}]}"""
        store.replacePermissions(snapshot().copy(roster=roster))
        val scan=java.time.Instant.parse("2026-11-10T10:20:00Z").toEpochMilli()
        val decision=store.checkCard("B269EF4D",scan)
        assertEquals("ALLOWED",decision.result)
        assertEquals("MATCH",decision.rosterResult)
        assertEquals("503824",decision.employee?.employeeNo)
    }
    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun replacePermissions_enablesAllowedAndDeniedCardDecisions() = runBlocking {
        store.replacePermissions(snapshot())

        val allowed = store.checkCard("CARD-01")
        val denied = store.checkCard("UNKNOWN")
        val state = database.deviceState().get()

        assertEquals("ALLOWED", allowed.result)
        assertEquals("employee-1", allowed.employee?.employeeId)
        assertEquals(42L, allowed.permissionVersion)
        assertEquals("route-1", allowed.routeIds)
        assertEquals("DENIED_NO_PERMISSION", denied.result)
        assertEquals("route-1,route-2", denied.routeIds)
        assertEquals("route-1,route-2", state?.routeIds)
        assertEquals("North, South", state?.routeNames)
        assertEquals(1, database.permissions().count())
    }

    @Test
    fun checkCard_withoutAssignedRoutes_reportsAuthDataNotReady() = runBlocking {
        store.replacePermissions(snapshot(routes = emptyList()))

        val decision = store.checkCard("CARD-01")

        assertEquals("AUTH_DATA_NOT_READY", decision.result)
        assertNull(decision.employee)
        assertNull(decision.permissionVersion)
        assertEquals("", decision.routeIds)
    }

    @Test
    fun recordBoarding_capturesEmployeeRouteAndLocationSnapshot() = runBlocking {
        store.replacePermissions(snapshot())
        val decision = store.checkCard("CARD-01")
        val location = Location("test").apply {
            latitude = 25.033
            longitude = 121.5654
            time = 1_700_000_000_500
            accuracy = 4.5f
        }

        val id = store.recordBoarding(
            cardSn = "CARD-01",
            decision = decision,
            scannedAt = 1_700_000_000_000,
            capture = ScanLocationProvider.Capture(location, "CURRENT"),
        )

        val event = database.boardingEvents().pending(10).single()
        assertNotNull(id)
        assertEquals(id, event.id)
        assertEquals("employee-1", event.employeeId)
        assertEquals("E001", event.employeeNoSnapshot)
        assertEquals("Alice", event.employeeNameSnapshot)
        assertEquals("QA", event.employeeDepartmentSnapshot)
        assertEquals("route-1", event.routeIds)
        assertEquals(25.033, event.latitude!!, 0.000001)
        assertEquals(121.5654, event.longitude!!, 0.000001)
        assertEquals(1_700_000_000_500, event.locationRecordedAt)
        assertEquals("CURRENT", event.locationSource)
        assertEquals(4.5f, event.accuracyMeters)
    }

    @Test
    fun recurringGrantSurvivesMidnightAndPersistsSnapshotRevision() = runBlocking {
        store.replacePermissions(snapshot().copy(roster = offlineRoster()))
        val reloaded = LocalStore(database)
        val nextDay = Instant.parse("2026-12-02T07:51:53Z").toEpochMilli()
        val decision = reloaded.checkCard("B269EF4D", nextDay)
        assertEquals("ALLOWED", decision.result)
        assertEquals("503824", decision.employee?.employeeNo)
        assertEquals("ecopark", decision.shiftId)

        reloaded.recordBoarding("B269EF4D", decision, nextDay, ScanLocationProvider.Capture(null, "UNAVAILABLE"))
        assertEquals("a".repeat(64), database.boardingEvents().pending(10).single().rosterRevision)

        val daily = reloaded.checkCard("04A1B2C3D4", Instant.parse("2026-12-01T07:51:53Z").toEpochMilli())
        assertEquals("MATCH", daily.rosterResult)
        assertEquals("DAILY_NOT_SYNCED", reloaded.checkCard("04A1B2C3D4", nextDay).rosterResult)
        assertEquals("DAILY_NOT_SYNCED", reloaded.checkCard("B269EF4D",
            Instant.parse("2027-11-02T07:51:53Z").toEpochMilli()).rosterResult)
        assertEquals("NO_SHIFT", reloaded.checkCard("B269EF4D",
            Instant.parse("2027-12-02T07:51:53Z").toEpochMilli()).rosterResult)
    }

    @Test
    fun overlappingEligibleShiftsRequireManualConfirmation() = runBlocking {
        val roster = org.json.JSONObject(offlineRoster())
        val shifts = roster.getJSONArray("shifts")
        shifts.put(org.json.JSONObject(shifts.getJSONObject(0).toString()).put("id", "second-shift"))
        store.replacePermissions(snapshot().copy(roster = roster.toString()))

        val decision = store.checkCard("B269EF4D", Instant.parse("2026-12-02T07:51:53Z").toEpochMilli())
        assertEquals("AUTH_DATA_NOT_READY", decision.result)
        assertEquals("AMBIGUOUS_SHIFT", decision.rosterResult)
        assertNull(decision.shiftId)
    }

    private fun offlineRoster(): String = """
        {"date":"2026-12-01","scheduled":true,"etag":"\u0022${"a".repeat(64)}\u0022",
         "employees":{
            "e1":{"id":"e1","card_sn":"1307535794","card_sn_format":"DECIMAL","employee_no":"503824",
                  "name":"Fixed rider","department":"D"},
            "e2":{"id":"e2","card_sn":"04A1B2C3D4","card_sn_format":"HEX","employee_no":"503825",
                  "name":"Daily rider","department":"D"}},
         "shifts":[{"id":"ecopark","name":"Ecopark","route_id":"route","direction":"OUTBOUND",
                    "starts_at":"01:40","ends_at":"21:40","valid_from":"2026-12-01","valid_until":"2027-12-01",
                    "grants":[{"employee_id":"e1","valid_from":"2026-12-01","valid_until":"2027-11-01"}],
                    "daily":[{"employee_id":"e2","status":"MATCH"}]}]}
    """.trimIndent()

    private fun snapshot(
        routes: List<LocalStore.RouteData> = listOf(
            LocalStore.RouteData("route-1", "R01", "North"),
            LocalStore.RouteData("route-2", "R02", "South"),
        ),
    ) = LocalStore.PermissionSnapshotData(
        version = 42,
        busId = "bus-1",
        busCode = "BUS-01",
        busName = "Morning Bus",
        routes = routes,
        employees = listOf(
            PermissionEntity(
                cardSn = "CARD-01",
                employeeId = "employee-1",
                employeeNo = "E001",
                employeeName = "Alice",
                department = "QA",
                routeIds = "route-1",
            ),
        ),
    )
}

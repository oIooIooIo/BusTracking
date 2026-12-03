package com.company.bustracking;

import static org.junit.jupiter.api.Assertions.*;

import com.company.bustracking.api.RidePlanningApi;
import com.company.bustracking.domain.Bus;
import com.company.bustracking.domain.Device;
import com.company.bustracking.service.OfflineRosterService;
import com.company.bustracking.service.ShiftRosterService;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class RidePlanningIntegrationTests {
    @Autowired JdbcTemplate db;
    @Autowired RidePlanningApi planning;
    @Autowired ShiftRosterService rosters;
    @Autowired OfflineRosterService offlineRosters;
    @Autowired com.company.bustracking.service.AdminService admin;
    @Autowired jakarta.persistence.EntityManager entityManager;

    @Test
    void twoBusesShareOneRosterAndKeepEligibleUnregisteredPeopleDistinct() {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        List<UUID> stops=createStops();
        var buses = List.of(UUID.randomUUID(),UUID.randomUUID());
        var employees = List.of(UUID.randomUUID(),UUID.randomUUID());
        for (UUID bus : buses)
            db.update("insert into bus(id,code,name) values(?,?,?)",bus,bus.toString(),"Test bus");
        for (UUID employee : employees)
            db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",
                employee,employee.toString(),"Test rider",employee.toString());
        planning.shift(new RidePlanningApi.Shift("Other","OUTBOUND",day,day,
            LocalTime.of(18,20),LocalTime.of(18,0),LocalTime.of(18,40),
            Set.of(buses.get(0)),Set.of(employees.get(1)),Set.of(),Set.of(),stops));
        UUID shift = planning.shift(new RidePlanningApi.Shift("Shared","OUTBOUND",day,day,
            LocalTime.of(17,20),LocalTime.of(17,0),LocalTime.of(17,40),
            Set.copyOf(buses),Set.of(employees.get(0)),Set.of(),Set.of(),stops));
        assertEquals(1,db.queryForObject("select count(*) from ride_shift_passenger where shift_id=?",Integer.class,shift));
        for (UUID bus : buses) {
            var selected = rosters.forBus(bus).shifts().stream().filter(row->shift.equals(row.get("id"))).findFirst().orElseThrow();
            var cards = (List<?>)selected.get("cards");
            assertTrue(cards.stream().map(Map.class::cast).anyMatch(card->
                employees.get(0).equals(card.get("id")) && "MATCH".equals(card.get("status"))));
            assertTrue(cards.stream().map(Map.class::cast).anyMatch(card->
                employees.get(1).equals(card.get("id")) && !"MATCH".equals(card.get("status"))));
        }
        assertEquals(1,planning.shifts(day).stream().filter(row->shift.equals(row.get("id"))).count());
        planning.reconciliation(day);
        long version=db.queryForObject("select configuration_version from bus where id=?",Long.class,buses.get(0));
        UUID employee=employees.get(0);
        admin.updateEmployee(employee,new com.company.bustracking.api.AdminApi.EmployeeInput(
            employee.toString(),"Test rider","",employee.toString(),false));
        // This test rolls back one outer transaction; expose the JPA change to the JDBC snapshot query.
        entityManager.flush();
        assertTrue(db.queryForObject("select configuration_version from bus where id=?",Long.class,buses.get(0))>version);
        for(UUID bus : buses) {
            assertTrue(rosters.forBus(bus).shifts().stream().flatMap(row->((List<?>)row.get("cards")).stream())
                .map(Map.class::cast).noneMatch(card->employees.get(0).equals(card.get("id"))));
        }
    }
    @Test
    void endingPickupRemovesPreviouslyCopiedPassengerFromDeviceRoster() {
        LocalDate day=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        List<UUID> stops=createStops();
        UUID stop=stops.get(0), employee=UUID.randomUUID(), bus=UUID.randomUUID();
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",employee,employee.toString(),"Guest",employee.toString());
        db.update("insert into bus(id,code,name) values(?,?,?)",bus,bus.toString(),"Bus");
        UUID pickup=planning.createPickup(new RidePlanningApi.Pickup(employee,stop,day,day.plusDays(90)));
        UUID morning=planning.shift(new RidePlanningApi.Shift("Morning","INBOUND",day,day,
            LocalTime.of(7,0),LocalTime.of(6,30),LocalTime.of(7,30),Set.of(bus),Set.of(),Set.of(),Set.of(),stops));
        planning.batchPassengers(morning,new RidePlanningApi.BatchPassengers(day,Set.of(stop),Set.of()));
        planning.batchPassengers(morning,new RidePlanningApi.BatchPassengers(day,Set.of(stop),Set.of()));
        assertEquals(1,((List<?>)rosters.forBus(bus).shifts().get(0).get("cards")).size());
        planning.endPickup(pickup);
        assertEquals(0,((List<?>)rosters.forBus(bus).shifts().get(0).get("cards")).size());
        assertNotNull(planning.pickups(day).stream().filter(row->pickup.equals(row.get("id"))).findFirst().orElseThrow().get("ended_at"));
    }    @Autowired com.company.bustracking.service.AccommodationExpiryService expiry;

    @Test
    void expiryRevokesManuallyAddedPassengersAcrossShiftsAndIsRepeatable() {
        LocalDate day=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        List<UUID> stops=createStops();
        UUID stop=stops.get(0), employee=UUID.randomUUID(), bus=UUID.randomUUID();
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",employee,employee.toString(),"Guest",employee.toString());
        db.update("insert into bus(id,code,name) values(?,?,?)",bus,bus.toString(),"Bus");
        planning.createPickup(new RidePlanningApi.Pickup(employee,stop,day.minusDays(10),day.minusDays(1)));
        for(int hour : List.of(7,17)) planning.shift(new RidePlanningApi.Shift("Shift","OUTBOUND",day,day.plusYears(1),
            LocalTime.of(hour,20),LocalTime.of(hour,10),LocalTime.of(hour+1,10),Set.of(bus),Set.of(employee),Set.of(),Set.of(),stops));
        expiry.expirePassengers();
        expiry.expirePassengers();
        assertEquals(2,db.queryForObject("select count(*) from ride_shift_passenger where employee_id=? and revoked_at is not null",Integer.class,employee));
        assertTrue(rosters.forBus(bus).shifts().stream().allMatch(s->((List<?>)s.get("cards")).isEmpty()));
        assertTrue(planning.members(db.queryForObject("select shift_id from ride_shift_passenger where employee_id=? limit 1",UUID.class,employee),day).isEmpty());
    }    @Test
    void eachShiftOwnsItsStopOrderAndCanBatchResidentsWithoutChoosingARoute() {
        LocalDate day=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        List<UUID> stops=List.of(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
        for(int i=0;i<stops.size();i++)
            db.update("insert into stop(id,code,name,latitude,longitude) values(?,?,?,0,0)",stops.get(i),stops.get(i).toString(),"Stop "+i);
        UUID employee=UUID.randomUUID(),bus=UUID.randomUUID();
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",employee,employee.toString(),"Guest",employee.toString());
        db.update("insert into bus(id,code,name) values(?,?,?)",bus,bus.toString(),"Bus");
        planning.createPickup(new RidePlanningApi.Pickup(employee,stops.get(1),day,day.plusDays(20)));
        UUID first=planning.shift(new RidePlanningApi.Shift("First","INBOUND",day,day,
            LocalTime.of(7,20),LocalTime.of(7,10),LocalTime.of(8,10),Set.of(bus),Set.of(),
            Set.of(stops.get(1)),Set.of(),List.of(stops.get(0),stops.get(1),stops.get(2))));
        UUID second=planning.shift(new RidePlanningApi.Shift("Second","INBOUND",day.plusDays(1),day.plusDays(1),
            LocalTime.of(7,20),LocalTime.of(7,10),LocalTime.of(8,10),Set.of(bus),Set.of(),
            Set.of(),Set.of(),List.of(stops.get(0),stops.get(2),stops.get(1))));
        assertEquals(stops,planning.shiftStops(first).stream().map(row->row.get("stop_id")).toList());
        assertEquals(List.of(stops.get(0),stops.get(2),stops.get(1)),
            planning.shiftStops(second).stream().map(row->row.get("stop_id")).toList());
        assertEquals(1,planning.members(first,day).size());
        assertThrows(IllegalArgumentException.class,()->planning.shift(new RidePlanningApi.Shift("Invalid","INBOUND",day,day,
            LocalTime.of(9,20),LocalTime.of(9,10),LocalTime.of(10,10),Set.of(bus),Set.of(),
            Set.of(),Set.of(),List.of(stops.get(0),stops.get(0)))));
    }

    @Test
    void offlineRosterCoversFutureAssignmentsAndCapsGrantsAtTheFirstAccommodationGap() {
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        var bus = new Bus("OFFLINE-" + UUID.randomUUID(), "Offline bus", true);
        entityManager.persist(bus);
        entityManager.flush();
        UUID employee = UUID.randomUUID();
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",
                employee, employee.toString(), "Test rider", employee.toString());
        List<UUID> stops = createStops();
        planning.createPickup(new RidePlanningApi.Pickup(employee, stops.getFirst(), day, day.plusDays(2)));
        planning.createPickup(new RidePlanningApi.Pickup(employee, stops.getFirst(), day.plusDays(3), day.plusDays(5)));
        planning.createPickup(new RidePlanningApi.Pickup(employee, stops.getFirst(), day.plusDays(7), day.plusDays(9)));
        UUID shift = planning.shift(new RidePlanningApi.Shift("Offline shift", "INBOUND", day.plusDays(1),
                day.plusYears(1), LocalTime.of(7, 20), LocalTime.of(7, 0), LocalTime.of(7, 40),
                Set.of(bus.getId()), Set.of(employee), Set.of(), Set.of(), stops));

        var snapshot = offlineRosters.forDevice(new Device("OFFLINE", "OFFLINE", bus, true));
        var row = snapshot.shifts().getFirst();
        assertEquals(shift, row.get("id"));
        assertEquals(day.plusDays(1).toString(), row.get("valid_from"));
        assertEquals(day.plusYears(1).toString(), row.get("valid_until"));
        assertEquals(List.of(Map.of("employee_id", employee.toString(),
                "valid_from", day.plusDays(1).toString(), "valid_until", day.plusDays(5).toString())),
                row.get("grants"));
        assertEquals(List.of(), row.get("daily"));
    }

    private List<UUID> createStops() {
        List<UUID> stops=List.of(UUID.randomUUID(),UUID.randomUUID());
        for(UUID stop:stops) db.update("insert into stop(id,code,name,latitude,longitude) values(?,?,?,0,0)",
            stop,stop.toString(),"Test stop");
        return stops;
    }
}

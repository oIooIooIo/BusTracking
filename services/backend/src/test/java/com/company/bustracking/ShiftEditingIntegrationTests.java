package com.company.bustracking;

import static org.junit.jupiter.api.Assertions.*;

import com.company.bustracking.api.RidePlanningApi;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class ShiftEditingIntegrationTests {
    @Autowired JdbcTemplate db;
    @Autowired RidePlanningApi planning;

    @Test
    void editPreservesPastShiftAndCarriesFuturePassengers() {
        LocalDate today=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        UUID bus=createBus(), employee=createEmployee();
        List<UUID> stops=createStops();
        UUID old=planning.shift(details("Old",today.minusDays(1),today.plusDays(30),bus,Set.of(employee),stops));
        UUID next=planning.editShift(old,new RidePlanningApi.ShiftEdit(today,
            details("Updated",today,today.plusDays(60),bus,Set.of(),List.of(stops.get(1),stops.get(0)))));
        assertNotEquals(old,next);
        assertEquals(today,((java.sql.Date)db.queryForObject(
            "select superseded_from from ride_shift where id=?",java.sql.Date.class,old)).toLocalDate());
        assertEquals("Old",planning.shiftDetails(old,today.minusDays(1)).get("name"));
        assertEquals(stops,planning.shiftStops(old).stream().map(row->row.get("stop_id")).toList());
        assertEquals(List.of(stops.get(1),stops.get(0)),planning.shiftStops(next).stream().map(row->row.get("stop_id")).toList());
        assertEquals(1,planning.members(old,today.minusDays(1)).size());
        assertEquals(0,planning.members(old,today).size());
        assertEquals(1,planning.members(next,today.plusDays(60)).size());
        assertTrue(planning.shifts(today).stream().noneMatch(row->old.equals(row.get("id"))));
        assertTrue(planning.shifts(today).stream().anyMatch(row->next.equals(row.get("id"))));
        // A queued offline scan can still refer to its original shift.
        assertEquals(1,db.queryForObject("select count(*) from ride_shift where id=?",Integer.class,old));
    }

    @Test
    void firstDayEditRetainsOldIdentifierAndRejectsPeriodsWithBoarding() {
        LocalDate today=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        UUID bus=createBus(), employee=createEmployee();
        List<UUID> stops=createStops();
        UUID old=planning.shift(details("Original",today,today,bus,Set.of(employee),stops));
        UUID next=planning.editShift(old,new RidePlanningApi.ShiftEdit(today,
            details("Updated",today,today,bus,Set.of(),stops)));
        UUID device=UUID.randomUUID();
        db.update("insert into device(id,device_code,hardware_serial,bus_id,api_key_hash) values(?,?,?,?,?)",
            device,device.toString(),device.toString(),bus,device.toString());
        db.update("""
            insert into boarding_event(id,bus_id,device_id,employee_id,card_sn,result,scanned_at,shift_id)
            values(?,?,?,?,?,'ALLOWED',?,?)
            """,UUID.randomUUID(),bus,device,employee,"CARD",java.sql.Timestamp.from(Instant.now()),next);
        assertThrows(IllegalArgumentException.class,()->planning.editShift(next,
            new RidePlanningApi.ShiftEdit(today,details("Invalid",today,today,bus,Set.of(),stops))));
        assertEquals("Updated",planning.shiftDetails(next,today).get("name"));
        assertNotNull(planning.shiftDetails(old,today));
    }

    private RidePlanningApi.Shift details(String name,LocalDate start,LocalDate end,UUID bus,Set<UUID> people,List<UUID> stops) {
        return new RidePlanningApi.Shift(name,null,"INBOUND",start,end,127,
            LocalTime.of(7,20),LocalTime.of(7,10),LocalTime.of(8,10),Set.of(bus),people,Set.of(),Set.of(),stops);
    }

    private UUID createBus() {
        UUID id=UUID.randomUUID();
        db.update("insert into bus(id,code,name) values(?,?,?)",id,id.toString(),"Test");
        return id;
    }

    private UUID createEmployee() {
        UUID id=UUID.randomUUID();
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",id,id.toString(),"Test",id.toString());
        return id;
    }

    private List<UUID> createStops() {
        List<UUID> ids=List.of(UUID.randomUUID(),UUID.randomUUID());
        for(UUID id:ids) db.update("insert into stop(id,code,name,latitude,longitude) values(?,?,?,0,0)",id,id.toString(),"Stop");
        return ids;
    }
}

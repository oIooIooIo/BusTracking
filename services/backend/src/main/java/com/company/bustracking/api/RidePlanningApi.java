package com.company.bustracking.api;

import com.company.bustracking.service.RideRegistrationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/v1/planning")
@Transactional
public class RidePlanningApi {
    private final JdbcTemplate db;

    private final RideRegistrationService registrationService;

    public RidePlanningApi(JdbcTemplate db,RideRegistrationService registrationService) {
        this.registrationService = registrationService;
        this.db = db;
    }

    @GetMapping("/options")
    public List<Map<String,Object>> options() {
        return db.queryForList("select departure::text, active from departure_option order by departure");
    }

    public record TimeOption(@NotNull LocalTime departure, boolean active) {}

    @PutMapping("/options/{original}")
    public void option(@PathVariable LocalTime original, @Valid @RequestBody TimeOption input) {
        if (!original.equals(input.departure())) {
            db.update("update departure_option set active=false where departure=?", original);
        }
        db.update("""
            insert into departure_option values (?,?) on conflict(departure)
            do update set active=excluded.active
            """, input.departure(), input.active());
    }

    @PutMapping("/pickup-stops/{id}")
    public void pickupStop(@PathVariable UUID id, @RequestBody boolean enabled) {
        require(db.update("update stop set residential_pickup=? where id=?", enabled, id) == 1, "Unknown stop");
    }

    @GetMapping("/pickup-stops")
    public List<UUID> pickupStops() {
        return db.queryForList("select id from stop where active", UUID.class);
    }

    public record Pickup(@NotNull UUID employeeId, @NotNull UUID stopId,
                         @NotNull LocalDate start, @NotNull LocalDate end) {}

    @PostMapping("/pickups")
    public UUID createPickup(@Valid @RequestBody Pickup p) {
        UUID id = UUID.randomUUID();
        pickup(id,p);
        return id;
    }

    @PutMapping("/pickups/{id}")
    public void pickup(@PathVariable UUID id, @Valid @RequestBody Pickup p) {
        require(db.queryForObject("select not exists(select 1 from employee_pickup where id=? and ended_at is not null)",Boolean.class,id),"This pickup record has ended");
        require(!p.end().isBefore(p.start()), "Invalid date range");
        db.queryForObject("select id from employee where id=? and active for update", UUID.class, p.employeeId());
        require(db.queryForObject("""
            select not exists(select 1 from employee_pickup where ended_at is null and employee_id=? and id<>?
                and valid_from<=? and valid_until>=?)
            """, Boolean.class, p.employeeId(), id, p.end(), p.start()), "Pickup dates overlap");
        require(db.update("""
            insert into employee_pickup(id,employee_id,stop_id,valid_from,valid_until)
            select ?,?,id,?,? from stop where id=? and active
            on conflict(id) do update set stop_id=excluded.stop_id, valid_from=excluded.valid_from,
                valid_until=excluded.valid_until where employee_pickup.employee_id=excluded.employee_id and employee_pickup.ended_at is null
            """, id, p.employeeId(), p.start(), p.end(), p.stopId()) == 1, "Invalid pickup");
        db.update("update bus set configuration_version=configuration_version+1");
    }

    @PostMapping("/pickups/{id}/end")
    public void endPickup(@PathVariable UUID id) {
        require(db.update("update employee_pickup set ended_at=coalesce(ended_at,now()) where id=?",id)==1,
            "Unknown pickup record");
        db.queryForObject("select expire_accommodation_passengers()",Integer.class);
        db.update("update bus set configuration_version=configuration_version+1");
    }
    @GetMapping("/pickups")
    public List<Map<String,Object>> pickups(@RequestParam LocalDate date) {
        return db.queryForList("""
            select p.*, e.employee_no, e.name, s.name as stop_name from employee_pickup p
            join employee e on e.id=p.employee_id join stop s on s.id=p.stop_id
            where ? between valid_from and valid_until order by s.name,e.employee_no
            """, date);
    }

    @GetMapping("/registrations")
    public List<Map<String,Object>> registrations(@RequestParam LocalDate date) {
        return db.queryForList("""
            select r.*, p.shift_id from ride_registration r
            left join ride_shift_passenger p on p.registration_id=r.id
            where ride_date=? order by departure, origin_name, destination_name, employee_no
            """, date);
    }

    public record Registration(@NotNull UUID employeeId, @NotNull UUID origin, @NotNull UUID destination,
        @NotNull LocalTime departure, @NotBlank @Size(max=200) String project) {}

    @PutMapping("/registrations/{date}")
    public UUID register(@PathVariable LocalDate date, @Valid @RequestBody Registration r) {
        return registrationService.register(r.employeeId(),date,r.origin(),r.destination(),r.departure(),r.project());
    }

    @GetMapping("/reconciliation")
    public List<Map<String,Object>> reconciliation(@RequestParam LocalDate date) {
        return db.queryForList("""
            with scans as (select b.employee_id,b.employee_no_snapshot as employee_no,b.employee_name_snapshot as name,
              b.scanned_at,s.departure as actual,s.name as shift_name,v.code as bus,b.roster_result,b.result,s.route_id,s.id as shift_id
              from boarding_event b left join ride_shift s on s.id=b.shift_id join bus v on v.id=b.bus_id
              where (s.direction='OUTBOUND' or b.roster_result in ('STALE','NO_SHIFT'))
              and (b.scanned_at at time zone 'Asia/Ho_Chi_Minh')::date=?)
            select coalesce(r.employee_no,b.employee_no) as employee_no,coalesce(r.employee_name,b.name) as name,
              r.departure as expected,b.actual,b.shift_name,b.bus,b.scanned_at,b.result,b.roster_result,
              case when b.scanned_at is null then 'NO_BUS_SCAN'
                   when b.result<>'ALLOWED' then b.result
                   when b.roster_result='MATCH' then 'MATCH'
                   when r.id is null then 'UNREGISTERED'
                   when b.actual<>r.departure or not exists(select 1 from ride_shift_stop o join ride_shift_stop d
                     on d.shift_id=o.shift_id where o.shift_id=b.shift_id and o.stop_id=r.origin_id
                     and d.stop_id=r.destination_id and o.stop_order<d.stop_order) then 'MISMATCH'
                   when exists(select 1 from ride_shift_passenger p where p.registration_id=r.id and p.shift_id=b.shift_id)
                     then 'MATCH'
                   else 'NOT_ASSIGNED' end as comparison
            from (select * from ride_registration where ride_date=?) r full join scans b
              on b.employee_id=r.employee_id and b.result='ALLOWED'
            order by employee_no,scanned_at
            """,date,date);
    }

    public record Shift(@NotBlank @Size(max=100) String name, UUID routeId,
        @NotNull String direction, @NotNull LocalDate start, @NotNull LocalDate end,
        int weekdays, @NotNull LocalTime departure,
        @NotNull LocalTime startsAt, @NotNull LocalTime endsAt,
        @NotEmpty Set<UUID> busIds, @NotNull Set<UUID> employeeIds,
        @NotNull Set<UUID> pickupStops, @NotNull Set<UUID> registrationIds, List<UUID> stopIds) {
        public Shift(String name, UUID routeId, String direction, LocalDate start, LocalDate end, int weekdays,
            LocalTime departure, LocalTime startsAt, LocalTime endsAt, Set<UUID> busIds, Set<UUID> employeeIds,
            Set<UUID> pickupStops, Set<UUID> registrationIds) {
            this(name,routeId,direction,start,end,weekdays,departure,startsAt,endsAt,busIds,employeeIds,pickupStops,registrationIds,null);
        }
    }

    @GetMapping("/shifts")
    public List<Map<String,Object>> shifts(@RequestParam LocalDate date) {
        return db.queryForList("""
            select s.*, (select string_agg(stop_name,' → ' order by stop_order) from ride_shift_stop where shift_id=s.id) as itinerary,
              (select string_agg(b.code,', ' order by b.code) from ride_shift_bus a join bus b on b.id=a.bus_id
                where a.shift_id=s.id and ? between a.valid_from and a.valid_until) as buses,
              (select count(*) from ride_shift_passenger p where p.revoked_at is null and p.shift_id=s.id
                and ? between p.valid_from and p.valid_until) as passengers
            from ride_shift s join route r on r.id=s.route_id where ? between s.valid_from and s.valid_until
              and (s.superseded_from is null or ? < s.superseded_from)
              order by departure,name
            """, date,date,date,date);
    }

    @PostMapping("/shifts")
    public UUID shift(@Valid @RequestBody Shift s) {
        UUID id=UUID.randomUUID();
        require(!s.end().isBefore(s.start()) && !s.departure().isBefore(s.startsAt())
            && s.departure().isBefore(s.endsAt()), "Invalid shift period");
        require(s.registrationIds().isEmpty() || (s.start().equals(s.end()) && s.direction().equals("OUTBOUND")
            && !ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")).isBefore(
                s.start().atTime(15,0).atZone(ZoneId.of("Asia/Ho_Chi_Minh")))), "Dispatch after the registration cutoff");
        UUID routeId=createShiftRoute(s,id);
        db.update("""
            insert into ride_shift(id,name,direction,route_id,valid_from,valid_until,weekdays,departure,starts_at,ends_at)
            values(?,?,?,?,?,?,?,?,?,?)
            """,id,s.name(),s.direction(),routeId,s.start(),s.end(),127,s.departure(),s.startsAt(),s.endsAt());
        db.update("insert into ride_shift_stop select ?,rs.stop_id,rs.stop_order,stop.name from route_stop rs join stop on stop.id=rs.stop_id where rs.route_id=?",id,routeId);
        assignBuses(id,s.busIds(),s.start(),s.end(),s.startsAt(),s.endsAt(),127);
        insertPassengers(id,s);
        return id;
    }

    @GetMapping("/shifts/{id}")
    public Map<String,Object> shiftDetails(@PathVariable UUID id,@RequestParam LocalDate date) {
        var result=db.queryForMap("select * from ride_shift where id=?",id);
        result.put("stopIds",db.queryForList("select stop_id from ride_shift_stop where shift_id=? order by stop_order",UUID.class,id));
        result.put("busIds",db.queryForList("select bus_id from ride_shift_bus where shift_id=? and ? between valid_from and valid_until order by bus_id",UUID.class,id,date));
        return result;
    }

    public record ShiftEdit(@NotNull LocalDate effectiveFrom,@NotNull @Valid Shift details) {}

    @PutMapping("/shifts/{id}")
    public UUID editShift(@PathVariable UUID id,@Valid @RequestBody ShiftEdit edit) {
        var previous=db.queryForMap("select * from ride_shift where id=? for update",id);
        LocalDate first=((java.sql.Date)previous.get("valid_from")).toLocalDate();
        LocalDate last=((java.sql.Date)previous.get("valid_until")).toLocalDate();
        LocalDate effective=edit.effectiveFrom();
        Shift next=edit.details();
        require(!effective.isBefore(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))) &&
            !effective.isBefore(first) && !effective.isAfter(last),"Choose an effective date within the shift period");
        require(next.start().equals(effective),"Valid from must match the effective date");
        require(next.employeeIds().isEmpty() && next.pickupStops().isEmpty() && next.registrationIds().isEmpty(),
            "Use the passenger controls to change the existing roster");
        require(db.queryForObject("""
            select not exists(select 1 from boarding_event where shift_id=?
              and (scanned_at at time zone 'Asia/Ho_Chi_Minh')::date>=?)
            """,Boolean.class,id,effective),"This period already has boarding records; choose a later effective date");
        var passengers=db.queryForList("""
            select * from ride_shift_passenger where shift_id=? and valid_until>=? for update
            """,id,effective);
        // Replace only the future portion. Keep the old shift ID so historical and
        // delayed offline boarding events still refer to the shift actually scanned.
        LocalDate cutoff=effective.minusDays(1);
        db.update("delete from ride_shift_bus where shift_id=? and valid_from>=?",id,effective);
        db.update("update ride_shift_bus set valid_until=? where shift_id=? and valid_until>=?",cutoff,id,effective);
        db.update("delete from ride_shift_passenger where shift_id=? and valid_from>=?",id,effective);
        db.update("update ride_shift_passenger set valid_until=? where shift_id=? and valid_until>=?",cutoff,id,effective);
        require(previous.get("superseded_from")==null,"This shift has already been replaced; refresh and edit its latest version");
        db.update("update ride_shift set superseded_from=? where id=?",effective,id);
        UUID replacement=shift(next);
        for(var passenger : passengers) {
            LocalDate starts=((java.sql.Date)passenger.get("valid_from")).toLocalDate();
            LocalDate ends=((java.sql.Date)passenger.get("valid_until")).toLocalDate();
            if(starts.isBefore(effective)) starts=effective;
            // Extend shift-wide manual memberships only; retain explicit shorter expiry dates.
            if("FIXED".equals(passenger.get("source")) && ends.equals(last)) ends=next.end();
            if(ends.isAfter(next.end())) ends=next.end();
            if(starts.isAfter(ends)) continue;
            db.update("""
                insert into ride_shift_passenger(shift_id,employee_id,valid_from,valid_until,source,
                  registration_id,revoked_at,revocation_reason) values(?,?,?,?,?,?,?,?)
                """,replacement,passenger.get("employee_id"),starts,ends,passenger.get("source"),
                    passenger.get("registration_id"),passenger.get("revoked_at"),passenger.get("revocation_reason"));
        }
        db.update("""
            update bus set configuration_version=configuration_version+1 where id in
              (select bus_id from ride_shift_bus where shift_id=?)
            """,replacement);
        return replacement;
    }
    private UUID createShiftRoute(Shift shift, UUID shiftId) {
        if (shift.stopIds() == null) {
            require(shift.routeId()!=null,"Select the shift stops");
            return shift.routeId();
        }
        require(shift.stopIds().stream().noneMatch(Objects::isNull),"Select a stop for each position");
        require(shift.stopIds().size()>=2,"Select at least two stops");
        require(new HashSet<>(shift.stopIds()).size()==shift.stopIds().size(),"A stop can appear only once");
        UUID routeId=UUID.randomUUID();
        db.update("insert into route(id,code,name) values(?,?,?)",routeId,"SHIFT-"+shiftId,shift.name());
        for(int i=0;i<shift.stopIds().size();i++){
            require(db.update("""
                insert into route_stop(route_id,stop_id,stop_order)
                select ?,id,? from stop where id=? and active
                """,routeId,i+1,shift.stopIds().get(i))==1,"Unknown or inactive stop");
        }
        return routeId;
    }

    @GetMapping("/shifts/{id}/stops")
    public List<Map<String,Object>> shiftStops(@PathVariable UUID id) {
        return db.queryForList("select stop_id,stop_name,stop_order from ride_shift_stop where shift_id=? order by stop_order",id);
    }
    private void assignBuses(UUID id,Set<UUID> buses,LocalDate start,LocalDate end,LocalTime startsAt,LocalTime endsAt,int weekdays) {
        for (UUID bus : new TreeSet<>(buses)) {
            db.queryForObject("select id from bus where id=? and active for update",UUID.class,bus);
            require(db.queryForObject("""
                select not exists(select 1 from ride_shift_bus b join ride_shift s on s.id=b.shift_id
                  where bus_id=? and b.valid_from<=? and b.valid_until>=? and starts_at<? and ends_at>?
                  )
                """,Boolean.class,bus,end,start,endsAt,startsAt),"Bus has an overlapping shift");
            db.update("insert into ride_shift_bus values(?,?,?,?)",id,bus,start,end);
        }
    }

    private void insertPassengers(UUID id,Shift s) {
        for (UUID employee : s.employeeIds()) {
            db.update("insert into ride_shift_passenger(shift_id,employee_id,valid_from,valid_until,source,registration_id) values(?,?,?,?, 'FIXED',null)",id,employee,s.start(),s.end());
        }
        for (UUID stop : s.pickupStops()) {
            require(db.queryForObject("select exists(select 1 from ride_shift_stop where shift_id=? and stop_id=?)",
                Boolean.class,id,stop),"Accommodation is not included in this shift");
            db.update("""
                insert into ride_shift_passenger(shift_id,employee_id,valid_from,valid_until,source,registration_id)
                select ?,employee_id,greatest(valid_from,?),least(valid_until,?),'PICKUP',null from employee_pickup
                where ended_at is null and stop_id=? and valid_from<=? and valid_until>=? on conflict do nothing
                """,id,s.start(),s.end(),stop,s.end(),s.start());
        }
        for (UUID registration : s.registrationIds()) {
            require(db.update("""
                insert into ride_shift_passenger(shift_id,employee_id,valid_from,valid_until,source,registration_id) select ?,employee_id,ride_date,ride_date,'REGISTRATION',id
                from ride_registration r where id=? and ride_date=? and departure=? and exists(
                select 1 from ride_shift_stop a join ride_shift_stop b on a.shift_id=b.shift_id
                where a.shift_id=? and a.stop_id=r.origin_id and b.stop_id=r.destination_id and a.stop_order<b.stop_order)
                """,id,registration,s.start(),s.departure(),id)==1,"Registration does not match this shift");
        }
    }

    public record BatchPassengers(@NotNull LocalDate date,@NotNull Set<UUID> pickupStops,
        @NotNull Set<UUID> registrationIds) {}

    @PostMapping("/shifts/{id}/passengers/batch")
    public void batchPassengers(@PathVariable UUID id,@Valid @RequestBody BatchPassengers batch) {
        var row=db.queryForMap("select * from ride_shift where id=? for update",id);
        LocalDate first=((java.sql.Date)row.get("valid_from")).toLocalDate();
        LocalDate last=((java.sql.Date)row.get("valid_until")).toLocalDate();
        require(!batch.date().isBefore(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))) &&
            !batch.date().isBefore(first) && !batch.date().isAfter(last),"Invalid effective date");
        require(batch.registrationIds().isEmpty() || ("OUTBOUND".equals(row.get("direction")) &&
            !ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")).isBefore(
                batch.date().atTime(15,0).atZone(ZoneId.of("Asia/Ho_Chi_Minh")))), "Dispatch after the registration cutoff");
        insertPassengers(id,new Shift((String)row.get("name"),(UUID)row.get("route_id"),
            (String)row.get("direction"),batch.date(),last,127,
            ((java.sql.Time)row.get("departure")).toLocalTime(),((java.sql.Time)row.get("starts_at")).toLocalTime(),
            ((java.sql.Time)row.get("ends_at")).toLocalTime(),Set.of(),Set.of(),batch.pickupStops(),batch.registrationIds()));
        db.update("update bus set configuration_version=configuration_version+1 where id in (select bus_id from ride_shift_bus where shift_id=?)",id);
    }
    public record FixedMemberChange(@NotNull LocalDate start,@NotEmpty Set<UUID> employeeIds,boolean include) {}

    @PutMapping("/shifts/{id}/fixed-members")
    public void changeFixedMembers(@PathVariable UUID id,@Valid @RequestBody FixedMemberChange change) {
        var dates=db.queryForMap("select valid_from,valid_until from ride_shift where id=? for update",id);
        LocalDate start=change.start(), end=((java.sql.Date)dates.get("valid_until")).toLocalDate();
        require(!start.isBefore(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))) && !start.isAfter(end)
            && !start.isBefore(((java.sql.Date)dates.get("valid_from")).toLocalDate()),"Invalid effective date");
        for (UUID person : change.employeeIds()) {
            db.update("""
                delete from ride_shift_passenger where shift_id=? and employee_id=? and source='FIXED' and valid_from>=?
                """,id,person,start);
            db.update("""
                update ride_shift_passenger set valid_until=? where shift_id=? and employee_id=?
                  and source='FIXED' and valid_until>=?
                """,start.minusDays(1),id,person,start);
            if (change.include()) {
                db.update("insert into ride_shift_passenger(shift_id,employee_id,valid_from,valid_until,source,registration_id) values(?,?,?,?,'FIXED',null)",id,person,start,end);
            }
        }
        db.update("""
            update bus set configuration_version=configuration_version+1 where id in
              (select bus_id from ride_shift_bus where shift_id=? and valid_until>=?)
            """,id,start);
    }

    @GetMapping("/shifts/{id}/passengers")
    public List<Map<String,Object>> members(@PathVariable UUID id,@RequestParam LocalDate date) {
        return db.queryForList("""
            select e.employee_no,e.name,p.source,p.valid_until from ride_shift_passenger p join employee e on e.id=p.employee_id
            where p.revoked_at is null and p.shift_id=? and ? between p.valid_from and p.valid_until order by e.employee_no
            """,id,date);
    }

    public record Fleet(@NotNull LocalDate start,@NotEmpty Set<UUID> busIds) {}

    @PutMapping("/shifts/{id}/buses")
    public void reassign(@PathVariable UUID id,@Valid @RequestBody Fleet fleet) {
        var row=db.queryForMap("select * from ride_shift where id=? for update",id);
        LocalDate start=fleet.start(), end=((java.sql.Date)row.get("valid_until")).toLocalDate();
        require(!start.isBefore(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))) && !start.isAfter(end)
            && !start.isBefore(((java.sql.Date)row.get("valid_from")).toLocalDate()),"Invalid effective date");
        db.update("delete from ride_shift_bus where shift_id=? and valid_from>=?",id,start);
        db.update("update ride_shift_bus set valid_until=? where shift_id=? and valid_until>=?",start.minusDays(1),id,start);
        assignBuses(id,fleet.busIds(),start,end,((java.sql.Time)row.get("starts_at")).toLocalTime(),
            ((java.sql.Time)row.get("ends_at")).toLocalTime(),(int)row.get("weekdays"));
    }

    private static void require(boolean valid,String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}

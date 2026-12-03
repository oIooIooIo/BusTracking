package com.company.bustracking.service;

import com.company.bustracking.api.DeviceApi.PermissionBus;
import com.company.bustracking.domain.Device;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OfflineRosterService {
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private final JdbcTemplate db;
    private final ShiftRosterService dailyRosters;

    public OfflineRosterService(JdbcTemplate db, ShiftRosterService dailyRosters) {
        this.db = db;
        this.dailyRosters = dailyRosters;
    }

    public record Snapshot(long version, PermissionBus bus, String date, boolean scheduled,
            List<Map<String, Object>> shifts, Map<String, Map<String, Object>> employees) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot forDevice(Device device) {
        var bus = device.getBus();
        UUID busId = bus.getId();
        LocalDate today = LocalDate.now(SERVICE_ZONE);
        long version = db.queryForObject("select configuration_version from bus where id=?", Long.class, busId);
        var shifts = db.queryForList("""
            select s.id, s.name, s.route_id, s.departure::text, s.starts_at::text, s.ends_at::text,
              s.direction, b.valid_from::text as assignment_from,
              greatest(b.valid_from,s.valid_from)::text as valid_from,
              least(b.valid_until,s.valid_until,s.superseded_from-1)::text as valid_until
            from ride_shift s join ride_shift_bus b on b.shift_id=s.id
            where b.bus_id=?
              and least(b.valid_until,s.valid_until,s.superseded_from-1)
                >= greatest(b.valid_from,s.valid_from,?)
            order by s.starts_at,s.id,b.valid_from
            """, busId, today);
        var employees = new TreeMap<String, Map<String, Object>>();
        var daily = new LinkedHashMap<Object, List<Map<String, Object>>>();
        for (var shift : dailyRosters.forBus(busId, today).shifts()) {
            var decisions = new ArrayList<Map<String, Object>>();
            @SuppressWarnings("unchecked")
            var cards = (List<Map<String, Object>>) shift.get("cards");
            for (var card : cards) {
                String employeeId = saveEmployee(employees, card);
                decisions.add(Map.of("employee_id", employeeId, "status", card.get("status")));
            }
            decisions.sort(java.util.Comparator.comparing(row -> row.get("employee_id").toString()));
            daily.put(shift.get("id"), decisions);
        }
        var stopsByShift = new LinkedHashMap<Object, List<Map<String, Object>>>();
        for (var shift : shifts) {
            Object id = shift.get("id");
            shift.put("stops", stopsByShift.computeIfAbsent(id, key -> db.queryForList(
                    "select stop_name from ride_shift_stop where shift_id=? order by stop_order", key)));
            var grants = new ArrayList<Map<String, Object>>();
            for (var row : recurringGrants(today, shift)) {
                String employeeId = saveEmployee(employees, row);
                var grant = new LinkedHashMap<String, Object>();
                grant.put("employee_id", employeeId);
                grant.put("valid_from", row.get("valid_from"));
                grant.put("valid_until", row.get("valid_until"));
                grants.add(grant);
            }
            shift.remove("assignment_from");
            shift.put("grants", grants);
            shift.put("daily", daily.getOrDefault(id, List.of()));
        }
        return new Snapshot(version, new PermissionBus(busId, bus.getCode(), bus.getName()),
                today.toString(), true, shifts, employees);
    }

    private List<Map<String, Object>> recurringGrants(LocalDate today, Map<String, Object> shift) {
        // The first known uncovered day after a stay ends caps the existing grant.
        // Overlapping or adjacent stays are merged before that day is calculated.
        return db.queryForList("""
            with limits as (
                select ?::date as today, ?::date as starts, ?::date as ends
            ), passengers as (
                select p.*, e.card_sn,e.card_sn_format,e.id,e.name,e.employee_no,e.department
                from ride_shift_passenger p join employee e on e.id=p.employee_id
                cross join limits l
                where p.shift_id=? and p.revoked_at is null and p.source in ('FIXED','PICKUP')
                  and e.active and p.valid_until>=greatest(l.today,l.starts) and p.valid_from<=l.ends
            ), candidates as (
                select p.*, daterange(greatest(l.today,l.starts,p.valid_from),
                    least(l.ends,p.valid_until)+1) as grant_range,
                    l.today, stays.first_possible_expiry, stays.covered, stays.pickups
                from passengers p cross join limits l
                cross join lateral (
                    select min(case when a.ended_at is null then a.valid_until+1
                                    else a.valid_from end) as first_possible_expiry,
                        coalesce(range_agg(daterange(a.valid_from,a.valid_until,'[]'))
                            filter (where a.ended_at is null), '{}'::datemultirange) as covered,
                        coalesce(range_agg(daterange(a.valid_from,a.valid_until,'[]'))
                            filter (where a.ended_at is null and exists (
                                select 1 from ride_shift_stop rs
                                where rs.shift_id=p.shift_id and rs.stop_id=a.stop_id
                            )), '{}'::datemultirange) as pickups
                    from employee_pickup a where a.employee_id=p.employee_id
                ) stays
            ), ranges as (
                select c.*, datemultirange(c.grant_range) *
                    case when c.source='PICKUP' then c.pickups else datemultirange(c.grant_range) end
                    * datemultirange(daterange(null, expiry.first_uncovered)) as allowed
                from candidates c
                cross join lateral (
                    select min(lower(gap)) as first_uncovered
                    from unnest(datemultirange(daterange(greatest(c.today,c.first_possible_expiry),null))
                        - c.covered) as gaps(gap)
                    where c.first_possible_expiry is not null
                ) expiry
            )
            select r.card_sn,r.card_sn_format,r.id,r.name,r.employee_no,r.department,
              lower(period)::text as valid_from,(upper(period)-1)::text as valid_until
            from ranges r cross join lateral unnest(r.allowed) as periods(period)
            order by r.id,lower(period),upper(period)
            """, today, shift.get("valid_from"), shift.get("valid_until"), shift.get("id"));
    }

    private String saveEmployee(Map<String, Map<String, Object>> employees, Map<String, Object> row) {
        String id = row.get("id").toString();
        employees.computeIfAbsent(id, key -> {
            var fields = new LinkedHashMap<String, Object>();
            for (String field : List.of("id", "card_sn", "card_sn_format", "employee_no", "name", "department")) {
                fields.put(field, row.get(field));
            }
            return fields;
        });
        return id;
    }
}

package com.company.bustracking.service;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ShiftRosterService {
    private final JdbcTemplate db;
    public ShiftRosterService(JdbcTemplate db) { this.db = db; }

    public record Roster(LocalDate date, boolean scheduled, List<Map<String,Object>> shifts) {}

    public Roster forBus(UUID bus) {
        return forBus(bus, LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")));
    }

    Roster forBus(UUID bus, LocalDate date) {
        boolean scheduled = true;
        var shifts = db.queryForList("""
            select s.id, s.name, s.route_id, s.direction, s.departure::text, s.starts_at::text, s.ends_at::text
            from ride_shift s join ride_shift_bus b on b.shift_id=s.id
            where b.bus_id=? and ? between b.valid_from and b.valid_until and ? between s.valid_from and s.valid_until
              and (s.superseded_from is null or ? < s.superseded_from)
              order by starts_at
            """,bus,date,date,date);
        for (var shift : shifts) {
            shift.put("stops",db.queryForList("select stop_id,stop_name,stop_order from ride_shift_stop where shift_id=? order by stop_order",shift.get("id")));
            // Send eligible candidates as well as assigned passengers so offline scans can
            // distinguish an unregistered/mismatched ride from an unknown card.
            // Active status and current accommodation are rechecked when building each snapshot.
            var cards = db.queryForList("""
                select e.card_sn,e.card_sn_format,e.id,e.name,e.employee_no,e.department,
                  case when p.employee_id is not null and (p.source<>'REGISTRATION' or
                    (r.departure=s.departure and exists(select 1 from ride_shift_stop origin join ride_shift_stop destination
                       on origin.shift_id=destination.shift_id where origin.shift_id=s.id
                         and origin.stop_id=r.origin_id and destination.stop_id=r.destination_id
                         and origin.stop_order<destination.stop_order))) then 'MATCH'
                       when s.direction='INBOUND' then 'NOT_ASSIGNED'
                       when (now() at time zone 'Asia/Ho_Chi_Minh')::time < time '15:00' then 'PENDING'
                       when r.id is null then 'UNREGISTERED'
                       when r.departure=s.departure and exists(select 1 from ride_shift_stop a join ride_shift_stop z
                         on a.shift_id=z.shift_id where a.shift_id=s.id and a.stop_id=r.origin_id
                         and z.stop_id=r.destination_id and a.stop_order<z.stop_order) then 'NOT_ASSIGNED'
                       else 'MISMATCH' end as status
                from ride_shift s cross join employee e
                left join ride_shift_passenger p on p.shift_id=s.id and p.revoked_at is null and p.employee_id=e.id and ? between p.valid_from and p.valid_until
                  and (p.source<>'PICKUP' or exists(select 1 from employee_pickup current_pickup
                    join ride_shift_stop current_stop on current_stop.stop_id=current_pickup.stop_id
                    where current_pickup.employee_id=e.id and current_stop.shift_id=s.id
                      and current_pickup.ended_at is null
                      and (now() at time zone 'Asia/Ho_Chi_Minh')::date between current_pickup.valid_from and current_pickup.valid_until))
                left join ride_registration r on r.employee_id=e.id and r.ride_date=?
                where s.id=? and e.active
                  and not (exists(select 1 from employee_pickup expired where expired.employee_id=e.id
                    and expired.valid_from <= ? and (expired.valid_until < ? or expired.ended_at is not null))
                    and not exists(select 1 from employee_pickup current_stay where current_stay.employee_id=e.id
                      and current_stay.ended_at is null and ? between current_stay.valid_from and current_stay.valid_until))
                  and (p.employee_id is not null or exists(
                  select 1 from ride_shift_passenger other_p join ride_shift other_s on other_s.id=other_p.shift_id
                    where (other_s.route_id=s.route_id or
                      array(select stop_id from ride_shift_stop where shift_id=other_s.id order by stop_order)=
                      array(select stop_id from ride_shift_stop where shift_id=s.id order by stop_order))
                      and other_p.employee_id=e.id and other_p.revoked_at is null
                      and ? between other_p.valid_from and other_p.valid_until
                      and ? between other_s.valid_from and other_s.valid_until)
                  or exists(select 1 from employee_pickup ep join ride_shift_stop rs on rs.stop_id=ep.stop_id
                    where ep.ended_at is null and rs.shift_id=s.id and ep.employee_id=e.id and ? between ep.valid_from and ep.valid_until))
                """,date,date,shift.get("id"),date,date,date,date,date,date);
            shift.put("cards",cards);
        }
        return new Roster(date,scheduled,shifts);
    }
}

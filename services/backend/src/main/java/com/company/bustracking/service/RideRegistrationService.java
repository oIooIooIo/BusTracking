package com.company.bustracking.service;

import java.time.*;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RideRegistrationService {
    private final JdbcTemplate db;
    public RideRegistrationService(JdbcTemplate db) { this.db = db; }

    @Transactional
    public UUID register(UUID employeeId, LocalDate date, UUID origin, UUID destination, LocalTime departure, String project) {
        var now=ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        if (!date.equals(now.toLocalDate()) || !now.toLocalTime().isBefore(LocalTime.of(15,0))) throw new IllegalArgumentException(
            "Registration is open for today until 15:00");
        var ids = db.queryForList("""
            insert into ride_registration(id,employee_id,ride_date,employee_no,employee_name,department,
              project,origin_id,destination_id,origin_name,destination_name,departure)
            select ?,e.id,?,e.employee_no,e.name,e.department,?,a.id,z.id,a.name,z.name,t.departure
            from employee e,stop a,stop z,departure_option t where e.id=? and e.active and a.id=? and a.active
              and z.id=? and z.active  and t.departure=? and t.active
            on conflict(ride_date,employee_id) do update set project=excluded.project,origin_id=excluded.origin_id,
              destination_id=excluded.destination_id,origin_name=excluded.origin_name,destination_name=excluded.destination_name,
              departure=excluded.departure,updated_at=now()
            returning id
            """,UUID.class,UUID.randomUUID(),date,project.trim(),employeeId,origin,destination,departure);
        if (ids.isEmpty()) throw new IllegalArgumentException("Invalid registration details");
        return ids.get(0);
    }

}

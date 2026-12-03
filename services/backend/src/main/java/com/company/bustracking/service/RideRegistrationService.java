package com.company.bustracking.service;

import java.time.*;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RideRegistrationService {
    private static final ZoneId REGISTRATION_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final LocalTime REGISTRATION_CUTOFF = LocalTime.of(15, 0);

    private final JdbcTemplate db;
    private final boolean enforceCutoff;

    public RideRegistrationService(JdbcTemplate db, @Value("${APP_ENV:}") String appEnvironment) {
        this.db = db;
        this.enforceCutoff = !"local".equals(appEnvironment);
    }

    public record RegistrationStop(UUID id, String code, String name) {}

    public record RegistrationOptions(List<RegistrationStop> stops, List<String> departures) {}

    @Transactional(readOnly = true)
    public RegistrationOptions options() {
        var stops = db.query("""
                select id, code, name from stop where active order by code, id
                """, (rs, row) -> new RegistrationStop(
                rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name")));
        var departures = db.queryForList("""
                select departure::text from departure_option where active order by departure_option.departure
                """, String.class);
        return new RegistrationOptions(stops, departures);
    }

    @Transactional
    public UUID register(UUID employeeId, LocalDate date, UUID origin, UUID destination, LocalTime departure, String project) {
        return saveRegistration(employeeId, null, date, origin, destination, departure, project);
    }

    @Transactional
    public UUID registerByEmployeeNumber(
            String employeeNumber, LocalDate date, UUID origin, UUID destination, LocalTime departure, String project) {
        return saveRegistration(null, employeeNumber.trim(), date, origin, destination, departure, project);
    }

    private UUID saveRegistration(
            UUID employeeId, String employeeNumber, LocalDate date, UUID origin, UUID destination,
            LocalTime departure, String project) {
        var now = ZonedDateTime.now(REGISTRATION_ZONE);
        if (!date.equals(now.toLocalDate())) {
            throw new IllegalArgumentException("Registration is only open for today");
        }
        if (enforceCutoff && !now.toLocalTime().isBefore(REGISTRATION_CUTOFF)) {
            throw new IllegalArgumentException("Registration is open for today until 15:00");
        }
        var ids = db.queryForList("""
            insert into ride_registration(id,employee_id,ride_date,employee_no,employee_name,department,
              project,origin_id,destination_id,origin_name,destination_name,departure)
            select ?,e.id,?,e.employee_no,e.name,e.department,?,a.id,z.id,a.name,z.name,t.departure
            from employee e,stop a,stop z,departure_option t
            where (e.id=? or e.employee_no=?) and e.active and a.id=? and a.active
              and z.id=? and z.active and t.departure=? and t.active
            on conflict(ride_date,employee_id) do update set project=excluded.project,origin_id=excluded.origin_id,
              destination_id=excluded.destination_id,origin_name=excluded.origin_name,destination_name=excluded.destination_name,
              departure=excluded.departure,updated_at=now()
            returning id
            """, UUID.class, UUID.randomUUID(), date, project.trim(), employeeId, employeeNumber,
                origin, destination, departure);
        if (ids.isEmpty()) throw new IllegalArgumentException("Invalid registration details");
        return ids.get(0);
    }

}

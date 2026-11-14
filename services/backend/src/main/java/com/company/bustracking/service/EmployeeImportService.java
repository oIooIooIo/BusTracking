package com.company.bustracking.service;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeImportService {
    private final JdbcTemplate db;
    private final EmployeeExcelReader reader;

    public EmployeeImportService(JdbcTemplate db, EmployeeExcelReader reader) {
        this.db = db;
        this.reader = reader;
    }

    public record Result(int total, int created, int updated, int unchanged, boolean preview) {}
    private record Existing(UUID id, String number, String name, String department, String card, boolean active, String format) {}
    private record Change(EmployeeExcelReader.Entry row, Existing existing, boolean active) {}

    @Transactional(timeout = 120)
    public Result importWorkbook(byte[] bytes, EmployeeExcelReader.Mapping mapping, boolean preview) {
        var rows = reader.read(bytes, mapping);
        // Also serializes against ordinary admin INSERT/UPDATE, across backend replicas.
        db.execute("SET LOCAL lock_timeout = '5s'");
        db.execute("LOCK TABLE employee IN SHARE ROW EXCLUSIVE MODE");
        List<Existing> employees = db.query("select id,employee_no,name,department,card_sn,active,card_sn_format from employee",
                (rs, index) -> new Existing(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getBoolean(6),rs.getString(7)));
        Map<String, Existing> byNumber = new HashMap<>(), byCard = new HashMap<>();
        for (Existing employee : employees) {
            if (byNumber.putIfAbsent(EmployeeExcelReader.key(employee.number()), employee) != null
                    || byCard.putIfAbsent(CardSerial.identity(employee.card(),employee.format()), employee) != null)
                throw new IllegalArgumentException("Existing employee data contains case-insensitive identity duplicates");
        }
        List<Change> changes = new ArrayList<>();
        int created = 0, updated = 0;
        for (var row : rows) {
            Existing existing = byNumber.get(EmployeeExcelReader.key(row.employeeNo()));
            Existing cardOwner = byCard.get(CardSerial.identity(row.cardSn(),"DECIMAL"));
            if (cardOwner != null && (existing == null || !cardOwner.id().equals(existing.id())))
                throw EmployeeExcelReader.invalid(row.row(), "Card belongs to another employee; manual reconciliation required");
            boolean active = row.active() != null ? row.active()
                    : existing == null ? mapping.newEmployeeActive() : existing.active();
            if (existing == null) created++;
            else if (existing.number().equals(row.employeeNo()) && existing.name().equals(row.name())
                    && existing.department().equals(row.department()) && existing.card().equals(row.cardSn())
                    && existing.active() == active && "DECIMAL".equals(existing.format())) continue;
            else updated++;
            changes.add(new Change(row, existing, active));
        }
        if (!preview) {
            for (Change change : changes) {
                var row = change.row();
                if (change.existing() == null) {
                    db.update("""
                        insert into employee(id,employee_no,name,department,card_sn,active,card_sn_format)
                        values (?,?,?,?,?,?,'DECIMAL')
                        """, UUID.randomUUID(), row.employeeNo(), row.name(), row.department(), row.cardSn(), change.active());
                } else {
                    db.update("""
                        update employee set employee_no=?,name=?,department=?,card_sn=?,active=?,card_sn_format='DECIMAL',updated_at=now()
                        where id=?
                        """, row.employeeNo(), row.name(), row.department(), row.cardSn(), change.active(), change.existing().id());
                }
            }
            if (!changes.isEmpty()) {
                // Current dispatch rosters include employee/card snapshots in device configuration.
                db.update("update bus set configuration_version=configuration_version+1, permission_version=permission_version+1, updated_at=now()");
            }
        }
        return new Result(rows.size(), created, updated, rows.size() - created - updated, preview);
    }
}

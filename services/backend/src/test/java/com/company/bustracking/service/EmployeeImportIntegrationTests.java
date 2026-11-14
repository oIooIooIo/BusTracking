package com.company.bustracking.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class EmployeeImportIntegrationTests {
    @Autowired EmployeeImportService importer;
    @Autowired JdbcTemplate db;
    private final EmployeeExcelReader.Mapping mapping = new EmployeeExcelReader.Mapping(
            "Employees", 1, "Number", "Name", "Department", "Card", null, null, null, true);

    @Test void previewDoesNotWriteAndRepeatedImportIsIdempotent() throws Exception {
        String number = UUID.randomUUID().toString(), card = decimalCard();
        byte[] file = EmployeeExcelReaderTests.workbook(new Object[]{"Number", "Name", "Department", "Card"},
                new Object[]{number, "Nguyễn", "SEC", card});
        assertEquals(1, importer.importWorkbook(file, mapping, true).created());
        assertEquals(0, db.queryForObject("select count(*) from employee where employee_no=?", Integer.class, number));
        assertEquals(1, importer.importWorkbook(file, mapping, false).created());
        var id = db.queryForObject("select id from employee where employee_no=?", UUID.class, number);
        assertEquals(1, importer.importWorkbook(file, mapping, false).unchanged());
        assertEquals(id, db.queryForObject("select id from employee where employee_no=?", UUID.class, number));
    }

    @Test void updatesCardAndPreservesDisabledStatusAndAbsentEmployees() throws Exception {
        UUID id = UUID.randomUUID(), absent = UUID.randomUUID(), bus = UUID.randomUUID();
        String card = decimalCard();
        db.update("insert into employee(id,employee_no,name,card_sn,active) values (?,?,?, ?,false)", id, id.toString(), "Before", id.toString());
        db.update("insert into employee(id,employee_no,name,card_sn) values (?,?,?,?)", absent, absent.toString(), "Absent", absent.toString());
        db.update("insert into bus(id,code,name) values (?,?,?)", bus, bus.toString(), "Test bus");
        long version = db.queryForObject("select configuration_version from bus where id=?", Long.class, bus);
        byte[] file = EmployeeExcelReaderTests.workbook(new Object[]{"Number", "Name", "Department", "Card"},
                new Object[]{id.toString(), "After", "SEC", card});
        assertEquals(1, importer.importWorkbook(file, mapping, false).updated());
        assertEquals(card, db.queryForObject("select card_sn from employee where id=?", String.class, id));
        assertFalse(db.queryForObject("select active from employee where id=?", Boolean.class, id));
        assertTrue(db.queryForObject("select active from employee where id=?", Boolean.class, absent));
        assertEquals(version + 1, db.queryForObject("select configuration_version from bus where id=?", Long.class, bus));
    }

    @Test void lateCardConflictDoesNotWriteEarlierRows() throws Exception {
        UUID owner = UUID.randomUUID();
        String first = UUID.randomUUID().toString();
        String decimalCardOwner=decimalCard();
        db.update("insert into employee(id,employee_no,name,card_sn) values (?,?,?,?)", owner, owner.toString(), "Owner", decimalCardOwner);
        db.update("update employee set card_sn_format='DECIMAL' where id=?",owner);
        byte[] file = EmployeeExcelReaderTests.workbook(new Object[]{"Number", "Name", "Department", "Card"},
                new Object[]{first, "First", "SEC", decimalCard()},
                new Object[]{UUID.randomUUID().toString(), "Conflict", "SEC", decimalCardOwner});
        assertThrows(IllegalArgumentException.class, () -> importer.importWorkbook(file, mapping, false));
        assertEquals(0, db.queryForObject("select count(*) from employee where employee_no=?", Integer.class, first));
    }
    private static String decimalCard() {
        return new java.math.BigInteger(java.util.UUID.randomUUID().toString().replace("-",""),16)
            .and(new java.math.BigInteger("FFFFFFFFFF",16)).toString();
    }

    @Test void decimalCardCannotTakeAnotherEmployeesHexCard() throws Exception {
        UUID owner=UUID.randomUUID();
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",owner,owner.toString(),"Owner","B269EF4D");
        byte[] file=EmployeeExcelReaderTests.workbook(new Object[]{"Number","Name","Department","Card"},
            new Object[]{UUID.randomUUID().toString(),"Other","SEC","1307535794"});
        assertThrows(IllegalArgumentException.class,()->importer.importWorkbook(file,mapping,false));
    }}

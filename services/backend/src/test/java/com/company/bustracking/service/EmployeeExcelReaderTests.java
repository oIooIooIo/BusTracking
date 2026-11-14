package com.company.bustracking.service;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class EmployeeExcelReaderTests {
    private final EmployeeExcelReader reader = new EmployeeExcelReader();
    private final EmployeeExcelReader.Mapping mapping = new EmployeeExcelReader.Mapping(
            "Employees", 1, "Number", "Name", "Department", "Card", null, null, null, true);

    static byte[] workbook(Object[]... rows) throws IOException {
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Employees");
            for (int i = 0; i < rows.length; i++) {
                var row = sheet.createRow(i);
                for (int j = 0; j < rows[i].length; j++) {
                    var cell = row.createCell(j);
                    if (rows[i][j] instanceof Number number) cell.setCellValue(number.doubleValue());
                    else cell.setCellValue((String) rows[i][j]);
                }
            }
            book.write(out);
            return out.toByteArray();
        }
    }

    @Test void resolvesReorderedHeadersAndPreservesSerialAndVietnameseName() throws Exception {
        var rows = reader.read(workbook(new Object[]{"Card", "Department", "Name", "Number"},
                new Object[]{"1307535794", "SEC", "Nguyễn Thị Thuỷ", "00123"}), mapping);
        assertEquals("00123", rows.getFirst().employeeNo());
        assertEquals("1307535794", rows.getFirst().cardSn());
        assertEquals("Nguyễn Thị Thuỷ", rows.getFirst().name());
        assertNull(rows.getFirst().active());
    }

    @Test void rejectsCaseInsensitiveDuplicateCardsBeforeImport() throws Exception {
        byte[] file = workbook(new Object[]{"Number", "Name", "Department", "Card"},
                new Object[]{"1", "A", "SEC", "0001"}, new Object[]{"2", "B", "SEC", "1"});
        assertTrue(assertThrows(IllegalArgumentException.class, () -> reader.read(file, mapping)).getMessage().contains("row 3"));
    }

    @Test void acceptsExactNumericDecimalSerial() throws Exception {
        byte[] file = workbook(new Object[]{"Number", "Name", "Department", "Card"}, new Object[]{"1", "A", "SEC", 123456});
        assertEquals("123456",reader.read(file,mapping).getFirst().cardSn());
    }

    @Test void rejectsMissingOrDuplicateHeadersAndEmptyFile() throws Exception {
        byte[] missing = workbook(new Object[]{"Number", "Name", "Department"});
        byte[] duplicate = workbook(new Object[]{"Number", "Name", "Department", "Card", "Card"});
        byte[] empty = workbook(new Object[]{"Number", "Name", "Department", "Card"});
        for (byte[] file : new byte[][]{missing, duplicate, empty})
            assertThrows(IllegalArgumentException.class, () -> reader.read(file, mapping));
    }

    @Test void requiresExplicitEmploymentStatusValues() throws Exception {
        var withStatus = new EmployeeExcelReader.Mapping("Employees", 1, "Number", "Name", "Department", "Card", "Status", "Y", "N", true);
        byte[] valid = workbook(new Object[]{"Number", "Name", "Department", "Card", "Status"}, new Object[]{"1", "A", "SEC", "0001", "N"});
        assertEquals(false, reader.read(valid, withStatus).getFirst().active());
        byte[] invalid = workbook(new Object[]{"Number", "Name", "Department", "Card", "Status"}, new Object[]{"1", "A", "SEC", "0001", "UNKNOWN"});
        assertThrows(IllegalArgumentException.class, () -> reader.read(invalid, withStatus));
    }

    @Test void rejectsFormulasInsteadOfTrustingCachedResults() throws Exception {
        byte[] file;
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Employees");
            var header = sheet.createRow(0);
            String[] names = {"Number", "Name", "Department", "Card"};
            for (int i = 0; i < names.length; i++) header.createCell(i).setCellValue(names[i]);
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("1"); row.createCell(1).setCellValue("A");
            row.createCell(2).setCellValue("SEC"); row.createCell(3).setCellFormula("1+1");
            book.write(out); file = out.toByteArray();
        }
        assertThrows(IllegalArgumentException.class, () -> reader.read(file, mapping));
    }
    @Test void rejectsNonDecimalOrUnsafeNumericCardValues() throws Exception {
        for(Object value: new Object[]{"B269EF4D","-1","1E8",1.5,1e16}) {
            byte[] file=workbook(new Object[]{"Number","Name","Department","Card"},
                new Object[]{"1","A","SEC",value});
            assertThrows(IllegalArgumentException.class,()->reader.read(file,mapping));
        }
    }}

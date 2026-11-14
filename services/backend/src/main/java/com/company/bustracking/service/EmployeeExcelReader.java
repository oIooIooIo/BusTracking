package com.company.bustracking.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.springframework.stereotype.Component;

/** Explicit source mapping: never guess which SEC column contains the NFC serial. */
@Component
public class EmployeeExcelReader {
    public static final int MAX_BYTES = 20 * 1024 * 1024;
    public static final int MAX_ROWS = 100_000;

    public record Mapping(String sheet, int headerRow, String employeeNo, String name,
                          String department, String cardSn, String active,
                          String activeValue, String inactiveValue, Boolean newEmployeeActive) {
        public Mapping {
            if (newEmployeeActive == null) newEmployeeActive = true;
        }
    }
    public record Entry(int row, String employeeNo, String name, String department,
                        String cardSn, Boolean active) {}

    public List<Entry> read(byte[] bytes, Mapping mapping) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
            throw new IllegalArgumentException("Excel file must be between 1 byte and 20 MiB");
        if (mapping == null || mapping.sheet() == null || mapping.headerRow() < 1)
            throw new IllegalArgumentException("Sheet name and one-based header row are required");
        List<String> required = new ArrayList<>();
        for (String value : new String[]{mapping.employeeNo(), mapping.name(), mapping.department(), mapping.cardSn()}) {
            if (value == null || value.isBlank()) throw new IllegalArgumentException("All four employee column names are required");
            required.add(value.trim());
        }
        boolean hasActive = mapping.active() != null && !mapping.active().isBlank();
        if (hasActive) {
            required.add(mapping.active().trim());
            if (mapping.activeValue() == null || mapping.inactiveValue() == null
                    || mapping.activeValue().isBlank() || mapping.inactiveValue().isBlank()
                    || mapping.activeValue().trim().equalsIgnoreCase(mapping.inactiveValue().trim()))
                throw new IllegalArgumentException("Distinct nonblank active/inactive values are required");
        }
        if (new HashSet<>(required).size() != required.size())
            throw new IllegalArgumentException("Mapped columns must be distinct");
        try (Workbook book = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sheet = book.getSheet(mapping.sheet());
            if (sheet == null) throw new IllegalArgumentException("Configured sheet was not found");
            Row header = sheet.getRow(mapping.headerRow() - 1);
            if (header == null) throw new IllegalArgumentException("Header row is missing");
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            Map<String, Integer> columns = new HashMap<>();
            for (Cell cell : header) {
                String label = formatter.formatCellValue(cell).trim();
                if (required.contains(label) && columns.putIfAbsent(label, cell.getColumnIndex()) != null)
                    throw new IllegalArgumentException("Duplicate mapped header: " + label);
            }
            for (String name : required) if (!columns.containsKey(name))
                throw new IllegalArgumentException("Missing Excel header: " + name);
            if (sheet.getLastRowNum() - mapping.headerRow() + 1 > MAX_ROWS)
                throw new IllegalArgumentException("Excel exceeds 100000 data rows");
            List<Entry> entries = new ArrayList<>();
            Set<String> numbers = new HashSet<>(), cards = new HashSet<>();
            for (int i = mapping.headerRow(); i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;
                List<String> values = new ArrayList<>();
                for (String name : required) {
                    Cell cell = row.getCell(columns.get(name));
                    if (cell != null && (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR))
                        throw invalid(i + 1, "Formulas and error cells are not accepted in employee columns");
                    if (cell != null && cell.getCellType()==CellType.NUMERIC &&
                        (name.equals(required.get(0)) || name.equals(required.get(3)))) {
                        double number=cell.getNumericCellValue();
                        if(!Double.isFinite(number) || number<0 || number!=Math.rint(number) || number>=1e15)
                            throw invalid(i+1,"Store large or non-integral identifiers as exact Excel text");
                        values.add(java.math.BigDecimal.valueOf(number).toBigIntegerExact().toString());
                    } else {
                        values.add(formatter.formatCellValue(cell).trim());
                    }
                }
                if (values.stream().allMatch(String::isBlank)) continue;
                for (int j = 0; j < 4; j++) {
                    if (values.get(j).isBlank() || values.get(j).length() > (j == 0 ? 50 : j == 2 ? 255 : 100))
                        throw invalid(i + 1, "Missing or overlong value in " + required.get(j));
                }
                try { values.set(3,CardSerial.decimal(values.get(3))); }
                catch(IllegalArgumentException error){throw invalid(i+1,error.getMessage());}
                if (!numbers.add(key(values.get(0)))) throw invalid(i + 1, "Duplicate employee number");
                if (!cards.add(key(values.get(3)))) throw invalid(i + 1, "Duplicate card serial");
                Boolean active = null;
                if (hasActive) {
                    String value = values.get(4);
                    if (value.equalsIgnoreCase(mapping.activeValue().trim())) active = true;
                    else if (value.equalsIgnoreCase(mapping.inactiveValue().trim())) active = false;
                    else throw invalid(i + 1, "Unrecognized employment status");
                }
                entries.add(new Entry(i + 1, values.get(0), values.get(1), values.get(2), values.get(3), active));
            }
            if (entries.isEmpty()) throw new IllegalArgumentException("Excel contains no employees");
            return List.copyOf(entries);
        } catch (IOException exception) {
            throw new IllegalArgumentException("Unable to read Excel workbook", exception);
        }
    }

    static String key(String value) { return value.toLowerCase(Locale.ROOT); }
    static IllegalArgumentException invalid(int row, String message) {
        return new IllegalArgumentException("Excel row " + row + ": " + message);
    }
}

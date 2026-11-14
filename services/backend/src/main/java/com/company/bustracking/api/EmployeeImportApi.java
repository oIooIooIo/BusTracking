package com.company.bustracking.api;

import java.io.IOException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import com.company.bustracking.service.EmployeeExcelReader;
import com.company.bustracking.service.EmployeeImportService;

@RestController
@RequestMapping("/api/admin/v1/employees/import")
public class EmployeeImportApi {
    private final EmployeeImportService service;
    public EmployeeImportApi(EmployeeImportService service) { this.service = service; }

    @PostMapping(consumes = "multipart/form-data")
    public EmployeeImportService.Result upload(@RequestPart("file") MultipartFile file,
            @RequestPart("mapping") EmployeeExcelReader.Mapping mapping,
            @RequestParam(defaultValue = "true") boolean preview) throws IOException {
        if (file.isEmpty() || file.getSize() > EmployeeExcelReader.MAX_BYTES)
            throw new IllegalArgumentException("Excel file must be between 1 byte and 20 MiB");
        return service.importWorkbook(file.getBytes(), mapping, preview);
    }
}

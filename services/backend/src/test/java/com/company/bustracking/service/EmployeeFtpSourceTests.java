package com.company.bustracking.service;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.apache.commons.net.ftp.FTPFile;
import org.junit.jupiter.api.Test;

class EmployeeFtpSourceTests {
    private final Instant now = Instant.parse("2026-11-12T00:00:00Z");
    private final EmployeeFtpSource.Settings settings = new EmployeeFtpSource.Settings("test",
            EmployeeFtpSource.Protocol.FTP, "example.invalid", 21, "test", "secret", "/sec",
            "employees-.*\\.xlsx", Duration.ofMinutes(5), Duration.ofDays(2));

    private FTPFile file(String name, Duration age) {
        FTPFile file = new FTPFile();
        file.setName(name); file.setType(FTPFile.FILE_TYPE); file.setSize(100);
        file.setTimestamp(GregorianCalendar.from(now.minus(age).atZone(ZoneOffset.UTC)));
        return file;
    }

    @Test void selectsNewestMatchingFileAndIgnoresOtherWorkbooks() throws Exception {
        FTPFile expected = file("employees-today.xlsx", Duration.ofMinutes(10));
        assertSame(expected, EmployeeFtpSource.selectLatest(new FTPFile[]{file("unrelated.xlsx", Duration.ZERO),
                file("employees-yesterday.xlsx", Duration.ofDays(1)), expected}, settings, now));
    }
    @Test void doesNotFallBackWhenNewestUploadIsNotReady() {
        assertThrows(IOException.class, () -> EmployeeFtpSource.selectLatest(new FTPFile[]{
                file("employees-today.xlsx", Duration.ofSeconds(10)), file("employees-yesterday.xlsx", Duration.ofDays(1))}, settings, now));
    }
    @Test void rejectsStaleFutureAmbiguousAndMissingFiles() {
        for (FTPFile[] files : List.of(new FTPFile[0],
                new FTPFile[]{file("employees-old.xlsx", Duration.ofDays(3))},
                new FTPFile[]{file("employees-future.xlsx", Duration.ofMinutes(-1))},
                new FTPFile[]{file("employees-a.xlsx", Duration.ofMinutes(10)), file("employees-b.xlsx", Duration.ofMinutes(10))}))
            assertThrows(IOException.class, () -> EmployeeFtpSource.selectLatest(files, settings, now));
    }
    @Test void doesNotExposePasswordInSettingsRepresentation() {
        assertFalse(settings.toString().contains("secret"));
    }
}

package com.company.bustracking.service;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.*;
import java.util.concurrent.ScheduledFuture;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

/** No startup registration until owner-approved environment settings are supplied. */
@Component
public class EmployeeSyncSchedule {
    private final EmployeeFtpSyncService sync;
    private ThreadPoolTaskScheduler scheduler;
    private ScheduledFuture<?> daily;

    public EmployeeSyncSchedule(EmployeeFtpSyncService sync) { this.sync = sync; }

    public synchronized void start(EmployeeFtpSource.Settings settings, EmployeeExcelReader.Mapping mapping,
            LocalTime time, ZoneId zone) {
        if (settings == null || mapping == null || time == null || zone == null)
            throw new IllegalArgumentException("Complete FTP, mapping and schedule settings are required");
        if (scheduler != null) throw new IllegalStateException("Employee sync schedule is already registered");
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("employee-sync-");
        scheduler.initialize();
        daily = scheduler.schedule(() -> {
            try { sync.sync(settings, mapping); }
            catch (IOException | RuntimeException ignored) { /* sync persists and logs its outcome */ }
        }, new CronTrigger(time.getSecond() + " " + time.getMinute() + " " + time.getHour() + " * * *", zone));
    }

    @PreDestroy
    public synchronized void stop() {
        if (daily != null) daily.cancel(false);
        if (scheduler != null) scheduler.shutdown();
        daily = null;
        scheduler = null;
    }
}

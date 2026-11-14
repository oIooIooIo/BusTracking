package com.company.bustracking.service;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@EnableScheduling
public class AccommodationExpiryService {
    private final JdbcTemplate db;

    public AccommodationExpiryService(JdbcTemplate db) {
        this.db = db;
    }

    // Startup catches expirations missed while offline; the database operation is repeatable.
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 1 0 * * *", zone = "Asia/Ho_Chi_Minh")
    @Transactional
    public void expirePassengers() {
        db.queryForObject("select expire_accommodation_passengers()", Integer.class);
    }
}

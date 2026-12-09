package com.miniride.server;

import com.miniride.server.repository.DriverRepository;
import com.miniride.server.repository.RiderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Logs the seed data on startup, so you can see the DB layer works (Step 3 check). */
@Component
@Order(2)
class StartupReport implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupReport.class);

    private final RiderRepository riders;
    private final DriverRepository drivers;

    StartupReport(RiderRepository riders, DriverRepository drivers) {
        this.riders = riders;
        this.drivers = drivers;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("DB ready: {} riders, {} drivers", riders.count(), drivers.count());
        drivers.findAll().forEach(d ->
            log.info("  {} {} [{} {}] rating={} status={}",
                d.getId(), d.getName(), d.getVehicleType(), d.getVehicleNumber(), d.getRating(), d.getStatus()));
    }
}

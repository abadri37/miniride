package com.miniride.server.live;

import com.miniride.server.domain.Driver;
import com.miniride.server.repository.DriverRepository;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * STEP 4 ONLY: pretends the 6 seeded drivers are online at fixed spots in Chennai,
 * so RequestRide has someone to match. Turned off in Step 5, when the driver
 * simulator sends real positions over DriverSession.
 *
 * On every server start it also resets those drivers to AVAILABLE in the DB,
 * so you can book again after a restart.
 */
@Component
@Order(1)
@ConditionalOnProperty(name = "miniride.fake-drivers.enabled", havingValue = "true")
public class FakeDriverSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FakeDriverSeeder.class);

    /** driverId -> {lat, lng} */
    private static final Map<String, double[]> POSITIONS = Map.of(
            "driver-1", new double[] {13.0850, 80.2101},   // Anna Nagar      (CAR)
            "driver-2", new double[] {13.0418, 80.2341},   // T. Nagar        (CAR)
            "driver-3", new double[] {13.0732, 80.2609},   // Egmore          (AUTO)
            "driver-4", new double[] {13.0368, 80.2676},   // Mylapore        (AUTO)
            "driver-5", new double[] {13.0067, 80.2206},   // Guindy          (BIKE)
            "driver-6", new double[] {13.0012, 80.2565});  // Adyar           (BIKE)

    private final DriverRepository drivers;
    private final LiveDriverRegistry registry;

    public FakeDriverSeeder(DriverRepository drivers, LiveDriverRegistry registry) {
        this.drivers = drivers;
        this.registry = registry;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        for (Driver driver : drivers.findAllById(POSITIONS.keySet())) {
            driver.goOnline();                       // DB: status = AVAILABLE
            publish(driver.getId(), driver);         // memory: position
        }
        log.info("Fake drivers online: {} (miniride.fake-drivers.enabled=true)", registry.size());
    }

    /** Fake drivers don't send pings, so keep their timestamps fresh or matching would skip them as stale. */
    @Scheduled(fixedRate = 10_000, initialDelay = 10_000)
    public void refresh() {
        POSITIONS.keySet().forEach(id -> registry.get(id).ifPresent(s ->
                registry.update(new LiveDriverState(s.driverId(), s.vehicleType(), s.lat(), s.lng(),
                        0, 0, Instant.now()))));
    }

    private void publish(String id, Driver driver) {
        double[] p = POSITIONS.get(id);
        registry.update(new LiveDriverState(id, driver.getVehicleType(), p[0], p[1], 0, 0, Instant.now()));
    }
}

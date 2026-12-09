package com.miniride.server.ride;

import com.miniride.server.domain.Driver;
import com.miniride.server.domain.DriverStatus;
import com.miniride.server.repository.DriverRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable side of a driver going online/offline (the DB status column). */
@Service
public class DriverPresenceService {

    private final DriverRepository drivers;

    public DriverPresenceService(DriverRepository drivers) {
        this.drivers = drivers;
    }

    /** OFFLINE -> AVAILABLE. A driver reconnecting mid-trip stays ON_TRIP. */
    @Transactional
    public Driver goOnline(String driverId) {
        Driver driver = drivers.findById(driverId).orElseThrow(() -> new DriverNotFoundException(driverId));
        if (driver.getStatus() == DriverStatus.OFFLINE) {
            driver.goOnline();
        }
        return driver;
    }

    /** AVAILABLE -> OFFLINE. A driver ON_TRIP keeps the trip (they may reconnect). */
    @Transactional
    public void goOffline(String driverId) {
        drivers.findById(driverId).filter(Driver::isAvailable).ifPresent(Driver::goOffline);
    }
}

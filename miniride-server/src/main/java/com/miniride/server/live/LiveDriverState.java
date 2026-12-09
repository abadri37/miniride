package com.miniride.server.live;

import com.miniride.server.domain.VehicleType;
import java.time.Instant;

/**
 * The latest known position of one online driver. Lives only in memory.
 * Replaced (not appended) on every location ping: we keep one entry per driver.
 */
public record LiveDriverState(
        String driverId,
        VehicleType vehicleType,
        double lat,
        double lng,
        double headingDegrees,
        double speedKmph,
        Instant updatedAt) {
}

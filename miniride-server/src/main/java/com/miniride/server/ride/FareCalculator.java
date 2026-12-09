package com.miniride.server.ride;

import com.miniride.server.domain.VehicleType;
import org.springframework.stereotype.Component;

/** Simple fare rules, in paise (1 rupee = 100 paise). Integer money, never double. */
@Component
public class FareCalculator {

    /** Average city speed used for ETA estimates. */
    private static final double AVG_CITY_SPEED_KMPH = 20.0;

    public long estimateFarePaise(VehicleType type, double distanceKm) {
        long base = switch (type) {
            case BIKE -> 20_00;   // Rs 20
            case AUTO -> 30_00;   // Rs 30
            case CAR  -> 50_00;   // Rs 50
        };
        long perKm = switch (type) {
            case BIKE -> 8_00;    // Rs 8 / km
            case AUTO -> 12_00;   // Rs 12 / km
            case CAR  -> 18_00;   // Rs 18 / km
        };
        long raw = base + Math.round(perKm * distanceKm);
        return Math.round(raw / 100.0) * 100;   // round to the nearest rupee
    }

    /** Rough ETA in seconds for a distance, at least one minute. */
    public int etaSeconds(double distanceKm) {
        return Math.max(60, (int) Math.round(distanceKm / AVG_CITY_SPEED_KMPH * 3600));
    }
}

package com.miniride.server.live;

import com.miniride.server.domain.VehicleType;
import com.miniride.server.geo.Geo;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * In-memory "where is every online driver right now" map.
 *
 * Step 4: filled with fake fixed positions (FakeDriverSeeder).
 * Step 5: filled by real LocationPings arriving on each driver's DriverSession stream.
 *
 * ConcurrentHashMap because many gRPC threads read and write it at once.
 * Scanning all drivers is fine for a demo; at scale you'd use a geo index
 * (geohash/H3 buckets, or Redis GEOSEARCH).
 */
@Component
public class LiveDriverRegistry {

    /** A driver found near a point, with the distance to it. */
    public record Nearby(LiveDriverState state, double distanceKm) { }

    private final Map<String, LiveDriverState> drivers = new ConcurrentHashMap<>();

    public void update(LiveDriverState state) {
        drivers.put(state.driverId(), state);
    }

    public void remove(String driverId) {
        drivers.remove(driverId);
    }

    public Optional<LiveDriverState> get(String driverId) {
        return Optional.ofNullable(drivers.get(driverId));
    }

    public int size() {
        return drivers.size();
    }

    /**
     * Nearest drivers of a vehicle type within a radius, nearest first.
     * Positions older than maxAge are skipped: a stale position is worse than none.
     */
    public List<Nearby> findNearest(VehicleType vehicleType, double lat, double lng,
                                    double radiusKm, Duration maxAge, int limit) {
        Instant freshAfter = Instant.now().minus(maxAge);
        return drivers.values().stream()
                .filter(d -> d.vehicleType() == vehicleType)
                .filter(d -> d.updatedAt().isAfter(freshAfter))
                .map(d -> new Nearby(d, Geo.distanceKm(lat, lng, d.lat(), d.lng())))
                .filter(n -> n.distanceKm() <= radiusKm)
                .sorted(Comparator.comparingDouble(Nearby::distanceKm))
                .limit(limit)
                .toList();
    }
}

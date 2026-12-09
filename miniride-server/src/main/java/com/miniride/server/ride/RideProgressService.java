package com.miniride.server.ride;

import com.miniride.server.domain.Ride;
import com.miniride.server.domain.RideStatus;
import com.miniride.server.geo.Geo;
import com.miniride.server.live.LiveDriverRegistry;
import com.miniride.server.repository.RideRepository;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns a driver's location pings into ride progress.
 *
 *   ping arrives (DriverSession) -> onDriverMoved()
 *     -> is this driver on a ride? how far from pickup?
 *     -> status changed? (ASSIGNED -> ARRIVING -> ARRIVED)  -> save to DB (rare)
 *     -> publish a RideSnapshot                              -> pushed to TrackRide watchers
 */
@Service
public class RideProgressService {

    private static final Logger log = LoggerFactory.getLogger(RideProgressService.class);
    private static final double ARRIVAL_RADIUS_KM = 0.05;   // 50 m from pickup = "arrived"

    /** What we need to know about an active ride, kept in memory per driver. */
    private record Active(String rideId, double pickupLat, double pickupLng,
                          double dropLat, double dropLng, RideStatus status) {
        Active withStatus(RideStatus s) { return new Active(rideId, pickupLat, pickupLng, dropLat, dropLng, s); }
    }

    private final Map<String, Active> activeByDriver = new ConcurrentHashMap<>();

    private final RideRepository rides;
    private final LiveDriverRegistry liveDrivers;
    private final FareCalculator fares;
    private final RideEventPublisher publisher;
    private final TransactionTemplate tx;

    public RideProgressService(RideRepository rides, LiveDriverRegistry liveDrivers, FareCalculator fares,
                               RideEventPublisher publisher, TransactionTemplate tx) {
        this.rides = rides;
        this.liveDrivers = liveDrivers;
        this.fares = fares;
        this.publisher = publisher;
        this.tx = tx;
    }

    /** Called by RideBookingService once a driver accepted. */
    public void rideAssigned(Ride ride) {
        activeByDriver.put(ride.getDriverId(),
                new Active(ride.getId(), ride.getPickupLat(), ride.getPickupLng(),
                        ride.getDropLat(), ride.getDropLng(), RideStatus.DRIVER_ASSIGNED));
        publisher.publish(snapshot(ride.getId()));
    }

    /** Called for EVERY location ping (from DriverGrpcService). Most pings: no DB write, just a push. */
    public void onDriverMoved(String driverId, double lat, double lng) {
        Active active = activeByDriver.get(driverId);
        if (active == null) return;   // driver is cruising, not on a ride: nobody to tell

        // Step 7: rider on board -> report distance to the DROP instead
        if (active.status() == RideStatus.IN_PROGRESS) {
            double kmToDrop = Geo.distanceKm(lat, lng, active.dropLat(), active.dropLng());
            publisher.publish(new RideSnapshot(active.rideId(), RideStatus.IN_PROGRESS, lat, lng,
                    fares.etaSeconds(kmToDrop), String.format("%.2f km to your drop", kmToDrop), Instant.now()));
            return;
        }

        double kmToPickup = Geo.distanceKm(lat, lng, active.pickupLat(), active.pickupLng());
        RideStatus next = active.status();
        if (next == RideStatus.DRIVER_ASSIGNED) next = RideStatus.DRIVER_ARRIVING;     // first move after accepting
        if (next == RideStatus.DRIVER_ARRIVING && kmToPickup <= ARRIVAL_RADIUS_KM) next = RideStatus.DRIVER_ARRIVED;

        if (next != active.status()) {
            saveStatus(active.rideId(), next);                // DB write only when the status changes
            activeByDriver.put(driverId, active.withStatus(next));
            log.info("[{}] {} -> {}", active.rideId(), active.status(), next);
        }

        boolean arrived = next == RideStatus.DRIVER_ARRIVED;
        publisher.publish(new RideSnapshot(active.rideId(), next, lat, lng,
                arrived ? 0 : fares.etaSeconds(kmToPickup),
                arrived ? "Your driver has arrived" : String.format("Driver is %.2f km away", kmToPickup),
                Instant.now()));
    }

    /** Step 7: rider on board (first TripPoint arrived). */
    public void tripStarted(String rideId) {
        tx.executeWithoutResult(s -> rides.findById(rideId).ifPresent(Ride::start));   // DB: IN_PROGRESS
        activeByDriver.replaceAll((driver, a) -> a.rideId().equals(rideId) ? a.withStatus(RideStatus.IN_PROGRESS) : a);
        RideSnapshot now = snapshot(rideId);
        publisher.publish(new RideSnapshot(rideId, now.status(), now.driverLat(), now.driverLng(),
                now.etaSeconds(), "Trip started, enjoy your ride", now.at()));
        log.info("[{}] trip started", rideId);
    }

    /** Ride cancelled or completed: final update to watchers, then close their streams. */
    public void rideEnded(String rideId) {
        rideEnded(rideId, null);
    }

    public void rideEnded(String rideId, String finalMessage) {
        activeByDriver.values().removeIf(a -> a.rideId().equals(rideId));
        RideSnapshot last = snapshot(rideId);
        if (finalMessage != null) {
            last = new RideSnapshot(rideId, last.status(), last.driverLat(), last.driverLng(), 0, finalMessage, last.at());
        }
        publisher.close(last);
    }

    /** Current state of a ride, built from the DB (status) + memory (driver position). */
    public RideSnapshot snapshot(String rideId) {
        Ride ride = rides.findById(rideId).orElseThrow(() -> new RideNotFoundException(rideId));
        Double lat = null, lng = null;
        int eta = 0;
        if (ride.getDriverId() != null) {
            var pos = liveDrivers.get(ride.getDriverId()).orElse(null);
            if (pos != null) {
                lat = pos.lat();
                lng = pos.lng();
                boolean onBoard = ride.getStatus() == RideStatus.IN_PROGRESS;
                eta = fares.etaSeconds(Geo.distanceKm(lat, lng,
                        onBoard ? ride.getDropLat() : ride.getPickupLat(),
                        onBoard ? ride.getDropLng() : ride.getPickupLng()));
            }
        }
        String message = switch (ride.getStatus()) {
            case REQUESTED -> "Looking for a driver";
            case DRIVER_ASSIGNED, DRIVER_ARRIVING -> "Driver is on the way";
            case DRIVER_ARRIVED -> "Your driver has arrived";
            case IN_PROGRESS -> "On the way to your drop";
            case COMPLETED -> "Ride completed";
            case CANCELLED -> "Ride cancelled";
        };
        return new RideSnapshot(rideId, ride.getStatus(), lat, lng, eta, message, Instant.now());
    }

    private void saveStatus(String rideId, RideStatus status) {
        tx.executeWithoutResult(s -> rides.findById(rideId).ifPresent(r -> {
            if (status == RideStatus.DRIVER_ARRIVING) r.markArriving();
            if (status == RideStatus.DRIVER_ARRIVED) r.markArrived();
        }));
    }
}

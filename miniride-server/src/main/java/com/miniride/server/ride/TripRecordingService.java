package com.miniride.server.ride;

import com.miniride.server.domain.Driver;
import com.miniride.server.domain.Ride;
import com.miniride.server.domain.RideStatus;
import com.miniride.server.domain.Trip;
import com.miniride.server.domain.TripPoint;
import com.miniride.server.geo.Geo;
import com.miniride.server.repository.DriverRepository;
import com.miniride.server.repository.RideRepository;
import com.miniride.server.repository.TripPointRepository;
import com.miniride.server.repository.TripRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Business side of RecordTrip (client streaming). No gRPC types here.
 *
 *   first point  -> startTrip():  ride IN_PROGRESS
 *   ...points are collected by the gRPC layer...
 *   stream ends  -> finishTrip(): distance + fare, save trip + trail, ride COMPLETED, driver AVAILABLE
 */
@Service
public class TripRecordingService {

    private static final Logger log = LoggerFactory.getLogger(TripRecordingService.class);

    /** A trip can start once a driver is assigned (normally after DRIVER_ARRIVED). */
    private static final Set<RideStatus> CAN_START =
            EnumSet.of(RideStatus.DRIVER_ASSIGNED, RideStatus.DRIVER_ARRIVING, RideStatus.DRIVER_ARRIVED);

    /** One GPS point, as plain values. */
    public record PointData(double lat, double lng, double speedKmph, Instant recordedAt) { }

    /** What the driver gets back at the end. */
    public record TripResult(String rideId, int points, double distanceKm, long durationSeconds, long farePaise) { }

    private final RideRepository rides;
    private final DriverRepository drivers;
    private final TripRepository trips;
    private final TripPointRepository tripPoints;
    private final FareCalculator fares;
    private final RideProgressService progress;
    private final TransactionTemplate tx;

    public TripRecordingService(RideRepository rides, DriverRepository drivers, TripRepository trips,
                                TripPointRepository tripPoints, FareCalculator fares,
                                RideProgressService progress, TransactionTemplate tx) {
        this.rides = rides;
        this.drivers = drivers;
        this.trips = trips;
        this.tripPoints = tripPoints;
        this.fares = fares;
        this.progress = progress;
        this.tx = tx;
    }

    /** Called when the FIRST point of the stream arrives. */
    public void startTrip(String rideId) {
        Ride ride = rides.findById(rideId).orElseThrow(() -> new RideNotFoundException(rideId));
        if (!CAN_START.contains(ride.getStatus())) {
            throw new IllegalStateException("Ride " + rideId + " is " + ride.getStatus() + ", can't start a trip");
        }
        progress.tripStarted(rideId);
    }

    /** Called when the driver CLOSES the stream: everything we received is in `points`. */
    public TripResult finishTrip(String rideId, List<PointData> points) {
        // 1. Distance = sum of the straight-line hops between consecutive points
        double km = 0;
        for (int i = 1; i < points.size(); i++) {
            PointData a = points.get(i - 1), b = points.get(i);
            km += Geo.distanceKm(a.lat(), a.lng(), b.lat(), b.lng());
        }
        Instant startedAt = points.get(0).recordedAt();
        Instant endedAt = points.get(points.size() - 1).recordedAt();
        long seconds = Math.max(0, Duration.between(startedAt, endedAt).toSeconds());
        double distanceKm = km;

        // 2. One transaction: trip summary + the whole trail + ride/driver status
        long farePaise = tx.execute(s -> {
            Ride ride = rides.findById(rideId).orElseThrow(() -> new RideNotFoundException(rideId));
            long fare = fares.estimateFarePaise(ride.getVehicleType(), distanceKm);   // fare on ACTUAL distance

            trips.save(new Trip(rideId, points.size(), distanceKm, seconds, fare, startedAt, endedAt));

            List<TripPoint> trail = new ArrayList<>(points.size());
            for (int i = 0; i < points.size(); i++) {
                PointData p = points.get(i);
                trail.add(new TripPoint(rideId, i, p.lat(), p.lng(), p.speedKmph(), p.recordedAt()));
            }
            tripPoints.saveAll(trail);   // the trail is written ONCE, at the end

            ride.complete();                                                      // ride: COMPLETED
            drivers.findById(ride.getDriverId()).ifPresent(Driver::finishTrip);  // driver: AVAILABLE again
            return fare;
        });

        log.info("[{}] trip completed: {} points, {} km, {} s, fare {} paise",
                rideId, points.size(), String.format("%.2f", distanceKm), seconds, farePaise);

        // 3. Final update to everyone tracking the ride; their TrackRide streams end
        progress.rideEnded(rideId, String.format("Ride completed: %.2f km, fare Rs %.2f", distanceKm, farePaise / 100.0));

        return new TripResult(rideId, points.size(), distanceKm, seconds, farePaise);
    }
}

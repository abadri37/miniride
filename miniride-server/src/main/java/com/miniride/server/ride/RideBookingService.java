package com.miniride.server.ride;

import com.miniride.server.domain.Driver;
import com.miniride.server.domain.Ride;
import com.miniride.server.domain.RideStatus;
import com.miniride.server.domain.VehicleType;
import com.miniride.server.geo.Geo;
import com.miniride.server.live.LiveDriverRegistry;
import com.miniride.server.live.LiveDriverRegistry.Nearby;
import com.miniride.server.repository.DriverRepository;
import com.miniride.server.repository.RideRepository;
import com.miniride.server.repository.RiderRepository;
import com.miniride.server.ride.DriverDispatcher.OfferAttempt;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Business logic for booking a ride. Knows nothing about gRPC: it takes plain
 * values and returns domain objects, and signals problems with exceptions.
 *
 * Step 5 matching: for each nearby driver (nearest first), OFFER the ride over
 * their DriverSession stream and wait for ACCEPT/REJECT. First accept wins.
 * Everything must finish before the client's deadline.
 */
@Service
public class RideBookingService {

    private static final Logger log = LoggerFactory.getLogger(RideBookingService.class);
    private static final int MAX_CANDIDATES = 5;
    /** Keep a little time back so we can still reply before the client's deadline hits. */
    private static final Duration SAFETY_MARGIN = Duration.ofMillis(500);

    private final RiderRepository riders;
    private final DriverRepository drivers;
    private final RideRepository rides;
    private final LiveDriverRegistry registry;
    private final DriverDispatcher dispatcher;
    private final RideProgressService progress;
    private final FareCalculator fares;
    private final TransactionTemplate tx;
    private final double searchRadiusKm;
    private final Duration maxPositionAge;
    private final Duration offerTimeout;

    public RideBookingService(RiderRepository riders, DriverRepository drivers, RideRepository rides,
                              LiveDriverRegistry registry, DriverDispatcher dispatcher,
                              RideProgressService progress, FareCalculator fares,
                              TransactionTemplate tx,
                              @Value("${miniride.matching.search-radius-km}") double searchRadiusKm,
                              @Value("${miniride.matching.max-position-age}") Duration maxPositionAge,
                              @Value("${miniride.dispatch.offer-timeout}") Duration offerTimeout) {
        this.riders = riders;
        this.drivers = drivers;
        this.rides = rides;
        this.registry = registry;
        this.dispatcher = dispatcher;
        this.progress = progress;
        this.fares = fares;
        this.tx = tx;
        this.searchRadiusKm = searchRadiusKm;
        this.maxPositionAge = maxPositionAge;
        this.offerTimeout = offerTimeout;
    }

    /**
     * @param deadline when the caller stops waiting (from the gRPC deadline), or null for none
     */
    public RideBooking requestRide(String riderId, VehicleType vehicleType,
                                   double pickupLat, double pickupLng, double dropLat, double dropLng,
                                   Instant deadline) {
        if (!riders.existsById(riderId)) {
            throw new RiderNotFoundException(riderId);
        }

        // 1. Price the trip and save the ride as REQUESTED
        double tripKm = Geo.distanceKm(pickupLat, pickupLng, dropLat, dropLng);
        long farePaise = fares.estimateFarePaise(vehicleType, tripKm);
        String rideId = "ride-" + UUID.randomUUID().toString().substring(0, 8);
        Ride ride = tx.execute(s -> rides.save(new Ride(rideId, riderId, vehicleType,
                pickupLat, pickupLng, dropLat, dropLng, tripKm, farePaise)));
        log.info("[{}] requested by {}: {} {} km, est. fare {} paise", rideId, riderId, vehicleType,
                String.format("%.2f", tripKm), farePaise);

        // 2. Nearby drivers from the in-memory registry (fed by the drivers' location pings)
        List<Nearby> candidates = registry.findNearest(vehicleType, pickupLat, pickupLng,
                searchRadiusKm, maxPositionAge, MAX_CANDIDATES);
        log.info("[{}] {} candidate(s) within {} km", rideId, candidates.size(), searchRadiusKm);

        // 3. Offer to each, nearest first, until someone accepts
        boolean ranOutOfTime = false;
        for (Nearby candidate : candidates) {
            String driverId = candidate.state().driverId();

            Duration timeLeft = timeLeft(deadline);
            if (timeLeft.compareTo(Duration.ofSeconds(1)) < 0) {
                ranOutOfTime = true;
                break;
            }
            if (drivers.findById(driverId).filter(Driver::isAvailable).isEmpty()) {
                continue;   // already on a trip
            }

            // Never wait longer than the client will: min(offer timeout, time left on the deadline)
            Duration wait = offerTimeout.compareTo(timeLeft) < 0 ? offerTimeout : timeLeft;
            OfferAttempt attempt = dispatcher.offerRide(driverId, ride, candidate.distanceKm(), wait);

            switch (attempt.outcome()) {
                case ACCEPTED -> {
                    Optional<Driver> assigned = tryAssign(rideId, driverId);
                    if (assigned.isPresent()) {
                        dispatcher.sendOutcome(driverId, attempt.offerId(), rideId, true, "Ride is yours. Head to pickup.");
                        Ride booked = rides.findById(rideId).orElseThrow();
                        progress.rideAssigned(booked);   // start turning this driver's pings into ride updates
                        int eta = fares.etaSeconds(candidate.distanceKm());
                        log.info("[{}] assigned to {} ({} km away, ETA {}s)", rideId, driverId,
                                String.format("%.2f", candidate.distanceKm()), eta);
                        return new RideBooking(booked, assigned.get(), candidate.distanceKm(), eta);
                    }
                    dispatcher.sendOutcome(driverId, attempt.offerId(), rideId, false, "Sorry, the ride is no longer available.");
                }
                case TIMED_OUT -> dispatcher.sendOutcome(driverId, attempt.offerId(), rideId, false, "Offer expired.");
                case REJECTED, UNAVAILABLE -> { /* try the next driver */ }
            }
        }

        // 4. Nobody accepted: close the ride and tell the caller why
        tx.executeWithoutResult(s -> rides.findById(rideId).ifPresent(Ride::cancel));
        progress.rideEnded(rideId);
        if (ranOutOfTime || timeLeft(deadline).isZero()) {
            log.info("[{}] ran out of time, cancelled", rideId);
            throw new RideRequestTimeoutException(rideId);
        }
        log.info("[{}] no driver accepted, cancelled", rideId);
        throw new NoDriverAvailableException(vehicleType, searchRadiusKm);
    }

    /**
     * Cancel a ride that was assigned but whose rider is gone (e.g. the client's
     * call was cancelled while we were matching). Frees the driver and tells them.
     */
    public void cancelAssignedRide(String rideId, String reason) {
        String driverId = tx.execute(s -> {
            Ride ride = rides.findById(rideId).orElseThrow();
            if (ride.getStatus() == RideStatus.COMPLETED || ride.getStatus() == RideStatus.CANCELLED) {
                return null;
            }
            ride.cancel();
            if (ride.getDriverId() != null) {
                drivers.findById(ride.getDriverId()).ifPresent(Driver::finishTrip);   // ON_TRIP -> AVAILABLE
            }
            return ride.getDriverId();
        });
        if (driverId != null) {
            dispatcher.notifyRideCancelled(driverId, rideId, reason);
        }
        progress.rideEnded(rideId);   // tell TrackRide watchers, close their streams
        log.info("[{}] cancelled: {}", rideId, reason);
    }

    /**
     * Assign one driver in its own transaction. If another request changed this
     * driver at the same moment, the @Version check fails on commit and we report
     * "not assigned" instead of double-booking.
     */
    private Optional<Driver> tryAssign(String rideId, String driverId) {
        try {
            return tx.execute(s -> {
                Driver driver = drivers.findById(driverId).orElse(null);
                if (driver == null || !driver.isAvailable()) {
                    return Optional.<Driver>empty();
                }
                driver.startTrip();                                     // AVAILABLE -> ON_TRIP
                rides.findById(rideId).orElseThrow().assignDriver(driverId);
                return Optional.of(driver);
            });
        } catch (ObjectOptimisticLockingFailureException e) {
            log.debug("[{}] {} was taken by another request", rideId, driverId);
            return Optional.empty();
        }
    }

    private static Duration timeLeft(Instant deadline) {
        if (deadline == null) return Duration.ofDays(1);
        Duration left = Duration.between(Instant.now(), deadline).minus(SAFETY_MARGIN);
        return left.isNegative() ? Duration.ZERO : left;
    }
}

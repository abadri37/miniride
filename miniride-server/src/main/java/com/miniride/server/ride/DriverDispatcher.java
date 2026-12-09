package com.miniride.server.ride;

import com.miniride.server.domain.Ride;
import java.time.Duration;

/**
 * How the booking logic talks to drivers, without knowing about gRPC.
 * (A "port": the business layer defines the interface; the gRPC layer implements it,
 * see dispatch/GrpcDriverDispatcher. Swap in a fake for unit tests.)
 */
public interface DriverDispatcher {

    enum Outcome { ACCEPTED, REJECTED, TIMED_OUT, UNAVAILABLE }

    record OfferAttempt(String offerId, Outcome outcome) { }

    /** Send a ride offer to a connected driver and wait (up to timeout) for ACCEPT/REJECT. */
    OfferAttempt offerRide(String driverId, Ride ride, double distanceToPickupKm, Duration timeout);

    /** Tell the driver how their answer turned out ("ride is yours" / "expired" / "taken"). */
    void sendOutcome(String driverId, String offerId, String rideId, boolean confirmed, String message);

    /** Tell an assigned driver the ride was cancelled. */
    void notifyRideCancelled(String driverId, String rideId, String reason);
}

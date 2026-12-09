package com.miniride.server.ride;

import com.miniride.server.domain.RideStatus;
import java.time.Instant;

/** "How is this ride doing right now?" One of these becomes one RideUpdate on the TrackRide stream. */
public record RideSnapshot(
        String rideId,
        RideStatus status,
        Double driverLat,      // null if no driver yet
        Double driverLng,
        int etaSeconds,
        String message,
        Instant at) {

    public boolean isFinished() {
        return status == RideStatus.COMPLETED || status == RideStatus.CANCELLED;
    }
}

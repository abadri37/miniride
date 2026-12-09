package com.miniride.server.ride;

public class RideRequestTimeoutException extends RuntimeException {
    public RideRequestTimeoutException(String rideId) {
        super("Ran out of time finding a driver for " + rideId);
    }
}

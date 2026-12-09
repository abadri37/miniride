package com.miniride.server.ride;

public class RiderNotFoundException extends RuntimeException {
    public RiderNotFoundException(String riderId) {
        super("Rider not found: " + riderId);
    }
}

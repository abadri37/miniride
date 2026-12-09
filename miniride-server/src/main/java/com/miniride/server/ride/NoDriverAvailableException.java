package com.miniride.server.ride;

import com.miniride.server.domain.VehicleType;

public class NoDriverAvailableException extends RuntimeException {
    public NoDriverAvailableException(VehicleType type, double radiusKm) {
        super("No " + type + " driver available within " + radiusKm + " km");
    }
}

package com.miniride.server.ride;

import com.miniride.server.domain.Driver;
import com.miniride.server.domain.Ride;

/** Result of a successful booking: plain domain objects, no proto types here. */
public record RideBooking(Ride ride, Driver driver, double driverDistanceKm, int etaSeconds) { }

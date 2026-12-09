package com.miniride.server.ride;

/**
 * Where ride updates go. The business layer just says "publish"; the gRPC layer
 * (grpc/RideWatchers) pushes them to everyone watching that ride over TrackRide.
 */
public interface RideEventPublisher {

    /** Send an update to everyone watching snapshot.rideId(). */
    void publish(RideSnapshot snapshot);

    /** Final update, then end every watcher's stream for this ride. */
    void close(RideSnapshot finalSnapshot);
}

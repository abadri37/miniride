package com.miniride.server.grpc;

import com.miniride.proto.v1.GeoPoint;
import com.miniride.proto.v1.RequestRideRequest;
import com.miniride.proto.v1.RequestRideResponse;
import com.miniride.proto.v1.RideServiceGrpc;
import com.miniride.proto.v1.RideUpdate;
import com.miniride.proto.v1.TrackRideRequest;
import com.miniride.server.domain.Ride;
import com.miniride.server.domain.VehicleType;
import com.miniride.server.geo.Geo;
import com.miniride.server.ride.RideBooking;
import com.miniride.server.ride.RideBookingService;
import com.miniride.server.ride.RideNotFoundException;
import com.miniride.server.ride.RideProgressService;
import com.miniride.server.ride.RideSnapshot;
import com.miniride.server.security.Caller;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.service.GrpcService;

/**
 * Rider-facing gRPC service (rider_service.proto).
 *
 * This class is the "controller" layer: validate the request, call the
 * business service, map the result to proto, and turn exceptions into
 * gRPC status codes. No business logic lives here.
 */
@GrpcService
public class RideGrpcService extends RideServiceGrpc.RideServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(RideGrpcService.class);

    private final RideBookingService bookings;
    private final RideProgressService progress;
    private final RideWatchers watchers;

    public RideGrpcService(RideBookingService bookings, RideProgressService progress, RideWatchers watchers) {
        this.bookings = bookings;
        this.progress = progress;
        this.watchers = watchers;
    }

    /**
     * (1) UNARY. Exactly one of these must happen per call:
     *     onNext(response) + onCompleted()   -> success
     *     onError / a thrown exception       -> failure with a status code
     *
     * Step 8: auth already happened in AuthInterceptor before we get here, and
     * exceptions we throw are turned into status codes by GrpcErrorHandler.
     */
    @Override
    public void requestRide(RequestRideRequest request,
                            StreamObserver<RequestRideResponse> responseObserver) {

        // Who is calling? Set by AuthInterceptor from the x-user-id header.
        Caller caller = Caller.current();
        if (!caller.userId().equals(request.getRiderId())) {
            throw Status.PERMISSION_DENIED
                    .withDescription(caller.userId() + " can't book a ride for " + request.getRiderId())
                    .asRuntimeException();
        }

        // The client's deadline travels with the call.
        Deadline deadline = Context.current().getDeadline();
        log.debug("RequestRide from {} (client deadline: {})", caller.userId(),
                deadline == null ? "none!" : deadline.timeRemaining(TimeUnit.MILLISECONDS) + " ms left");

        // 1. Validate input
        String problem = validate(request);
        if (problem != null) {
            throw new IllegalArgumentException(problem);              // -> INVALID_ARGUMENT
        }

        // 2. Business logic. Any exception it throws (rider not found, no driver, timeout)
        //    becomes the right status code in GrpcErrorHandler.
        VehicleType type = ProtoMapper.toDomain(request.getVehicleType());
        Instant deadlineAt = deadline == null ? null
                : Instant.now().plusMillis(deadline.timeRemaining(TimeUnit.MILLISECONDS));
        RideBooking booking = bookings.requestRide(request.getRiderId(), type,
                request.getPickup().getLatitude(), request.getPickup().getLongitude(),
                request.getDrop().getLatitude(), request.getDrop().getLongitude(),
                deadlineAt);

        // Matching can take seconds. If the client gave up meanwhile, undo the booking.
        if (Context.current().isCancelled()) {
            bookings.cancelAssignedRide(booking.ride().getId(), "Rider stopped waiting");
            return;
        }

        // 3. Map domain -> proto and reply
        Ride ride = booking.ride();
        responseObserver.onNext(RequestRideResponse.newBuilder()
                .setRideId(ride.getId())
                .setStatus(ProtoMapper.toProto(ride.getStatus()))
                .setDriver(ProtoMapper.toProto(booking.driver()))
                .setEtaSeconds(booking.etaSeconds())
                .setEstimatedFare(ProtoMapper.inr(ride.getEstimatedFarePaise()))
                .setEstimatedDistanceKm(ride.getEstimatedDistanceKm())
                .build());
        responseObserver.onCompleted();
    }

    /** Returns a description of the first problem found, or null if the request is valid. */
    private static String validate(RequestRideRequest r) {
        if (r.getRiderId().isBlank()) return "rider_id is required";
        // For message fields, proto3 gives you hasX(): was it actually set?
        if (!r.hasPickup()) return "pickup is required";
        if (!r.hasDrop())   return "drop is required";
        if (!isValid(r.getPickup())) return "pickup has invalid coordinates";
        if (!isValid(r.getDrop()))   return "drop has invalid coordinates";
        if (r.getPickup().equals(r.getDrop())) return "pickup and drop must differ";
        return null;
    }

    private static boolean isValid(GeoPoint p) {
        return Geo.isValidLatitude(p.getLatitude()) && Geo.isValidLongitude(p.getLongitude());
    }

    /**
     * (2) SERVER STREAMING.
     *
     * Same method shape as unary (one request in), but:
     *  - we may call onNext() MANY times,
     *  - and NOT from this method: updates are pushed later, from the driver's
     *    location-ping thread, through RideWatchers.publish().
     *
     * So this method just registers the viewer and RETURNS WITHOUT onCompleted().
     * The stream stays open until the ride ends (we complete it) or the viewer
     * leaves (gRPC runs our cancel handler).
     */
    @Override
    public void trackRide(TrackRideRequest request, StreamObserver<RideUpdate> responseObserver) {
        if (request.getRideId().isBlank()) {
            responseObserver.onError(Status.INVALID_ARGUMENT.withDescription("ride_id is required").asRuntimeException());
            return;
        }
        RideSnapshot current;
        try {
            current = progress.snapshot(request.getRideId());
        } catch (RideNotFoundException e) {
            responseObserver.onError(Status.NOT_FOUND.withDescription(e.getMessage()).asRuntimeException());
            return;
        }

        // Ride already over: one final update and close.
        if (current.isFinished()) {
            responseObserver.onNext(RideWatchers.toProto(current));
            responseObserver.onCompleted();
            return;
        }

        // The server-side observer is really a ServerCallStreamObserver, which adds
        // isCancelled() and setOnCancelHandler(): how we notice a viewer leaving.
        var out = (ServerCallStreamObserver<RideUpdate>) responseObserver;
        String viewer = request.getViewerId().isBlank() ? "anonymous" : request.getViewerId();
        watchers.subscribe(request.getRideId(), viewer, out, current);
        // ...and return. No onCompleted() here: the stream stays open.
    }
}

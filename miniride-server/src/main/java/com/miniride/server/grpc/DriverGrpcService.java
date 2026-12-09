package com.miniride.server.grpc;

import com.miniride.proto.v1.DriverMessage;
import com.miniride.proto.v1.DriverServiceGrpc;
import com.miniride.proto.v1.GeoPoint;
import com.miniride.proto.v1.GoOnline;
import com.miniride.proto.v1.LocationPing;
import com.miniride.proto.v1.ServerMessage;
import com.miniride.proto.v1.SessionAck;
import com.miniride.proto.v1.TripPoint;
import com.miniride.proto.v1.TripSummary;
import com.miniride.server.dispatch.DriverSession;
import com.miniride.server.dispatch.DriverSessionRegistry;
import com.miniride.server.dispatch.GrpcDriverDispatcher;
import com.miniride.server.domain.Driver;
import com.miniride.server.geo.Geo;
import com.miniride.server.live.LiveDriverRegistry;
import com.miniride.server.live.LiveDriverState;
import com.miniride.server.ride.DriverNotFoundException;
import com.miniride.server.ride.DriverPresenceService;
import com.miniride.server.ride.RideNotFoundException;
import com.miniride.server.ride.RideProgressService;
import com.miniride.server.ride.TripRecordingService;
import com.miniride.server.ride.TripRecordingService.PointData;
import com.miniride.server.ride.TripRecordingService.TripResult;
import com.miniride.server.security.Caller;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.grpc.server.service.GrpcService;

/**
 * Driver-facing gRPC service (driver_service.proto).
 */
@GrpcService
public class DriverGrpcService extends DriverServiceGrpc.DriverServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(DriverGrpcService.class);

    private final DriverPresenceService presence;
    private final DriverSessionRegistry sessions;
    private final LiveDriverRegistry liveDrivers;
    private final GrpcDriverDispatcher dispatcher;
    private final RideProgressService progress;
    private final TripRecordingService tripRecording;
    private final int pingIntervalSeconds;

    public DriverGrpcService(DriverPresenceService presence, DriverSessionRegistry sessions,
                             LiveDriverRegistry liveDrivers, GrpcDriverDispatcher dispatcher,
                             RideProgressService progress, TripRecordingService tripRecording,
                             @Value("${miniride.dispatch.ping-interval-seconds}") int pingIntervalSeconds) {
        this.presence = presence;
        this.sessions = sessions;
        this.liveDrivers = liveDrivers;
        this.dispatcher = dispatcher;
        this.progress = progress;
        this.tripRecording = tripRecording;
        this.pingIntervalSeconds = pingIntervalSeconds;
    }

    /**
     * (3) BIDIRECTIONAL STREAMING.
     *
     * gRPC calls this ONCE when a driver opens the stream. We return an observer
     * that gRPC then calls for EVERY message the driver sends, for as long as the
     * stream stays open (minutes or hours). Meanwhile we can push messages to the
     * driver at any time through responseObserver (wrapped in DriverSession).
     *
     * One instance of the anonymous class below = one connected driver, so its
     * fields hold that driver's state. gRPC delivers inbound callbacks for a
     * single call one at a time, so those fields need no locking.
     */
    @Override
    public StreamObserver<DriverMessage> driverSession(StreamObserver<ServerMessage> responseObserver) {
        return new StreamObserver<>() {

            private DriverSession session;                         // set by GoOnline
            private final AtomicBoolean cleanedUp = new AtomicBoolean();
            private boolean ended;                                  // we already closed the stream

            @Override
            public void onNext(DriverMessage message) {
                if (ended) return;
                // A stream carries ONE message type; the oneof tells us which kind this is.
                switch (message.getPayloadCase()) {
                    case GO_ONLINE      -> onGoOnline(message.getGoOnline());
                    case LOCATION       -> onLocation(message.getLocation());
                    case OFFER_RESPONSE -> {
                        if (requireOnline()) dispatcher.onOfferResponse(session.driverId(), message.getOfferResponse());
                    }
                    case GO_OFFLINE     -> {
                        if (!requireOnline()) return;
                        log.info("{} going offline: {}", driverId(), message.getGoOffline().getReason());
                        cleanUp();
                        session.complete();                         // we end our side too
                        ended = true;
                    }
                    case PAYLOAD_NOT_SET -> endWithError(Status.INVALID_ARGUMENT.withDescription("empty DriverMessage"));
                }
            }

            /** The driver's side failed: network drop, app killed, client cancelled. */
            @Override
            public void onError(Throwable t) {
                log.info("{} disconnected: {}", driverId(), Status.fromThrowable(t).getCode());
                if (session != null) session.markClosed();
                cleanUp();
            }

            /** The driver closed their side normally. We close ours too. */
            @Override
            public void onCompleted() {
                log.info("{} closed the session", driverId());
                cleanUp();
                if (session != null) session.complete(); else responseObserver.onCompleted();
            }

            // ---------- handlers ----------

            private void onGoOnline(GoOnline goOnline) {
                if (session != null) {
                    endWithError(Status.FAILED_PRECONDITION.withDescription("already online"));
                    return;
                }
                if (!goOnline.hasLocation() || !valid(goOnline.getLocation())) {
                    endWithError(Status.INVALID_ARGUMENT.withDescription("GoOnline needs a valid location"));
                    return;
                }
                // Step 8: the x-user-id header (checked by AuthInterceptor) must match the driver_id
                String caller = Caller.current().userId();
                if (!caller.equals(goOnline.getDriverId())) {
                    endWithError(Status.PERMISSION_DENIED
                            .withDescription(caller + " can't go online as " + goOnline.getDriverId()));
                    return;
                }
                Driver driver;
                try {
                    driver = presence.goOnline(goOnline.getDriverId());   // DB: OFFLINE -> AVAILABLE
                } catch (DriverNotFoundException e) {
                    endWithError(Status.NOT_FOUND.withDescription(e.getMessage()));
                    return;
                }

                session = new DriverSession(driver.getId(), "sess-" + UUID.randomUUID().toString().substring(0, 8),
                        driver.getVehicleType(), responseObserver);
                DriverSession previous = sessions.register(session);
                if (previous != null) {
                    // Same driver connected again (e.g. phone reconnected): newest stream wins.
                    previous.fail(Status.ALREADY_EXISTS.withDescription("replaced by a newer session"));
                }

                GeoPoint p = goOnline.getLocation();
                liveDrivers.update(new LiveDriverState(driver.getId(), driver.getVehicleType(),
                        p.getLatitude(), p.getLongitude(), 0, 0, Instant.now()));

                session.send(ServerMessage.newBuilder()
                        .setSessionAck(SessionAck.newBuilder()
                                .setSessionId(session.sessionId())
                                .setPingIntervalSeconds(pingIntervalSeconds))
                        .build());
                log.info("{} ONLINE ({} {}) session {} -- {} driver(s) connected",
                        driver.getId(), driver.getName(), driver.getVehicleType(), session.sessionId(), sessions.size());
            }

            private void onLocation(LocationPing ping) {
                if (!requireOnline()) return;
                if (!valid(ping.getLocation())) return;   // ignore a bad GPS fix rather than kill the session
                // This is THE place live positions enter the server: overwrite the driver's entry.
                liveDrivers.update(new LiveDriverState(session.driverId(), session.vehicleType(),
                        ping.getLocation().getLatitude(), ping.getLocation().getLongitude(),
                        ping.getHeadingDegrees(), ping.getSpeedKmph(), Instant.now()));
                log.trace("{} @ {},{}", session.driverId(), ping.getLocation().getLatitude(), ping.getLocation().getLongitude());
                // Step 6: if this driver is on a ride, this ping becomes a RideUpdate for its watchers.
                progress.onDriverMoved(session.driverId(),
                        ping.getLocation().getLatitude(), ping.getLocation().getLongitude());
            }

            // ---------- helpers ----------

            private boolean requireOnline() {
                if (session == null) {
                    endWithError(Status.FAILED_PRECONDITION.withDescription("send GoOnline first"));
                    return false;
                }
                return true;
            }

            private void endWithError(Status status) {
                log.info("ending session for {}: {} {}", driverId(), status.getCode(), status.getDescription());
                cleanUp();
                if (session != null) session.fail(status); else responseObserver.onError(status.asRuntimeException());
                ended = true;
            }

            /** Runs once, however the stream ends. */
            private void cleanUp() {
                if (session == null || !cleanedUp.compareAndSet(false, true)) return;
                if (sessions.remove(session)) {                    // false if a newer session replaced us
                    liveDrivers.remove(session.driverId());        // no longer matchable
                    dispatcher.failPendingOffers(session.driverId());
                    presence.goOffline(session.driverId());        // DB: AVAILABLE -> OFFLINE
                    log.info("{} OFFLINE -- {} driver(s) connected", session.driverId(), sessions.size());
                }
            }

            private String driverId() {
                return session != null ? session.driverId() : "(unidentified driver)";
            }
        };
    }

    private static boolean valid(GeoPoint p) {
        return Geo.isValidLatitude(p.getLatitude()) && Geo.isValidLongitude(p.getLongitude());
    }

    /**
     * (4) CLIENT STREAMING.
     *
     * Same shape as bidi (we return an observer for incoming messages), but the
     * server replies ONCE, and only when the client says it has finished:
     *
     *   onNext(point)  x N   -> just collect (and start the trip on the first one)
     *   onCompleted()        -> compute the summary, send it, close:
     *                            responseObserver.onNext(summary); responseObserver.onCompleted();
     *
     * Nothing is sent back while the points are arriving.
     */
    @Override
    public StreamObserver<TripPoint> recordTrip(StreamObserver<TripSummary> responseObserver) {
        return new StreamObserver<>() {

            private String rideId;                                  // taken from the first point
            private final List<PointData> points = new ArrayList<>();
            private boolean ended;                                  // we already replied/failed

            @Override
            public void onNext(TripPoint point) {
                if (ended) return;

                if (rideId == null) {                               // FIRST point: start the trip
                    rideId = point.getRideId();
                    try {
                        tripRecording.startTrip(rideId);            // ride -> IN_PROGRESS
                    } catch (RideNotFoundException e) {
                        fail(Status.NOT_FOUND.withDescription(e.getMessage()));
                        return;
                    } catch (IllegalStateException e) {
                        fail(Status.FAILED_PRECONDITION.withDescription(e.getMessage()));
                        return;
                    }
                    log.info("[{}] RecordTrip stream opened", rideId);
                } else if (!rideId.equals(point.getRideId())) {     // every point must be for the same ride
                    fail(Status.INVALID_ARGUMENT.withDescription("points from different rides in one stream"));
                    return;
                }

                if (!point.hasLocation() || !valid(point.getLocation())) return;   // skip a bad GPS fix
                Instant at = point.hasRecordedAt()
                        ? Instant.ofEpochSecond(point.getRecordedAt().getSeconds(), point.getRecordedAt().getNanos())
                        : Instant.now();
                points.add(new PointData(point.getLocation().getLatitude(), point.getLocation().getLongitude(),
                        point.getSpeedKmph(), at));
                log.debug("[{}] trip point #{}", rideId, points.size());
            }

            /** Client gave up mid-trip (app crash, network). Nothing to reply to. */
            @Override
            public void onError(Throwable t) {
                log.warn("[{}] RecordTrip aborted after {} point(s): {}", rideId, points.size(),
                        Status.fromThrowable(t).getCode());
                // The ride stays IN_PROGRESS; a real app would let the driver resume or support close it.
            }

            /** Client finished sending: NOW we reply, exactly once. */
            @Override
            public void onCompleted() {
                if (ended) return;
                if (points.size() < 2) {
                    fail(Status.INVALID_ARGUMENT.withDescription("a trip needs at least 2 points"));
                    return;
                }
                try {
                    TripResult r = tripRecording.finishTrip(rideId, points);
                    responseObserver.onNext(TripSummary.newBuilder()
                            .setRideId(r.rideId())
                            .setStatus(com.miniride.proto.v1.RideStatus.RIDE_STATUS_COMPLETED)
                            .setPointsReceived(r.points())
                            .setDistanceKm(r.distanceKm())
                            .setDurationSeconds(r.durationSeconds())
                            .setFare(ProtoMapper.inr(r.farePaise()))
                            .build());
                    responseObserver.onCompleted();
                    ended = true;
                } catch (Exception e) {
                    log.error("[{}] finishing trip failed", rideId, e);
                    fail(Status.INTERNAL.withDescription("could not complete the trip"));
                }
            }

            private void fail(Status status) {
                log.info("[{}] RecordTrip rejected: {} {}", rideId, status.getCode(), status.getDescription());
                responseObserver.onError(status.asRuntimeException());
                ended = true;
            }
        };
    }
}

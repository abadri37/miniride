package com.miniride.driversim;

import com.google.protobuf.Timestamp;
import com.miniride.proto.v1.DriverMessage;
import com.miniride.proto.v1.DriverServiceGrpc;
import com.miniride.proto.v1.GeoPoint;
import com.miniride.proto.v1.GoOffline;
import com.miniride.proto.v1.GoOnline;
import com.miniride.proto.v1.LocationPing;
import com.miniride.proto.v1.OfferDecision;
import com.miniride.proto.v1.OfferOutcome;
import com.miniride.proto.v1.OfferResponse;
import com.miniride.proto.v1.RideOffer;
import com.miniride.proto.v1.ServerMessage;
import com.miniride.proto.v1.TripPoint;
import com.miniride.proto.v1.TripSummary;
import com.miniride.proto.Headers;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One fake driver app. Uses TWO gRPC calls:
 *
 *  - DriverSession (BIDI, Step 5): open all shift long.
 *      toServer.onNext(...)  -> GoOnline, LocationPing (every 2 s), OfferResponse, GoOffline
 *      this.onNext(...)      <- SessionAck, RideOffer, OfferOutcome, RideCancelled
 *
 *  - RecordTrip (CLIENT STREAMING, Step 7): open only while the rider is on board.
 *      tripStream.onNext(TripPoint)  x N   while driving to the drop
 *      tripStream.onCompleted()            at the drop -> server replies ONE TripSummary
 *
 * A ride goes through these phases:
 *   CRUISING -> (offer accepted) -> TO_PICKUP -> AT_PICKUP (5 s boarding) -> TO_DROP -> CRUISING
 */
class SimulatedDriver implements StreamObserver<ServerMessage> {

    private static final Logger log = LoggerFactory.getLogger(SimulatedDriver.class);
    private static final double DEMO_SPEED_KMPH = 72;    // fast, so the demo doesn't take minutes
    private static final long BOARDING_SECONDS = 5;

    private enum Phase { CRUISING, TO_PICKUP, AT_PICKUP, TO_DROP }

    private final String driverId;
    private final DriverServiceGrpc.DriverServiceStub stub;
    private final ScheduledExecutorService scheduler;
    private final double acceptRate;
    private final Random random = new Random();

    private final double homeLat, homeLng;
    private double lat, lng;
    private double headingDegrees = random.nextDouble() * 360;
    private final double cruiseSpeedKmph = 15 + random.nextDouble() * 20;

    private StreamObserver<DriverMessage> toServer;      // DriverSession: messages we send
    private ScheduledFuture<?> pinger;
    private volatile boolean stopping;                    // Ctrl+C: don't reconnect
    private int reconnectAttempt;                         // for exponential backoff

    private volatile Phase phase = Phase.CRUISING;
    private final Map<String, RideOffer> offers = new ConcurrentHashMap<>();
    private volatile RideOffer currentRide;               // the ride we're doing, or null
    private StreamObserver<TripPoint> tripStream;         // RecordTrip: points we send (only during TO_DROP)

    SimulatedDriver(String driverId, double lat, double lng, double acceptRate,
                    DriverServiceGrpc.DriverServiceStub stub, ScheduledExecutorService scheduler) {
        this.driverId = driverId;
        this.homeLat = this.lat = lat;
        this.homeLng = this.lng = lng;
        this.acceptRate = acceptRate;
        // Every call this driver makes carries x-user-id = its driver id (the api key is added by the channel).
        Metadata headers = new Metadata();
        headers.put(Headers.USER_ID, driverId);
        this.stub = stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
        this.scheduler = scheduler;
    }

    // =====================================================================
    // DriverSession (bidi): start / stop
    // =====================================================================

    void start() {
        // Opening a bidi call: pass OUR observer (for server messages), get back THEIRS (to send).
        toServer = stub.driverSession(this);
        send(DriverMessage.newBuilder()
                .setGoOnline(GoOnline.newBuilder().setDriverId(driverId).setLocation(point()))
                .build());
        log.info("[{}] connecting...", driverId);
    }

    void stop() {
        stopping = true;
        if (pinger != null) pinger.cancel(false);
        send(DriverMessage.newBuilder().setGoOffline(GoOffline.newBuilder().setReason("shift over")).build());
        synchronized (this) {
            try { toServer.onCompleted(); } catch (RuntimeException ignored) { }
        }
    }

    // =====================================================================
    // Messages FROM the server (DriverSession)
    // =====================================================================

    @Override
    public void onNext(ServerMessage message) {
        switch (message.getPayloadCase()) {
            case SESSION_ACK -> {
                reconnectAttempt = 0;                       // connected again: reset the backoff
                if (pinger != null) pinger.cancel(false);   // (after a reconnect, replace the old timer)
                int every = Math.max(1, message.getSessionAck().getPingIntervalSeconds());
                log.info("[{}] ONLINE  session={}  sending location every {}s", driverId,
                        message.getSessionAck().getSessionId(), every);
                pinger = scheduler.scheduleAtFixedRate(this::tick, every, every, TimeUnit.SECONDS);
            }
            case RIDE_OFFER -> onOffer(message.getRideOffer());
            case OFFER_OUTCOME -> {
                OfferOutcome o = message.getOfferOutcome();
                RideOffer offer = offers.remove(o.getOfferId());
                log.info("[{}] {} {}: {}", driverId, o.getConfirmed() ? "GOT RIDE" : "no ride", o.getRideId(), o.getMessage());
                if (o.getConfirmed() && offer != null) {
                    currentRide = offer;
                    phase = Phase.TO_PICKUP;
                }
            }
            case RIDE_CANCELLED -> {
                log.info("[{}] ride {} cancelled: {}", driverId,
                        message.getRideCancelled().getRideId(), message.getRideCancelled().getReason());
                currentRide = null;
                phase = Phase.CRUISING;
            }
            case PAYLOAD_NOT_SET -> { }
        }
    }

    @Override
    public void onError(Throwable t) {
        if (pinger != null) pinger.cancel(false);
        Status s = Status.fromThrowable(t);
        log.warn("[{}] session ended with error: {} {}", driverId, s.getCode(),
                s.getDescription() == null ? "" : s.getDescription());
        if (stopping) return;
        if (isRetryable(s.getCode())) {
            scheduleReconnect();
        } else {
            log.warn("[{}] not retrying {}: fix the cause and restart", driverId, s.getCode());
        }
    }

    @Override
    public void onCompleted() {
        if (pinger != null) pinger.cancel(false);
        log.info("[{}] server closed the session", driverId);
        if (!stopping) scheduleReconnect();
    }

    // =====================================================================
    // Step 9: reconnect with exponential backoff + jitter
    // =====================================================================

    /**
     * Retry only errors that might go away by themselves. Retrying a bad API key
     * (UNAUTHENTICATED) or an unknown driver (NOT_FOUND) would just hammer the
     * server forever. ALREADY_EXISTS = another session replaced us: don't fight it.
     */
    private static boolean isRetryable(Status.Code code) {
        return switch (code) {
            case UNAVAILABLE, UNKNOWN, INTERNAL, CANCELLED, DEADLINE_EXCEEDED, RESOURCE_EXHAUSTED -> true;
            default -> false;
        };
    }

    /**
     * Wait 1s, 2s, 4s, 8s ... up to 30s between attempts, plus a random 0-1s.
     * The jitter matters: when a server restarts, thousands of drivers would
     * otherwise all reconnect in the same millisecond (a "thundering herd").
     */
    private void scheduleReconnect() {
        reconnectAttempt++;
        long delayMs = Math.min(30_000, 1_000L << Math.min(reconnectAttempt - 1, 5)) + random.nextInt(1_000);
        log.info("[{}] reconnecting in {} ms (attempt {})", driverId, delayMs, reconnectAttempt);
        scheduler.schedule(() -> {
            if (!stopping) start();   // opens a NEW DriverSession and sends GoOnline again
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private void onOffer(RideOffer offer) {
        offers.put(offer.getOfferId(), offer);
        boolean accept = phase == Phase.CRUISING && random.nextDouble() < acceptRate;
        long thinkMs = 1000 + random.nextInt(2000);   // a human takes a moment to tap
        log.info("[{}] OFFER {}  ride {}  pickup {} km away  fare Rs {}  -> will {} in {} ms",
                driverId, offer.getOfferId(), offer.getRideId(),
                String.format("%.2f", offer.getDistanceToPickupKm()),
                offer.getEstimatedFare().getAmountMinor() / 100,
                accept ? "ACCEPT" : "REJECT", thinkMs);

        scheduler.schedule(() -> send(DriverMessage.newBuilder()
                .setOfferResponse(OfferResponse.newBuilder()
                        .setOfferId(offer.getOfferId())
                        .setDecision(accept ? OfferDecision.OFFER_DECISION_ACCEPT : OfferDecision.OFFER_DECISION_REJECT))
                .build()), thinkMs, TimeUnit.MILLISECONDS);
    }

    // =====================================================================
    // Every 2 seconds: move, then report
    // =====================================================================

    private void tick() {
        switch (phase) {
            case CRUISING -> wander();
            case TO_PICKUP -> {
                if (driveTo(currentRide.getPickup())) {
                    phase = Phase.AT_PICKUP;
                    log.info("[{}] at pickup, rider boarding ({}s)...", driverId, BOARDING_SECONDS);
                    scheduler.schedule(this::startTrip, BOARDING_SECONDS, TimeUnit.SECONDS);
                }
            }
            case AT_PICKUP -> { /* parked, waiting for the rider */ }
            case TO_DROP -> {
                boolean arrived = driveTo(currentRide.getDrop());
                sendTripPoint();                            // RecordTrip: one more point
                if (arrived) finishTrip();
            }
        }
        sendLocation();                                     // DriverSession: always keep the server updated
    }

    // =====================================================================
    // RecordTrip (client streaming)
    // =====================================================================

    /** Rider on board: open the RecordTrip stream. */
    private void startTrip() {
        RideOffer ride = currentRide;
        if (ride == null) return;   // cancelled while boarding

        // Client streaming: we pass an observer for the ONE reply, and get back
        // an observer to send our MANY points into.
        tripStream = stub.recordTrip(new StreamObserver<TripSummary>() {
            @Override
            public void onNext(TripSummary s) {              // called once, after we complete
                log.info("[{}] TRIP DONE  {}  {} points  {} km  {} s  fare Rs {}", driverId, s.getRideId(),
                        s.getPointsReceived(), String.format("%.2f", s.getDistanceKm()),
                        s.getDurationSeconds(), String.format("%.2f", s.getFare().getAmountMinor() / 100.0));
            }

            @Override
            public void onError(Throwable t) {
                Status st = Status.fromThrowable(t);
                log.warn("[{}] RecordTrip failed: {} {}", driverId, st.getCode(),
                        st.getDescription() == null ? "" : st.getDescription());
            }

            @Override
            public void onCompleted() { }
        });

        phase = Phase.TO_DROP;
        log.info("[{}] TRIP STARTED  ride {}  heading to drop", driverId, ride.getRideId());
        sendTripPoint();                                    // first point (at the pickup) starts the trip
    }

    private void sendTripPoint() {
        Instant now = Instant.now();
        synchronized (this) {
            if (tripStream == null) return;
            try {
            tripStream.onNext(TripPoint.newBuilder()
                    .setRideId(currentRide.getRideId())
                    .setLocation(point())
                    .setSpeedKmph(DEMO_SPEED_KMPH)
                    .setRecordedAt(Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano()))
                    .build());
            } catch (RuntimeException e) {
                log.debug("[{}] trip point not sent: {}", driverId, e.getMessage());
            }
        }
    }

    /** At the drop: close OUR side. That's the signal for the server to reply. */
    private void finishTrip() {
        log.info("[{}] at drop, closing RecordTrip stream", driverId);
        synchronized (this) {
            try { tripStream.onCompleted(); } catch (RuntimeException ignored) { }
        }
        tripStream = null;
        currentRide = null;
        phase = Phase.CRUISING;
    }

    // =====================================================================
    // Movement + location pings
    // =====================================================================

    private void sendLocation() {
        Instant now = Instant.now();
        send(DriverMessage.newBuilder()
                .setLocation(LocationPing.newBuilder()
                        .setLocation(point())
                        .setHeadingDegrees((headingDegrees % 360 + 360) % 360)
                        .setSpeedKmph(phase == Phase.CRUISING ? cruiseSpeedKmph : DEMO_SPEED_KMPH)
                        .setRecordedAt(Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano())))
                .build());
    }

    /** Move one step toward `to`. Returns true once we're there. */
    private boolean driveTo(GeoPoint to) {
        double stepKm = DEMO_SPEED_KMPH / 3600.0 * 2;
        double dLatKm = (to.getLatitude() - lat) * 111;
        double dLngKm = (to.getLongitude() - lng) * 111 * Math.cos(Math.toRadians(lat));
        double leftKm = Math.hypot(dLatKm, dLngKm);
        if (leftKm <= stepKm) {
            lat = to.getLatitude();
            lng = to.getLongitude();
            return true;
        }
        headingDegrees = Math.toDegrees(Math.atan2(dLngKm, dLatKm));
        lat += stepKm / leftKm * dLatKm / 111;
        lng += stepKm / leftKm * dLngKm / (111 * Math.cos(Math.toRadians(lat)));
        return false;
    }

    /** Cruise around near home, like a driver waiting for rides. */
    private void wander() {
        double km = cruiseSpeedKmph / 3600.0 * 2;
        double awayKm = Math.hypot((lat - homeLat) * 111, (lng - homeLng) * 108);
        if (awayKm > 1.0) {
            headingDegrees = Math.toDegrees(Math.atan2((homeLng - lng) * 108, (homeLat - lat) * 111));
        } else {
            headingDegrees += random.nextGaussian() * 20;
        }
        lat += km / 111.0 * Math.cos(Math.toRadians(headingDegrees));
        lng += km / (111.0 * Math.cos(Math.toRadians(lat))) * Math.sin(Math.toRadians(headingDegrees));
    }

    /** StreamObserver isn't thread-safe: serialize all writes to the DriverSession stream. */
    private synchronized void send(DriverMessage message) {
        try {
            toServer.onNext(message);
        } catch (RuntimeException e) {
            log.debug("[{}] could not send: {}", driverId, e.getMessage());
        }
    }

    private GeoPoint point() {
        return GeoPoint.newBuilder().setLatitude(lat).setLongitude(lng).build();
    }
}

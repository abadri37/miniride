package com.miniride.server.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Timestamp;
import com.miniride.proto.Headers;
import com.miniride.proto.v1.DriverMessage;
import com.miniride.proto.v1.DriverServiceGrpc;
import com.miniride.proto.v1.GeoPoint;
import com.miniride.proto.v1.GoOnline;
import com.miniride.proto.v1.OfferDecision;
import com.miniride.proto.v1.OfferResponse;
import com.miniride.proto.v1.RequestRideRequest;
import com.miniride.proto.v1.RequestRideResponse;
import com.miniride.proto.v1.RideServiceGrpc;
import com.miniride.proto.v1.RideStatus;
import com.miniride.proto.v1.ServerMessage;
import com.miniride.proto.v1.TripPoint;
import com.miniride.proto.v1.TripSummary;
import com.miniride.proto.v1.VehicleType;
import com.miniride.server.repository.RideRepository;
import com.miniride.server.repository.TripPointRepository;
import com.miniride.server.repository.TripRepository;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * END-TO-END: the real Spring app (gRPC server + JPA + Flyway) against a real
 * PostgreSQL started in Docker by Testcontainers. Exercises three call types:
 *
 *   1. DriverSession (bidi):       a scripted driver goes online and auto-accepts offers
 *   2. RequestRide (unary):        a rider books -> gets that driver
 *   3. RecordTrip (client stream): the driver streams 3 points -> gets one TripSummary
 *
 * Skipped automatically when Docker isn't running.
 */
@SpringBootTest(properties = {
        "spring.grpc.server.port=19091",            // fixed test port so the client knows where to connect
        "miniride.dispatch.offer-timeout=5s"
})
@Testcontainers(disabledWithoutDocker = true)
class RideFlowIT {

    // @ServiceConnection points spring.datasource.* at this container automatically
    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired RideRepository rides;
    @Autowired TripRepository trips;
    @Autowired TripPointRepository tripPoints;

    private ManagedChannel channel;

    @BeforeEach
    void connect() {
        channel = ManagedChannelBuilder.forAddress("localhost", 19091).usePlaintext().build();
    }

    @AfterEach
    void disconnect() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    private static ClientInterceptor as(String apiKey, String userId) {
        Metadata h = new Metadata();
        h.put(Headers.API_KEY, apiKey);
        h.put(Headers.USER_ID, userId);
        return MetadataUtils.newAttachHeadersInterceptor(h);
    }

    private static GeoPoint at(double lat, double lng) {
        return GeoPoint.newBuilder().setLatitude(lat).setLongitude(lng).build();
    }

    @Test
    void fullRide_bookAcceptAndCompleteTrip() throws Exception {
        var driverStub = DriverServiceGrpc.newStub(channel).withInterceptors(as("driver-app-secret", "driver-3"));
        var riderStub = RideServiceGrpc.newBlockingStub(channel).withInterceptors(as("rider-app-secret", "rider-1"));

        // ---- 1. BIDI: driver-3 goes online near Egmore and accepts every offer ----
        BlockingQueue<ServerMessage> received = new LinkedBlockingQueue<>();
        Object sendLock = new Object();
        @SuppressWarnings("unchecked")
        StreamObserver<DriverMessage>[] toServer = new StreamObserver[1];

        toServer[0] = driverStub.driverSession(new StreamObserver<>() {
            @Override public void onNext(ServerMessage m) {
                received.add(m);
                if (m.hasRideOffer()) {                                  // auto-accept
                    synchronized (sendLock) {
                        toServer[0].onNext(DriverMessage.newBuilder().setOfferResponse(OfferResponse.newBuilder()
                                .setOfferId(m.getRideOffer().getOfferId())
                                .setDecision(OfferDecision.OFFER_DECISION_ACCEPT)).build());
                    }
                }
            }
            @Override public void onError(Throwable t) { }
            @Override public void onCompleted() { }
        });
        synchronized (sendLock) {
            toServer[0].onNext(DriverMessage.newBuilder().setGoOnline(GoOnline.newBuilder()
                    .setDriverId("driver-3").setLocation(at(13.0732, 80.2609))).build());
        }
        ServerMessage first = received.poll(5, TimeUnit.SECONDS);
        assertThat(first).isNotNull();
        assertThat(first.hasSessionAck()).isTrue();

        // ---- 2. UNARY: rider-1 books an AUTO from Chennai Central ----
        RequestRideResponse booking = riderStub.withDeadlineAfter(20, TimeUnit.SECONDS)
                .requestRide(RequestRideRequest.newBuilder()
                        .setRiderId("rider-1")
                        .setVehicleType(VehicleType.VEHICLE_TYPE_AUTO)
                        .setPickup(at(13.0827, 80.2707))
                        .setDrop(at(13.0500, 80.2824))
                        .build());

        assertThat(booking.getDriver().getDriverId()).isEqualTo("driver-3");
        assertThat(booking.getStatus()).isEqualTo(RideStatus.RIDE_STATUS_DRIVER_ASSIGNED);
        assertThat(booking.getEstimatedFare().getAmountMinor()).isPositive();

        // ---- 3. CLIENT STREAMING: driver streams 3 points, closes, gets ONE summary ----
        CompletableFuture<TripSummary> summary = new CompletableFuture<>();
        StreamObserver<TripPoint> trip = driverStub.recordTrip(new StreamObserver<>() {
            @Override public void onNext(TripSummary s) { summary.complete(s); }
            @Override public void onError(Throwable t) { summary.completeExceptionally(t); }
            @Override public void onCompleted() { }
        });
        Instant t0 = Instant.now();
        GeoPoint[] route = { at(13.0827, 80.2707), at(13.0660, 80.2760), at(13.0500, 80.2824) };
        for (int i = 0; i < route.length; i++) {
            Instant t = t0.plusSeconds(60L * i);
            trip.onNext(TripPoint.newBuilder()
                    .setRideId(booking.getRideId())
                    .setLocation(route[i])
                    .setSpeedKmph(30)
                    .setRecordedAt(Timestamp.newBuilder().setSeconds(t.getEpochSecond()))
                    .build());
        }
        trip.onCompleted();                                              // "done" -> server replies

        TripSummary s = summary.get(10, TimeUnit.SECONDS);
        assertThat(s.getStatus()).isEqualTo(RideStatus.RIDE_STATUS_COMPLETED);
        assertThat(s.getPointsReceived()).isEqualTo(3);
        assertThat(s.getDistanceKm()).isBetween(3.5, 4.5);
        assertThat(s.getDurationSeconds()).isEqualTo(120);
        assertThat(s.getFare().getAmountMinor()).isPositive();

        // ---- 4. The database agrees ----
        assertThat(rides.findById(booking.getRideId()).orElseThrow().getStatus())
                .isEqualTo(com.miniride.server.domain.RideStatus.COMPLETED);
        assertThat(trips.findById(booking.getRideId())).isPresent();
        assertThat(tripPoints.findByRideIdOrderBySeq(booking.getRideId())).hasSize(3);

        synchronized (sendLock) {
            toServer[0].onCompleted();
        }
    }

    @Test
    void bookingForSomeoneElseIsPermissionDenied() {
        var riderStub = RideServiceGrpc.newBlockingStub(channel).withInterceptors(as("rider-app-secret", "rider-1"));
        assertThatThrownBy(() -> riderStub.requestRide(RequestRideRequest.newBuilder()
                        .setRiderId("rider-2")
                        .setVehicleType(VehicleType.VEHICLE_TYPE_CAR)
                        .setPickup(at(13.0418, 80.2341)).setDrop(at(13.0827, 80.2707)).build()))
                .isInstanceOf(StatusRuntimeException.class)
                .extracting(e -> ((StatusRuntimeException) e).getStatus().getCode())
                .isEqualTo(Status.Code.PERMISSION_DENIED);
    }

    @Test
    void unknownRideCantBeTracked() {
        var riderStub = RideServiceGrpc.newBlockingStub(channel).withInterceptors(as("rider-app-secret", "rider-1"));
        assertThatThrownBy(() -> riderStub.trackRide(com.miniride.proto.v1.TrackRideRequest.newBuilder()
                        .setRideId("ride-nope").build()).hasNext())
                .extracting(e -> ((StatusRuntimeException) e).getStatus().getCode())
                .isEqualTo(Status.Code.NOT_FOUND);
    }
}

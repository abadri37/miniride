package com.miniride.rider;

import com.miniride.proto.v1.GeoPoint;
import com.miniride.proto.v1.Money;
import com.miniride.proto.v1.RequestRideRequest;
import com.miniride.proto.v1.RequestRideResponse;
import com.miniride.proto.v1.RideServiceGrpc;
import com.miniride.proto.v1.RideUpdate;
import com.miniride.proto.v1.TrackRideRequest;
import com.miniride.proto.v1.VehicleType;
import com.miniride.proto.Headers;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 1. Books a ride with a UNARY call:      stub.requestRide(request) -> response
 * 2. Then watches it with SERVER STREAMING: stub.trackRide(request) -> Iterator of updates
 *
 * Watch someone else's ride ("share trip") without booking:
 *   --watch=ride-1a2b3c4d --viewer=friend-1
 *
 * Options (all optional):
 *   --rider=rider-1
 *   --vehicle=AUTO              BIKE | AUTO | CAR | UNSPECIFIED (to see validation)
 *   --pickup=13.0827,80.2707    lat,lng (default: Chennai Central)
 *   --drop=13.0500,80.2824      lat,lng (default: Marina Beach)
 *   --deadline-ms=30000         (matching now waits for drivers to accept)
 *   --no-track                  book only, don't watch
 *   --as=rider-2                send x-user-id as someone else (to see PERMISSION_DENIED)
 */
@Component
class RequestRideCommand implements ApplicationRunner {

    private final RideServiceGrpc.RideServiceBlockingStub rides;

    RequestRideCommand(RideServiceGrpc.RideServiceBlockingStub rides) {
        this.rides = rides;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (args.containsOption("watch")) {
            String viewer = opt(args, "viewer", "friend-1");
            track(asUser(viewer), opt(args, "watch", ""), viewer);
            return;
        }
        String riderId = opt(args, "rider", "rider-1");
        // Per-call header: WHO is using the app. Normally the logged-in user = the rider.
        RideServiceGrpc.RideServiceBlockingStub stub = asUser(opt(args, "as", riderId));
        String rideId = book(stub, args);
        if (rideId != null && !args.containsOption("no-track")) {
            track(stub, rideId, riderId);
        }
    }

    /** A copy of the stub that adds x-user-id to every call made through it. */
    private RideServiceGrpc.RideServiceBlockingStub asUser(String userId) {
        Metadata headers = new Metadata();
        headers.put(Headers.USER_ID, userId);
        return rides.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    /** UNARY: book a ride. Returns the ride id, or null if it failed. */
    private String book(RideServiceGrpc.RideServiceBlockingStub stub, ApplicationArguments args) {
        String riderId = opt(args, "rider", "rider-1");
        String vehicle = opt(args, "vehicle", "AUTO").toUpperCase();
        GeoPoint pickup = point(opt(args, "pickup", "13.0827,80.2707"));
        GeoPoint drop = point(opt(args, "drop", "13.0500,80.2824"));
        long deadlineMs = Long.parseLong(opt(args, "deadline-ms", "30000"));

        RequestRideRequest request = RequestRideRequest.newBuilder()
                .setRiderId(riderId)
                .setVehicleType(VehicleType.valueOf("VEHICLE_TYPE_" + vehicle))
                .setPickup(pickup)
                .setDrop(drop)
                .build();

        System.out.printf("%n>>> RequestRide  rider=%s  vehicle=%s  deadline=%dms%n", riderId, vehicle, deadlineMs);
        long start = System.nanoTime();
        try {
            // ALWAYS set a deadline. Without one, a stuck server means this call waits forever.
            // withDeadlineAfter returns a NEW stub; the injected one is unchanged.
            RequestRideResponse r = stub
                    .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .requestRide(request);

            System.out.printf("<<< OK in %d ms%n", elapsedMs(start));
            System.out.printf("    ride:     %s  [%s]%n", r.getRideId(), r.getStatus());
            System.out.printf("    driver:   %s (%s) %s %s, rating %.1f%n",
                    r.getDriver().getName(), r.getDriver().getDriverId(),
                    r.getDriver().getVehicleType(), r.getDriver().getVehicleNumber(), r.getDriver().getRating());
            System.out.printf("    ETA:      %d min%n", Math.round(r.getEtaSeconds() / 60.0));
            System.out.printf("    distance: %.2f km%n", r.getEstimatedDistanceKm());
            System.out.printf("    fare:     %s%n", rupees(r.getEstimatedFare()));
            System.out.printf("    (share trip: --watch=%s)%n", r.getRideId());
            return r.getRideId();

        } catch (StatusRuntimeException e) {
            // A failed gRPC call arrives as an exception carrying a Status: code + description.
            Status s = e.getStatus();
            System.out.printf("<<< FAILED in %d ms: %s%n    %s%n", elapsedMs(start), s.getCode(), s.getDescription());
            return null;
        }
    }

    /**
     * SERVER STREAMING with the blocking stub: the call returns an Iterator.
     * Each hasNext() waits for the server's next push. The loop ends when the
     * server calls onCompleted() (ride finished/cancelled). Ctrl+C cancels the
     * call, and the server's cancel handler removes us as a watcher.
     *
     * Step 9: if the stream breaks with UNAVAILABLE (server restarted, network
     * blip), we RESUBSCRIBE with backoff. That's safe because the server sends
     * the current state first on every new subscription, so we just pick up
     * where we left off.
     */
    private void track(RideServiceGrpc.RideServiceBlockingStub stub, String rideId, String viewerId) {
        System.out.printf("%n>>> TrackRide  ride=%s  viewer=%s   (Ctrl+C to stop)%n", rideId, viewerId);
        DateTimeFormatter hhmmss = DateTimeFormatter.ofPattern("HH:mm:ss");
        int failures = 0;
        while (true) {
            try {
                Iterator<RideUpdate> updates = stub
                        .withDeadlineAfter(30, TimeUnit.MINUTES)     // streams get long deadlines, but still one
                        .trackRide(TrackRideRequest.newBuilder().setRideId(rideId).setViewerId(viewerId).build());

                while (updates.hasNext()) {                          // blocks until the next update arrives
                    RideUpdate u = updates.next();
                    failures = 0;                                    // healthy again
                    String where = u.hasDriverLocation()
                            ? String.format("driver @ %.5f,%.5f", u.getDriverLocation().getLatitude(), u.getDriverLocation().getLongitude())
                            : "no driver yet";
                    System.out.printf("  %s  %-28s %-34s ETA %3ds  %s%n",
                            LocalTime.now().format(hhmmss), u.getStatus(), where, u.getEtaSeconds(), u.getMessage());
                }
                System.out.println("<<< stream ended by server");
                return;
            } catch (StatusRuntimeException e) {
                Status.Code code = e.getStatus().getCode();
                if (code == Status.Code.UNAVAILABLE && failures < 6) {
                    failures++;
                    long waitMs = Math.min(30_000, 1_000L << (failures - 1));   // 1s, 2s, 4s ... max 30s
                    System.out.printf("  !! connection lost (%s), resubscribing in %d s (attempt %d)%n",
                            code, waitMs / 1000, failures);
                    sleep(waitMs);
                    continue;
                }
                System.out.printf("<<< stream ended: %s %s%n", code,
                        e.getStatus().getDescription() == null ? "" : e.getStatus().getDescription());
                return;
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String opt(ApplicationArguments args, String name, String fallback) {
        List<String> values = args.getOptionValues(name);
        return (values == null || values.isEmpty()) ? fallback : values.get(0);
    }

    private static GeoPoint point(String latLng) {
        String[] p = latLng.split(",");
        return GeoPoint.newBuilder()
                .setLatitude(Double.parseDouble(p[0].trim()))
                .setLongitude(Double.parseDouble(p[1].trim()))
                .build();
    }

    private static String rupees(Money m) {
        return String.format("Rs %.2f", m.getAmountMinor() / 100.0);
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}

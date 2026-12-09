package com.miniride.server.grpc;

import com.google.protobuf.Timestamp;
import com.miniride.proto.v1.RideUpdate;
import com.miniride.server.ride.RideEventPublisher;
import com.miniride.server.ride.RideSnapshot;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Everyone currently watching a ride over TrackRide:  rideId -> set of open streams.
 *
 * publish() is the BROADCAST: one driver ping -> one RideUpdate -> sent to every
 * watcher of that ride (the rider + anyone they shared the trip with).
 */
@Component
public class RideWatchers implements RideEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(RideWatchers.class);

    /** One open TrackRide stream. */
    private static final class Watcher {
        final String rideId;
        final String viewerId;
        final ServerCallStreamObserver<RideUpdate> out;
        private boolean closed;

        Watcher(String rideId, String viewerId, ServerCallStreamObserver<RideUpdate> out) {
            this.rideId = rideId;
            this.viewerId = viewerId;
            this.out = out;
        }

        /** StreamObserver isn't thread-safe; pings for one ride can arrive on different threads. */
        synchronized boolean send(RideUpdate update) {
            if (closed || out.isCancelled()) return false;
            try {
                out.onNext(update);
                return true;
            } catch (RuntimeException e) {
                closed = true;
                return false;
            }
        }

        synchronized void fail(Status status) {
            if (closed) return;
            closed = true;
            try { out.onError(status.asRuntimeException()); } catch (RuntimeException ignored) { }
        }

        synchronized void complete() {
            if (closed) return;
            closed = true;
            try { out.onCompleted(); } catch (RuntimeException ignored) { }
        }
    }

    private final Map<String, Set<Watcher>> byRide = new ConcurrentHashMap<>();

    /** Add a watcher and send them the current state straight away. */
    void subscribe(String rideId, String viewerId, ServerCallStreamObserver<RideUpdate> out, RideSnapshot current) {
        Watcher w = new Watcher(rideId, viewerId, out);

        // When the viewer goes away (Ctrl+C, app closed, deadline), gRPC runs this.
        // Must be registered before trackRide() returns.
        out.setOnCancelHandler(() -> {
            remove(w);
            log.info("[{}] {} stopped watching ({} left)", rideId, viewerId, count(rideId));
        });

        byRide.computeIfAbsent(rideId, k -> ConcurrentHashMap.newKeySet()).add(w);
        w.send(toProto(current));
        log.info("[{}] {} is watching ({} watcher(s))", rideId, viewerId, count(rideId));
    }

    @Override
    public void publish(RideSnapshot snapshot) {
        Set<Watcher> watchers = byRide.get(snapshot.rideId());
        if (watchers == null || watchers.isEmpty()) return;
        RideUpdate update = toProto(snapshot);      // build once, send to all
        for (Watcher w : watchers) {
            if (!w.send(update)) remove(w);         // that viewer is gone
        }
    }

    @Override
    public void close(RideSnapshot finalSnapshot) {
        Set<Watcher> watchers = byRide.remove(finalSnapshot.rideId());
        if (watchers == null) return;
        RideUpdate last = toProto(finalSnapshot);
        for (Watcher w : watchers) {
            w.send(last);
            w.complete();                            // server ends the stream: client's loop finishes
        }
        log.info("[{}] closed {} watcher stream(s): {}", finalSnapshot.rideId(), watchers.size(), finalSnapshot.status());
    }

    /** Server shutting down: end every TrackRide stream with the given status. Returns how many. */
    public int closeAll(Status status) {
        int n = 0;
        for (Set<Watcher> watchers : byRide.values()) {
            for (Watcher w : watchers) { w.fail(status); n++; }
        }
        byRide.clear();
        return n;
    }

    private void remove(Watcher w) {
        Set<Watcher> watchers = byRide.get(w.rideId);
        if (watchers != null) watchers.remove(w);
    }

    private int count(String rideId) {
        Set<Watcher> watchers = byRide.get(rideId);
        return watchers == null ? 0 : watchers.size();
    }

    static RideUpdate toProto(RideSnapshot s) {
        RideUpdate.Builder b = RideUpdate.newBuilder()
                .setRideId(s.rideId())
                .setStatus(ProtoMapper.toProto(s.status()))
                .setEtaSeconds(s.etaSeconds())
                .setMessage(s.message())
                .setUpdatedAt(Timestamp.newBuilder().setSeconds(s.at().getEpochSecond()).setNanos(s.at().getNano()));
        if (s.driverLat() != null) {
            b.setDriverLocation(ProtoMapper.geo(s.driverLat(), s.driverLng()));
        }
        return b.build();
    }
}

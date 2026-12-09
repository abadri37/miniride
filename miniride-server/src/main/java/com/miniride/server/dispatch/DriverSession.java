package com.miniride.server.dispatch;

import com.miniride.proto.v1.ServerMessage;
import com.miniride.server.domain.VehicleType;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One connected driver = one open DriverSession bidi stream.
 *
 * Wraps the stream's outbound StreamObserver. IMPORTANT: StreamObserver is NOT
 * thread-safe, and we write to it from several threads (the driver's own
 * inbound thread sends the SessionAck; RequestRide threads send offers), so
 * every write goes through a synchronized method.
 */
public final class DriverSession {

    private final String driverId;
    private final String sessionId;
    private final VehicleType vehicleType;
    private final StreamObserver<ServerMessage> out;

    /** At most one open offer per driver, so two riders can't offer the same driver at once. */
    private final AtomicReference<String> pendingOfferId = new AtomicReference<>();
    private boolean closed;

    public DriverSession(String driverId, String sessionId, VehicleType vehicleType, StreamObserver<ServerMessage> out) {
        this.driverId = driverId;
        this.sessionId = sessionId;
        this.vehicleType = vehicleType;
        this.out = out;
    }

    /** Push a message to the driver. Returns false if the stream is already gone. */
    public synchronized boolean send(ServerMessage message) {
        if (closed) return false;
        try {
            out.onNext(message);
            return true;
        } catch (RuntimeException e) {   // e.g. the client already cancelled
            closed = true;
            return false;
        }
    }

    /** End the stream normally (server side). */
    public synchronized void complete() {
        if (closed) return;
        closed = true;
        try { out.onCompleted(); } catch (RuntimeException ignored) { }
    }

    /** End the stream with an error status (server side). */
    public synchronized void fail(Status status) {
        if (closed) return;
        closed = true;
        try { out.onError(status.asRuntimeException()); } catch (RuntimeException ignored) { }
    }

    /** The client side went away; just stop writing. */
    public synchronized void markClosed() {
        closed = true;
    }

    boolean tryReserveOffer(String offerId) { return pendingOfferId.compareAndSet(null, offerId); }
    void releaseOffer(String offerId)       { pendingOfferId.compareAndSet(offerId, null); }

    public String driverId()         { return driverId; }
    public String sessionId()        { return sessionId; }
    public VehicleType vehicleType() { return vehicleType; }
}

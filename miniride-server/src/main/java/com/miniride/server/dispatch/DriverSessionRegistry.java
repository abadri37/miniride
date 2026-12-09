package com.miniride.server.dispatch;

import io.grpc.Status;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * driverId -> open stream. This is the "open streams live in memory" part:
 * a stream is a live connection to THIS server process, so it can't be in a DB.
 */
@Component
public class DriverSessionRegistry {

    private final Map<String, DriverSession> sessions = new ConcurrentHashMap<>();

    /** Register a session; returns the previous one for this driver (if they reconnected), or null. */
    public DriverSession register(DriverSession session) {
        return sessions.put(session.driverId(), session);
    }

    /** Remove only if it's still THIS session (a newer reconnect may have replaced it). */
    public boolean remove(DriverSession session) {
        return sessions.remove(session.driverId(), session);
    }

    public Optional<DriverSession> get(String driverId) {
        return Optional.ofNullable(sessions.get(driverId));
    }

    /** Server shutting down: end every driver stream with the given status. Returns how many. */
    public int closeAll(Status status) {
        int n = sessions.size();
        sessions.values().forEach(s -> s.fail(status));
        sessions.clear();
        return n;
    }

    public int size() {
        return sessions.size();
    }
}

package com.miniride.server.grpc;

import com.miniride.server.dispatch.DriverSessionRegistry;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * Graceful shutdown for LONG-LIVED streams.
 *
 * The gRPC server's grace period waits for in-flight calls to finish, but a
 * DriverSession or TrackRide stream may never finish on its own. So as soon as
 * shutdown starts, we end them ourselves with UNAVAILABLE ("try again"), which
 * tells well-behaved clients to reconnect (to another instance, or to us after
 * the restart) instead of hanging until the grace period runs out.
 */
@Component
class StreamShutdown implements ApplicationListener<ContextClosedEvent> {

    private static final Logger log = LoggerFactory.getLogger(StreamShutdown.class);

    private final DriverSessionRegistry sessions;
    private final RideWatchers watchers;

    StreamShutdown(DriverSessionRegistry sessions, RideWatchers watchers) {
        this.sessions = sessions;
        this.watchers = watchers;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        Status goAway = Status.UNAVAILABLE.withDescription("server shutting down, please reconnect");
        int drivers = sessions.closeAll(goAway);
        int viewers = watchers.closeAll(goAway);
        log.info("Shutdown: closed {} driver stream(s) and {} TrackRide stream(s) with UNAVAILABLE", drivers, viewers);
    }
}

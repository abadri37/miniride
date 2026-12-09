package com.miniride.server.observability;

import com.miniride.proto.Headers;
import io.grpc.ForwardingServerCall;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One access-log line per call, written when the call ENDS:
 *   CALL miniride.v1.RideService/RequestRide user=rider-1 -> OK (2381 ms)
 *
 * It wraps the ServerCall and overrides close(), the single point every call
 * passes through at the end, whether it succeeded, failed, or was rejected by
 * another interceptor. For streams, the time is how long the stream was open.
 */
public class LoggingInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger("grpc.access");

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {

        long start = System.nanoTime();
        String method = call.getMethodDescriptor().getFullMethodName();
        String user = headers.get(Headers.USER_ID);

        ServerCall<ReqT, RespT> logged = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
            @Override
            public void close(Status status, Metadata trailers) {
                long ms = (System.nanoTime() - start) / 1_000_000;
                if (status.isOk()) {
                    log.info("CALL {} user={} -> OK ({} ms)", method, user, ms);
                } else {
                    log.info("CALL {} user={} -> {} {} ({} ms)", method, user, status.getCode(),
                            status.getDescription() == null ? "" : status.getDescription(), ms);
                }
                super.close(status, trailers);
            }
        };
        return next.startCall(logged, headers);
    }
}

package com.miniride.server.grpc;

import com.miniride.server.ride.DriverNotFoundException;
import com.miniride.server.ride.NoDriverAvailableException;
import com.miniride.server.ride.RideNotFoundException;
import com.miniride.server.ride.RideRequestTimeoutException;
import com.miniride.server.ride.RiderNotFoundException;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.exception.GrpcExceptionHandler;
import org.springframework.stereotype.Component;

/**
 * ONE place that turns exceptions into gRPC status codes, for any exception a
 * service method THROWS (the gRPC version of @ControllerAdvice).
 * Service code can now just throw; no try/catch per method.
 */
@Component
class GrpcErrorHandler implements GrpcExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GrpcErrorHandler.class);

    @Override
    public StatusException handleException(Throwable e) {
        Status status;
        if (e instanceof StatusRuntimeException sre) {
            status = sre.getStatus();                                   // already a gRPC status: keep it
        } else if (e instanceof RiderNotFoundException || e instanceof RideNotFoundException
                || e instanceof DriverNotFoundException) {
            status = Status.NOT_FOUND.withDescription(e.getMessage());
        } else if (e instanceof IllegalArgumentException) {
            status = Status.INVALID_ARGUMENT.withDescription(e.getMessage());
        } else if (e instanceof NoDriverAvailableException || e instanceof IllegalStateException) {
            status = Status.FAILED_PRECONDITION.withDescription(e.getMessage());
        } else if (e instanceof RideRequestTimeoutException) {
            status = Status.DEADLINE_EXCEEDED.withDescription(e.getMessage());
        } else {
            log.error("Unexpected error in gRPC call", e);              // full details stay in OUR log
            status = Status.INTERNAL.withDescription("Unexpected server error");   // never leak internals
        }
        return status.asException();
    }
}

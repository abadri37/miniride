package com.miniride.server.security;

import com.miniride.proto.Headers;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;

/**
 * Runs BEFORE any service method, for every call (like a servlet Filter).
 *
 *  1. Authentication: is x-api-key a known app key?        no  -> UNAUTHENTICATED
 *                     is x-user-id present?                 no  -> UNAUTHENTICATED
 *  2. Authorization:  rider app calling RideService,
 *                     driver app calling DriverService?     no  -> PERMISSION_DENIED
 *  3. Put the Caller into the gRPC Context and continue.
 *
 * Rejecting = close the call with a status and return an empty listener,
 * so the service method is never invoked.
 */
public class AuthInterceptor implements ServerInterceptor {

    private final AuthProperties props;

    public AuthInterceptor(AuthProperties props) {
        this.props = props;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {

        String service = call.getMethodDescriptor().getServiceName();

        // Standard infrastructure services stay open (tools, load balancers, k8s probes)
        if (service != null && (service.startsWith("grpc.health.") || service.startsWith("grpc.reflection."))) {
            return next.startCall(call, headers);
        }

        // 1. Authentication
        // Check for a missing header BEFORE the map lookup: the map is immutable
        // (Map.copyOf), and immutable maps throw NullPointerException on get(null).
        String apiKey = headers.get(Headers.API_KEY);
        Role role = apiKey == null ? null : props.apiKeys().get(apiKey);
        if (role == null) {
            return reject(call, Status.UNAUTHENTICATED.withDescription("missing or invalid x-api-key"));
        }
        String userId = headers.get(Headers.USER_ID);
        if (userId == null || userId.isBlank()) {
            return reject(call, Status.UNAUTHENTICATED.withDescription("missing x-user-id"));
        }

        // 2. Authorization: which app may call which service
        Role required = "miniride.v1.DriverService".equals(service) ? Role.DRIVER : Role.RIDER;
        if (role != required) {
            return reject(call, Status.PERMISSION_DENIED
                    .withDescription(role + " app may not call " + service));
        }

        // 3. Attach the caller to this call's Context and hand over to the next interceptor / the service
        Context ctx = Context.current().withValue(Caller.KEY, new Caller(userId, role));
        return Contexts.interceptCall(ctx, call, headers, next);
    }

    private static <ReqT, RespT> ServerCall.Listener<ReqT> reject(ServerCall<ReqT, RespT> call, Status status) {
        call.close(status, new Metadata());
        return new ServerCall.Listener<>() { };   // ignore anything the client sends
    }
}

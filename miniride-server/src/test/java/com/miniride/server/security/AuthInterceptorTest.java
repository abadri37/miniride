package com.miniride.server.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.miniride.proto.Headers;
import com.miniride.proto.v1.RequestRideRequest;
import com.miniride.proto.v1.RequestRideResponse;
import com.miniride.proto.v1.RideServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests the AuthInterceptor with an IN-PROCESS gRPC server: a real gRPC server
 * and channel, but in memory (no ports, no network, no Spring). Fast, and it
 * exercises the real interceptor + metadata + status code machinery.
 */
class AuthInterceptorTest {

    /** A tiny fake service: replies with the caller id the interceptor put in the Context. */
    static class EchoCallerService extends RideServiceGrpc.RideServiceImplBase {
        @Override
        public void requestRide(RequestRideRequest request, StreamObserver<RequestRideResponse> out) {
            out.onNext(RequestRideResponse.newBuilder().setRideId("caller=" + Caller.current().userId()).build());
            out.onCompleted();
        }
    }

    private Server server;
    private ManagedChannel channel;

    @BeforeEach
    void start() throws Exception {
        String name = InProcessServerBuilder.generateName();
        AuthProperties props = new AuthProperties(Map.of("rider-key", Role.RIDER, "driver-key", Role.DRIVER));
        server = InProcessServerBuilder.forName(name)
                .directExecutor()
                .addService(ServerInterceptors.intercept(new EchoCallerService(), new AuthInterceptor(props)))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    private RideServiceGrpc.RideServiceBlockingStub stub(String apiKey, String userId) {
        Metadata headers = new Metadata();
        if (apiKey != null) headers.put(Headers.API_KEY, apiKey);
        if (userId != null) headers.put(Headers.USER_ID, userId);
        return RideServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    @Test
    void noApiKeyIsUnauthenticated() {
        assertThatThrownBy(() -> stub(null, "rider-1").requestRide(RequestRideRequest.getDefaultInstance()))
                .isInstanceOf(StatusRuntimeException.class)
                .extracting(e -> ((StatusRuntimeException) e).getStatus().getCode())
                .isEqualTo(Status.Code.UNAUTHENTICATED);
    }

    @Test
    void noUserIdIsUnauthenticated() {
        assertThatThrownBy(() -> stub("rider-key", null).requestRide(RequestRideRequest.getDefaultInstance()))
                .extracting(e -> ((StatusRuntimeException) e).getStatus().getCode())
                .isEqualTo(Status.Code.UNAUTHENTICATED);
    }

    @Test
    void driverAppCallingRideServiceIsPermissionDenied() {
        assertThatThrownBy(() -> stub("driver-key", "driver-1").requestRide(RequestRideRequest.getDefaultInstance()))
                .extracting(e -> ((StatusRuntimeException) e).getStatus().getCode())
                .isEqualTo(Status.Code.PERMISSION_DENIED);
    }

    @Test
    void validHeadersReachTheServiceWithCallerInContext() {
        RequestRideResponse response = stub("rider-key", "rider-1").requestRide(RequestRideRequest.getDefaultInstance());
        assertThat(response.getRideId()).isEqualTo("caller=rider-1");
    }
}

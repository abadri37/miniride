package com.miniride.rider;

import com.miniride.proto.Headers;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelBuilderCustomizer;

/** Settings for the "miniride" channel (connection) used by every stub in this app. */
@Configuration(proxyBeanMethods = false)
class GrpcClientConfig {

    /** Step 8: the APP's api key is the same for every call, so attach it once, on the channel. */
    @Bean
    GrpcChannelBuilderCustomizer<?> apiKeyHeader(@Value("${miniride.api-key}") String apiKey) {
        Metadata headers = new Metadata();
        headers.put(Headers.API_KEY, apiKey);
        return GrpcChannelBuilderCustomizer.matching("miniride",
                builder -> builder.intercept(MetadataUtils.newAttachHeadersInterceptor(headers)));
    }

    /**
     * Step 9: keepalive. Send an HTTP/2 PING every 30 s of silence so a long
     * TrackRide stream isn't silently dropped by a proxy/NAT, and a dead server is
     * noticed within ~10 s. (The server must permit this: permit.time: 20s.)
     */
    @Bean
    GrpcChannelBuilderCustomizer<?> keepAlive() {
        return GrpcChannelBuilderCustomizer.matching("miniride", builder -> builder
                .keepAliveTime(30, TimeUnit.SECONDS)
                .keepAliveTimeout(10, TimeUnit.SECONDS)
                .keepAliveWithoutCalls(true));
    }

    /**
     * Step 9: a "service config" = per-method defaults, applied by the channel.
     *
     *  - RequestRide: default deadline 30 s, NO retry. It creates a ride, so
     *    retrying after a lost response could book twice (not idempotent).
     *  - TrackRide: retried on UNAVAILABLE with exponential backoff. Safe: it only
     *    reads. gRPC only retries BEFORE the first response arrives; resuming a
     *    stream that broke midway is done by our own code (RequestRideCommand.track).
     *
     * Numbers must be Doubles and durations strings like "0.5s" (it mirrors JSON).
     */
    @Bean
    GrpcChannelBuilderCustomizer<?> serviceConfig() {
        Map<String, Object> requestRide = Map.of(
                "name", List.of(Map.of("service", "miniride.v1.RideService", "method", "RequestRide")),
                "timeout", "30s");
        Map<String, Object> trackRide = Map.of(
                "name", List.of(Map.of("service", "miniride.v1.RideService", "method", "TrackRide")),
                "retryPolicy", Map.of(
                        "maxAttempts", 4.0,
                        "initialBackoff", "0.5s",
                        "maxBackoff", "5s",
                        "backoffMultiplier", 2.0,
                        "retryableStatusCodes", List.of("UNAVAILABLE")));
        Map<String, Object> config = Map.of("methodConfig", List.of(requestRide, trackRide));
        return GrpcChannelBuilderCustomizer.matching("miniride",
                builder -> builder.defaultServiceConfig(config).enableRetry());
    }
}

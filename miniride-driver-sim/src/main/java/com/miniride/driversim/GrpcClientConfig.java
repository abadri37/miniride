package com.miniride.driversim;

import com.miniride.proto.Headers;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelBuilderCustomizer;

/**
 * Channel-level header: the APP's api key is the same for every call this app
 * makes, so we attach it once, on the "miniride" channel, with a client interceptor.
 */
@Configuration(proxyBeanMethods = false)
class GrpcClientConfig {

    @Bean
    GrpcChannelBuilderCustomizer<?> apiKeyHeader(@Value("${miniride.api-key}") String apiKey) {
        Metadata headers = new Metadata();
        headers.put(Headers.API_KEY, apiKey);
        return GrpcChannelBuilderCustomizer.matching("miniride",
                builder -> builder.intercept(MetadataUtils.newAttachHeadersInterceptor(headers)));
    }

    /** Step 9: keepalive pings so an idle DriverSession isn't silently dropped, and a dead server is noticed fast. */
    @Bean
    GrpcChannelBuilderCustomizer<?> keepAlive() {
        return GrpcChannelBuilderCustomizer.matching("miniride", builder -> builder
                .keepAliveTime(30, TimeUnit.SECONDS)
                .keepAliveTimeout(10, TimeUnit.SECONDS)
                .keepAliveWithoutCalls(true));
    }
}

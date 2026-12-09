package com.miniride.server.security;

import com.miniride.server.observability.LoggingInterceptor;
import io.grpc.ServerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.grpc.server.GlobalServerInterceptor;

/**
 * Registers our interceptors for ALL gRPC services.
 * Lower @Order runs first: logging wraps auth, so even rejected calls get logged.
 */
@Configuration(proxyBeanMethods = false)
class InterceptorConfig {

    @Bean
    @Order(10)
    @GlobalServerInterceptor
    ServerInterceptor loggingInterceptor() {
        return new LoggingInterceptor();
    }

    @Bean
    @Order(20)
    @GlobalServerInterceptor
    ServerInterceptor authInterceptor(AuthProperties props) {
        return new AuthInterceptor(props);
    }
}

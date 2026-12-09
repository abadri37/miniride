package com.miniride.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * MiniRide gRPC server: gRPC on port 9090, PostgreSQL for durable data,
 * in-memory registry for live driver positions.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class MiniRideServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(MiniRideServerApplication.class, args);
    }
}

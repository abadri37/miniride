package com.miniride.driversim;

import com.miniride.proto.v1.DriverServiceGrpc;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.grpc.client.ImportGrpcClients;

/**
 * Simulates several drivers, each with its own DriverSession bidi stream.
 *
 * Streaming calls need the ASYNC stub (DriverServiceStub): the blocking stub
 * can't send and receive at the same time.
 *
 * Runs until you press Ctrl+C; then each driver sends GoOffline and closes its stream.
 */
@SpringBootApplication(proxyBeanMethods = false)
@ImportGrpcClients(target = "miniride", types = DriverServiceGrpc.DriverServiceStub.class)
public class DriverSimApplication {
    public static void main(String[] args) {
        SpringApplication.run(DriverSimApplication.class, args);
    }
}

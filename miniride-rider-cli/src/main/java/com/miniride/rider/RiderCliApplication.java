package com.miniride.rider;

import com.miniride.proto.v1.RideServiceGrpc;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.grpc.client.ImportGrpcClients;

/**
 * Rider command-line client.
 *
 * @ImportGrpcClients creates a RideServiceBlockingStub bean wired to the
 * channel named "miniride" (address in application.yml). You inject the stub
 * like any other bean; Spring manages the underlying channel (connection).
 */
@SpringBootApplication(proxyBeanMethods = false)
@ImportGrpcClients(target = "miniride", types = RideServiceGrpc.RideServiceBlockingStub.class)
public class RiderCliApplication {
    public static void main(String[] args) {
        // Run the command, then exit (closes the gRPC channel cleanly)
        System.exit(SpringApplication.exit(SpringApplication.run(RiderCliApplication.class, args)));
    }
}

package com.miniride.driversim;

import com.miniride.proto.v1.DriverServiceGrpc;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Starts the simulated drivers.
 *
 * Options:
 *   --drivers=driver-1,driver-3     which drivers to bring online (default: all 6)
 *   --accept-rate=0.8               chance a driver accepts an offer (0.0 - 1.0)
 */
@Component
class DriverSimulator implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DriverSimulator.class);

    /** Starting spots in Chennai (same as the seeded drivers' home areas). */
    private static final Map<String, double[]> HOME = Map.of(
            "driver-1", new double[] {13.0850, 80.2101},   // Anna Nagar  (CAR)
            "driver-2", new double[] {13.0418, 80.2341},   // T. Nagar    (CAR)
            "driver-3", new double[] {13.0732, 80.2609},   // Egmore      (AUTO)
            "driver-4", new double[] {13.0368, 80.2676},   // Mylapore    (AUTO)
            "driver-5", new double[] {13.0067, 80.2206},   // Guindy      (BIKE)
            "driver-6", new double[] {13.0012, 80.2565});  // Adyar       (BIKE)

    private final DriverServiceGrpc.DriverServiceStub stub;
    // Non-daemon threads: they keep the JVM running until Ctrl+C.
    // A thread pool only creates its threads when the first task arrives, so we start
    // them up front (see the constructor). Otherwise main() returns before any task is
    // scheduled, only gRPC's daemon threads are left, and the JVM exits straight away.
    private final ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(4);
    private final List<SimulatedDriver> drivers = new ArrayList<>();

    DriverSimulator(DriverServiceGrpc.DriverServiceStub stub) {
        this.stub = stub;
        scheduler.prestartAllCoreThreads();
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> ids = args.containsOption("drivers")
                ? Arrays.asList(args.getOptionValues("drivers").get(0).split(","))
                : HOME.keySet().stream().sorted().toList();
        double acceptRate = args.containsOption("accept-rate")
                ? Double.parseDouble(args.getOptionValues("accept-rate").get(0)) : 0.8;

        log.info("Starting {} driver(s): {}  (accept rate {})", ids.size(), ids, acceptRate);
        for (String id : ids) {
            double[] home = HOME.getOrDefault(id.trim(), new double[] {13.0827, 80.2707});
            SimulatedDriver d = new SimulatedDriver(id.trim(), home[0], home[1], acceptRate, stub, scheduler);
            drivers.add(d);
            d.start();
        }
        log.info("Press Ctrl+C to take all drivers offline.");
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        log.info("Shutting down: sending GoOffline for {} driver(s)", drivers.size());
        drivers.forEach(SimulatedDriver::stop);
        Thread.sleep(500);   // give the GoOffline messages a moment to leave
        scheduler.shutdownNow();
        scheduler.awaitTermination(2, TimeUnit.SECONDS);
    }
}

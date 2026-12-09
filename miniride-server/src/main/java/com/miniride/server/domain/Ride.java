package com.miniride.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * A ride from request to completion. This is the durable source of truth;
 * live progress (driver position, ETA) is pushed over TrackRide from memory.
 */
@Entity
@Table(name = "rides")
public class Ride {

    @Id
    private String id;

    @Column(name = "rider_id", nullable = false)
    private String riderId;

    @Column(name = "driver_id")
    private String driverId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RideStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "vehicle_type", nullable = false)
    private VehicleType vehicleType;

    @Column(name = "pickup_lat", nullable = false) private double pickupLat;
    @Column(name = "pickup_lng", nullable = false) private double pickupLng;
    @Column(name = "drop_lat", nullable = false)   private double dropLat;
    @Column(name = "drop_lng", nullable = false)   private double dropLng;

    @Column(name = "estimated_distance_km", nullable = false)
    private double estimatedDistanceKm;

    @Column(name = "estimated_fare_paise", nullable = false)
    private long estimatedFarePaise;

    @Column(name = "requested_at", nullable = false) private Instant requestedAt;
    @Column(name = "assigned_at")  private Instant assignedAt;
    @Column(name = "started_at")   private Instant startedAt;
    @Column(name = "completed_at") private Instant completedAt;
    @Column(name = "cancelled_at") private Instant cancelledAt;

    @Version
    private long version;

    protected Ride() { }   // for JPA

    public Ride(String id, String riderId, VehicleType vehicleType,
                double pickupLat, double pickupLng, double dropLat, double dropLng,
                double estimatedDistanceKm, long estimatedFarePaise) {
        this.id = id;
        this.riderId = riderId;
        this.vehicleType = vehicleType;
        this.pickupLat = pickupLat;
        this.pickupLng = pickupLng;
        this.dropLat = dropLat;
        this.dropLng = dropLng;
        this.estimatedDistanceKm = estimatedDistanceKm;
        this.estimatedFarePaise = estimatedFarePaise;
        this.status = RideStatus.REQUESTED;
        this.requestedAt = Instant.now();
    }

    public void assignDriver(String driverId) {
        this.driverId = driverId;
        this.status = RideStatus.DRIVER_ASSIGNED;
        this.assignedAt = Instant.now();
    }

    public void markArriving() { this.status = RideStatus.DRIVER_ARRIVING; }
    public void markArrived()  { this.status = RideStatus.DRIVER_ARRIVED; }

    public void start() {
        this.status = RideStatus.IN_PROGRESS;
        this.startedAt = Instant.now();
    }

    public void complete() {
        this.status = RideStatus.COMPLETED;
        this.completedAt = Instant.now();
    }

    public void cancel() {
        this.status = RideStatus.CANCELLED;
        this.cancelledAt = Instant.now();
    }

    public String getId() { return id; }
    public String getRiderId() { return riderId; }
    public String getDriverId() { return driverId; }
    public RideStatus getStatus() { return status; }
    public VehicleType getVehicleType() { return vehicleType; }
    public double getPickupLat() { return pickupLat; }
    public double getPickupLng() { return pickupLng; }
    public double getDropLat() { return dropLat; }
    public double getDropLng() { return dropLng; }
    public double getEstimatedDistanceKm() { return estimatedDistanceKm; }
    public long getEstimatedFarePaise() { return estimatedFarePaise; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getAssignedAt() { return assignedAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getCancelledAt() { return cancelledAt; }
    public long getVersion() { return version; }
}

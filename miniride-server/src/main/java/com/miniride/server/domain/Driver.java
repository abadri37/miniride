package com.miniride.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "drivers")
public class Driver {

    @Id
    private String id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String phone;

    @Column(name = "vehicle_number", nullable = false, unique = true)
    private String vehicleNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "vehicle_type", nullable = false)
    private VehicleType vehicleType;

    @Column(nullable = false)
    private double rating;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DriverStatus status;

    /**
     * Optimistic locking. Hibernate adds "WHERE version = ?" to every UPDATE.
     * If two ride requests try to assign the same driver at once, the second
     * UPDATE matches 0 rows and throws, so a driver can never be double-booked.
     * We rely on this in Step 5.
     */
    @Version
    private long version;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected Driver() { }   // for JPA

    public void goOnline()   { this.status = DriverStatus.AVAILABLE; }
    public void goOffline()  { this.status = DriverStatus.OFFLINE; }
    public void startTrip()  { this.status = DriverStatus.ON_TRIP; }
    public void finishTrip() { this.status = DriverStatus.AVAILABLE; }

    public boolean isAvailable() { return status == DriverStatus.AVAILABLE; }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getPhone() { return phone; }
    public String getVehicleNumber() { return vehicleNumber; }
    public VehicleType getVehicleType() { return vehicleType; }
    public double getRating() { return rating; }
    public DriverStatus getStatus() { return status; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
}

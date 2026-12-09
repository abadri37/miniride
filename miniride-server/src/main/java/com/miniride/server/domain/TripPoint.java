package com.miniride.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * One GPS point of a trip's trail (database entity).
 * Not to be confused with the proto message com.miniride.proto.v1.TripPoint,
 * which is what the driver streams; we convert one into the other in Step 7.
 */
@Entity
@Table(name = "trip_points")
public class TripPoint {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ride_id", nullable = false)    private String rideId;
    @Column(nullable = false)                      private int seq;
    @Column(nullable = false)                      private double lat;
    @Column(nullable = false)                      private double lng;
    @Column(name = "speed_kmph", nullable = false) private double speedKmph;
    @Column(name = "recorded_at", nullable = false) private Instant recordedAt;

    protected TripPoint() { }   // for JPA

    public TripPoint(String rideId, int seq, double lat, double lng, double speedKmph, Instant recordedAt) {
        this.rideId = rideId;
        this.seq = seq;
        this.lat = lat;
        this.lng = lng;
        this.speedKmph = speedKmph;
        this.recordedAt = recordedAt;
    }

    public Long getId() { return id; }
    public String getRideId() { return rideId; }
    public int getSeq() { return seq; }
    public double getLat() { return lat; }
    public double getLng() { return lng; }
    public double getSpeedKmph() { return speedKmph; }
    public Instant getRecordedAt() { return recordedAt; }
}

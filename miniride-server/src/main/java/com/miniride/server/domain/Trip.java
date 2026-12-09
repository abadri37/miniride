package com.miniride.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Summary of a completed trip: the single response of the RecordTrip client stream. */
@Entity
@Table(name = "trips")
public class Trip {

    @Id
    @Column(name = "ride_id")
    private String rideId;

    @Column(name = "points_received", nullable = false)  private int pointsReceived;
    @Column(name = "distance_km", nullable = false)      private double distanceKm;
    @Column(name = "duration_seconds", nullable = false) private long durationSeconds;
    @Column(name = "fare_paise", nullable = false)       private long farePaise;
    @Column(name = "started_at", nullable = false)       private Instant startedAt;
    @Column(name = "ended_at", nullable = false)         private Instant endedAt;

    protected Trip() { }   // for JPA

    public Trip(String rideId, int pointsReceived, double distanceKm, long durationSeconds,
                long farePaise, Instant startedAt, Instant endedAt) {
        this.rideId = rideId;
        this.pointsReceived = pointsReceived;
        this.distanceKm = distanceKm;
        this.durationSeconds = durationSeconds;
        this.farePaise = farePaise;
        this.startedAt = startedAt;
        this.endedAt = endedAt;
    }

    public String getRideId() { return rideId; }
    public int getPointsReceived() { return pointsReceived; }
    public double getDistanceKm() { return distanceKm; }
    public long getDurationSeconds() { return durationSeconds; }
    public long getFarePaise() { return farePaise; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }
}

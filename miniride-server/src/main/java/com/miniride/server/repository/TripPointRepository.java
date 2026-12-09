package com.miniride.server.repository;

import com.miniride.server.domain.TripPoint;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TripPointRepository extends JpaRepository<TripPoint, Long> {
    List<TripPoint> findByRideIdOrderBySeq(String rideId);
}

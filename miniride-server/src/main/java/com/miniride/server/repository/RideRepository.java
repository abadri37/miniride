package com.miniride.server.repository;

import com.miniride.server.domain.Ride;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RideRepository extends JpaRepository<Ride, String> { }

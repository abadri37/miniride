package com.miniride.server.repository;

import com.miniride.server.domain.Trip;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TripRepository extends JpaRepository<Trip, String> { }

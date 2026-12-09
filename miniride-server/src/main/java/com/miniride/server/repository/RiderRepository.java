package com.miniride.server.repository;

import com.miniride.server.domain.Rider;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RiderRepository extends JpaRepository<Rider, String> { }

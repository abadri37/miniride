package com.miniride.server.repository;

import com.miniride.server.domain.Driver;
import com.miniride.server.domain.DriverStatus;
import com.miniride.server.domain.VehicleType;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface DriverRepository extends JpaRepository<Driver, String> {

    List<Driver> findByStatusAndVehicleType(DriverStatus status, VehicleType vehicleType);

    /** Bulk update in one SQL statement (skips @Version; used only at startup). */
    @Modifying
    @Query("update Driver d set d.status = :status")
    int setAllStatus(DriverStatus status);
}

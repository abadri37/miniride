package com.miniride.server.ride;

import static org.assertj.core.api.Assertions.assertThat;

import com.miniride.server.domain.VehicleType;
import org.junit.jupiter.api.Test;

class FareCalculatorTest {

    private final FareCalculator fares = new FareCalculator();

    @Test
    void autoFareIsBasePlusPerKmRoundedToRupee() {
        // Rs 30 base + Rs 12/km x 2 km = Rs 54
        assertThat(fares.estimateFarePaise(VehicleType.AUTO, 2.0)).isEqualTo(54_00);
    }

    @Test
    void carCostsMoreThanBikeForSameDistance() {
        assertThat(fares.estimateFarePaise(VehicleType.CAR, 5.0))
                .isGreaterThan(fares.estimateFarePaise(VehicleType.BIKE, 5.0));
    }

    @Test
    void etaIsAtLeastOneMinute() {
        assertThat(fares.etaSeconds(0.01)).isEqualTo(60);
        assertThat(fares.etaSeconds(10)).isEqualTo(1800);   // 10 km at 20 km/h = 30 min
    }
}

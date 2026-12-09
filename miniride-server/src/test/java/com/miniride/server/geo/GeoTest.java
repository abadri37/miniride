package com.miniride.server.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class GeoTest {

    @Test
    void chennaiCentralToMarinaIsAboutFourKm() {
        double km = Geo.distanceKm(13.0827, 80.2707, 13.0500, 80.2824);
        assertThat(km).isCloseTo(3.85, within(0.15));
    }

    @Test
    void samePointIsZero() {
        assertThat(Geo.distanceKm(13.0, 80.0, 13.0, 80.0)).isZero();
    }

    @Test
    void validatesCoordinates() {
        assertThat(Geo.isValidLatitude(91)).isFalse();
        assertThat(Geo.isValidLongitude(-181)).isFalse();
        assertThat(Geo.isValidLatitude(13.08)).isTrue();
    }
}

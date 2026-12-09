package com.miniride.server.grpc;

import com.miniride.proto.v1.DriverInfo;
import com.miniride.proto.v1.GeoPoint;
import com.miniride.proto.v1.Money;
import com.miniride.server.domain.Driver;
import com.miniride.server.domain.RideStatus;
import com.miniride.server.domain.VehicleType;

/**
 * Converts between proto messages (the API contract) and domain types (the
 * business/database model). Keeping this in one place means neither side
 * leaks into the other.
 *
 * Proto and domain both have a VehicleType/RideStatus, so the proto ones are
 * written with their full package name here.
 */
final class ProtoMapper {

    private ProtoMapper() { }

    static VehicleType toDomain(com.miniride.proto.v1.VehicleType type) {
        return switch (type) {
            case VEHICLE_TYPE_BIKE -> VehicleType.BIKE;
            case VEHICLE_TYPE_AUTO -> VehicleType.AUTO;
            case VEHICLE_TYPE_CAR  -> VehicleType.CAR;
            // UNSPECIFIED = field not set; UNRECOGNIZED = a newer client sent a value this server doesn't know
            case VEHICLE_TYPE_UNSPECIFIED, UNRECOGNIZED ->
                    throw new IllegalArgumentException("vehicle_type must be BIKE, AUTO or CAR");
        };
    }

    static com.miniride.proto.v1.VehicleType toProto(VehicleType type) {
        return switch (type) {
            case BIKE -> com.miniride.proto.v1.VehicleType.VEHICLE_TYPE_BIKE;
            case AUTO -> com.miniride.proto.v1.VehicleType.VEHICLE_TYPE_AUTO;
            case CAR  -> com.miniride.proto.v1.VehicleType.VEHICLE_TYPE_CAR;
        };
    }

    static com.miniride.proto.v1.RideStatus toProto(RideStatus status) {
        return switch (status) {
            case REQUESTED       -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_REQUESTED;
            case DRIVER_ASSIGNED -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_DRIVER_ASSIGNED;
            case DRIVER_ARRIVING -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_DRIVER_ARRIVING;
            case DRIVER_ARRIVED  -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_DRIVER_ARRIVED;
            case IN_PROGRESS     -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_IN_PROGRESS;
            case COMPLETED       -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_COMPLETED;
            case CANCELLED       -> com.miniride.proto.v1.RideStatus.RIDE_STATUS_CANCELLED;
        };
    }

    static Money inr(long paise) {
        return Money.newBuilder().setCurrencyCode("INR").setAmountMinor(paise).build();
    }

    static GeoPoint geo(double lat, double lng) {
        return GeoPoint.newBuilder().setLatitude(lat).setLongitude(lng).build();
    }

    static DriverInfo toProto(Driver d) {
        return DriverInfo.newBuilder()
                .setDriverId(d.getId())
                .setName(d.getName())
                .setVehicleNumber(d.getVehicleNumber())
                .setVehicleType(toProto(d.getVehicleType()))
                .setRating(d.getRating())
                .build();
    }
}

package com.miniride.server.domain;

/**
 * Domain enum, deliberately separate from the generated proto enum
 * (com.miniride.proto.v1.VehicleType). The proto types are the API contract;
 * these are the database/business model. We map between them at the gRPC
 * boundary, so a contract change doesn't ripple into the schema and vice versa.
 */
public enum VehicleType { BIKE, AUTO, CAR }

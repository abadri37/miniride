-- MiniRide schema. Flyway runs this once and records it in flyway_schema_history.
-- Never edit a migration after it has run: add V3__..., V4__... instead.
--
-- Rule of thumb for this project:
--   DURABLE records live here (riders, drivers, rides, trips).
--   LIVE state (driver GPS every 1-2s, open gRPC streams) lives in memory.

CREATE TABLE riders (
    id          VARCHAR(40)  PRIMARY KEY,
    name        VARCHAR(100) NOT NULL,
    phone       VARCHAR(20)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE drivers (
    id              VARCHAR(40)      PRIMARY KEY,
    name            VARCHAR(100)     NOT NULL,
    phone           VARCHAR(20)      NOT NULL,
    vehicle_number  VARCHAR(20)      NOT NULL UNIQUE,
    vehicle_type    VARCHAR(20)      NOT NULL,              -- BIKE | AUTO | CAR
    rating          DOUBLE PRECISION NOT NULL DEFAULT 5.0,
    status          VARCHAR(20)      NOT NULL DEFAULT 'OFFLINE',  -- OFFLINE | AVAILABLE | ON_TRIP
    version         BIGINT           NOT NULL DEFAULT 0,    -- optimistic locking: stops two rides grabbing one driver
    created_at      TIMESTAMPTZ      NOT NULL DEFAULT now()
);

CREATE TABLE rides (
    id                     VARCHAR(40)      PRIMARY KEY,
    rider_id               VARCHAR(40)      NOT NULL REFERENCES riders(id),
    driver_id              VARCHAR(40)      REFERENCES drivers(id),   -- null until a driver accepts
    status                 VARCHAR(30)      NOT NULL,
    vehicle_type           VARCHAR(20)      NOT NULL,
    pickup_lat             DOUBLE PRECISION NOT NULL,
    pickup_lng             DOUBLE PRECISION NOT NULL,
    drop_lat               DOUBLE PRECISION NOT NULL,
    drop_lng               DOUBLE PRECISION NOT NULL,
    estimated_distance_km  DOUBLE PRECISION NOT NULL,
    estimated_fare_paise   BIGINT           NOT NULL,
    requested_at           TIMESTAMPTZ      NOT NULL DEFAULT now(),
    assigned_at            TIMESTAMPTZ,
    started_at             TIMESTAMPTZ,
    completed_at           TIMESTAMPTZ,
    cancelled_at           TIMESTAMPTZ,
    version                BIGINT           NOT NULL DEFAULT 0
);
CREATE INDEX idx_rides_rider  ON rides (rider_id);
CREATE INDEX idx_rides_driver ON rides (driver_id);
CREATE INDEX idx_rides_status ON rides (status);

-- One row per completed trip: the result of the RecordTrip client stream.
CREATE TABLE trips (
    ride_id           VARCHAR(40)      PRIMARY KEY REFERENCES rides(id),
    points_received   INT              NOT NULL,
    distance_km       DOUBLE PRECISION NOT NULL,
    duration_seconds  BIGINT           NOT NULL,
    fare_paise        BIGINT           NOT NULL,
    started_at        TIMESTAMPTZ      NOT NULL,
    ended_at          TIMESTAMPTZ      NOT NULL
);

-- The GPS trail of a trip, inserted in one batch when the stream completes.
CREATE TABLE trip_points (
    id           BIGSERIAL        PRIMARY KEY,
    ride_id      VARCHAR(40)      NOT NULL REFERENCES rides(id),
    seq          INT              NOT NULL,     -- order within the trip
    lat          DOUBLE PRECISION NOT NULL,
    lng          DOUBLE PRECISION NOT NULL,
    speed_kmph   DOUBLE PRECISION NOT NULL,
    recorded_at  TIMESTAMPTZ      NOT NULL,
    UNIQUE (ride_id, seq)
);

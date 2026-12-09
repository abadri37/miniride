# MiniRide

A mini ride-hailing backend (a tiny Uber/Ola) built to learn **gRPC** with **Spring Boot**.
One realistic flow uses all four gRPC call types:

1. A driver goes online.
2. A rider books a ride.
3. The rider watches the driver arrive live.
4. The trip ends with a fare receipt.

---

## Contents

1. [What the app holds](#1-what-the-app-holds)
2. [Key concepts in 2 minutes](#2-key-concepts-in-2-minutes)
3. [Project structure](#3-project-structure)
4. [The API contract (proto files)](#4-the-api-contract-proto-files)
5. [How the server is organised](#5-how-the-server-is-organised)
6. [A ride, end to end](#6-a-ride-end-to-end)
7. [Reliability features](#7-reliability-features)
8. [Prerequisites](#8-prerequisites)
9. [Build](#9-build)
10. [Run locally](#10-run-locally)
11. [Test manually (grpcurl, Postman, error cases)](#11-test-manually)
12. [Automated tests](#12-automated-tests)
13. [Database: inspect and reset](#13-database-inspect-and-reset)
14. [Troubleshooting](#14-troubleshooting)
15. [What each step taught](#15-what-each-step-taught)
16. [Next ideas](#16-next-ideas)

---

## 1. What the app holds

MiniRide is **three programs** that talk over the network. The two client apps never talk to each other; everything goes through the server.

| Program | Plays the role of | What it does |
|---|---|---|
| `miniride-server` | The company's backend | Owns the data and logic: matches drivers, prices rides, tracks progress, records trips |
| `miniride-driver-sim` | 6 drivers' phones | Simulated drivers cruise around Chennai, accept offers, drive to pickup and drop, stream GPS |
| `miniride-rider-cli` | A rider's phone | Books a ride from the command line and prints live updates until the trip ends |

A fourth module, `miniride-proto`, is the **shared contract** (the `.proto` files) that all three use.

| Call type | RPC | What it does in MiniRide |
|---|---|---|
| Unary | `RideService/RequestRide` | Rider books a ride, gets driver + ETA + fare estimate |
| Bidirectional streaming | `DriverService/DriverSession` | Driver streams location pings; server pushes ride offers; driver accepts/rejects on the same stream |
| Server streaming | `RideService/TrackRide` | Rider (and anyone the trip is shared with) gets live location, ETA and status |
| Client streaming | `DriverService/RecordTrip` | Driver streams GPS points during the trip; server replies once with distance, duration and final fare |

```mermaid
flowchart LR
    subgraph Clients
        D[driver-sim<br/>6 simulated drivers]
        R[rider-cli<br/>book + track]
    end
    subgraph Server[miniride-server :9090]
        I[Interceptors<br/>logging, auth]
        DS[DriverGrpcService]
        RS[RideGrpcService]
        M[(In memory<br/>live positions,<br/>open streams)]
        B[Booking / progress /<br/>trip services]
    end
    PG[(PostgreSQL :5433<br/>riders, drivers,<br/>rides, trips)]

    D -- "DriverSession (bidi)" --> I
    D -- "RecordTrip (client stream)" --> I
    R -- "RequestRide (unary)" --> I
    R -- "TrackRide (server stream)" --> I
    I --> DS & RS
    DS & RS --> B
    B --> M
    B --> PG
```

**Stack:** Java 21 · Spring Boot 4.1 (built-in gRPC starters) · Gradle 9 · Spring Data JPA · PostgreSQL 17 (Docker Compose) · Flyway · Testcontainers

---

## 2. Key concepts in 2 minutes

| Term | Meaning here |
|---|---|
| **Server / client** | The server (port **9090**) waits for calls; driver-sim and rider-cli are clients that make them. |
| **gRPC** | An API style like REST, but with compact binary messages over **HTTP/2**. One connection can carry **streams**: many messages flowing over time. |
| **Protobuf / `.proto`** | Language-neutral definitions of messages and services. Gradle generates Java classes from them. |
| **Stub** | Generated client class. `stub.requestRide(req)` looks like a method call but sends a network request. Blocking stubs wait for the answer; async stubs are needed for streams. |
| **Metadata** | gRPC's request headers. MiniRide sends `x-api-key` (which app) and `x-user-id` (which user). |
| **Status code** | gRPC's equivalent of HTTP status: `OK`, `NOT_FOUND`, `INVALID_ARGUMENT`, `UNAVAILABLE`, ... |
| **Deadline** | "Give up if there's no answer by then." Every MiniRide call sets one. |
| **Gradle / `./gradlew`** | Build tool. `./gradlew` downloads the right Gradle version itself. |
| **Flyway** | Creates and updates database tables from versioned SQL files on startup. |
| **JPA / Hibernate** | Maps Java classes (`Ride`, `Driver`) to table rows. |
| **Docker / Compose** | Runs PostgreSQL in a container, so you don't install it yourself. |

---

## 3. Project structure

```
miniride/
├── settings.gradle                 the 4 modules
├── build.gradle                    shared config: Java 21 toolchain, plugin versions, test logging
├── gradlew, gradle/wrapper/        Gradle wrapper
│
├── miniride-proto/                 THE CONTRACT (a library, not runnable)
│   ├── build.gradle                protobuf plugin: .proto -> Java
│   └── src/main/
│       ├── proto/miniride/v1/
│       │   ├── common.proto            GeoPoint, Money, VehicleType, RideStatus, DriverInfo
│       │   ├── rider_service.proto     RideService: RequestRide, TrackRide
│       │   └── driver_service.proto    DriverService: DriverSession, RecordTrip
│       └── java/com/miniride/proto/Headers.java   shared header names
│
├── miniride-server/                THE BACKEND (Spring Boot gRPC server)
│   ├── compose.yaml                PostgreSQL 17 on host port 5433
│   └── src/
│       ├── main/resources/
│       │   ├── application.yml         port, keepalive, DB, matching radius, API keys
│       │   └── db/migration/
│       │       ├── V1__init_schema.sql     tables: riders, drivers, rides, trips, trip_points
│       │       └── V2__seed_data.sql       3 riders, 6 drivers
│       ├── main/java/com/miniride/server/
│       │   ├── grpc/            gRPC services (controllers), proto<->domain mapping, error handler, watchers
│       │   ├── security/        AuthInterceptor, Caller, roles, interceptor registration
│       │   ├── observability/   LoggingInterceptor (one access-log line per call)
│       │   ├── ride/            business logic: booking, progress, trip recording, fares
│       │   ├── dispatch/        open driver streams, sending offers and waiting for answers
│       │   ├── live/            in-memory driver positions
│       │   ├── domain/          JPA entities (Rider, Driver, Ride, Trip, TripPoint) and enums
│       │   ├── repository/      Spring Data repositories
│       │   └── geo/             haversine distance, coordinate validation
│       └── test/java/...        unit, in-process gRPC, and Testcontainers end-to-end tests
│
├── miniride-driver-sim/            FAKE DRIVER APP (async stub: bidi + client streaming)
│   └── src/main/java/com/miniride/driversim/
│       ├── DriverSimulator.java        starts N drivers, parses options, Ctrl+C -> GoOffline
│       ├── SimulatedDriver.java        one driver: session, movement, offers, trips, reconnect
│       └── GrpcClientConfig.java       api-key header, keepalive
│
└── miniride-rider-cli/             FAKE RIDER APP (blocking stub: unary + server streaming)
    └── src/main/java/com/miniride/rider/
        ├── RequestRideCommand.java     book, then track; options; resubscribe on UNAVAILABLE
        └── GrpcClientConfig.java       api-key header, keepalive, deadline + retry policy
```

Generated gRPC code is **not** checked in. After a build it is in
`miniride-proto/build/generated/sources/proto/main/` (`java/` = messages, `grpc/` = `RideServiceGrpc`, `DriverServiceGrpc`).

---

## 4. The API contract (proto files)

Everything starts in `miniride-proto/src/main/proto/miniride/v1/`. Rules worth knowing:

- **Field numbers travel on the wire, not names.** `double latitude = 1;` Never change or reuse a number once released.
- **Money is an integer in paise.** `Money { currency_code: "INR", amount_minor: 7600 }` = Rs 76.00. Never `double` for money.
- **Every enum has `0 = UNSPECIFIED`.** An unset enum reads as 0, so 0 must mean "not chosen". The server rejects it.
- **`oneof` = exactly one field set.** A stream carries one message type, so `DriverMessage` wraps `GoOnline | LocationPing | OfferResponse | GoOffline`, and `ServerMessage` wraps `SessionAck | RideOffer | OfferOutcome | RideCancelled`. Java code switches on `getPayloadCase()`.
- **`package miniride.v1`** lets a breaking `v2` ship later while v1 clients keep working.

Domain enums (`domain/VehicleType`, `domain/RideStatus`) are deliberately separate from the proto enums; `grpc/ProtoMapper` converts between them so API changes and DB changes don't leak into each other.

---

## 5. How the server is organised

Every call passes through four layers:

```
1. Interceptors     security/, observability/     who is calling? log the call
2. gRPC services    grpc/                          validate, map proto <-> domain, reply
3. Business logic   ride/, dispatch/               matching, offers, progress, trips, fares
4. Storage          live/ (memory)                 driver positions, open streams, watchers
                    domain/ + repository/ (DB)     riders, drivers, rides, trips, GPS trails
```

**Interceptors** (run before every service method; `InterceptorConfig` registers them, logging first):
- `LoggingInterceptor`: `CALL miniride.v1.RideService/RequestRide user=rider-1 -> OK (2381 ms)`
- `AuthInterceptor`:
  - `x-api-key` must be a known app key (`rider-app-secret` -> RIDER, `driver-app-secret` -> DRIVER), else `UNAUTHENTICATED`
  - `x-user-id` must be present, else `UNAUTHENTICATED`
  - rider app may only call `RideService`, driver app only `DriverService`, else `PERMISSION_DENIED`
  - health and reflection services need no headers
  - the caller is stored in the gRPC `Context`; services read it with `Caller.current()`

**gRPC services:**
- `RideGrpcService`: `requestRide` (unary), `trackRide` (server streaming)
- `DriverGrpcService`: `driverSession` (bidi), `recordTrip` (client streaming)
- `GrpcErrorHandler`: one place that turns exceptions into status codes (like `@ControllerAdvice`)
- `RideWatchers`: who is watching which ride; broadcasts each update to all of them
- `StreamShutdown`: ends long-lived streams with `UNAVAILABLE` when the server stops

**Business logic:**
- `RideBookingService`: validates rider, prices the ride, finds nearby drivers, offers nearest-first, assigns the first who accepts
- `GrpcDriverDispatcher`: sends a `RideOffer` down a driver's stream and waits for the answer using a `CompletableFuture`
- `RideProgressService`: turns location pings into `ASSIGNED -> ARRIVING -> ARRIVED -> IN_PROGRESS` updates
- `TripRecordingService`: starts the trip on the first GPS point; on stream close computes distance and fare and saves everything
- `DriverPresenceService`: driver status in the DB (`OFFLINE / AVAILABLE / ON_TRIP`)
- `FareCalculator`: base + per-km, rounded to the rupee; ETA at 20 km/h (min 1 minute)

| Vehicle | Base | Per km |
|---|---|---|
| BIKE | Rs 20 | Rs 8 |
| AUTO | Rs 30 | Rs 12 |
| CAR | Rs 50 | Rs 18 |

**Durable vs live data.** Riders, drivers, rides, trips and GPS trails go to **PostgreSQL** because they must survive a restart. Each driver's latest position (overwritten every 2 s), open driver streams and ride watchers live **in memory** (`ConcurrentHashMap`): they change constantly, are worthless seconds later, and a stream is a connection to *this* process.

**Matching settings** (`miniride-server/src/main/resources/application.yml`):

| Property | Default | Meaning |
|---|---|---|
| `miniride.matching.search-radius-km` | 5.0 | only drivers this close to pickup |
| `miniride.matching.max-position-age` | 30s | ignore drivers whose last ping is older |
| `miniride.dispatch.offer-timeout` | 10s | time a driver has to answer an offer |
| `miniride.dispatch.ping-interval-seconds` | 2 | ping interval told to drivers |

---

## 6. A ride, end to end

```mermaid
sequenceDiagram
    participant Dr as driver-sim
    participant S as server
    participant Ri as rider-cli
    Dr->>S: DriverSession: GoOnline
    S-->>Dr: SessionAck (ping every 2s)
    loop every 2 s
        Dr->>S: LocationPing
    end
    Ri->>S: RequestRide (AUTO)
    S-->>Dr: RideOffer
    Dr->>S: OfferResponse ACCEPT
    S-->>Dr: OfferOutcome confirmed
    S-->>Ri: RequestRideResponse (driver, ETA, fare)
    Ri->>S: TrackRide
    loop driver moving
        Dr->>S: LocationPing
        S-->>Ri: RideUpdate (ARRIVING, km away, ETA)
    end
    Dr->>S: RecordTrip: TripPoint x N
    S-->>Ri: RideUpdate (IN_PROGRESS)
    Dr->>S: (close stream)
    S-->>Dr: TripSummary (km, time, fare)
    S-->>Ri: RideUpdate (COMPLETED), stream ends
```

**A. Server starts**
1. Spring Boot starts Postgres from `compose.yaml` (Docker).
2. Flyway runs `V1` (tables) and `V2` (seed data) the first time.
3. `StartupDriverReset` sets all drivers `OFFLINE` (no streams are connected yet).
4. `StartupReport` logs `DB ready: 3 riders, 6 drivers`; gRPC listens on 9090.

**B. Drivers go online (bidi `DriverSession`)**
1. Each `SimulatedDriver` opens the stream and sends `GoOnline` with its location.
2. Server checks `x-user-id` = `driver_id`, sets the driver `AVAILABLE`, stores the session and position, replies `SessionAck`.
3. Every 2 s the driver moves and sends a `LocationPing`; the server overwrites its position in memory.

**C. Rider books (unary `RequestRide`)**
1. rider-cli sends rider, vehicle type, pickup and drop with a 30 s deadline, and blocks.
2. Server validates input and that the caller books for themselves.
3. `RideBookingService` saves the ride as `REQUESTED` with distance and fare estimate.
4. It finds up to 5 drivers of that type within 5 km with a fresh position, nearest first.
5. For each, `GrpcDriverDispatcher` sends a `RideOffer` down the driver's stream and waits on a `CompletableFuture`. The driver's `OfferResponse` arrives on another thread and completes the future.
6. On `ACCEPT`, one transaction sets driver `ON_TRIP` and ride `DRIVER_ASSIGNED`. A `@Version` column (**optimistic locking**) guarantees a driver can't be double-booked.
7. Driver gets `OfferOutcome(confirmed)`; rider gets ride id, driver, ETA and fare.
8. Nobody accepts -> `FAILED_PRECONDITION`. Time runs out -> `DEADLINE_EXCEEDED`.

**D. Rider tracks (server streaming `TrackRide`)**
1. rider-cli gets an `Iterator`; each `hasNext()` waits for the next update.
2. Server registers the watcher, sends the current state, and returns **without closing** the stream.
3. Each ping from the assigned driver -> `RideProgressService` -> `RideWatchers.publish()` -> the same `RideUpdate` to every watcher (rider + anyone the trip is shared with).
4. Status reaches `DRIVER_ARRIVED` within 50 m of pickup. The DB is written only when status changes.

**E. Trip (client streaming `RecordTrip`)**
1. At pickup the driver waits 5 s (boarding), opens `RecordTrip`, sends a `TripPoint` every 2 s.
2. First point -> ride `IN_PROGRESS`; watchers see "x km to your drop". The server sends nothing back yet.
3. At the drop the driver closes its side (`onCompleted`).
4. Server sums distance between points, prices on actual distance, and in one transaction saves `trips` + `trip_points`, sets ride `COMPLETED` and driver `AVAILABLE`.
5. Driver gets one `TripSummary`; watchers get a final update and their streams close.

---

## 7. Reliability features

| Feature | Where | Why |
|---|---|---|
| Deadlines | rider-cli, `RideBookingService` | A call never waits forever; the server never makes a driver wait longer than the rider will |
| Keepalive pings | server `application.yml`, client `GrpcClientConfig` | Idle long-lived streams aren't silently dropped; dead peers are noticed fast |
| Retry policy | rider `GrpcClientConfig` | `TrackRide` retries on `UNAVAILABLE` (read-only, safe). `RequestRide` is never retried (could book twice) |
| Reconnect with backoff + jitter | `SimulatedDriver.scheduleReconnect` | 1 s, 2 s, 4 s ... 30 s + random 0-1 s, so restarted servers aren't hit by everyone at once. Bad keys / unknown drivers are not retried |
| Resubscribe | `RequestRideCommand.track` | If tracking breaks with `UNAVAILABLE`, resubscribe; the server sends current state first |
| Graceful stream shutdown | `StreamShutdown` | Ends open streams with `UNAVAILABLE` so clients reconnect instead of hanging |
| Thread-safe writes | `DriverSession`, `RideWatchers.Watcher`, `SimulatedDriver.send` | `StreamObserver` is not thread-safe; writes are `synchronized` |
| Newest session wins | `DriverGrpcService.onGoOnline` | A reconnecting driver replaces its old stream (`ALREADY_EXISTS` to the old one) |

---

## 8. Prerequisites

- **JDK 21.** Gradle downloads one automatically if it's missing (foojay toolchain resolver).
- **Docker Desktop, running.** Needed for Postgres (server) and Testcontainers (integration test).
- **Port 9090** (gRPC) and **port 5433** (Postgres) free.
- Optional: `brew install grpcurl`, or Postman (New -> gRPC).

All commands below run from the project root (`miniride/`).

---

## 9. Build

```bash
# Compile everything, generate gRPC code, run all tests
./gradlew build

# Same, but skip tests (faster)
./gradlew assemble

# Start fresh (delete build/ folders first)
./gradlew clean build

# Only regenerate Java code from the .proto files
./gradlew :miniride-proto:generateProto

# Build one module
./gradlew :miniride-server:build
```

Runnable jars land in each module's `build/libs/`, e.g. `miniride-server/build/libs/miniride-server-0.1.0-SNAPSHOT.jar`.

Running from jars instead of Gradle:

```bash
# Docker Compose auto-start only works with bootRun, so start Postgres yourself
docker compose -f miniride-server/compose.yaml up -d

java -jar miniride-server/build/libs/miniride-server-0.1.0-SNAPSHOT.jar
java -jar miniride-driver-sim/build/libs/miniride-driver-sim-0.1.0-SNAPSHOT.jar
java -jar miniride-rider-cli/build/libs/miniride-rider-cli-0.1.0-SNAPSHOT.jar --vehicle=AUTO
```

---

## 10. Run locally

Open three terminals, start them **in this order**, and wait for each to be ready.

```bash
# Terminal 1: server. Starts Postgres via Docker Compose, runs migrations, gRPC on :9090
./gradlew :miniride-server:bootRun
```
Ready when you see `DB ready: 3 riders, 6 drivers`.

```bash
# Terminal 2: drivers. 6 simulated drivers come online around Chennai
./gradlew :miniride-driver-sim:bootRun
```
Ready when you see six `ONLINE  session=...  sending location every 2s` lines. It keeps running until Ctrl+C (which sends `GoOffline` for every driver).

```bash
# Terminal 3: rider. Books an AUTO, prints live updates until the trip completes (a few minutes)
./gradlew :miniride-rider-cli:bootRun --args='--vehicle=AUTO'
```
Expect `<<< OK` with the driver, ETA, distance and fare, then updates `DRIVER_ARRIVING -> DRIVER_ARRIVED -> IN_PROGRESS -> COMPLETED`, then `<<< stream ended by server`. The rider app exits when the ride ends (or right away if booking fails).

Share the trip from a 4th terminal while a ride is running (use the ride id printed in terminal 3):

```bash
./gradlew :miniride-rider-cli:bootRun --args='--watch=ride-1a2b3c4d --viewer=friend-1'
```

### Options

**rider-cli** (pass inside `--args='...'`):

| Option | Default | Meaning |
|---|---|---|
| `--rider=rider-1` | rider-1 | who is booking |
| `--vehicle=BIKE\|AUTO\|CAR` | AUTO | vehicle type (`UNSPECIFIED` to see validation) |
| `--pickup=lat,lng` | 13.0827,80.2707 (Chennai Central) | pickup point |
| `--drop=lat,lng` | 13.0500,80.2824 (Marina Beach) | drop point |
| `--deadline-ms=30000` | 30000 | booking deadline |
| `--no-track` | off | book only, don't watch |
| `--watch=<rideId> --viewer=<name>` | | watch an existing ride without booking |
| `--as=<userId>` | same as rider | send a different `x-user-id` |

**driver-sim:**

| Option | Default | Meaning |
|---|---|---|
| `--drivers=driver-1,driver-3` | all 6 | which drivers to bring online |
| `--accept-rate=0.8` | 0.8 | chance a driver accepts an offer (0.0-1.0) |

Example: `./gradlew :miniride-driver-sim:bootRun --args='--drivers=driver-3 --accept-rate=1'`

### Seed data

| Riders | Drivers (vehicle, home area) |
|---|---|
| rider-1 Priya | driver-1 Ravi (CAR, Anna Nagar) |
| rider-2 Arjun | driver-2 Suresh (CAR, T. Nagar) |
| rider-3 Meena | driver-3 Karthik (AUTO, Egmore) |
| | driver-4 Lakshmi (AUTO, Mylapore) |
| | driver-5 Vignesh (BIKE, Guindy) |
| | driver-6 Anitha (BIKE, Adyar) |

Drivers wander within about 1 km of home. Pick a pickup within 5 km of a driver of the type you request, or booking fails with `FAILED_PRECONDITION`.

---

## 11. Test manually

### grpcurl

Server reflection is on, so no `.proto` files are needed. Health and reflection need no headers; everything else needs `x-api-key` + `x-user-id`.

```bash
# Discover
grpcurl -plaintext localhost:9090 list
grpcurl -plaintext localhost:9090 describe miniride.v1.RideService
grpcurl -plaintext localhost:9090 describe miniride.v1.DriverService
grpcurl -plaintext localhost:9090 grpc.health.v1.Health/Check

# Book (unary). Needs driver-sim running.
grpcurl -plaintext -H 'x-api-key: rider-app-secret' -H 'x-user-id: rider-2' \
  -d '{"rider_id":"rider-2","vehicle_type":"VEHICLE_TYPE_BIKE",
       "pickup":{"latitude":13.0067,"longitude":80.2206},
       "drop":{"latitude":13.0500,"longitude":80.2824}}' \
  localhost:9090 miniride.v1.RideService/RequestRide

# Track (server streaming). Prints updates until the ride ends; Ctrl+C to stop.
grpcurl -plaintext -H 'x-api-key: rider-app-secret' -H 'x-user-id: rider-2' \
  -d '{"ride_id":"ride-xxxxxxxx","viewer_id":"rider-2"}' \
  localhost:9090 miniride.v1.RideService/TrackRide
```

### Postman

New -> gRPC -> URL `localhost:9090` (TLS off) -> *Use server reflection* -> pick a method.
Add `x-api-key` and `x-user-id` under **Metadata**.

### Status codes you can trigger

| Code | How |
|---|---|
| `INVALID_ARGUMENT` | `--vehicle=UNSPECIFIED`, missing pickup, pickup = drop |
| `NOT_FOUND` | `--rider=rider-99`, or tracking an unknown ride id |
| `FAILED_PRECONDITION` | no driver of that type within 5 km, or all reject (driver-sim `--accept-rate=0`) |
| `DEADLINE_EXCEEDED` | `--deadline-ms=2000` while drivers "think" for 1-3 s |
| `UNAUTHENTICATED` | missing or wrong `x-api-key`, or missing `x-user-id` (try grpcurl without `-H`) |
| `PERMISSION_DENIED` | driver app key on RideService, or `--rider=rider-2 --as=rider-1` |
| `UNAVAILABLE` | stop the server mid-ride: drivers reconnect with backoff, the tracker resubscribes |

Watch terminal 1 while you try these: every call ends with a `CALL ... -> <status> (<ms>)` line.

---

## 12. Automated tests

```bash
# All tests (all modules)
./gradlew test

# Server tests only
./gradlew :miniride-server:test

# One test class
./gradlew :miniride-server:test --tests 'com.miniride.server.ride.FareCalculatorTest'

# One test method
./gradlew :miniride-server:test --tests '*RideFlowIT.fullRide_bookAcceptAndCompleteTrip'

# Re-run even if nothing changed
./gradlew :miniride-server:test --rerun
```

The HTML report is at `miniride-server/build/reports/tests/test/index.html`.

| Test | Kind | What it checks |
|---|---|---|
| `GeoTest` | Unit | Haversine distance (Chennai Central -> Marina ~3.85 km), coordinate validation |
| `FareCalculatorTest` | Unit | Fare = base + per-km rounded to rupee; ETA minimum 1 minute |
| `AuthInterceptorTest` | In-process gRPC | Real gRPC server and channel in memory (no network, no Spring): missing/wrong key, missing user, wrong app |
| `RideFlowIT` | End-to-end | Full Spring app + real Postgres (Testcontainers): driver bidi session, unary booking, client-streamed trip, DB rows; permission denied; unknown ride `NOT_FOUND` |

`RideFlowIT` needs Docker running and is **skipped** (not failed) without it. It uses port 19091, so it can run while your local server is on 9090.

---

## 13. Database: inspect and reset

Postgres runs in the container `miniride-postgres` (user / password / db = `miniride`, host port **5433**).

```bash
# Open a SQL shell
docker exec -it miniride-postgres psql -U miniride -d miniride
```

```sql
SELECT id, name, vehicle_type, status FROM drivers;
SELECT id, rider_id, driver_id, status, estimated_fare_paise FROM rides ORDER BY requested_at DESC;
SELECT * FROM trips;
SELECT ride_id, seq, lat, lng FROM trip_points ORDER BY ride_id, seq;
SELECT version, description FROM flyway_schema_history;
```

Any DB client works too: `localhost:5433`, database `miniride`, user `miniride`, password `miniride`.

```bash
# Stop Postgres (data kept)
docker compose -f miniride-server/compose.yaml down

# Stop and DELETE all data; the next server start recreates tables and seed data
docker compose -f miniride-server/compose.yaml down -v
```

Schema changes go in a **new** migration (`V3__...sql`); never edit one that has already run.

---

## 14. Troubleshooting

| Symptom | Fix |
|---|---|
| IntelliJ shows generated classes in red | Open the project via `settings.gradle` as a Gradle project, then *Reload All Gradle Projects* |
| `Could not find com.google.protobuf:protoc:` | Proto tool versions come from Spring Boot's BOM (`miniride-proto/build.gradle`); reload Gradle |
| Server can't connect to Postgres | Start Docker Desktop; port 5433 must be free |
| Driver-sim exits right after starting | Fixed in `DriverSimulator` (thread pool threads are prestarted so the JVM stays alive). Pull the latest code |
| Rider-cli exits immediately with `FAILED_PRECONDITION` | Is driver-sim running and showing `ONLINE`? Is the pickup within 5 km of a driver of that type? |
| Rider-cli exits after `COMPLETED` | Expected: it exits once the ride ends |
| Drivers stuck after a crash | Restart the server: on startup every driver is reset to OFFLINE until it reconnects |
| `Address already in use` on 9090 | Another server instance is still running; stop it |

---

## 15. What each step taught

| Step | Topic | Where to look |
|---|---|---|
| 1 | Contract: proto3, field numbers, enums, `oneof`, codegen | `miniride-proto/src/main/proto/miniride/v1/` |
| 2 | Spring gRPC server, `@GrpcService`, reflection, health | `grpc/RideGrpcService`, `grpc/DriverGrpcService` |
| 3 | Postgres + Flyway + JPA; durable vs live data | `db/migration/`, `domain/` |
| 4 | Unary call, status codes, deadlines, proto/domain mapping | `RideGrpcService.requestRide`, `ProtoMapper` |
| 5 | Bidi streaming, `oneof` dispatch, joining two streams with a `CompletableFuture` | `DriverGrpcService.driverSession`, `dispatch/` |
| 6 | Server streaming, broadcast, cancel handlers | `RideGrpcService.trackRide`, `RideWatchers` |
| 7 | Client streaming, reply on `onCompleted` | `DriverGrpcService.recordTrip`, `TripRecordingService` |
| 8 | Metadata, interceptors, `Context`, global error handler | `security/`, `observability/`, `GrpcErrorHandler` |
| 9 | Keepalive, retry policy, reconnect with backoff, graceful stream shutdown | `application.yml`, `GrpcClientConfig`, `SimulatedDriver`, `StreamShutdown` |
| 10 | In-process gRPC tests, Testcontainers end-to-end test | `src/test/java` |

Suggested reading order for the code: the three `.proto` files -> `V1__init_schema.sql` and `domain/` -> `RideGrpcService.requestRide` -> `RideBookingService` -> `GrpcDriverDispatcher` -> `DriverGrpcService` next to `SimulatedDriver` -> `RideWatchers` and `RideProgressService` -> `TripRecordingService` -> `security/` -> `RideFlowIT`.

---

## 16. Next ideas

- **CancelRide RPC**: let a rider cancel (the server already has `cancelAssignedRide` and the `RideCancelled` message)
- **Redis** for the live-driver registry, so several server instances share it
- **Kafka** for location fan-out to other consumers (ETA, analytics)
- **Two server instances behind Envoy**, to see HTTP/2 load balancing for real
- **gRPC-Web** UI in the browser

package com.miniride.server.dispatch;

import com.miniride.proto.v1.Money;
import com.miniride.proto.v1.OfferDecision;
import com.miniride.proto.v1.OfferOutcome;
import com.miniride.proto.v1.OfferResponse;
import com.miniride.proto.v1.RideCancelled;
import com.miniride.proto.v1.RideOffer;
import com.miniride.proto.v1.ServerMessage;
import com.miniride.proto.v1.GeoPoint;
import com.miniride.server.domain.Ride;
import com.miniride.server.ride.DriverDispatcher;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Sends ride offers down a driver's bidi stream and waits for the answer that
 * comes back UP the same stream.
 *
 * The trick: the offer goes out on one thread (the rider's RequestRide call),
 * but the driver's answer arrives later on a different thread (the driver's
 * DriverSession inbound callback). A CompletableFuture per offer joins them:
 *   RequestRide thread:  send offer, then future.get(timeout)   (waits)
 *   driver's thread:     OfferResponse arrives -> future.complete(decision)
 */
@Component
public class GrpcDriverDispatcher implements DriverDispatcher {

    private static final Logger log = LoggerFactory.getLogger(GrpcDriverDispatcher.class);

    private record Pending(String driverId, CompletableFuture<OfferDecision> answer) { }

    private final DriverSessionRegistry sessions;
    private final Map<String, Pending> pendingOffers = new ConcurrentHashMap<>();

    public GrpcDriverDispatcher(DriverSessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public OfferAttempt offerRide(String driverId, Ride ride, double distanceToPickupKm, Duration timeout) {
        DriverSession session = sessions.get(driverId).orElse(null);
        String offerId = "offer-" + UUID.randomUUID().toString().substring(0, 8);
        if (session == null || !session.tryReserveOffer(offerId)) {
            return new OfferAttempt(offerId, Outcome.UNAVAILABLE);   // not connected, or busy with another offer
        }

        Pending pending = new Pending(driverId, new CompletableFuture<>());
        pendingOffers.put(offerId, pending);
        try {
            RideOffer offer = RideOffer.newBuilder()
                    .setOfferId(offerId)
                    .setRideId(ride.getId())
                    .setPickup(point(ride.getPickupLat(), ride.getPickupLng()))
                    .setDrop(point(ride.getDropLat(), ride.getDropLng()))
                    .setDistanceToPickupKm(distanceToPickupKm)
                    .setEstimatedFare(Money.newBuilder().setCurrencyCode("INR").setAmountMinor(ride.getEstimatedFarePaise()))
                    .setExpiresInSeconds((int) Math.max(1, timeout.toSeconds()))
                    .build();

            if (!session.send(ServerMessage.newBuilder().setRideOffer(offer).build())) {
                return new OfferAttempt(offerId, Outcome.UNAVAILABLE);
            }
            log.info("[{}] offer {} -> {} (expires in {}s)", ride.getId(), offerId, driverId, timeout.toSeconds());

            OfferDecision decision = pending.answer().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            Outcome outcome = decision == OfferDecision.OFFER_DECISION_ACCEPT ? Outcome.ACCEPTED : Outcome.REJECTED;
            log.info("[{}] {} {} offer {}", ride.getId(), driverId, outcome, offerId);
            return new OfferAttempt(offerId, outcome);

        } catch (TimeoutException e) {
            log.info("[{}] {} did not answer offer {} in time", ride.getId(), driverId, offerId);
            return new OfferAttempt(offerId, Outcome.TIMED_OUT);
        } catch (ExecutionException e) {          // driver disconnected while we waited
            return new OfferAttempt(offerId, Outcome.UNAVAILABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new OfferAttempt(offerId, Outcome.UNAVAILABLE);
        } finally {
            pendingOffers.remove(offerId);
            session.releaseOffer(offerId);
        }
    }

    /** Called from the driver's DriverSession stream when an OfferResponse arrives. */
    public void onOfferResponse(String driverId, OfferResponse response) {
        Pending pending = pendingOffers.get(response.getOfferId());
        if (pending == null) {
            log.info("{} answered offer {} too late (already expired)", driverId, response.getOfferId());
            return;
        }
        if (!pending.driverId().equals(driverId)) {
            log.warn("{} tried to answer an offer sent to {}", driverId, pending.driverId());
            return;
        }
        pending.answer().complete(response.getDecision());
    }

    /** Driver disconnected: wake up anyone waiting on their offers. */
    public void failPendingOffers(String driverId) {
        pendingOffers.values().stream()
                .filter(p -> p.driverId().equals(driverId))
                .forEach(p -> p.answer().completeExceptionally(new IllegalStateException("driver disconnected")));
    }

    @Override
    public void sendOutcome(String driverId, String offerId, String rideId, boolean confirmed, String message) {
        sessions.get(driverId).ifPresent(s -> s.send(ServerMessage.newBuilder()
                .setOfferOutcome(OfferOutcome.newBuilder()
                        .setOfferId(offerId).setRideId(rideId).setConfirmed(confirmed).setMessage(message))
                .build()));
    }

    @Override
    public void notifyRideCancelled(String driverId, String rideId, String reason) {
        sessions.get(driverId).ifPresent(s -> s.send(ServerMessage.newBuilder()
                .setRideCancelled(RideCancelled.newBuilder().setRideId(rideId).setReason(reason))
                .build()));
    }

    private static GeoPoint point(double lat, double lng) {
        return GeoPoint.newBuilder().setLatitude(lat).setLongitude(lng).build();
    }
}

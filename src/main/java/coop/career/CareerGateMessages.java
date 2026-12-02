package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;

import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Gate messages for one bound campaign. CareerChannel authenticates the sender and lease. */
final class CareerGateMessages {
    static final String TRANSIT = "KANTA_GATE_TRANSIT";
    static final String CONFIRMED = "KANTA_GATE_CONFIRMED";

    private final CoopGuestGateTransit transit;
    private final Function<String, CampaignFleetAPI> mirror;
    private final LongSupplier clock;

    CareerGateMessages(CoopGuestGateTransit transit, Function<String, CampaignFleetAPI> mirror, LongSupplier clock) {
        this.transit = transit;
        this.mirror = mirror;
        this.clock = clock;
    }

    void receiveTransit(String traveller, String lease, Map<String, Object> body, Consumer<Map<String, Object>> reply) {
        var trip = CoopGuestGateTransit.Trip.read(body);
        long now = clock.getAsLong();
        transit.observe(traveller, lease, mirror.apply(traveller), now);
        if (transit.confirm(traveller, lease, trip, now)) reply.accept(trip.wire());
    }

    void receiveConfirmation(Map<String, Object> body) {
        transit.acknowledge(CoopGuestGateTransit.Trip.read(body));
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.GateTransitListener;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Confirms the endpoints of the guest's native gate trip against recent room fleet samples. */
final class CoopGuestGateTransit implements GateTransitListener {
    private static final String JOURNAL = "kantaGuestGateTransits";
    private static final long FRESH_MILLIS = 12_000L;
    private static final int EVENTS_PER_PLAYER = 64;
    private static final int MAX_PENDING = 4;

    record Trip(String id, String from, String to) {
        Map<String, Object> wire() { return Map.of("id", id, "from", from, "to", to); }

        static Trip read(Map<String, Object> body) {
            if (!(body.get("id") instanceof String id) || id.length() != 36
                    || !(body.get("from") instanceof String from) || from.isBlank() || from.length() > 160
                    || !(body.get("to") instanceof String to) || to.isBlank() || to.length() > 160 || from.equals(to)) return null;
            try { return UUID.fromString(id).toString().equals(id) ? new Trip(id, from, to) : null; }
            catch (IllegalArgumentException invalid) { return null; }
        }
    }

    record Transit(SectorEntityToken from, SectorEntityToken to, long campaignTimestamp) {}
    private record Position(LocationAPI location, Vector2f point, long seen, long campaignTimestamp) {}
    private record Awaiting(Trip trip, long originSeen, long originTime, long received) {
        String wire() {
            var row = new HashMap<>(trip.wire());
            row.put("originSeen", originSeen);
            row.put("originTime", originTime);
            row.put("received", received);
            return json(row);
        }

        static Awaiting read(String saved) {
            var row = CoopJson.parseObject(saved);
            var trip = Trip.read(row);
            return trip != null && row.get("originSeen") instanceof Number seen && row.get("originTime") instanceof Number time
                    && row.get("received") instanceof Number received
                    ? new Awaiting(trip, seen.longValue(), time.longValue(), received.longValue()) : null;
        }
    }

    private final SectorAPI sector;
    private final LongSupplier clock;
    private final long receiptWindow;
    private final Consumer<Trip> sendLocal;
    private final Map<String, ArrayDeque<Position>> samples = new HashMap<>();
    private final Map<String, String> sampleLeases = new HashMap<>();
    private final Map<String, String> waiting;
    private final Map<String, String> outbox;
    private final boolean durable;
    private boolean attached;

    CoopGuestGateTransit(SectorAPI sector, LongSupplier clock, Consumer<Trip> sendLocal) {
        this(sector, clock, sendLocal, "", 0);
    }

    CoopGuestGateTransit(SectorAPI sector, LongSupplier clock, Consumer<Trip> sendLocal, String scope, long grace) {
        this.sector = sector;
        this.clock = clock;
        this.sendLocal = sendLocal;
        durable = !scope.isBlank() && grace > 0;
        receiptWindow = durable ? Math.max(grace, FRESH_MILLIS) : FRESH_MILLIS;
        waiting = durable ? CareerBoard.table(sector.getPersistentData(), "gateOrigin." + CareerBoard.hash(scope)) : new HashMap<>();
        outbox = durable ? CareerBoard.table(sector.getPersistentData(), "gateTravelOutbox." + CareerBoard.hash(scope)) : new LinkedHashMap<>();
    }

    void attach() {
        if (!attached && sector.getListenerManager() != null) {
            sector.getListenerManager().addListener(this, true);
            attached = true;
        }
    }

    void reset() {
        if (attached && sector.getListenerManager() != null) sector.getListenerManager().removeListener(this);
        attached = false;
        samples.clear();
        sampleLeases.clear();
        if (!durable) {
            waiting.clear();
            outbox.clear();
        }
    }

    @Override public void reportFleetTransitingGate(CampaignFleetAPI fleet, SectorEntityToken from, SectorEntityToken to) {
        if (!attached || fleet == null || fleet != sector.getPlayerFleet() || from == null || to == null
                || from == to || !canUseGates(sector) || gate(sector, from.getId()) != from || gate(sector, to.getId()) != to) return;
        var trip = new Trip(UUID.randomUUID().toString(), from.getId(), to.getId());
        while (outbox.size() >= MAX_PENDING) outbox.remove(outbox.keySet().iterator().next());
        var pending = new HashMap<>(trip.wire());
        pending.put("created", clock.getAsLong());
        outbox.put(trip.id(), json(pending));
        sendLocal.accept(trip);
    }

    void retryLocal(long now) {
        for (var item : List.copyOf(outbox.entrySet())) {
            var row = CoopJson.parseObject(item.getValue());
            var trip = Trip.read(row);
            if (trip == null || !(row.get("created") instanceof Number created) || !withinWindow(created.longValue(), now))
                outbox.remove(item.getKey(), item.getValue());
            else sendLocal.accept(trip);
        }
    }

    void acknowledge(Trip message) {
        String raw = outbox.get(message.id());
        if (raw != null && message.equals(Trip.read(CoopJson.parseObject(raw)))) outbox.remove(message.id(), raw);
    }

    void forget(String owner) {
        samples.remove(owner);
        sampleLeases.remove(owner);
        if (!durable) waiting.remove(owner);
    }

    void observe(String owner, String lease, CampaignFleetAPI actor, long now) {
        if (!lease.equals(sampleLeases.get(owner))) {
            forget(owner);
            sampleLeases.put(owner, lease);
        }
        if (actor == null || !actor.isAlive() || actor.getContainingLocation() == null || actor.getLocation() == null
                || sector.getClock() == null || !canUseGates(sector)) return;
        var row = samples.computeIfAbsent(owner, key -> new ArrayDeque<>());
        row.removeIf(sample -> now - sample.seen() > FRESH_MILLIS || now < sample.seen());
        var previous = row.peekLast();
        if (previous != null && previous.location() == actor.getContainingLocation() && now - previous.seen() < 200L) return;
        row.addLast(new Position(actor.getContainingLocation(), new Vector2f(actor.getLocation()), now, sector.getClock().getTimestamp()));
        while (row.size() > EVENTS_PER_PLAYER) row.removeFirst();
    }

    /** Returns true for a newly confirmed arrival or a duplicate of the same confirmed trip. */
    boolean confirm(String owner, String lease, Trip trip, long now) {
        if (trip == null || !canUseGates(sector) || !lease.equals(sampleLeases.get(owner))) return false;
        var data = sector.getPersistentData();
        var completed = history(data, owner);
        var previous = completed.get(trip.id());
        if (previous != null) return trip.equals(Trip.read(coop.net.CoopJson.parseObject(previous)));
        var from = gate(sector, trip.from());
        var to = gate(sector, trip.to());
        if (from == null || to == null || from == to) return false;
        var row = samples.get(owner);
        if (row == null) return false;
        var pending = waiting.get(owner);
        var candidate = pending == null ? null : Awaiting.read(pending);
        if (pending != null && (candidate == null || !withinWindow(candidate.received(), now))) {
            waiting.remove(owner);
            candidate = null;
        }
        if (candidate == null) {
            var origin = row.stream().filter(position -> fresh(position, now) && near(position, from))
                    .reduce((older, newer) -> newer).orElse(null);
            if (origin == null) return false;
            candidate = new Awaiting(trip, origin.seen(), origin.campaignTimestamp(), now);
            waiting.put(owner, candidate.wire());
        } else if (!candidate.trip().equals(trip)) return false;
        long originSeen = candidate.originSeen();
        long originTime = candidate.originTime();
        if (row.stream().noneMatch(position -> position.seen() > originSeen && position.campaignTimestamp() >= originTime
                && fresh(position, now) && near(position, to))) return false;
        var saved = new HashMap<>(trip.wire());
        saved.put("time", originTime);
        completed.put(trip.id(), json(saved));
        while (completed.size() > EVENTS_PER_PLAYER) completed.remove(completed.keySet().iterator().next());
        waiting.remove(owner);
        return true;
    }

    private boolean withinWindow(long recorded, long now) { return recorded >= 0 && now >= recorded && now - recorded <= receiptWindow; }

    private static boolean fresh(Position position, long now) {
        return position.seen() <= now && now - position.seen() <= FRESH_MILLIS;
    }

    private static boolean near(Position position, SectorEntityToken gate) {
        return position.location() == gate.getContainingLocation() && gate.getLocation() != null
                && Misc.getDistance(position.point(), gate.getLocation()) <= Math.max(750f, gate.getRadius() + 500f);
    }

    static List<Transit> confirmed(SectorAPI sector, String player, long since) {
        var data = sector.getPersistentData();
        if (!data.containsKey("coop.career." + JOURNAL + "." + player + ".v1")) return List.of();
        var out = new ArrayList<Transit>();
        for (var raw : history(data, player).values()) {
            var row = coop.net.CoopJson.parseObject(raw);
            if (!(row.get("time") instanceof Number stamp) || stamp.longValue() < since) continue;
            var trip = Trip.read(row);
            if (trip == null) continue;
            var from = gate(sector, trip.from());
            var to = gate(sector, trip.to());
            if (from != null && to != null) out.add(new Transit(from, to, stamp.longValue()));
        }
        return List.copyOf(out);
    }

    private static Map<String, String> history(Map<String, Object> data, String owner) {
        return CareerBoard.table(data, JOURNAL + "." + owner);
    }

    private static boolean canUseGates(SectorAPI sector) {
        var global = sector.getMemoryWithoutUpdate();
        return global != null && global.getBoolean(GateEntityPlugin.GATES_ACTIVE) && global.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES);
    }

    private static SectorEntityToken gate(SectorAPI sector, String id) {
        if (id == null || id.isBlank()) return null;
        var token = sector.getEntityById(id);
        return token != null && token.getId().equals(id) && token.getContainingLocation() != null
                && token.getContainingLocation().getEntityById(id) == token && token.getMemoryWithoutUpdate() != null
                && token.getCustomPlugin() instanceof GateEntityPlugin && !token.getMemoryWithoutUpdate().getBoolean("$gateExploded")
                && GateEntityPlugin.isScanned(token) ? token : null;
    }
}

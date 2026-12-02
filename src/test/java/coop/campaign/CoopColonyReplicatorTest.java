package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.listeners.PlayerColonizationListener;
import com.fs.starfarer.api.characters.MarketConditionSpecAPI;
import com.fs.starfarer.api.impl.campaign.population.PopulationComposition;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BiFunction;

import static coop.campaign.ColonyRecoveryFixtures298.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The original six listener/replicator regressions, supplied with real room handshakes, seed locks,
 * durable campaign data and authenticated revisioned colony envelopes. No raw legacy envelope is
 * made valid by these fixtures. Every inbound call goes through the production replicator adapter.
 * The native abandonment case supplies a finite public-API shell and actually runs DecivTracker;
 * it does not replace abandonment with a fixture-side boolean mutation.
 */
class CoopColonyReplicatorTest {
    private static final String PLANET = "planet_eos";
    private static final String WORLD = "campaign298\nMN-298-colony-world\nterrain298";
    private SettingsAPI previousSettings;
    private SectorAPI previousSector;

    @BeforeEach
    void stubSettings() {
        previousSettings = Global.getSettings();
        previousSector = Global.getSector();
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach
    void clearGlobals() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test
    void aFoundedColonyIsCapturedOnTheTickAndSentOnce() {
        try (Room room = room()) {
            End guest = room.ends.get(1);
            Market market = market(guest);
            guest.register();
            // Arm the empty baseline first. Reconnect outbox retransmission is a separate reliability
            // behavior, not a second listener capture or pending-drain event.
            guest.tick();
            assertTrue(colonyWires(guest).isEmpty());

            listener(guest).reportPlayerColonizedPlanet(market.planet);
            guest.tick();
            assertTrue(colonyWires(guest).isEmpty(),
                    "nothing ships until the market is really a colony");

            market.nativeFounded("New Hope");
            market.addIndustry("population");
            guest.tick();

            List<Wire> sent = colonyWires(guest);
            assertEquals(1, sent.size());
            assertEquals(CoopMessages.Type.COLONY_FOUNDED, sent.get(0).message().type());
            assertEquals("LIVE", action(sent.get(0)));
            CoopColonySync.Event event = event(sent.get(0));
            assertEquals(PLANET, event.planetId());
            assertEquals("market_" + PLANET, event.marketId());
            assertEquals(guest.id(), event.actingPlayerId());
            assertEquals(guest.id() + ":1", event.eventId());
            assertEquals(3, event.size());
            assertTrue(guest.replicator.colonyLedger().isApplied(event.eventId()));

            // The pending entry has drained; another ordinary frame cannot create a second LIVE.
            guest.tick();
            assertEquals(1, colonyWires(guest).size());
        }
    }

    @Test
    void anAbandonedColonyIsSentImmediately() {
        try (Room room = room()) {
            End host = room.host;
            Market market = market(host);
            host.register();
            host.tick(); // Prime while vacant; do not count a bootstrap STATE as abandonment.
            market.nativeFounded("New Hope");
            // This local listener is emitted AFTER vanilla's native teardown. Supply that input
            // boundary here; the remote teardown algorithm is exercised by the oscillation test.
            market.owned = false;
            market.conditionOnly = true;
            market.inEconomy = false;
            market.size = 1;
            listener(host).reportPlayerAbandonedColony(market.api);

            List<Wire> sent = colonyWires(host);
            assertEquals(1, sent.size());
            assertEquals(CoopMessages.Type.COLONY_ABANDONED, sent.get(0).message().type());
            assertEquals("STATE", action(sent.get(0)));
            CoopColonySync.Event event = event(sent.get(0));
            assertEquals(CoopColonySync.Kind.ABANDONED, event.kind());
            assertEquals(PLANET, event.planetId());
            assertEquals(host.id() + ":1", event.eventId());
            assertEquals(1, CoopMessages.payload(sent.get(0).message()).optionalLong("revision", 0));
        }
    }

    @Test
    void captureIsSkippedWhileApplyingARemoteEvent() {
        try (Room room = room()) {
            End host = room.host;
            Market market = market(host);
            host.register();
            host.tick(); // Only listener capture, not an initial canonical bootstrap, is under test.
            market.nativeFounded("New Hope");

            host.replicator.replayGuard().begin();
            try {
                PlayerColonizationListener capture = listener(host);
                capture.reportPlayerColonizedPlanet(market.planet);
                capture.reportPlayerAbandonedColony(market.api);
                host.tick();
            } finally {
                host.replicator.replayGuard().end();
            }

            assertTrue(colonyWires(host).isEmpty(),
                    "re-driving a remote colony event must not be recaptured as a fresh one");
            assertEquals(0, host.replicator.colonyLedger().size());
        }
    }

    @Test
    void theHostAppliesTheGuestsColonyRebroadcastsItAndTheEchoDies() {
        try (Room room = room()) {
            End host = room.host;
            End guest = room.ends.get(1);
            Market target = market(host);
            CoopColonyRecovery.Snapshot founded = nativeFounded(guest, guest.id() + ":1");
            CoopMessages.Message inbound = wire(room, guest, "LIVE", 0, 0, "guest-live-1", founded);
            host.use();
            assertTrue(host.replicator.handle(inbound));

            assertTrue(target.owned, "the host builds the colony on its canonical market");
            assertEquals(3, target.size);
            assertTrue(target.industryAdds > 0, "the first delivery actually builds native industries");
            assertEquals(1, colonyWires(host).size(), "the host rebroadcasts its canonical view");
            assertEquals(CoopMessages.Type.COLONY_FOUNDED, colonyWires(host).get(0).message().type());
            assertEquals("STATE", action(colonyWires(host).get(0)));
            assertEquals(1, CoopMessages.payload(colonyWires(host).get(0).message()).optionalLong("revision", 0));
            assertEquals(List.of(new CoopColonyManagement.QueueItem("spaceport", 50_000)),
                    CoopColonyManagement.capture("queue-check", host.id(), target.api).queue());

            target.industryAdds = 0;
            assertTrue(host.replicator.handle(inbound));
            assertEquals(0, target.industryAdds, "the echo must not rebuild the colony");
            assertTrue(host.replicator.colonyLedger().isApplied(guest.id() + ":1"));
            assertEquals(2, colonyWires(host).size(), "the host keeps rebroadcasting: self-healing");
            assertEquals(1, CoopMessages.payload(colonyWires(host).get(1).message()).optionalLong("revision", 0),
                    "a repeated authenticated operation cannot advance authority revision");
        }
    }

    /** Same planet: founded, abandoned, then founded again, driven through the real adapter. */
    @Test
    void theGuestAppliesFoundThenAbandonThenRefoundAndNeverRebroadcasts() {
        try (Room room = room()) {
            End host = room.host;
            End guest = room.ends.get(1);
            Market target = market(guest);
            NativeTeardownShell nativeShell = new NativeTeardownShell(guest.world, target);
            CoopColonyRecovery.Snapshot first = nativeFounded(host, host.id() + ":1");
            nativeShell.use();
            assertTrue(guest.replicator.handle(wire(room, host, "STATE", 1, 0, "host-state-1", first)));
            assertTrue(target.owned);
            assertTrue(target.inEconomy);

            CoopColonyRecovery.Snapshot abandoned = new CoopColonyRecovery.Snapshot(
                    CoopColonySync.Event.abandoned(host.id() + ":2", host.id(), PLANET, target.id), null);
            assertTrue(guest.replicator.handle(wire(room, host, "STATE", 2, 0, "host-state-2", abandoned)));
            assertFalse(target.owned);
            assertTrue(target.conditionOnly);
            assertFalse(target.inEconomy, "actual vanilla teardown drops the native market from the economy");
            assertTrue(nativeShell.adminCleared, "actual DecivTracker.removeColony was entered");
            assertTrue(target.industries.isEmpty());
            assertFalse(target.conditions.contains("population_3"));
            assertEquals(CoopColonySync.Kind.ABANDONED, guest.replicator.colonyLedger().latestKind(PLANET));

            // The authoritative peer really refounds before the revision-3 capture.
            CoopColonyRecovery.Snapshot third = nativeFounded(host, host.id() + ":3");
            nativeShell.use();
            assertTrue(guest.replicator.handle(wire(room, host, "STATE", 3, 0, "host-state-3", third)));
            assertTrue(target.owned, "re-founding the same planet has to work");
            assertTrue(target.inEconomy);
            assertTrue(colonyWires(guest).isEmpty(), "a guest never rebroadcasts authoritative lifecycle state");
            assertEquals(CoopColonySync.Kind.FOUNDED, guest.replicator.colonyLedger().latestKind(PLANET));
        }
    }

    @Test
    void sessionTeardownClearsTheLedgerAndRemovesTheListener() {
        try (Room room = room()) {
            End host = room.host;
            End guest = room.ends.get(1);
            host.register();
            CoopColonyRecovery.Snapshot founded = nativeFounded(guest, guest.id() + ":1");
            host.use();
            assertTrue(host.replicator.handle(wire(room, guest, "LIVE", 0, 0, "teardown-live-1", founded)));
            assertEquals(1, host.replicator.colonyLedger().size());
            assertNotNull(listener(host));

            host.replicator.dispose(host.world.sector);

            assertEquals(0, host.replicator.colonyLedger().size());
            assertNull(listener(host));
            assertFalse(host.replicator.isRegistered());
        }
    }

    private static Room room() {
        Room room = new Room(2);
        for (End end : room.ends) {
            end.world.add(PLANET);
            end.use();
            // Accepted shared lineage is explicit input to this replicator-level test. The actual
            // seed-lock/ownership Pump producer has separate S56/S57 tests, not a tagless bypass.
            CoopSeedSync.storeCampaignId("campaign298");
        }
        return room;
    }

    private static Market market(End end) { return end.world.planets.get(PLANET); }
    private static PlayerColonizationListener listener(End end) {
        return end.world.listeners.stream().filter(PlayerColonizationListener.class::isInstance)
                .map(PlayerColonizationListener.class::cast).findFirst().orElse(null);
    }
    private static List<Wire> colonyWires(End end) {
        return end.net.wire.stream().filter(w -> w.message().type() == CoopMessages.Type.COLONY_FOUNDED
                || w.message().type() == CoopMessages.Type.COLONY_ABANDONED).toList();
    }
    private static String action(Wire wire) {
        return CoopMessages.payload(wire.message()).optionalString("colonyRecovery", "");
    }
    private static CoopColonySync.Event event(Wire wire) {
        return CoopColonySync.decode(CoopMessages.requiredPayloadString(wire.message(), "colony"));
    }
    private static CoopColonyRecovery.Snapshot nativeFounded(End actor, String eventId) {
        actor.use();
        Market market = market(actor);
        market.nativeFounded("New Hope");
        market.addIndustry("population");
        market.queue.getItems().clear();
        market.queue.addToEnd("spaceport", 50_000);
        CoopColonySync.Event event = CoopColonySync.captureFounded(eventId, actor.id(), PLANET, market.api);
        return new CoopColonyRecovery.Snapshot(event,
                CoopColonyManagement.capture("management:" + eventId, actor.id(), market.api));
    }
    private static CoopMessages.Message wire(Room room, End sender, String action, long revision,
            long base, String nonce, CoopColonyRecovery.Snapshot snapshot) {
        return CoopColonyRecovery.message(snapshot.event().kind() == CoopColonySync.Kind.FOUNDED
                        ? CoopMessages.Type.COLONY_FOUNDED : CoopMessages.Type.COLONY_ABANDONED,
                sender.session.sessionId(), sender.net.nextSeq(), room.now.get(), action, WORLD,
                revision, base, nonce, snapshot, "").withSenderId(sender.id());
    }

    /**
     * Native public-API input shell only, attached to the shared primitive world. The fixture's
     * ordinary market intentionally has no PopulationComposition or condition-spec implementation.
     * Supply those API values so production tryApplyToEngine can run real DecivTracker.removeColony.
     * All ordinary market writes, management/queue apply, pd, sessions and transport remain real
     * production calls backed by ColonyRecoveryFixtures298. No private production field is patched.
     */
    private static final class NativeTeardownShell {
        private static final Object PASS = new Object();
        final SectorAPI sector;
        final PopulationComposition population = new PopulationComposition();
        boolean adminCleared;

        NativeTeardownShell(World source, Market market) {
            MarketAPI[] mirrored = new MarketAPI[1];
            PlanetAPI planet = decorate(PlanetAPI.class, market.planet,
                    (method, args) -> method.getName().equals("getMarket") ? mirrored[0] : PASS);
            mirrored[0] = decorate(MarketAPI.class, market.api, (method, args) -> switch (method.getName()) {
                case "getPopulation" -> population;
                case "getPrimaryEntity", "getPlanetEntity" -> planet;
                case "getConnectedEntities" -> new LinkedHashSet<>(List.of(planet));
                case "setPrimaryEntity" -> null; // This one-planet fixture always retains that planet.
                case "setAdmin" -> { adminCleared = args[0] == null; yield null; }
                case "getConditions" -> {
                    List<MarketConditionAPI> conditions = new ArrayList<>();
                    for (MarketConditionAPI condition : market.api.getConditions()) {
                        String id = condition.getId();
                        MarketConditionSpecAPI spec = api(MarketConditionSpecAPI.class,
                                (name, values) -> switch (name) {
                                    case "getId" -> id;
                                    case "isDecivRemove" -> id.startsWith("population_");
                                    default -> null;
                                });
                        conditions.add(decorate(MarketConditionAPI.class, condition,
                                (name, values) -> switch (name.getName()) {
                                    case "getSpec" -> spec;
                                    case "getIdForPluginModifications" -> id;
                                    default -> PASS;
                                }));
                    }
                    yield conditions;
                }
                case "removeSpecificCondition" -> {
                    market.conditions.remove(args[0]); market.surveyed.remove(args[0]); yield null;
                }
                default -> PASS;
            });
            EconomyAPI economy = decorate(EconomyAPI.class, source.sector.getEconomy(),
                    (method, args) -> switch (method.getName()) {
                        case "getMarket" -> market.inEconomy && market.id.equals(args[0]) ? mirrored[0] : null;
                        case "getMarketsCopy" -> market.inEconomy ? List.of(mirrored[0]) : List.of();
                        case "addMarket" -> { if (args[0] == mirrored[0]) market.inEconomy = true; yield null; }
                        case "removeMarket" -> { if (args[0] == mirrored[0]) market.inEconomy = false; yield null; }
                        default -> PASS;
                    });
            sector = decorate(SectorAPI.class, source.sector, (method, args) -> switch (method.getName()) {
                case "getEconomy" -> economy;
                case "getEntityById" -> market.planetId.equals(args[0]) ? planet : null;
                default -> PASS;
            });
        }
        void use() { Global.setSector(sector); }

        @SuppressWarnings("unchecked")
        private static <T> T decorate(Class<T> type, T source,
                BiFunction<Method, Object[], Object> override) {
            return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, raw) -> {
                Object[] args = raw == null ? new Object[0] : raw;
                if (method.getName().equals("equals")) return proxy == args[0];
                if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                Object result = override.apply(method, args);
                if (result != PASS) return result;
                try { return method.invoke(source, args); }
                catch (InvocationTargetException failure) { throw failure.getCause(); }
            });
        }
    }
}

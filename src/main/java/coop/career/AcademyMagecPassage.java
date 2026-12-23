package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** The guest's one temporary Janus trip between the two gates attached to the original mission. */
final class AcademyMagecPassage {
    static final String GRANT = "ACADEMY_MAGEC_GRANT";
    static final String SCAN = "ACADEMY_MAGEC_SCAN";
    static final String ARRIVAL = "ACADEMY_MAGEC_ARRIVAL";
    static final String CONFIRMED = "ACADEMY_MAGEC_CONFIRMED";
    static final String USED_GATE = "$gaATG_usedMagecGateToEscape";
    private static final String REFERENCE = "$gaATG_ref";
    private static final VarHandle MAGEC_GATE = field(GAAtTheGates.class, "magecGate", SectorEntityToken.class);
    private static final VarHandle GALATIA_GATE = field(GAAtTheGates.class, "galatiaGate", SectorEntityToken.class);
    private static final VarHandle CONNECTIONS = field(BaseHubMission.class, "connections", List.class);

    record Route(String mission, String player, String from, String to) {
        Map<String, Object> wire() { return Map.of("mission", mission, "player", player, "from", from, "to", to); }

        static Route read(Map<String, Object> row) {
            if (row.get("mission") instanceof String mission && !mission.isBlank() && mission.length() <= 192
                    && row.get("player") instanceof String player && !player.isBlank() && player.length() <= 160
                    && row.get("from") instanceof String from && !from.isBlank() && from.length() <= 160
                    && row.get("to") instanceof String to && !to.isBlank() && to.length() <= 160 && !from.equals(to))
                return new Route(mission, player, from, to);
            return null;
        }
    }

    private record Gates(SectorEntityToken from, SectorEntityToken to) {}
    private final SectorAPI sector;
    private final String host;
    private final Map<String, String> local;
    private Route grant;
    private boolean sourceScanned;

    AcademyMagecPassage(SectorAPI sector, String host, String scope) {
        this.sector = sector;
        this.host = host;
        local = CareerBoard.table(sector.getPersistentData(), "magecGuest." + CareerBoard.hash(scope));
    }

    Route offer(String actor, CampaignFleetAPI fleet) {
        var mission = original(sector);
        if (mission == null || mission.getCurrentStage() != Stage.GO_TO_MAGEC_GATE) return null;
        var route = route(sector, host, mission, actor);
        if (route == null || !at(fleet, sector.getEntityById(route.from()))) return null;
        if (!route.equals(read(offers().get(route.mission())))) offers().put(route.mission(), json(route.wire()));
        return route;
    }

    Map<String, Object> grantMessage(Route route) {
        var body = new LinkedHashMap<>(route.wire());
        body.put("sourceScanned", Boolean.toString(gate(sector, route.from()) != null));
        return body;
    }

    boolean acceptScan(String actor, Route route, CampaignFleetAPI fleet) {
        if (route == null || !actor.equals(route.player()) || Global.getSector() != sector) return false;
        var mission = original(sector);
        if (mission == null || mission.getCurrentStage() != Stage.GO_TO_MAGEC_GATE
                || !route.equals(read(offers().get(route.mission()))) || !route.equals(route(sector, host, mission, actor))) return false;
        var source = sector.getEntityById(route.from());
        if (!at(fleet, source)) return false;
        recordSourceScan(source);
        return true;
    }

    boolean acceptArrival(String actor, Route route, CampaignFleetAPI fleet) {
        if (route == null || !actor.equals(route.player())) return false;
        if (route.equals(read(arrivals().get(route.mission())))) return true;
        var mission = original(sector);
        if (mission == null || mission.getCurrentStage() != Stage.GO_TO_MAGEC_GATE
                && mission.getCurrentStage() != Stage.ZAL_TO_GALATIA) return false;
        if (!route.equals(read(offers().get(route.mission()))) || !route.equals(route(sector, host, mission, actor))
                || gate(sector, route.from()) == null
                || !at(fleet, gate(sector, route.to()))) return false;
        arrivals().put(route.mission(), json(route.wire()));
        resume(sector, host, route.mission(), mission);
        return true;
    }

    @SuppressWarnings("unchecked")
    static void resume(SectorAPI sector, String host, String id, GAAtTheGates mission) {
        var gates = originalGates(mission);
        if (CONNECTIONS == null || gates == null || original(sector) != mission) return;
        var destination = gates.to().getContainingLocation();
        for (var connection : (List<BaseHubMission.StageConnection>) CONNECTIONS.get(mission)) {
            if (connection.from == Stage.GO_TO_MAGEC_GATE && connection.to == Stage.ZAL_TO_GALATIA
                    && connection.checker instanceof BaseHubMission.EnteredLocationChecker entered
                    && entered.location == destination) {
                connection.checker = new GuestEnteredGalatia(id, host, destination);
            }
        }
        var arrival = read(arrivals(sector.getPersistentData()).get(id));
        if (arrival == null || !arrival.equals(route(sector, host, mission, arrival.player()))) return;
        sector.getMemoryWithoutUpdate().set(USED_GATE, true);
        if (mission.getCurrentStage() == Stage.GO_TO_MAGEC_GATE) mission.checkStageChangesAndTriggers(null, null);
    }

    private static final class GuestEnteredGalatia implements BaseHubMission.ConditionChecker {
        private final String mission;
        private final String host;
        private final LocationAPI destination;

        GuestEnteredGalatia(String mission, String host, LocationAPI destination) {
            this.mission = mission;
            this.host = host;
            this.destination = destination;
        }

        @Override public boolean conditionsMet() {
            var sector = Global.getSector();
            var data = sector.getPersistentData();
            String owner = owner(data, mission);
            if (owner == null || host.equals(owner)) return sector.getCurrentLocation() == destination;
            Route confirmed = read(arrivals(data).get(mission));
            if (confirmed != null && owner.equals(confirmed.player())) return true;
            var fleet = CoopGuestMirrorHandle.current(owner);
            return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getContainingLocation() == destination;
        }
    }

    private static Route route(SectorAPI sector, String host, GAAtTheGates mission, String actor) {
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || host.equals(actor) || !actor.equals(owner(sector.getPersistentData(), id))
                || !sector.getMemoryWithoutUpdate().getBoolean("$gaATG_foundZal")) return null;
        var gates = originalGates(mission);
        return gates == null || !authenticGate(sector, gates.from()) || gate(sector, gates.to().getId()) != gates.to()
                ? null : new Route(id, actor, gates.from().getId(), gates.to().getId());
    }

    private static GAAtTheGates original(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(REFERENCE) instanceof GAAtTheGates mission
                && !mission.isEnding() && !mission.isEnded() ? mission : null;
    }

    private static Gates originalGates(GAAtTheGates mission) {
        if (MAGEC_GATE == null || GALATIA_GATE == null) return null;
        var from = (SectorEntityToken) MAGEC_GATE.get(mission);
        var to = (SectorEntityToken) GALATIA_GATE.get(mission);
        return from == null || to == null || from.getContainingLocation() == null || to.getContainingLocation() == null
                || from.getContainingLocation() == to.getContainingLocation() ? null : new Gates(from, to);
    }

    static boolean canPrepareDeparture(SectorAPI sector, GAAtTheGates mission) {
        var gates = originalGates(mission);
        return gates != null && authenticGate(sector, gates.from()) && authenticGate(sector, gates.to());
    }

    static boolean prepareDeparture(SectorAPI sector, GAAtTheGates mission) {
        if (!canPrepareDeparture(sector, mission)) return false;
        var gates = originalGates(mission);
        gates.to().getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
        return true;
    }

    private static SectorEntityToken gate(SectorAPI sector, String id) {
        var token = sector.getEntityById(id);
        return authenticGate(sector, token) && GateEntityPlugin.isScanned(token) ? token : null;
    }

    private static boolean authenticGate(SectorAPI sector, SectorEntityToken token) {
        return token != null && token.getId() != null && sector.getEntityById(token.getId()) == token
                && token.getContainingLocation() != null && token.getContainingLocation().getEntityById(token.getId()) == token
                && token.getCustomPlugin() instanceof GateEntityPlugin && token.getMemoryWithoutUpdate() != null
                && !token.getMemoryWithoutUpdate().getBoolean("$gateExploded");
    }

    private static boolean at(CampaignFleetAPI fleet, SectorEntityToken gate) {
        return fleet != null && gate != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && !fleet.isInHyperspaceTransition()
                && fleet.getContainingLocation() == gate.getContainingLocation() && fleet.getLocation() != null
                && gate.getLocation() != null && Misc.getDistance(fleet, gate) <= Math.max(750f, gate.getRadius() + 500f);
    }

    void receive(String player, Route offered, boolean scanned) {
        if (offered == null || !player.equals(offered.player())) return;
        sourceScanned = scanned || sourceScanned && offered.equals(grant);
        grant = offered;
    }

    void clearGrant() {
        grant = null;
        sourceScanned = false;
    }

    Route guestScanRequest(SectorEntityToken source) {
        return !sourceScanned && atGrantedSource(source) ? grant : null;
    }

    private boolean atGrantedSource(SectorEntityToken source) {
        return grant != null && authenticGate(sector, source) && grant.from().equals(source.getId())
                && at(sector.getPlayerFleet(), source) && !local.containsKey(grant.mission());
    }

    SectorEntityToken guestDestination(SectorEntityToken source) {
        if (!sourceScanned || !atGrantedSource(source)) return null;
        var destination = sector.getEntityById(grant.to());
        if (!authenticGate(sector, destination)) return null;
        if (Global.getSector() == sector) {
            recordSourceScan(source);
            // Zal exposes the Galatia Gate in the stock escape without adding a second scan to the tally.
            destination.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
        }
        return GateEntityPlugin.isScanned(source) && GateEntityPlugin.isScanned(destination) ? destination : null;
    }

    private static void recordSourceScan(SectorEntityToken source) {
        if (!GateEntityPlugin.isScanned(source)) {
            source.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
            GateEntityPlugin.addGateScanned();
        }
        if (!GateEntityPlugin.getGateData().scanned.contains(source)) {
            try { GateCMD.notifyScanned(source); }
            catch (RuntimeException | LinkageError interrupted) { CoopLog.warn(AcademyMagecPassage.class, "Could not refresh the Magec gate display", interrupted); }
        }
    }

    boolean departed(SectorEntityToken source, SectorEntityToken destination) {
        if (grant == null || source == null || destination == null || gate(sector, grant.from()) != source
                || gate(sector, grant.to()) != destination) return false;
        return local.putIfAbsent(grant.mission(), json(grant.wire())) == null;
    }

    List<Route> pending(String player) {
        return local.values().stream().map(AcademyMagecPassage::read)
                .filter(route -> route != null && player.equals(route.player()) && at(sector.getPlayerFleet(), gate(sector, route.to())))
                .toList();
    }

    void acknowledge(Route route) {
        if (route != null && route.equals(read(local.get(route.mission())))) local.put(route.mission(), "CONFIRMED");
    }

    private static String owner(Map<String, Object> data, String id) { return CareerBoard.table(data, "owners").get(id); }
    private Map<String, String> offers() { return CareerBoard.table(sector.getPersistentData(), "magecOffers"); }
    private Map<String, String> arrivals() { return arrivals(sector.getPersistentData()); }
    private static Map<String, String> arrivals(Map<String, Object> data) { return CareerBoard.table(data, "magecArrivals"); }
    private static Route read(String row) {
        return row == null || row.equals("CONFIRMED") ? null : Route.read(CoopJson.parseObject(row));
    }

    private static VarHandle field(Class<?> type, String key, Class<?> fieldType) {
        try { return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVarHandle(type, key, fieldType); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }
}

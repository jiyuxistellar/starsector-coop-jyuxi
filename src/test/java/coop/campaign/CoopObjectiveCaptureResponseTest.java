package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.listeners.ObjectiveEventListener;
import com.fs.starfarer.api.impl.campaign.CampaignObjective;
import com.fs.starfarer.api.impl.campaign.NavBuoyEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopObjectiveCaptureResponseTest {
    @Test void consecutiveCapturesClearNativeDamageAndNonRelayHackingWithOneNotificationPerChange() {
        var previous = Global.getSector();
        try {
            var location = proxy(LocationAPI.class,(name,args) -> null);
            var pirate = proxy(FactionAPI.class,(name,args) -> "getId".equals(name) ? "pirates" : null);
            var player = proxy(FactionAPI.class,(name,args) -> switch (name) {
                case "getId" -> "player";
                case "isPlayerFaction" -> true;
                default -> null;
            });
            var owner = new AtomicReference<>(pirate);
            var memory = memory(new HashMap<>());
            var plugin = new NavBuoyEntityPlugin();
            var objective = proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getFaction" -> owner.get();
                case "setFaction" -> { owner.set("player".equals(args[0]) ? player : pirate); yield null; }
                case "getCustomPlugin" -> plugin;
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> memory;
                case "getLocation" -> new Vector2f();
                case "hasTag" -> Tags.OBJECTIVE.equals(args[0]);
                default -> null;
            });
            plugin.init(objective,null);
            ((CampaignObjective)plugin).setHacked(true);
            memory.set(MemFlags.OBJECTIVE_NON_FUNCTIONAL,true);
            var notifications = new ArrayList<FactionAPI>();
            var listener = proxy(ObjectiveEventListener.class,(name,args) -> {
                if ("reportObjectiveChangedHands".equals(name)) notifications.add((FactionAPI)args[2]);
                return null;
            });
            var manager = proxy(ListenerManagerAPI.class,(name,args) -> "getListeners".equals(name) ? List.of(listener) : null);
            Global.setSector(proxy(SectorAPI.class,(name,args) -> "getListenerManager".equals(name) ? manager : null));
            var writes = new CoopSkeletonNativeWrites((sector,id) -> objective);
            var captor = fleet(location,30);
            for (String faction : List.of("player","player","pirates","player","player")) {
                writes.apply(new CoopWorldDelta("buoy",CoopWorldDelta.Kind.OBJECTIVE_OWNERSHIP,false,faction,"B"),captor);
                assertEquals(faction,objective.getFaction().getId());
            }
            assertEquals(List.of(player,pirate,player),notifications);
            assertFalse(plugin.isHacked());
            assertFalse(memory.getBoolean(MemFlags.OBJECTIVE_NON_FUNCTIONAL));
        } finally { Global.setSector(previous); }
    }

    @Test void onlyAWitnessedGuestCaptureNotifiesNativeWarSimulationOnce() {
        var previous = Global.getSector();
        try {
            for (String actor : List.of("A", "B", "C")) {
                var location = proxy(LocationAPI.class, (method, args) -> null);
                var prior = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? "enemy" : null);
                var player = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? "player" : null);
                var owner = new AtomicReference<>(prior);
                var flags = memory(new HashMap<>());
                var objective = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                    case "getFaction" -> owner.get();
                    case "setFaction" -> { owner.set("player".equals(args[0]) ? player : prior); yield null; }
                    case "getMemoryWithoutUpdate" -> flags;
                    case "getContainingLocation" -> location;
                    case "getLocation" -> new Vector2f(0, 0);
                    case "hasTag" -> Tags.OBJECTIVE.equals(args[0]);
                    default -> null;
                });
                var observed = new ArrayList<List<FactionAPI>>();
                var listener = proxy(ObjectiveEventListener.class, (method, args) -> {
                    if ("reportObjectiveChangedHands".equals(method) && args[0] == objective)
                        observed.add(List.of((FactionAPI) args[1], (FactionAPI) args[2]));
                    return null;
                });
                var manager = proxy(ListenerManagerAPI.class, (method, args) -> "getListeners".equals(method) ? List.of(listener) : null);
                Global.setSector(proxy(SectorAPI.class, (method, args) -> "getListenerManager".equals(method) ? manager : null));
                var writes = new CoopSkeletonNativeWrites((sector, id) -> objective);
                var delta = new CoopWorldDelta("relay", CoopWorldDelta.Kind.OBJECTIVE_OWNERSHIP, false, "player", actor);
                var nearby = fleet(location, 80);
                writes.apply(delta, fleet(location, 9_000));
                writes.apply(delta, nearby);
                assertEquals(0, observed.size());
                owner.set(prior);
                writes.apply(delta, nearby);
                writes.apply(delta, nearby);
                assertEquals(List.of(List.of(prior, player)), observed);
                owner.set(prior);
                writes.apply(delta);
                assertEquals(1, observed.size());
            }
        } finally { Global.setSector(previous); }
    }

    private static CampaignFleetAPI fleet(LocationAPI location, float x) {
        return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(x, 0);
            default -> null;
        });
    }
}

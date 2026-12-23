package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopAbilityEffectApplier;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.abilities.FollowMeAbility;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGuestRallyFlowTest {
    @Test void opposingCommissionsKeepTheirOwnEscortsInOneSystemAndDoNotOverwriteAnActiveRally() throws Exception {
        try (var engine = new NexFleetDispatchFixture()) {
            var system = new LocalFleets(engine);
            var a = system.add("A", Factions.PLAYER, 0);
            var b = system.add("B", Factions.PLAYER, 100);
            var heg = system.add("heg", Factions.HEGEMONY, 200);
            var tri = system.add("tri", Factions.TRITACHYON, 300);
            var common = system.add("shared-escort", Factions.PLAYER, 250);
            var commissions = CareerBoard.table(engine.save, "commissions");
            commissions.put("B", CoopNexCommandLedger.json(Map.of("faction", Factions.TRITACHYON)));
            engine.enemies.put(Factions.HEGEMONY, Factions.TRITACHYON);
            engine.enemies.put(Factions.TRITACHYON, Factions.HEGEMONY);
            CoopGuestMirrorHandle.publish("A", a.fleet);
            CoopGuestMirrorHandle.publish("B", b.fleet);
            rally("A");
            rally("B");
            assertRally(heg, a);
            assertRally(tri, b);
            assertRally(common, a);
            assertTrue(a.orders.isEmpty());
            assertTrue(b.orders.isEmpty());
            assertTrue(heg.fleet.getFaction().isHostileTo(tri.fleet.getFaction()));
            assertTrue(tri.fleet.getFaction().isHostileTo(heg.fleet.getFaction()));
        }
    }

    @Test void simultaneousRallyOrdersUseEachGuestCommissionAndLeaveTheOtherSystemAlone() throws Exception {
        try (var engine = new NexFleetDispatchFixture()) {
            var east = new LocalFleets(engine);
            var west = new LocalFleets(engine);
            var a = east.add("A",Factions.PLAYER,0);
            var b = west.add("B",Factions.PLAYER,0);
            var heg = east.add("heg",Factions.HEGEMONY,200);
            var tri = west.add("tri",Factions.TRITACHYON,200);
            var unrelated = east.add("east-tri",Factions.TRITACHYON,200);
            var distant = east.add("far-heg",Factions.HEGEMONY,FollowMeAbility.FOLLOW_FETCH_RANGE + 10);
            var busy = west.add("busy",Factions.TRITACHYON,180);
            busy.fleet.getMemoryWithoutUpdate().set(MemFlags.FLEET_BUSY,true);
            var commissions = CareerBoard.table(engine.save,"commissions");
            commissions.put("A",CoopNexCommandLedger.json(Map.of("faction",Factions.HEGEMONY)));
            commissions.put("B",CoopNexCommandLedger.json(Map.of("faction",Factions.TRITACHYON)));
            CoopGuestMirrorHandle.publish("A",a.fleet);
            CoopGuestMirrorHandle.publish("B",b.fleet);
            try {
                rally("A");
                assertRally(heg,a);
                assertTrue(tri.orders.isEmpty());
                rally("B");
                assertRally(tri,b);
                rally("A");
                assertRally(heg,a);
                assertRally(tri,b);
                for (var untouched : List.of(a,b,unrelated,distant,busy)) assertTrue(untouched.orders.isEmpty());
                assertEquals(0f,new FollowMeAbility().getDurationDays());
            } finally {
                CoopGuestMirrorHandle.clearIfSame("A",a.fleet);
                CoopGuestMirrorHandle.clearIfSame("B",b.fleet);
            }
        }
    }

    private static void rally(String actor) {
        assertEquals(CoopAbilityEffectApplier.Decision.ACTIVATE_ON_MIRROR,
                CoopAbilityEffectApplier.apply("exerelin_follow_me",actor));
    }

    private static void assertRally(Fleet npc,Fleet actor) {
        assertEquals(1,npc.orders.size());
        var order = npc.orders.get(0);
        assertEquals(FollowMeAbility.FLEET_ASSIGNMENT,order.getAssignment());
        assertSame(actor.fleet,order.getTarget());
        assertEquals(FollowMeAbility.FOLLOW_DURATION_PASSIVE,order.getMaxDurationInDays());
        assertTrue(Misc.flagHasReason(npc.fleet.getMemoryWithoutUpdate(),MemFlags.FLEET_BUSY,FollowMeAbility.BUSY_REASON));
    }

    private static final class LocalFleets {
        final NexFleetDispatchFixture engine;
        final List<CampaignFleetAPI> members = new ArrayList<>();
        final LocationAPI location = proxy(LocationAPI.class,(m,a) -> "getFleets".equals(m) ? List.copyOf(members) : null);

        LocalFleets(NexFleetDispatchFixture engine) { this.engine = engine; }

        Fleet add(String id,String faction,float x) {
            var created = new Fleet(this,id,faction,x);
            members.add(created.fleet);
            return created;
        }
    }

    private static final class Fleet {
        final List<FleetAssignmentDataAPI> orders = new ArrayList<>();
        final CampaignFleetAPI fleet;

        Fleet(LocalFleets system,String id,String faction,float x) {
            var flags = memory(new HashMap<>(Map.of(MemFlags.MEMORY_KEY_FLEET_TYPE,FleetTypes.PATROL_SMALL)));
            var ai = proxy(CampaignFleetAIAPI.class,(method,args) -> switch (method) {
                case "getCurrentAssignment" -> orders.isEmpty()?null:orders.get(0);
                case "removeFirstAssignmentIfItIs" -> {
                    if (!orders.isEmpty() && orders.get(0).getAssignment() == args[0]) orders.remove(0);
                    yield null;
                }
                case "addAssignmentAtStart" -> {
                    orders.add(0,proxy(FleetAssignmentDataAPI.class,(key,unused) -> switch (key) {
                        case "getAssignment" -> args[0];
                        case "getTarget" -> args[1];
                        case "getMaxDurationInDays" -> args[2];
                        default -> null;
                    }));
                    yield null;
                }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
                case "getId", "getName" -> id;
                case "getAI" -> ai;
                case "getFaction" -> system.engine.factions.get(faction);
                case "getLocation" -> new Vector2f(x,0);
                case "getContainingLocation" -> system.location;
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive", "knowsWhoPlayerIs" -> true;
                default -> null;
            });
        }
    }
}

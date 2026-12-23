package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.PlayerFleetPersonnelTracker;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.MercsOnTheRun;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopGuestMercenaryPatrol;
import com.fs.starfarer.api.impl.campaign.rulecmd.RemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MiscCMD;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import com.fs.starfarer.api.util.MutableValue;
import coop.combat.CoopCustomsDialogStaging;
import coop.combat.CoopNpcThreatWatcher;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeMercenaryPatrolTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyTheBuyerGetsTheOriginalMercenariesAndScanAfterReload(boolean claimArrivesFirst) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try {
            var guest = new NativePilgrimTransportTest.World("A", "motr");
            var buyer = new Hold();
            var observer = new Hold();
            var guestPatrol = new HashMap<String,Object>();
            var patrol = patrol(guest, ApiProxies.memory(guestPatrol));
            guest.portFleets.add(patrol);
            guest.fleets.put("A", fleet(guest, "A", true, buyer));
            guest.fleets.put("B", fleet(guest, "B", true, observer));
            var mission = assertInstanceOf(MercsOnTheRun.class, guest.generateOffer(91L));
            var dialog = guest.sector.getCampaignUI().getCurrentInteractionDialog();
            var local = ApiProxies.memory(new HashMap<>());
            local.set("$missionId","motr");
            var scopes = Map.of(MemKeys.LOCAL, local);
            mission.updateInteractionData(dialog, scopes);
            var purchase = GuestMercenaryPatrolReport.purchase(dialog, scopes);
            assertNotNull(purchase);
            assertTrue(purchase.count() >= 30 && purchase.count() <= 50);
            assertEquals(purchase.count()*112, purchase.fee());
            var hook = new CoopGuestMercenaryPatrol();
            assertTrue(hook.execute("motr", dialog, List.of(token("before")), scopes));
            mission.accept(dialog, scopes);
            assertEquals(1f, patrol.getMemoryWithoutUpdate().getFloat(MemFlags.PATROL_EXTRA_SUSPICION));
            new RemoveCommodity().execute("MOTRpostAccept", dialog,
                    List.of(token("credits"), token(Integer.toString(purchase.fee())), token("false")), scopes);
            new AddCommodity().execute("MOTRpostAccept", dialog,
                    List.of(token("marines"), token(Integer.toString(purchase.count())), token("false")), scopes);
            new MiscCMD().execute("MOTRpostAccept", dialog, List.of(token("addMarineXP"), token(Integer.toString(purchase.count()))), scopes);
            assertTrue(hook.execute("motr", dialog, List.of(token("after")), scopes));
            assertFalse(hook.execute("motr", dialog, List.of(token("after")), scopes));
            assertFalse(patrol.getMemoryWithoutUpdate().contains(MemFlags.PATROL_EXTRA_SUSPICION));
            float experience = PlayerFleetPersonnelTracker.getInstance().getMarineData().getXPLevel();
            assertEquals((float)purchase.count() / buyer.marines, experience, .0001f);
            assertEquals(50_000f-purchase.fee(),buyer.credits.get());
            assertEquals(20+purchase.count(),buyer.marines);
            assertEquals(50_000f,observer.credits.get());
            assertEquals(20,observer.marines);

            var room = new NativePilgrimTransportTest.World("H", "motr");
            var host = new Hold();
            room.fleets.put("H", fleet(room, "H", true, host));
            room.positions.put("H", room.gileadSystem);
            room.docks.remove("H");
            var patrolSaved = new HashMap<String,Object>();
            var original = patrol(room,ApiProxies.memory(patrolSaved));
            room.portFleets.add(original);
            publish(room,"A",true,buyer);
            publish(room,"B",true,observer);
            room.readyBar(91L);
            if (claimArrivesFirst) {
                GuestMercenaryPatrolReport.recordBarClaim(room.sector,room.event,"A");
                room.barData.removeEvent(room.event);
                assertFalse(GuestMercenaryPatrolReport.apply(room.sector,"B",purchase,room::docked));
            }
            assertTrue(GuestMercenaryPatrolReport.apply(room.sector,"A",purchase,room::docked));
            assertTrue(GuestMercenaryPatrolReport.apply(room.sector,"A",purchase,room::docked));
            assertFalse(GuestMercenaryPatrolReport.apply(room.sector,"B",purchase,room::docked));
            assertFalse(original.getMemoryWithoutUpdate().contains(MemFlags.PATROL_EXTRA_SUSPICION));

            // A cold watcher reads the saved original patrol and a replacement guest mirror.
            room.portFleets.clear();
            var reloaded = patrol(room,ApiProxies.memory(new HashMap<>(patrolSaved)));
            room.portFleets.add(reloaded);
            var reconnected = new Hold();
            reconnected.credits.set(buyer.credits.get());
            reconnected.marines = buyer.marines;
            CoopGuestMirrorHandle.clear();
            var loadedA = publish(room,"A",true,reconnected);
            var loadedB = publish(room,"B",true,observer);
            var net = new RecordingNetService(CoopConnectionRole.HOST,3);
            net.connectedPeerIds.addAll(List.of("A","B"));
            var b = new CoopNpcThreatWatcher(net,TestSessions.activeHostSession());
            b.scopePlayer("B");
            b.tick(room.sector,1000,false);
            assertTrue(net.sent.isEmpty());
            var a = new CoopNpcThreatWatcher(net,TestSessions.activeHostSession());
            a.scopePlayer("A");
            a.tick(room.sector,1000,false);
            var scan = net.lastOfType(CoopMessages.Type.DIALOG_BEGIN);
            assertNotNull(scan);
            assertEquals("INSPECTION",CoopMessages.payload(scan).requiredString("kind"));
            assertEquals(List.of(scan),net.strictRoutes.get("A"));
            assertFalse(net.strictRoutes.containsKey("B"));
            assertFalse(net.strictRoutes.containsKey("H"));
            assertEquals(0f,PlayerFleetPersonnelTracker.getInstance().getMarineData().getXPLevel());
            assertEquals(20,host.marines);
            assertEquals(50_000f,host.credits.get());

            assertNull(GuestMercenaryPatrolReport.inspectionMarket(reloaded,loadedA,"A",true,false));
            assertNull(GuestMercenaryPatrolReport.inspectionMarket(reloaded,loadedB,"B",true,false));
            assertTrue(GuestMercenaryPatrolReport.apply(room.sector,"A",purchase,room::docked));
            assertNull(GuestMercenaryPatrolReport.inspectionMarket(reloaded,loadedA,"A",true,false));
            publish(room,"B",false,observer);
            b.tick(room.sector,2000,false);
            assertEquals("CUSTOMS",CoopMessages.payload(net.strictRoutes.get("B").get(0)).requiredString("kind"));
            assertEquals(1,net.strictRoutes.get("A").size());

            // The receiving mirror stages the stock inspection, which has a distinct rule trigger.
            Global.setSector(guest.sector);
            var guestInspection = patrol(guest,ApiProxies.memory(new HashMap<>()));
            assertFalse(CoopCustomsDialogStaging.staleRunningDarkStop(guest.sector, CoopMessages.DialogKind.INSPECTION));
            CoopCustomsDialogStaging.stage(guest.sector,guestInspection,CoopMessages.DialogKind.INSPECTION);
            assertTrue(Misc.flagHasReason(guestInspection.getMemoryWithoutUpdate(),MemFlags.MEMORY_KEY_PURSUE_PLAYER,"smugglingScan"));
            assertEquals(experience,PlayerFleetPersonnelTracker.getInstance().getMarineData().getXPLevel(),.0001f);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static Token token(String text) {
        return new Token(text,TokenType.LITERAL);
    }

    private static CampaignFleetAPI publish(NativePilgrimTransportTest.World world, String seat, boolean on, Hold hold) {
        var fleet = fleet(world,seat,on,hold);
        world.fleets.put(seat,fleet);
        CoopGuestMirrorHandle.publish(seat,fleet);
        return fleet;
    }

    private static CampaignFleetAPI fleet(NativePilgrimTransportTest.World world, String seat, boolean on, Hold hold) {
        return proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
            case "getId", "getName" -> seat;
            case "getCargo" -> hold.cargo;
            case "getStats" -> hold.stats;
            case "getContainingLocation" -> world.positions.get(seat);
            case "getLocation", "getVelocity" -> new Vector2f();
            case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
            case "isAlive" -> true;
            case "isTransponderOn" -> on;
            default -> null;
        });
    }

    private static CampaignFleetAPI patrol(NativePilgrimTransportTest.World world, MemoryAPI memory) {
        memory.set(MemFlags.MEMORY_KEY_PATROL_FLEET,true);
        memory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET,world.sourceId());
        return proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
            case "getId", "getName" -> "jangala-patrol";
            case "getFaction" -> world.church;
            case "getFactionId" -> world.church.getId();
            case "getFleetPoints" -> 40;
            case "getContainingLocation" -> world.originSystem;
            case "getLocation", "getVelocity" -> new Vector2f(5f,0f);
            case "getMemory", "getMemoryWithoutUpdate" -> memory;
            case "isAlive" -> true;
            default -> null;
        });
    }

    private static final class Hold {
        private final MutableValue credits = new MutableValue(50_000f);
        private int marines = 20;
        private final CargoAPI cargo = proxy(CargoAPI.class,(method,args)->switch (method) {
            case "getMarines" -> marines;
            case "getCredits" -> credits;
            case "addCommodity" -> { if ("marines".equals(args[0])) marines += ((Number)args[1]).intValue(); yield null; }
            default -> null;
        });
        private final DynamicStatsAPI dynamic = proxy(DynamicStatsAPI.class,(method,args)->switch (method) {
            case "getStat" -> new MutableStat(1f);
            case "getMod" -> new StatBonus();
            default -> null;
        });
        private final MutableFleetStatsAPI stats = proxy(MutableFleetStatsAPI.class,
                (method,args)->"getDynamic".equals(method) ? dynamic : null);
    }
}

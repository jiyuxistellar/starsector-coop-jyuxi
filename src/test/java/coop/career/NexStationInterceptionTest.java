package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.missions.BuildStation;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexStationInterceptionTest {
    @Test void originalPatrolGetsOnlyAcceptedCargoAndRefusalLeavesTheEncounterHostile() throws Exception {
        var old=Global.getSector();
        var factory=Global.getFactory();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            for (String option:List.of("REFUSE","SURRENDER")) {
                var world=new Encounter("A",false);
                Global.setSector(world.sector);
                CoopGuestMirrorHandle.publish("A",world.guest);
                var amounts=BuildStation.COMMODITIES_REQUIRED.keySet().stream().sorted()
                        .map(item->Float.toHexString(BuildStation.getCommodityRequired(item))).toList();
                var report=Map.<String,Object>of("stationIntercept",List.of("patrol",amounts,0));
                var authority=new NexStationInterception(world.sector,world.transfers,world.clock::get);
                authority.receive("A",report);
                var card=authority.card("mission",world.nativeMission,"A");
                assertEquals(List.of("SURRENDER","REFUSE"),card.choices().stream().map(CareerBoard.Choice::id).toList());
                assertFalse(authority.choose("mission",world.nativeMission,"B",card,option).contains("已提交"));
                authority.choose("mission",world.nativeMission,"A",card,option);
                if ("REFUSE".equals(option)) {
                    assertTrue(world.flags.getBoolean("$ignorePlayerCommRequests"));
                    assertFalse(world.flags.getBoolean(com.fs.starfarer.api.util.Misc.FLEET_RETURNING_TO_DESPAWN));
                    assertTrue(world.transfers.pending("A").isEmpty());
                    assertTrue(world.patrolCargo.isEmpty());
                    continue;
                }
                var costs=world.transfers.pending("A");
                assertEquals(BuildStation.COMMODITIES_REQUIRED.size(),costs.size());
                world.transfers.acknowledge("B",costs.get(0).id(),"APPLIED");
                authority.advance("mission",world.nativeMission,"A");
                assertTrue(world.patrolCargo.isEmpty());
                costs.forEach(cost->world.transfers.acknowledge("A",cost.id(),"APPLIED"));
                world.interruptOnPatrolWrite=true;
                var firstWrite=new NexStationInterception(world.sector,world.transfers,world.clock::get);
                assertThrows(IllegalStateException.class,()->firstWrite.advance("mission",world.nativeMission,"A"));
                assertEquals(1,world.patrolCargo.size());
                authority=new NexStationInterception(world.sector,world.transfers,world.clock::get);
                authority.advance("mission",world.nativeMission,"A");
                authority.advance("mission",world.nativeMission,"A");
                for (var cost:costs) assertEquals((float)-cost.quantity(),world.patrolCargo.get(cost.item()));
                assertTrue(world.flags.getBoolean(com.fs.starfarer.api.util.Misc.FLEET_RETURNING_TO_DESPAWN));
                assertEquals(2,world.transfers.pending("A").stream().filter(effect->PersonalStoryStanding.KIND.equals(effect.kind())).count());
                assertTrue(world.transfers.pending("B").isEmpty());
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(old);
            Global.setFactory(factory);
        }
    }

    @Test void actorAndOriginalNpcMustMatchBeforeStockInspectionAndPodsCountTowardTheResult() throws Exception {
        var original=Global.getSector();
        var factory=Global.getFactory();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            for (String actor:List.of("A","B","C")) for (boolean hasPods:List.of(false,true)) {
                var world=new Encounter(actor,hasPods);
                Global.setSector(world.sector);
                CoopGuestMirrorHandle.publish(actor,world.guest);
                var adapter=new NexStationInterception(world.sector,world.transfers,world.clock::get);
                var waiting=adapter.card("mission",world.nativeMission,actor);
                assertNotNull(waiting);
                assertTrue(waiting.choices().isEmpty());
                String wrong=actor.equals("C")?"B":"C";
                adapter.receive(wrong,world.manifest);
                assertNull(adapter.card("mission",world.nativeMission,wrong));
                assertTrue(adapter.card("mission",world.nativeMission,actor).choices().isEmpty());
                adapter.receive(actor,world.manifest);
                var current=adapter.card("mission",world.nativeMission,actor);
                assertTrue(current.choices().stream().anyMatch(c -> c.id().equals("SCAN")));
                world.clock.addAndGet(6000);
                adapter.choose("mission",world.nativeMission,actor,current,"SCAN");
                assertFalse(world.flags.getBoolean("$ignorePlayerCommRequests"));
                adapter.receive(actor,world.manifest);
                var recovered=new NexStationInterception(world.sector,world.transfers,world.clock::get);
                recovered.choose("mission",world.nativeMission,actor,adapter.card("mission",world.nativeMission,actor),"SCAN");
                assertFalse(world.flags.getBoolean("$ignorePlayerCommRequests"));
                adapter.choose("mission",world.nativeMission,actor,adapter.card("mission",world.nativeMission,actor),"SCAN");
                assertTrue(world.flags.getBoolean("$ignorePlayerCommRequests"));
                assertEquals(!hasPods,world.flags.getBoolean(com.fs.starfarer.api.util.Misc.FLEET_RETURNING_TO_DESPAWN));
                assertTrue(world.transfers.pending(actor).isEmpty());
                assertNull(adapter.card("mission",world.nativeMission,actor));
                CoopGuestMirrorHandle.clear();
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(original);
            Global.setFactory(factory);
        }
    }

    @Test void surrenderChargesOnlyTheListedMaterialAndItsExactPersonalReceipt() {
        assertTrue(NexStationInterception.canDeny(Map.of()));
        var full=BuildStation.COMMODITIES_REQUIRED.keySet().stream()
                .collect(Collectors.toMap(item -> item,item -> BuildStation.getCommodityRequired(item)*.5f));
        assertFalse(NexStationInterception.canDeny(full));
        full.put(Commodities.METALS,0f);
        assertFalse(NexStationInterception.canDeny(full));
        full.put(Commodities.SUPPLIES,0f);
        assertTrue(NexStationInterception.canDeny(full));
        var ledger=new CareerTransfers(new HashMap<>(),"H");
        String tx=UUID.randomUUID().toString();
        for (String actor:List.of("A","B","C")) {
            String suffix=actor.equals("A")?Commodities.SUPPLIES:actor.equals("B")?Commodities.METALS:Commodities.RARE_METALS;
            var payment=new CareerTransfers.Effect(tx+".station."+suffix,actor,NexStationInterception.DEBIT,suffix,"patrol",-31);
            ledger.queue(payment);
            ledger.acknowledge("H",payment.id(),"APPLIED");
            assertEquals(List.of(payment),ledger.pending(actor));
            ledger.acknowledge(actor,payment.id(),"APPLIED");
            assertTrue(ledger.pending(actor).isEmpty());
        }
    }

    private static final class Encounter {
        final AtomicLong clock=new AtomicLong(1000);
        final Map<String,Object> save=new HashMap<>();
        final Map<String,Float> patrolCargo=new HashMap<>();
        boolean interruptOnPatrolWrite;
        final CareerTransfers transfers=new CareerTransfers(save,"H");
        final BuildStation nativeMission=new BuildStation();
        final SectorAPI sector;
        final CampaignFleetAPI guest;
        final com.fs.starfarer.api.campaign.rules.MemoryAPI flags;
        final Map<String,Object> manifest;

        Encounter(String actor,boolean hasPods) throws Exception {
            var field=new HashMap<String,Object>();
            flags=proxy(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(name,args) -> switch (name) {
                case "getRequired" -> new HashSet<String>();
                case "get" -> field.get(args[0]);
                case "contains" -> field.containsKey(args[0]);
                case "getBoolean" -> Boolean.TRUE.equals(field.get(args[0]));
                case "set" -> { field.put((String)args[0],args[1]); yield null; }
                case "unset" -> { field.remove(args[0]); yield null; }
                default -> null;
            });
            var point=new Vector2f(50,50);
            var fleets=new ArrayList<CampaignFleetAPI>();
            var cargo=proxy(CargoAPI.class,(name,args) -> "getCommodityQuantity".equals(name) ? 1000f : null);
            var pod=proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getCustomEntityType" -> Entities.CARGO_PODS;
                case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS;
                case "getCargo" -> cargo;
                default -> null;
            });
            var location=proxy(LocationAPI.class,(name,args) -> switch (name) {
                case "getFleets" -> fleets;
                case "getAllEntities" -> hasPods?List.of(pod):List.of();
                case "createToken" -> pod;
                default -> null;
            });
            var faction=proxy(FactionAPI.class,(name,args)->"getId".equals(name)?"hegemony":null);
            var commander=proxy(PersonAPI.class,(name,args)->switch (name) {
                case "getFaction" -> faction;
                case "getId" -> "original-commander";
                case "getName" -> new FullName("Patrol","Commander",FullName.Gender.ANY);
                case "getGender" -> FullName.Gender.ANY;
                default -> null;
            });
            var stock=proxy(CargoAPI.class,(name,args)->switch (name) {
                case "getCommodityQuantity" -> patrolCargo.getOrDefault((String)args[0],0f);
                case "addCommodity" -> {
                    patrolCargo.merge((String)args[0],(Float)args[1],Float::sum);
                    if (interruptOnPatrolWrite) {
                        interruptOnPatrolWrite=false;
                        throw new IllegalStateException("interrupted after the first patrol cargo write");
                    }
                    yield null;
                }
                default -> null;
            });
            var patrol=proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                case "getId" -> "patrol";
                case "getName" -> "Original patrol";
                case "isAlive" -> true;
                case "getLocation" -> point;
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> flags;
                case "getCargo" -> stock;
                case "getFaction" -> faction;
                case "getCommander" -> commander;
                default -> null;
            });
            fleets.add(patrol);
            guest=proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                case "isAlive" -> true;
                case "getLocation" -> point;
                case "getContainingLocation" -> location;
                default -> null;
            });
            sector=proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getHyperspace" -> location;
                case "getPersistentData" -> save;
                default -> null;
            });
            FourPlayerFieldReviewTest.field(nativeMission,"currentStage",BuildStation.Stage.DELIVER);
            flags.set("$nex_buildStation_ref",nativeMission);
            flags.set("$nex_buildStation_interception",true);
            flags.set(CoopMissionPursuit.OWNER,actor);
            manifest=Map.of("stationIntercept",List.of("patrol",List.of("0x0.0p0","0x0.0p0","0x0.0p0","0x0.0p0"),0));
        }
    }
}

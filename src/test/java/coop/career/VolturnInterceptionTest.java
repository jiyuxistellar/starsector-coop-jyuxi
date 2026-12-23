package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.missions.ANewHope;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.FleetQuality;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.FleetSize;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class VolturnInterceptionTest {
    @Test void theNativeVolturnTriggerWaitsForTheAssignedSeatToEnterTheSystem() throws Exception {
        var original = Global.getSector();
        var originalFactory = Global.getFactory();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            for (String owner : List.of("A","B","C")) {
                var save = new HashMap<String,Object>();
                var world = ApiProxies.memory(new HashMap<>());
                var system = proxy(StarSystemAPI.class,(name,args) -> "getFleets".equals(name) ? List.of() : null);
                var planet = proxy(SectorEntityToken.class,(name,args) -> null);
                var port = proxy(MarketAPI.class,(name,args) -> switch (name) {
                    case "getStarSystem" -> system;
                    case "getPlanetEntity" -> planet;
                    default -> null;
                });
                var actor = proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                    case "getContainingLocation" -> system;
                    case "isAlive" -> true;
                    default -> null;
                });
                var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
                    case "getPlayerFleet" -> actor;
                    case "getCurrentLocation" -> system;
                    case "getMemoryWithoutUpdate" -> world;
                    case "getPersistentData" -> save;
                    default -> null;
                });
                Global.setSector(sector);
                var mission = new ANewHope();
                NativeContactProductionLifecycleTest.field(ANewHope.class,mission,"volturn",port);
                FourPlayerFieldReviewTest.field(mission,"currentStage",ANewHope.Stage.GO_TO_VOLTURN);
                world.set(VolturnInterception.REF,mission);
                mission.beginEnteredLocationTrigger(system,false,ANewHope.Stage.GO_TO_VOLTURN);
                mission.triggerCreateFleet(FleetSize.SMALL,FleetQuality.DEFAULT,Factions.DIKTAT,FleetTypes.PATROL_SMALL,system);
                mission.triggerPickLocationTowardsPlayer(planet,90f,250);
                mission.triggerSpawnFleetAtPickedLocation("$anh_diktatPatrol",null);
                mission.triggerSetFleetMissionRef("$ahn_ref");
                mission.triggerOrderFleetInterceptPlayer();
                mission.endTrigger();
                var adapter = new VolturnInterception(sector,new CareerTransfers(save,"H"));
                assertTrue(adapter.assign("native",mission,owner));
                var condition = mission.getTriggers().get(0).getCondition();
                assertFalse(condition.conditionsMet());
                CoopGuestMirrorHandle.publish(owner.equals("A") ? "B" : "A",actor);
                assertFalse(condition.conditionsMet());
                CoopGuestMirrorHandle.publish(owner,actor);
                assertTrue(condition.conditionsMet());
                assertFalse(adapter.assign("native",mission,owner.equals("A") ? "B" : "A"));
                CoopGuestMirrorHandle.clear();
                assertFalse(condition.conditionsMet());
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(original);
            Global.setFactory(originalFactory);
        }
    }

    @Test void searchAndBluffChargesRemainBoundToTheirOriginalPassengerOwner() {
        var save = new HashMap<String,Object>();
        var transfers = new CareerTransfers(save,"H");
        for (String owner : List.of("A","B","C")) {
            String root="volturn."+UUID.randomUUID();
            var search=new CareerTransfers.Effect(root+".search",owner,VolturnInterception.SEARCH,"","[\"44\",\"-11234\"]",1);
            var bluff=new CareerTransfers.Effect(root+".story",owner,NativeStoryPointReceipt.KIND,VolturnInterception.BLUFF,"native-patrol",-1);
            transfers.queue(search); transfers.queue(bluff);
            transfers.acknowledge("H",search.id(),"APPLIED");
            assertEquals(List.of(search,bluff),transfers.pending(owner));
            transfers.acknowledge(owner,search.id(),"APPLIED");
            assertEquals(List.of(bluff),transfers.pending(owner));
            transfers.acknowledge(owner,bluff.id(),"APPLIED");
            assertTrue(transfers.pending(owner).isEmpty());
        }
    }
}

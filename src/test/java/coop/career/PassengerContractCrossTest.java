package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.LuddicPilgrimTransport;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.stream.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class PassengerContractCrossTest {
    @TestFactory Stream<DynamicTest> keepOneOriginalPassengerContractAcrossAllThreeGuestSeats() {
        return List.of("A","B","C").stream().flatMap(initial -> List.of("voluntary","expired").stream().map(mode ->
                DynamicTest.dynamicTest(initial+" "+mode,()->{
                    var prior=Global.getSector();
                    var settings=Global.getSettings();
                    var factory=Global.getFactory();
                    try {
                        Global.setSettings(ApiProxies.whiteSettings());
                        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
                        var save=new LinkedHashMap<String,Object>();
                        var owners=new LinkedHashMap<String,String>();
                        var refs=new LinkedHashMap<String,IntelInfoPlugin>();
                        save.put(NativeCareerMissions.REFERENCES,refs);
                        var memory=ApiProxies.memory(new HashMap<>());
                        var targetMemory=ApiProxies.memory(new HashMap<>());
                        var system=proxy(LocationAPI.class,(n,a)->null);
                        var point=new Vector2f();
                        var target=proxy(SectorEntityToken.class,(n,a)->switch(n) {
                            case "getContainingLocation" -> system; case "getLocation" -> point;
                            case "getMemoryWithoutUpdate" -> targetMemory;case "isAlive" -> true;
                            default -> null;
                        });
                        var fleets=new LinkedHashMap<String,CampaignFleetAPI>();
                        for (String id:List.of("H","A","B","C")) fleets.put(id,proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                            case "getContainingLocation" -> system;case "getLocation" -> point;case "isAlive" -> true;
                            default -> null;
                        }));
                        var fixture=coop.career.fixtures.CareerEngineFixture.sector(save,new ArrayList<>());
                        var s=proxy(SectorAPI.class,(n,a)->switch(n){
                            case "getPersistentData" -> save;case "getMemoryWithoutUpdate","getMemory" -> memory;
                            case "getIntelManager" -> fixture.getIntelManager();case "getListenerManager" -> fixture.getListenerManager();
                            case "getCampaignUI" -> fixture.getCampaignUI();case "getPlayerFleet" -> fleets.get("H");
                            default -> null;
                        });
                        Global.setSector(s);
                        var mission=new LuddicPilgrimTransport();
                        mission.setMissionId("lpt");
                        FourPlayerFieldReviewTest.field(mission,"personOverride",new MarketRaidContractCrossTest.Port("H",false).issuer());
                        String id="test-passenger";
                        refs.put(id,mission);
                        memory.set("$lpt_ref",mission);
                        targetMemory.set("$lpt_ref",mission);
                        FourPlayerFieldReviewTest.field(mission,"currentStage",LuddicPilgrimTransport.Stage.TRANSPORT);
                        NativeContactProductionLifecycleTest.field(LuddicPilgrimTransport.class,mission,"destination_entity",target);
                        mission.setStageOnMemoryFlag(LuddicPilgrimTransport.Stage.COMPLETED,target,"$lpt_completed");
                        mission.addSuccessStages(LuddicPilgrimTransport.Stage.COMPLETED);
                        mission.setCreditReward(20000);
                        var transfers=new CareerTransfers(save,"local");
                        var connected=new HashSet<>(fleets.keySet());
                        var clock=new java.util.concurrent.atomic.AtomicLong(200);
                        var contracts=new NativePassengerContracts(s,"H",transfers,owners,fleets::get,(a,b)->false,
                                connected::contains,clock::get,()->100);
                        assertTrue(contracts.assign(id,mission,initial));
                        owners.put(id,initial);
                        assertTrue(contracts.choices(id,mission,"H").isEmpty());
                        targetMemory.set("$lpt_completed",true);
                        mission.checkStageChangesAndTriggers(null,null);
                        assertEquals(LuddicPilgrimTransport.Stage.TRANSPORT,mission.getCurrentStage());
                        String successor=initial.equals("A")?"B":initial.equals("B")?"C":"A";

                        if (mode.equals("voluntary")) contracts.choose(id,mission,initial,"PORT_ESCROW");
                        else {
                            connected.remove(initial);
                            contracts.resume(id,mission);
                            assertTrue(contracts.choices(id,mission,successor).isEmpty());
                            clock.set(301);
                        }
                        var reloaded=new NativePassengerContracts(s,"H",new CareerTransfers(save,"local"),owners,
                                fleets::get,(a,b)->false,connected::contains,clock::get,()->100);
                        assertEquals("PORT_RECEIVE",reloaded.choices(id,mission,successor).get(0).id());
                        reloaded.choose(id,mission,successor,"PORT_RECEIVE");
                        assertEquals(successor,owners.get(id));
                        reloaded.choose(id,mission,initial,"PORT_DROPOFF");
                        assertEquals(LuddicPilgrimTransport.Stage.TRANSPORT,mission.getCurrentStage());
                        reloaded.choose(id,mission,successor,"PORT_DROPOFF");
                        assertEquals(LuddicPilgrimTransport.Stage.COMPLETED,mission.getCurrentStage());
                        reloaded.resume(id,mission);
                        var pay=transfers.pending(successor);
                        assertEquals(1,pay.stream().filter(e->"CREDITS".equals(e.kind()) && e.quantity()==20000).count());
                        assertEquals(1,pay.stream().filter(e->NativePassengerContracts.PILGRIMS.equals(e.kind())).count());
                        for (String other:fleets.keySet()) if (!other.equals(successor)) assertTrue(transfers.pending(other).isEmpty());
                    } finally {
                        Global.setSector(prior);Global.setSettings(settings);Global.setFactory(factory);
                    }
                })));
    }
}

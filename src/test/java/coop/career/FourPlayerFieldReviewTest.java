package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.missions.academy.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.intel.TriTachyonDeal;
import com.fs.starfarer.api.impl.campaign.intel.events.TriTachyonHostileActivityFactor;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class FourPlayerFieldReviewTest {
    final com.fs.starfarer.api.FactoryAPI oldFactory=Global.getFactory();
    final SectorAPI previous=Global.getSector();
    final SettingsAPI settings=Global.getSettings();
    @BeforeEach void start(){Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void end(){Global.setFactory(oldFactory);Global.setSector(previous);Global.setSettings(settings);}
    static void field(BaseHubMission m,String name,Object value)throws Exception{
        var f=BaseHubMission.class.getDeclaredField(name);f.setAccessible(true);f.set(m,value);
    }
    static final class World {
        final Map<String,Object> save=new LinkedHashMap<>(), globals=new HashMap<>(), player=new HashMap<>(), siteData=new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global=ApiProxies.memory(globals), personal=ApiProxies.memory(player), marker=ApiProxies.memory(siteData);
        final LocationAPI loc=proxy(LocationAPI.class,(n,a)->n.equals("getFleets")?List.of():null);
        final Vector2f destination=new Vector2f(100,0);
        final SectorAPI sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData"->save;case "getMemoryWithoutUpdate"->global;case "getPlayerMemoryWithoutUpdate"->personal;default->null;});
        final SectorEntityToken array=proxy(SectorEntityToken.class,(n,a)->switch(n){
            case "isAlive"->true;case "getMemoryWithoutUpdate"->marker;case "getLocation"->destination;case "getContainingLocation"->loc;default->null;});
        CampaignFleetAPI fleet(Vector2f pos){return proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "isAlive"->true;case "getLocation"->pos;case "getContainingLocation"->loc;default->null;});}
    }
    @TestFactory Stream<DynamicTest> visitingTheArrayUsesOnlyTheOwnerAtTheActualTarget(){
        return List.of("A","B","C").stream().map(owner->DynamicTest.dynamicTest("original array / "+owner,()->{
            var w=new World();Global.setSector(w.sector);
            var mission=new GADetectHyperspaceOddity();mission.setMissionId("gaDHO");
            field(mission,"currentStage",GADetectHyperspaceOddity.Stage.GO_TO_ARRAY);field(mission,"doNotEndMission",true);
            var mark=new BaseHubMission.ImportanceData();mark.flag="$gaDHO_object";mark.entity=w.array;mark.memory=w.marker;
            mission.getData(mission.getCurrentStage()).important.add(mark);w.siteData.put(mark.flag,true);w.globals.put("$gaDHO_ref",mission);
            mission.connectWithGlobalFlag(GADetectHyperspaceOddity.Stage.GO_TO_ARRAY,GADetectHyperspaceOddity.Stage.GO_TO_LOCATION,"$gaDHO_gotCoordinates");
            Map<String,CampaignFleetAPI> fleets=new HashMap<>();var moving=new Vector2f(9000,0);
            for(String id:FourPlayerCareerOrdersTest.ROOM)fleets.put(id,w.fleet(id.equals(owner)?moving:w.destination));
            var board=new NativeStoryWaypoints(w.sector,"H",fleets::get,(p,m)->false,new CareerTransfers(w.save,"H"));
            assertNull(board.choice(mission,owner,owner,null));
            moving.set(w.destination);
            var offer=board.choice(mission,owner,owner,null);assertNotNull(offer);
            for(String peer:FourPlayerCareerOrdersTest.ROOM)if(!peer.equals(owner)){
                assertNull(board.choice(mission,owner,peer,null));board.execute(mission,owner,peer,offer.id(),null);
                assertFalse(w.global.getBoolean("$gaDHO_gotCoordinates"));
            }
            board.execute(mission,owner,owner,offer.id(),null);
            assertTrue(w.global.getBoolean("$gaDHO_gotCoordinates"));assertEquals(GADetectHyperspaceOddity.Stage.GO_TO_LOCATION,mission.getCurrentStage());
            assertNull(board.choice(mission,owner,owner,null));
        }));
    }
    @Test void oldRuinsMissionKeepsItsIdentityAndOnlyReplacesTheKnownRelayCondition()throws Exception{
        var w=new World();Global.setSector(w.sector);var mission=new GADataFromRuins();
        w.global.set("$gaData_ref",mission);field(mission,"currentStage",GADataFromRuins.Stage.GET_IN_COMMS_RANGE);
        mission.connectWithInRangeOfCommRelay(GADataFromRuins.Stage.GET_IN_COMMS_RANGE,GADataFromRuins.Stage.COMPLETED);
        assertTrue(LegacyRuinsRelay.bind(w.sector,mission));assertTrue(LegacyRuinsRelay.bind(w.sector,mission));
        assertTrue(LegacyRuinsRelay.assignable(mission));assertSame(mission,w.global.get("$gaData_ref"));
        mission.connectWithCustomCondition(GADataFromRuins.Stage.GET_IN_COMMS_RANGE,GADataFromRuins.Stage.COMPLETED,()->true);
        assertFalse(LegacyRuinsRelay.bind(w.sector,mission));assertFalse(LegacyRuinsRelay.assignable(mission));
    }
    @Test void oldAccordSnapshotPreservesTriTachAndStalePacketsDoNotUndoTheDeal(){
        var w=new World();Global.setSector(w.sector);
        CareerColonyAccords.mirror(w.sector,"lease",Map.of("mask",0,"tri",5,"version",3));
        assertTrue(TriTachyonDeal.hasDeal());assertTrue(w.personal.getBoolean(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH));
        CareerColonyAccords.mirror(w.sector,"lease",Map.of("mask",0,"tri",2,"version",2));
        CareerColonyAccords.mirror(w.sector,"lease",Map.of("mask",0,"version",4));
        assertTrue(TriTachyonDeal.hasDeal());assertFalse(TriTachyonDeal.brokeDeal());
    }
    @Test void shipHijackChecksTheInitiatorsMarinesWithoutChargingThemAsCargo(){
        var w=new World();var transfers=new CareerTransfers(w.save,"H");
        var proof=new CareerTransfers.Effect("01234567-0123-0123-0123-012345678901.hijack.marines","A",CareerContactHulls.MARINE_PROOF,"","",100);
        for(int marines:new int[]{99,100,110}){
            var cargo=proxy(CargoAPI.class,(name,args)->{if(name.equals("getMarines"))return marines;throw new AssertionError("Unexpected cargo access "+name);});
            var fleet=proxy(CampaignFleetAPI.class,(name,args)->name.equals("getCargo")?cargo:null);
            assertEquals("REFUSED",transfers.apply("B",proof,fleet));assertEquals(marines>=100?"APPLIED":"REFUSED",transfers.apply("A",proof,fleet));
        }
    }
}

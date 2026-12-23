package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class FieldTradeCrossTest {
    private final SectorAPI oldSector=Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    private final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();
    @BeforeEach void boot(){Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(CareerEngineFixture.factory());}
    @AfterEach void restore(){Global.setSector(oldSector);Global.setSettings(settings);Global.setFactory(factory);}
    @TestFactory Stream<DynamicTest> tradeAtTheCorrectPort(){
        return List.of("A","B","C").stream().flatMap(actor->Stream.of("cheapCom","gaBA.PIRATE","gaBA.PATHER","gaRR.PIRATE","gaRR.CHURCH").map(scenario->DynamicTest.dynamicTest(actor+" / "+scenario,()->{
            var w=new FourPlayerFieldReviewTest.World();var sector=CareerEngineFixture.sector(w.save,new ArrayList<>());
            Global.setSector(sector);
            boolean cheap=scenario.equals("cheapCom"), artifact=scenario.startsWith("gaBA"),discount=!cheap && !scenario.endsWith("CHURCH");
            BaseHubMission m=cheap?new CheapCommodityMission():artifact?new GABuyArtifact():new GARansomResearcher();
            String prefix=scenario.split("\\.")[0];m.setMissionId(prefix);
            Enum<?> from=cheap?CheapCommodityMission.Stage.TALK_TO_PERSON:artifact?GABuyArtifact.Stage.GO_TO_MARKET:GARansomResearcher.Stage.GO_TO_MARKET;
            Enum<?> dest=cheap?CheapCommodityMission.Stage.COMPLETED:artifact?GABuyArtifact.Stage.RETURN_TO_ACADEMY:GARansomResearcher.Stage.RETURN_TO_ACADEMY;
            FourPlayerFieldReviewTest.field(m,"currentStage",from);FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
            var fac=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"pirates":null);
            var people=new ArrayList<PersonAPI>();
            var market=proxy(MarketAPI.class,(n,a)->switch(n){case "isInEconomy"->true;case "getId"->"port";case "getPeopleCopy"->people;case "getPrimaryEntity"->w.array;default->null;});
            var p=proxy(PersonAPI.class,(n,a)->switch(n){case "getId"->"trader";case "getName"->new FullName("Real","Trader",FullName.Gender.ANY);
                case "getGender"->FullName.Gender.ANY;case "getMarket"->market;case "getFaction"->fac;case "getMemoryWithoutUpdate"->w.marker;default->null;});
            people.add(p);m.setPersonOverride(p);m.setRepPersonChangesMedium();m.setRepFactionChangesLow();
            var global=sector.getMemoryWithoutUpdate();global.set("$"+prefix+"_ref",m);
            String flag=cheap?"$cheapCom_hasCommodity":"$"+prefix+"_contact";
            var mark=new BaseHubMission.ImportanceData();mark.person=p;mark.flag=flag;mark.memory=w.marker;
            m.getData(from).important.add(mark);w.marker.set(flag,true);
            if(cheap){
                w.marker.set("$cheapCom_ref",m);
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"commodityId","supplies");
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"quantity",10);
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"pricePerUnit",40);
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"variation",CheapCommodityMission.Variation.REMOTE);
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"remoteMarket",market);
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"remoteContact",p);
                m.setStageOnMemoryFlag(dest,p,"$cheapCom_completed");
            }else{
                String variant=scenario.split("\\.")[1];
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"variation",artifact?GABuyArtifact.Variation.valueOf(variant):GARansomResearcher.Variation.valueOf(variant));
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"costNormal",800);
                NativeContactProductionLifecycleTest.field(m.getClass(),m,"costVeryLow",200);
                m.connectWithGlobalFlag(from,dest,"$"+prefix+"_needToReturn");
            }
            var spec=proxy(ShipHullSpecAPI.class,(n,a)->n.equals("getHullSize")?ShipAPI.HullSize.CAPITAL_SHIP:null);
            var member=proxy(FleetMemberAPI.class,(n,a)->n.equals("getHullSpec")?spec:null);
            var fd=proxy(FleetDataAPI.class,(n,a)->n.equals("getMembersListCopy")?List.of(member):null);
            var fleet=proxy(CampaignFleetAPI.class,(n,a)->switch(n){case "getFleetData"->fd;case "isAlive"->true;case "getContainingLocation"->w.loc;case "getLocation"->w.destination;default->null;});
            var transfers=new CareerTransfers(w.save,"H");Map<String,IntelInfoPlugin> ids=Map.of("q",m);Map<String,String> owners=Map.of("q",actor);
            var board=new NativeFieldContracts(sector,"H",transfers,id->fleet,(id,port)->true);
            var actions=board.choices("q",m,actor,actor,null);
            int choiceCount = (discount ? 2 : 1) + (cheap ? 0 : 2);
            assertEquals(choiceCount, actions.size());
            var chosen = discount ? actions.stream().filter(option -> option.id().endsWith("_THREAT.200")).findFirst().orElseThrow()
                    : actions.get(0);
            for(var other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor))board.execute("q",m,actor,other,chosen.id(),null);
            assertFalse(board.pending("q"));
            board.execute("q",m,actor,actor,chosen.id(),null);board.reconcile(ids,owners,null);
            var debit=transfers.pending(actor).get(0);assertEquals(cheap?-400:discount?-200:-800,debit.quantity());
            transfers.acknowledge("H",debit.id(),"APPLIED");assertEquals("PENDING",transfers.status(debit.id()));
            transfers.acknowledge(actor,debit.id(),"APPLIED");
            var resumed=new NativeFieldContracts(sector,"H",transfers,id->fleet,(id,port)->true);
            resumed.reconcile(ids,owners,null);resumed.reconcile(ids,owners,null);
            assertEquals(dest,m.getCurrentStage());
            var pending=transfers.pending(actor);
            assertEquals(scenario.endsWith("PIRATE")?1:0,pending.stream().filter(e->e.kind().equals(PersonalStoryStanding.KIND)).count());
            assertEquals(cheap?10:0,pending.stream().filter(e->e.item().equals("supplies")).mapToInt(CareerTransfers.Effect::quantity).sum());
            for(var other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor))assertTrue(transfers.pending(other).isEmpty());
        })));
    }
}

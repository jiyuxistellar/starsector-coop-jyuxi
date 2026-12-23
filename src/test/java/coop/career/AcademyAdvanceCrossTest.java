package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyAdvanceCrossTest {
    final SectorAPI previous=Global.getSector();final SettingsAPI settings=Global.getSettings();final FactoryAPI factory=Global.getFactory();
    @BeforeEach void start(){Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void end(){Global.setSector(previous);Global.setFactory(factory);Global.setSettings(settings);}
    @TestFactory Stream<DynamicTest> onlyTheOriginalCaptainRepaysTheNativeAdvance() {
        return List.of("A","B","C").stream().flatMap(owner->Stream.of("gaBA","gaRR").flatMap(kind->Stream.of(true,false).map(success->
                DynamicTest.dynamicTest(owner+" "+kind+" success="+success,()->{
            var h=new MarketRaidContractCrossTest.Port("H",false);var person=h.issuer();
            var ip=proxy(ImportantPeopleAPI.class,(n,a)->n.equals("getPerson")&&People.SEBESTYEN.equals(a[0])?person:null);
            var sector=proxy(SectorAPI.class,(n,a)->switch(n){case "getImportantPeople"->ip;case "getPersistentData"->h.save;
                case "getMemoryWithoutUpdate"->h.world;default->null;});Global.setSector(sector);
            boolean artifact=kind.equals("gaBA");
            BaseHubMission mission=artifact?new GABuyArtifact():new GARansomResearcher();mission.setMissionId(kind);
            FourPlayerFieldReviewTest.field(mission,"currentStage",artifact?GABuyArtifact.Stage.GO_TO_MARKET:GARansomResearcher.Stage.GO_TO_MARKET);
            NativeContactProductionLifecycleTest.field(mission.getClass(),mission,"costNormal",18000);
            h.world.set("$"+kind+"_ref",mission);
            var transfers=new CareerTransfers(h.save,"host");var account=new AcademyAdvances(sector,transfers);
            account.accepted("job",owner,mission);new AcademyAdvances(sector,transfers).accepted("job","H",mission);
            var money=transfers.pending(owner);assertEquals(1,money.size());assertEquals(18000,money.get(0).quantity());
            transfers.acknowledge(owner,money.get(0).id(),"APPLIED");
            var nativeResult=new BaseHubMission.HubMissionResult();nativeResult.success=success;
            FourPlayerFieldReviewTest.field(mission,"result",nativeResult);
            FourPlayerFieldReviewTest.field(mission,"currentStage",artifact?(success?GABuyArtifact.Stage.COMPLETED:GABuyArtifact.Stage.FAILED):
                    success?GARansomResearcher.Stage.COMPLETED:GARansomResearcher.Stage.FAILED);
            if(!success){h.world.set("$"+kind+"_playerOwes",true);h.world.set("$"+kind+"_failedCredits",Misc.getWithDGS(18000));}
            account.advance(Map.of("job",mission));
            for(String peer:FourPlayerCareerOrdersTest.ROOM)assertEquals(!success&&peer.equals(owner),account.owes(peer,kind));
            assertTrue(transfers.pending("H").isEmpty());
            if(success){assertTrue(account.cards(owner,h.mirror).isEmpty());return;}
            var cards=account.cards(owner,h.mirror);assertEquals(1,cards.size());
            for(String peer:FourPlayerCareerOrdersTest.ROOM)if(!owner.equals(peer))assertTrue(account.cards(peer,h.mirror).isEmpty());
            account.repay(owner,h.mirror,cards.get(0),"REPAY");account.advance(Map.of());
            var debit=transfers.pending(owner).get(0);assertEquals(-18000,debit.quantity());
            transfers.acknowledge("wrong",debit.id(),"APPLIED");assertTrue(account.owes(owner,kind));
            transfers.acknowledge(owner,debit.id(),"APPLIED");
            var restart=new AcademyAdvances(sector,transfers);restart.advance(Map.of());
            assertFalse(restart.owes(owner,kind));assertTrue(restart.cards(owner,h.mirror).isEmpty());assertTrue(transfers.pending(owner).isEmpty());
        }))));
    }
}

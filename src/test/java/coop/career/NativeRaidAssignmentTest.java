package coop.career;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.missions.*;
import coop.colony.CoopRaidOutcomeSync.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeRaidAssignmentTest {
    final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    final com.fs.starfarer.api.FactoryAPI previous=Global.getFactory();
    @BeforeEach void start(){Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());}
    @AfterEach void end(){Global.setFactory(previous);Global.setSettings(settings);}
    @TestFactory Stream<DynamicTest> requiresReportedAndActualDisruption() {
        return Stream.of("spaceport","heavyindustry","bombard").flatMap(family->Stream.of("normal","wrongPort","deciv","wrongRaid","short").map(mode->
                DynamicTest.dynamicTest(family+" "+mode,()->{
            boolean bomb=family.equals("bombard");
            var industry=proxy(Industry.class,(n,a)->n.equals("getId")?family:n.equals("getDisruptedDays")?40f:null);
            var market=proxy(MarketAPI.class,(n,a)->n.equals("getId")?"market":n.equals("getIndustry")?industry:null);
            var m=bomb?new TacticallyBombardColony():family.equals("spaceport")?new DisruptSpaceport():new DisruptHeavyIndustry();
            var type=bomb?TacticallyBombardColony.class:BaseDisruptIndustry.class;
            NativeContactProductionLifecycleTest.field(type,m,"market",market);
            FourPlayerFieldReviewTest.field(m,"currentStage",bomb?TacticallyBombardColony.Stage.BOMBARD:BaseDisruptIndustry.Stage.DISRUPT);
            if(!bomb){NativeContactProductionLifecycleTest.field(type,m,"industry",industry);NativeContactProductionLifecycleTest.field(type,m,"disruptDays",40);}
            var receipt=new Outcome("witness",mode.equals("wrongRaid")?Kind.RAID_VALUABLES:bomb?Kind.BOMBARD_TACTICAL:Kind.RAID_DISRUPT,
                    mode.equals("wrongPort")?"elsewhere":"market","A",4,0,"",false,false,mode.equals("deciv"),
                    List.of(new IndustryState(family,mode.equals("short")?39:40,null,null,null)),List.of());
            assertEquals(mode.equals("normal") || bomb && mode.equals("short"),NativeRaidAssignments.matches(m,market,receipt));
        })));
    }
}

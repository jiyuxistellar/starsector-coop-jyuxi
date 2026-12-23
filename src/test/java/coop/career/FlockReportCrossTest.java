package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class FlockReportCrossTest {
    private final SectorAPI oldSector=Global.getSector();
    private final SettingsAPI oldSettings=Global.getSettings();
    @BeforeEach void start(){Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void end(){Global.setSector(oldSector);Global.setSettings(oldSettings);}
    @TestFactory Stream<DynamicTest> negotiatedFeeAndPlayerFlagsOnlyReachTheReporter() {
        return FourPlayerCareerOrdersTest.ROOM.stream().flatMap(actor->Stream.of(false,true).flatMap(high->Stream.of("REPORT","LIE")
                .map(option->DynamicTest.dynamicTest(actor+" "+high+" "+option,()->{
            var save=new HashMap<String,Object>();var flags=new HashMap<String,Object>();
            var mem=proxy(MemoryAPI.class,(n,a)->switch(n){
                case "getInt"->((Number)flags.getOrDefault(a[0],0)).intValue();case "getBoolean"->Boolean.TRUE.equals(flags.get(a[0]));
                case "set"->{flags.put((String)a[0],a[1]);yield null;}case "unset"->{flags.remove(a[0]);yield null;}default->null;});
            if(high)mem.set("$locrlf_negotiatedHigherRate",true);
            mem.set("$ethosLiar",3);
            var credits=new MutableValue();credits.set(100f);
            var cargo=proxy(CargoAPI.class,(n,a)->n.equals("getCredits")?credits:null);
            var data=proxy(FleetDataAPI.class,(n,a)->List.of());
            var fleet=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getCargo")?cargo:n.equals("getFleetData")?data:null);
            long[] xp={0};
            var stats=proxy(MutableCharacterStatsAPI.class,(n,a)->switch(n){
                case "addXP"->{xp[0]+=((Number)a[0]).longValue();yield null;}case "getXP"->xp[0];default->null;});
            Global.setSector(proxy(SectorAPI.class,(n,a)->switch(n){case "getPersistentData"->save;case "getPlayerFleet"->fleet;case "getPlayerStats"->stats;
                case "getPlayerMemoryWithoutUpdate"->mem;default->null;}));
            var wallet=new CareerTransfers(save,"room");
            var effect=new CareerTransfers.Effect(UUID.randomUUID()+".flock",actor,StrayFlockReport.KIND,option,
                    coop.compat.CoopNexCommandLedger.json(Map.of("ordinary",24000,"higher",36000)),1);
            for(String other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor))assertEquals("REFUSED",wallet.apply(other,effect,fleet));
            assertEquals(100f,credits.get());
            assertEquals("APPLIED",wallet.apply(actor,effect,fleet));
            assertEquals("APPLIED",new CareerTransfers(save,"room").apply(actor,effect,fleet));
            assertEquals(2400,xp[0]);assertEquals(high?36100f:24100f,credits.get());assertFalse(mem.getBoolean("$locrlf_negotiatedHigherRate"));
            boolean lie=option.equals("LIE");assertEquals(lie,mem.getBoolean("$locrlf_liedAboutFateOfHeretics"));assertEquals(lie?4:3,mem.getInt("$ethosLiar"));
        }))));
    }
}

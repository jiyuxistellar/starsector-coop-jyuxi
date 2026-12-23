package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class HypershuntPersonalPaymentTest {
    private final SectorAPI previous=Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    @BeforeEach void configure(){Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setSector(previous);Global.setSettings(settings);}
    @TestFactory Stream<DynamicTest> exactCostsAndReplay(){
        return FourPlayerCareerOrdersTest.ROOM.stream().flatMap(actor->Stream.of("charge","refund","crew","partial","metal","rare").map(mode->DynamicTest.dynamicTest(actor+" "+mode,()->{
            var loc=proxy(LocationAPI.class,(n,a)->null);
            var mem=ApiProxies.memory(new HashMap<>(Map.of("$defenderFleetDefeated",true)));
            var site=proxy(SectorEntityToken.class,(n,a)->switch(n){case "getId"->"shunt";case "isAlive"->true;case "getMemoryWithoutUpdate"->mem;
                case "getContainingLocation"->loc;case "getCustomEntityType"->Entities.CORONAL_TAP;case "getLocation"->new Vector2f();default->null;});
            Global.setSector(proxy(SectorAPI.class,(n,a)->n.equals("getEntityById") && "shunt".equals(a[0])?site:null));
            assertTrue(HypershuntRepairs.open(site));
            int sign=mode.equals("refund")?1:-1;
            Map<String,Map<String,Float>> inventories=new HashMap<>();
            for(String p:FourPlayerCareerOrdersTest.ROOM)inventories.put(p,new HashMap<>(Map.of(Commodities.METALS,25000f,Commodities.RARE_METALS,7000f)));
            var inv=inventories.get(actor);
            if(mode.equals("metal"))inv.put(Commodities.METALS,19999f);
            if(mode.equals("rare"))inv.put(Commodities.RARE_METALS,4999f);
            var cargo=proxy(CargoAPI.class,(n,a)->switch(n){
                case "getCrew"->mode.equals("crew")?999:1000;case "getCommodityQuantity"->inv.get(a[0]);
                case "addCommodity","removeCommodity"->{String item=(String)a[0];inv.merge(item,(float)a[1]*(n.equals("removeCommodity")?-1:1),Float::sum);yield null;}
                default->null;});
            var fleet=proxy(CampaignFleetAPI.class,(n,a)->switch(n){case "isAlive"->true;case "getCargo"->cargo;case "getContainingLocation"->loc;case "getLocation"->new Vector2f();
                case "getFleetData" -> proxy(FleetDataAPI.class,(method,args)->null); default->null;});
            var receipts=new HashMap<String,String>();
            String id="shunt."+UUID.randomUUID()+(sign<0?".debit":".refund");
            var effect=new CareerTransfers.Effect(id,actor,HypershuntRepairs.KIT,"","shunt",sign);
            if(mode.equals("partial")){
                receipts.put(id,coop.compat.CoopNexCommandLedger.json(Map.of("state","APPLYING","hash",CareerAssetCheckpoint.effectHash(effect),"metals","25000.0","rare","7000.0")));
                inv.put(Commodities.METALS,5000f);
            }
            var transfers=new CareerTransfers(new HashMap<>(),actor);
            boolean refuse=Set.of("crew","metal","rare").contains(mode);
            var before=Map.copyOf(inv);
            assertEquals(refuse?"REFUSED":"APPLIED",transfers.apply(actor,effect,fleet,receipts));
            if(refuse) assertEquals(before,inv);
            else {
                assertEquals(25000f+sign*20000,inv.get(Commodities.METALS));
                assertEquals(7000f+sign*5000,inv.get(Commodities.RARE_METALS));
                assertEquals("APPLIED",transfers.apply(actor,effect,fleet,receipts));
                var changed=new CareerTransfers.Effect(id,actor,HypershuntRepairs.KIT,"","other-shunt",sign);
                assertEquals("REVIEW",transfers.apply(actor,changed,fleet,receipts));
            }
            for(String p:FourPlayerCareerOrdersTest.ROOM)if(!p.equals(actor))assertEquals(25000f,inventories.get(p).get(Commodities.METALS));
        })));
    }
}

package coop.career;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_BlueprintSwap;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class NexPrismExchangeTest {
    final SettingsAPI priorSettings=Global.getSettings();final SectorAPI priorSector=Global.getSector();
    @BeforeEach void start(){
        var mods=proxy(ModManagerAPI.class,(n,a)->switch(n){case "isModEnabled"->true;case "getModSpec"->proxy(ModSpecAPI.class,(k,x)->k.equals("getVersion")?
                switch((String)a[0]){case "nexerelin"->"0.12.2d";case "MagicLib"->"1.5.6";default->"3.0";}:null);default->null;});
        Global.setSettings(proxy(SettingsAPI.class,(n,a)->n.equals("getModManager")?mods:null));
    }
    @AfterEach void end(){Global.setSector(priorSector);Global.setSettings(priorSettings);}
    @TestFactory Stream<DynamicTest> matchOneCopyToTheActualBuyer(){
        return FourPlayerCareerOrdersTest.ROOM.stream().flatMap(seat->Stream.of("sale","expiry","funds").map(mode->DynamicTest.dynamicTest(seat+" "+mode,()->{
            var inventory=new ArrayList<Nex_BlueprintSwap.PurchaseInfo>();
            inventory.add(new Nex_BlueprintSwap.PurchaseInfo("wolf",Nex_BlueprintSwap.PurchaseType.SHIP,"Wolf",25.5f));
            var mem=ApiProxies.memory(new HashMap<>(Map.of(Nex_BlueprintSwap.STOCK_ARRAY_KEY,inventory)));
            var port=proxy(MarketAPI.class,(n,a)->switch(n){case "hasSubmarket","isInEconomy"->true;case "getId","getName"->"prism";case "getMemoryWithoutUpdate"->mem;default->null;});
            var econ=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")?port:null);
            Map<String,Object> host=new HashMap<>(), own=new HashMap<>();own.put(Nex_BlueprintSwap.POINTS_KEY,mode.equals("funds")?5f:80f);
            var authority=proxy(SectorAPI.class,(n,a)->n.equals("getPersistentData")?host:n.equals("getEconomy")?econ:null);
            float[] count={0};var cargo=proxy(CargoAPI.class,(n,a)->switch(n){case "getQuantity"->count[0];case "addSpecial"->{count[0]+=(float)a[1];yield null;} default->null;});
            var fleet=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getCargo")?cargo:null);
            var guest=proxy(SectorAPI.class,(n,a)->n.equals("getPersistentData")?own:n.equals("getPlayerFleet")?fleet:null);
            Global.setSector(authority);
            var ledger=new CareerTransfers(host,"session");var board=new NexPrismExchange(authority,a->port,ledger);
            var offer=board.cards(seat).get(0);
            String rival=FourPlayerCareerOrdersTest.ROOM.stream().filter(other->!other.equals(seat)).findFirst().orElseThrow();
            var rivalOffer=board.cards(rival).get(0);
            for(String other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(seat))board.purchase(other,offer,"BUY");
            assertEquals(1,board.cards(seat).size());board.purchase(seat,offer,"BUY");
            assertEquals("蓝图报价或停靠地点已变化",board.purchase(rival,rivalOffer,"BUY"));
            for(String other:FourPlayerCareerOrdersTest.ROOM)assertTrue(board.cards(other).isEmpty());
            board.advance();var pay=ledger.pending(seat).get(0);Global.setSector(guest);
            var receipts=new CareerTransfers(own,"session");
            assertEquals("REFUSED",receipts.apply("other",pay,fleet));String result=receipts.apply(seat,pay,fleet);
            assertEquals(mode.equals("funds")?"REFUSED":"APPLIED",result);
            assertEquals(result,new CareerTransfers(own,"session").apply(seat,pay,fleet));
            Global.setSector(authority);if(mode.equals("expiry"))inventory.clear();
            ledger.acknowledge(seat,pay.id(),result);
            var retry=new NexPrismExchange(authority,a->port,ledger);retry.advance();retry.advance();
            if(mode.equals("funds")){assertEquals(1,retry.cards(seat).size());return;}
            var tail=ledger.pending(seat).get(0);
            Global.setSector(guest);assertEquals("APPLIED",receipts.apply(seat,tail,fleet));assertEquals("APPLIED",receipts.apply(seat,tail,fleet));
            assertEquals(mode.equals("sale")?1f:0f,count[0]);assertEquals(mode.equals("sale")?54.5f:80f,Nex_BlueprintSwap.getPoints());
            Global.setSector(authority);ledger.acknowledge(seat,tail.id(),"APPLIED");retry.advance();assertTrue(ledger.pending(seat).isEmpty());
            assertTrue(Nex_BlueprintSwap.getBlueprintStock(mem).isEmpty());
            assertTrue(ledger.pending(rival).isEmpty());
            if(mode.equals("sale")) {
                var next=new Nex_BlueprintSwap.PurchaseInfo("talon_wing",Nex_BlueprintSwap.PurchaseType.FIGHTER,"Talon",13f);
                Nex_BlueprintSwap.setBlueprintStock(mem,List.of(next),true);
                assertEquals("蓝图报价或停靠地点已变化",retry.purchase(rival,rivalOffer,"BUY"));
                assertEquals(rival,retry.cards(rival).get(0).owner());
                assertTrue(retry.cards(rival).get(0).title().contains("Talon"));
            }
        })));
    }
}

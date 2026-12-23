package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.*;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.util.*;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native mission data publication and native asset commands; renderer/cargo API shell only.
 * The normal accept click does not refresh data: its actual LOCAL post-accept condition and
 * RemoveCommodity -> AddCommodity order are preserved. No random mission generation.
 */
class CoopCheapCommodityAssets312Test {
    @TempDir static Path runtime;
    SectorAPI beforeSector;SettingsAPI beforeSettings;FactoryAPI beforeFactory;
    @BeforeAll static void runtime()throws Exception{CoopBarReturnMemory297Test.nativeRoot=runtime;CoopBarReturnMemory297Test.nativeRuntime();}
    @AfterAll static void stop()throws Exception{CoopBarReturnMemory297Test.closeNativeRuntime();}
    @BeforeEach void before(){beforeSector=Global.getSector();beforeSettings=Global.getSettings();beforeFactory=Global.getFactory();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(beforeSector);Global.setSettings(beforeSettings);Global.setFactory(beforeFactory);coop.ui.CoopSessionIntelFeed.uninstall();}
    static class Offer extends CheapCommodityMission {
        Offer(MemoryAPI local,PersonAPI giver){missionId="cheapCom";isBarEvent=true;personOverride=giver;interactionMemory=local;commodityId="supplies";quantity=5;pricePerUnit=120;variation=Variation.LOCAL;}
        void publish(){super.updateInteractionDataImpl();}
    }
    static final class Rig implements AutoCloseable {
        final CoopBarReturnMemory297Test.View v;
        final MutableValue cash=new MutableValue(1000);final Map<String,Float> goods=new LinkedHashMap<>();
        final List<String> effects=new ArrayList<>();final Map<String,Boolean> enabled=new LinkedHashMap<>();
        final SectorAPI sector;final SettingsAPI settings;final FactoryAPI factory;final InteractionDialogAPI dialog;final Offer offer;
        Rig()throws Exception{
            v=new CoopBarReturnMemory297Test.View(new CoopBarReturnMemory297Test.Room(2).host,true,true);
            var spec=api(CommoditySpecAPI.class,(m,a)->switch(m){case "getLowerCaseName","getName"->"supplies";default->null;});
            var white=coop.testing.ApiProxies.whiteSettings();settings=(SettingsAPI)Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),new Class<?>[]{SettingsAPI.class},(p,m,a)->m.getName().equals("getCommoditySpec")?spec:m.invoke(white,a));
            var cargo=api(CargoAPI.class,(m,a)->switch(m){
                case "getCredits"->cash;case "getStacksCopy"->List.of();case "getCommodityQuantity"->goods.getOrDefault((String)a[0],0f);
                case "addCommodity"->{goods.merge((String)a[0],((Number)a[1]).floatValue(),Float::sum);effects.add("add:"+a[0]+":"+a[1]);yield null;}
                case "removeCommodity"->{goods.merge((String)a[0],-((Number)a[1]).floatValue(),Float::sum);effects.add("remove:"+a[0]+":"+a[1]);yield null;}
                default->null;});
            factory=api(FactoryAPI.class,(m,a)->m.equals("createCargo")?cargo:null);
            var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?cargo:null);
            var playerMemory=CoopBarReturnMemory297Test.memory();var data=api(CharacterDataAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?playerMemory:null);
            sector=api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->player;case "getCharacterData"->data;case "getCampaignUI"->v.sector.getCampaignUI();case "isPaused"->CoopBarReturnMemory297Test.paused();case "setPaused"->{CoopBarReturnMemory297Test.pause((boolean)a[0]);yield null;}default->null;});
            var label=api(LabelAPI.class,(m,a)->null);var text=api(TextPanelAPI.class,(m,a)->m.equals("addPara")?label:null);
            var options=api(OptionPanelAPI.class,(m,a)->{if(m.equals("setEnabled"))enabled.put((String)a[0],(boolean)a[1]);return null;});
            dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getTextPanel"->text;case "getOptionPanel"->options;case "getInteractionTarget"->v.target;default->null;});
            use();var giver=api(PersonAPI.class,(m,a)->m.equals("getManOrWoman")?"trader":null);offer=new Offer(v.local,giver);
        }
        void use(){Global.setSector(sector);Global.setSettings(settings);Global.setFactory(factory);}
        void showOffer()throws Exception{
            v.use();v.currentPlugin=v.bar;v.options.clear();v.options.add("contact_acceptBar");CoopBarReturnMemory297Test.pause(false);
            v.clock.processCampaignInputPreCore(List.of());v.currentPlugin.optionSelected("低价货物","cheapCom_startBar");
            use();offer.publish();v.local.set("$missionId","cheapCom");
            assertEquals(0f,v.local.getExpire("$cheapCom_totalPrice"));checkAffordability();
        }
        void worldStep()throws Exception{v.clock.processCampaignInputPreFleetControl(List.of());v.worldFrame();v.protection.tick(v.sector);use();}
        boolean condition(String expression)throws Exception{
            var loader=CoopBarReturnMemory297Test.nativeLoader;
            Class<?> type;
            try {
                type=Class.forName(coop.Rc8Fixture.EXPRESSION,true,loader);
            } catch (ClassNotFoundException differentCoreMapping) {
                type=Class.forName("com.fs.starfarer.campaign.rules.A",true,loader);
            }
            return (boolean)type.getMethod("isTrueFor",String.class,InteractionDialogAPI.class,Map.class).invoke(type.getConstructor(String.class).newInstance(expression),"cheapComPostAccept",dialog,v.map);
        }
        void checkAffordability(){use();enabled.put("contact_acceptBar",true);assertTrue(new DoCanAffordCheck().execute("cheapComOfferTextLocalBar",dialog,Misc.tokenize("$cheapCom_totalPrice contact_acceptBar true"),v.map));}
        void accept()throws Exception{
            use();offer.accept(dialog,v.map); // Real LOCAL native abort does not republish its transient data.
            if(condition("$missionId == cheapCom")&&condition("$cheapCom_variation == LOCAL")){
                assertTrue(new RemoveCommodity().execute("cheapComPostAccept",dialog,Misc.tokenize("credits $cheapCom_totalPrice"),v.map));
                effects.add("credits:"+cash.get());
                assertTrue(new AddCommodity().execute("cheapComPostAccept",dialog,Misc.tokenize("$cheapCom_commodityId $cheapCom_quantity"),v.map));
            }
        }
        public void close(){v.close();}
    }
    @Test void freshNativeRuleSpendsSixHundredAndAddsFiveSupplies()throws Exception{
        try(var r=new Rig()){r.showOffer();r.accept();assertEquals(400f,r.cash.get());assertEquals(5f,r.goods.get("supplies"));assertEquals(List.of("credits:400.0","add:supplies:5.0"),r.effects);}
    }
    @Test void postInputWorldStepKeepsNativePurchaseAssets()throws Exception{
        try(var r=new Rig()){r.showOffer();r.worldStep();r.accept();assertEquals(400f,r.cash.get(),"native post-accept condition must still reach its debit");assertEquals(5f,r.goods.get("supplies"));}
    }
    @Test void affordabilityStillReadsChangedLiveBalanceAndRefusalSpendsNothing()throws Exception{
        try(var r=new Rig()){r.showOffer();assertTrue(r.enabled.get("contact_acceptBar"));r.worldStep();r.cash.set(500);r.checkAffordability();assertFalse(r.enabled.get("contact_acceptBar"));assertEquals(500f,r.cash.get());assertTrue(r.goods.isEmpty());r.v.returnTask();assertEquals(500f,r.cash.get());assertTrue(r.goods.isEmpty());}
    }
    @TestFactory Collection<DynamicTest> quoteLeaseFollowsNativeMutationScopeAndSave(){
        var tests=new ArrayList<DynamicTest>();
        for(String mode:List.of("unset","positive","replaced-price","task-switch","person-switch","world-scope","save-same","save-task-switch","equal-distinct-native-reference","equal-native-reference-on-task-switch","dynamic-qualification")){
            tests.add(DynamicTest.dynamicTest("quote "+mode,()->{
                try(var r=new Rig()){
                    r.showOffer();r.v.protection.tick(r.v.sector);String key="$cheapCom_totalPrice";
                    switch(mode){
                        case "unset"->{r.v.local.unset("$cheapCom_commodityId");r.v.protection.tick(r.v.sector);r.v.protection.release();assertFalse(r.v.local.contains("$cheapCom_commodityId"));}
                        case "positive"->{r.v.local.set(key,"600",.01f);r.v.protection.tick(r.v.sector);assertTrue(r.v.local.getExpire(key)>0f);r.v.local.advance(1f);r.v.protection.tick(r.v.sector);assertFalse(r.v.local.contains(key));}
                        case "replaced-price"->{r.v.local.set(key,"200",0f);r.worldStep();r.accept();assertEquals(800f,r.cash.get());assertEquals(5f,r.goods.get("supplies"));}
                        case "task-switch"->{r.v.local.set("$missionId","ddro");r.v.protection.tick(r.v.sector);assertEquals(0f,r.v.local.getExpire(key));r.worldStep();assertFalse(r.v.local.contains(key));assertEquals(1000f,r.cash.get());assertTrue(r.goods.isEmpty());}
                        case "person-switch"->{r.v.map.put("local",CoopBarReturnMemory297Test.memory());r.v.protection.tick(r.v.sector);assertEquals(0f,r.v.local.getExpire(key));r.worldStep();assertFalse(r.v.local.contains(key));}
                        case "world-scope"->{r.v.world.set(key,"600",0f);r.worldStep();r.v.world.advance(.016f);assertFalse(r.v.world.contains(key));r.accept();assertEquals(400f,r.cash.get());assertEquals(5f,r.goods.get("supplies"));}
                        case "save-same"->{r.v.protection.beforeSave();assertEquals(0f,r.v.local.getExpire(key));r.v.protection.afterSave(r.v.sector);r.worldStep();r.accept();assertEquals(400f,r.cash.get());assertEquals(5f,r.goods.get("supplies"));}
                        case "save-task-switch"->{r.v.protection.beforeSave();r.v.local.set("$missionId","ddro");r.v.protection.afterSave(r.v.sector);r.worldStep();assertFalse(r.v.local.contains(key));assertEquals(1000f,r.cash.get());assertTrue(r.goods.isEmpty());}
                        case "dynamic-qualification"->{r.v.local.set("$credits",1000,0f);r.v.local.set("$cheapCom_playerHasEnough",true,0f);r.worldStep();assertFalse(r.v.local.contains("$credits"));assertFalse(r.v.local.contains("$cheapCom_playerHasEnough"));r.cash.set(500);r.checkAffordability();assertFalse(r.enabled.get("contact_acceptBar"));assertTrue(r.goods.isEmpty());}
                        case "equal-distinct-native-reference","equal-native-reference-on-task-switch"->{
                            class EqualOffer extends Offer{EqualOffer(){super(r.v.local,r.offer.getPerson());}public boolean equals(Object o){return o instanceof Offer;}public int hashCode(){return 1;}}
                            var replacement=new EqualOffer();r.v.local.set("$cheapCom_ref2",replacement);
                            if(mode.equals("equal-native-reference-on-task-switch"))r.v.local.set("$missionId","ddro");
                            r.v.protection.tick(r.v.sector);r.v.protection.release();
                            assertSame(replacement,r.v.local.get("$cheapCom_ref2"));assertEquals(-1f,r.v.local.getExpire("$cheapCom_ref2"),"a different native object with equal value owns its permanent lifetime");
                        }
                        default->throw new AssertionError(mode);
                    }
                }
            }));
        }
        return tests;
    }
}

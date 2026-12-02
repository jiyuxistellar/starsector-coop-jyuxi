package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.MutableValue;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native task writer -> actual Memory.advance -> actual asset command expressions.
 * The generated member, campaign rendering, reputation and contacts are API boundaries.
 */
class CoopNativeShipAsset312Test {
    @TempDir static Path runtime;
    static JSONObject rows;
    static java.lang.reflect.Field scriptLoaderField;static Object oldScriptLoader;
    @BeforeAll static void start() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot=runtime;
        CoopBarReturnMemory297Test.nativeRuntime();
        // Configure the engine's existing loader seam; commands and expression bytecode stay native.
        var store=Class.forName("com.fs.starfarer.loading.scripts.ScriptStore");
        scriptLoaderField=Arrays.stream(store.getDeclaredFields()).filter(f->f.getType()==org.codehaus.janino.JavaSourceClassLoader.class).findFirst().orElseThrow();
        scriptLoaderField.setAccessible(true);oldScriptLoader=scriptLoaderField.get(null);
        scriptLoaderField.set(null,new org.codehaus.janino.JavaSourceClassLoader(CoopNativeShipAsset312Test.class.getClassLoader()));
        String configured=System.getProperty("coop.test.assetRules");
        if(configured!=null)rows=new JSONObject(Files.readString(Path.of(configured)));
        else try(var input=Objects.requireNonNull(CoopNativeShipAsset312Test.class.getResourceAsStream("/D11TASK312/native-asset-rules.json"),"native task rules test resource")){
            rows=new JSONObject(new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    @AfterAll static void end() throws Exception {if(scriptLoaderField!=null)scriptLoaderField.set(null,oldScriptLoader);CoopBarReturnMemory297Test.closeNativeRuntime();}
    @TestFactory Stream<DynamicTest> nativeAssetCommands() {
        var cases=new ArrayList<DynamicTest>();
        for(String id:List.of("hmdf","sShip","hijack"))for(String mode:List.of("immediate","S3-wait","native-refresh-control")){
            cases.add(DynamicTest.dynamicTest(id+" "+mode,()->{
                try(var w=new World(id)){
                    boolean leaseExpected=Boolean.parseBoolean(System.getProperty("coop.test.assetLeaseExpected","true"));
                    w.publish();
                    assertSame(w.member,w.local.get("$"+id+"_member"));
                    assertEquals(0f,w.local.getExpire("$"+id+"_member"));
                    if(!mode.equals("immediate")){
                        w.postInput();assertEquals(-1f,w.entity.getExpire("$BarCMD"));CoopBarReturnMemory297Test.pause(false);w.local.advance(.016f);w.entity.advance(.016f);w.protection.tick(w.sector);
                    }
                    if(mode.equals("native-refresh-control"))w.publish();
                    w.consume();
                    System.out.println("NATIVE_SHIP_ASSET "+id+" "+mode+" credits="+w.credits.get()+" fleet="+w.ships.size()+" calls="+w.assetCalls);
                    if(mode.equals("S3-wait")&&!leaseExpected){
                        assertEquals(100000f,w.credits.get(),"missing native numeric token currently removes zero credits");
                        assertTrue(w.ships.isEmpty(),"expired ship handle must not produce an invented replacement");
                        assertTrue(w.assetCalls.contains("addMember:null"));
                        assertEquals(1,w.commandErrors.size());
                        assertInstanceOf(NullPointerException.class,w.commandErrors.get(0));
                        assertTrue(Arrays.stream(w.commandErrors.get(0).getStackTrace()).anyMatch(e->e.getClassName().equals("com.fs.starfarer.api.impl.campaign.rulecmd.AddShip")&&e.getMethodName().equals("addShipGainText")),"native AddShip itself must dereference the expired member");
                    }else{
                        assertAll("the exact native asset commands must complete",
                                ()->assertEquals(75000f,w.credits.get()),
                                ()->assertEquals(List.of(w.member),w.ships),
                                ()->assertEquals(List.of("addMember:offered"),w.assetCalls),
                                ()->assertTrue(w.commandErrors.isEmpty()));
                    }
                }
            }));
        }
        return cases.stream();
    }
    @Test void aDistinctMemberWithNativeEqualityCannotBorrowTheOldLifetime() throws Exception {
        try(var w=new World("hmdf")){
            w.publish();w.postInput();String key="$hmdf_member";
            FleetMemberAPI replacement=(FleetMemberAPI)java.lang.reflect.Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class<?>[]{FleetMemberAPI.class},(p,m,a)->{
                if(m.getName().equals("equals"))return a[0]==w.member||a[0]==p;
                if(m.getName().equals("hashCode"))return w.member.hashCode();
                return m.invoke(w.member,a);
            });
            assertTrue(replacement.equals(w.member));assertNotSame(w.member,replacement);
            w.local.set(key,replacement,-1f);w.protection.release();
            assertSame(replacement,w.local.get(key));assertEquals(-1f,w.local.getExpire(key),"releasing the old member lease must preserve a distinct permanent native member");
        }
    }
    static final class World implements AutoCloseable {
        final SettingsAPI oldSettings=Global.getSettings();final FactoryAPI oldFactory=Global.getFactory();final SectorAPI oldSector=Global.getSector();
        final String id;final MemoryAPI local,entity;final Map<String,MemoryAPI> map=new LinkedHashMap<>();
        final MutableValue credits=new MutableValue(100000f);final List<FleetMemberAPI> ships=new ArrayList<>();final List<String> assetCalls=new ArrayList<>();
        final List<Throwable> commandErrors=new ArrayList<>();final org.apache.log4j.AppenderSkeleton logger;
        final CoopMarketDialogMemory protection=new CoopMarketDialogMemory();
        final FleetMemberAPI member;final PersonAPI giver;final SectorAPI sector;final InteractionDialogAPI dialog;final Task task;
        World(String id) throws Exception {
            this.id=id;Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getColor"->java.awt.Color.WHITE;case "getScriptClassLoader"->getClass().getClassLoader();default->null;}));
            Global.setFactory(api(FactoryAPI.class,(m,a)->null));
            local=CoopBarReturnMemory297Test.memory();entity=CoopBarReturnMemory297Test.memory();map.put("local",local);map.put("entity",entity);
            local.set("$missionId",id);
            var variant=api(ShipVariantAPI.class,(m,a)->m.startsWith("getFullDesignation")?"Fixture freighter":null);
            var hull=api(ShipHullSpecAPI.class,(m,a)->switch(m){case "getDesignation"->"Freighter";case "getHullNameWithDashClass"->"Fixture-class";default->null;});
            member=api(FleetMemberAPI.class,(m,a)->switch(m){case "getVariant"->variant;case "getHullSpec"->hull;case "getId"->"offered";default->null;});
            var location=api(LocationAPI.class,(m,a)->m.equals("getFleets")?List.of():null);
            var market=api(MarketAPI.class,(m,a)->m.equals("getContainingLocation")?location:null);
            giver=api(PersonAPI.class,(m,a)->switch(m){case "getMarket"->market;case "getMemoryWithoutUpdate","getMemory"->local;case "getManOrWoman"->"man";case "getHisOrHer"->"his";case "getRank"->"Lieutenant";case "getRankArticle"->"a";default->null;});
            var data=api(FleetDataAPI.class,(m,a)->{if(m.equals("addFleetMember")){FleetMemberAPI got=(FleetMemberAPI)a[0];assetCalls.add("addMember:"+(got==member?"offered":got==null?"null":"other"));if(got!=null)ships.add(got);}return null;});
            var cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?credits:null);
            var player=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "getCargo"->cargo;default->null;});
            var target=api(SectorEntityToken.class,(m,a)->switch(m){case "getMarket"->market;case "getActivePerson"->giver;case "getMemoryWithoutUpdate"->entity;default->null;});
            var page=new Page(map);
            var text=api(TextPanelAPI.class,(m,a)->null);var visual=api(VisualPanelAPI.class,(m,a)->null);
            dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->page;case "getTextPanel"->text;case "getVisualPanel"->visual;case "getInteractionTarget"->target;default->null;});
            var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->dialog;case "isShowingDialog"->true;default->null;});
            sector=api(SectorAPI.class,(m,a)->switch(m){case "getCampaignUI"->ui;case "getPlayerFleet"->player;default->null;});Global.setSector(sector);
            entity.set("$BarCMD",new NativeBar(dialog,page,map),0f);
            task=switch(id){case "hmdf"->new Freighter(this);case "sShip"->new Surplus(this);case "hijack"->new Hijack(this);default->throw new AssertionError(id);};
            logger=new org.apache.log4j.AppenderSkeleton(){
                protected void append(org.apache.log4j.spi.LoggingEvent e){if(e.getThrowableInformation()!=null)commandErrors.add(e.getThrowableInformation().getThrowable());}
                public void close(){}public boolean requiresLayout(){return false;}
            };
            org.apache.log4j.Logger.getLogger("com.fs.starfarer.campaign.rules.oOOO").addAppender(logger);
        }
        void publish(){task.publish();}
        void postInput(){new CoopHostMarketUiClock(()->true,()->false,()->protection.tick(sector)).processCampaignInputPreFleetControl(List.of());}
        void consume() throws Exception {
            // Generic contact acceptance calls these two native immediate-transaction accepts
            // before ContactPostAccept. HijackOperation2 transfers assets before its final accept.
            if(!id.equals("hijack"))((BaseHubMission)task).accept(dialog,map);
            var type=Class.forName("com.fs.starfarer.campaign.rules.oOOO",true,CoopBarReturnMemory297Test.nativeLoader);
            var row=rows.getJSONObject(id);var lines=row.getJSONArray("assets");
            for(int i=0;i<lines.length();i++){
                Object expression=type.getConstructor(String.class).newInstance(lines.getString(i));
                type.getMethod("execute",String.class,InteractionDialogAPI.class,Map.class).invoke(expression,row.getString("ruleId"),dialog,map);
            }
        }
        @Override public void close(){org.apache.log4j.Logger.getLogger("com.fs.starfarer.campaign.rules.oOOO").removeAppender(logger);protection.release();Global.setSector(oldSector);Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
    }
    interface Task {void publish();}
    static final class Freighter extends HandMeDownFreighter implements Task {
        Freighter(World w){setMissionId(w.id);member=w.member;price=25000;personOverride=w.giver;interactionMemory=w.local;isBarEvent=true;setPersonMissionRef(w.giver,"$"+w.id+"_ref");}
        public void publish(){super.updateInteractionDataImpl();}
    }
    static final class Surplus extends SurplusShipHull implements Task {
        Surplus(World w){setMissionId(w.id);member=w.member;price=25000;personOverride=w.giver;interactionMemory=w.local;isBarEvent=true;setPersonMissionRef(w.giver,"$"+w.id+"_ref");}
        public void publish(){super.updateInteractionDataImpl();}
    }
    static final class Hijack extends HijackingMission implements Task {
        Hijack(World w){setMissionId(w.id);member=w.member;price=25000;marines=100;personOverride=w.giver;interactionMemory=w.local;isBarEvent=true;setPersonMissionRef(w.giver,"$"+w.id+"_ref");}
        public void publish(){super.updateInteractionDataImpl();}
    }
    static final class Page extends RuleBasedInteractionDialogPluginImpl {final Map<String,MemoryAPI> map;Page(Map<String,MemoryAPI> map){this.map=map;}@Override public Map<String,MemoryAPI> getMemoryMap(){return map;}}
    static final class NativeBar extends BarCMD {NativeBar(InteractionDialogAPI d,InteractionDialogPlugin p,Map<String,MemoryAPI> m){dialog=d;originalPlugin=p;memoryMap=m;}}
}

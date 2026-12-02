package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.CallEvent;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native Memory/Expression/BaseCustomBounty/BarCMD boundaries. Established mission/person
 * inputs and UI are fixtures; this does not claim native mission generation, networking or graphics. */
class CoopBarDecisionMemory304Test {
    @TempDir static Path fixture;
    static Map<String,JSONObject> rows;
    SettingsAPI oldSettings;SectorAPI oldSector;FactoryAPI oldFactory;
    @BeforeAll static void runtime() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot=fixture;CoopBarReturnMemory297Test.nativeRuntime();
        var json=new JSONObject(new String(CoopBarDecisionMemory304Test.class.getResourceAsStream(
                "/D11CD/bar-decision-rules304.json").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        rows=new HashMap<>();var array=json.getJSONArray("rows");
        for(int i=0;i<array.length();i++){var row=array.getJSONObject(i);rows.put(row.getString("id"),row);}
    }
    @AfterAll static void closeRuntime() throws Exception {CoopBarReturnMemory297Test.closeNativeRuntime();}
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();oldFactory=Global.getFactory();
        Global.setSettings(nativeSettings(false));
        Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);coop.ui.CoopSessionIntelFeed.uninstall();}
    static SettingsAPI nativeSettings(boolean nex){
        var white=coop.testing.ApiProxies.whiteSettings();
        var manager=api(com.fs.starfarer.api.ModManagerAPI.class,
                (m,a)->m.equals("isModEnabled")&&"nexerelin".equals(a[0])?nex:null);
        return (SettingsAPI)java.lang.reflect.Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),new Class<?>[]{SettingsAPI.class},(p,m,a)->switch(m.getName()){
            case "getAllBarEventSpecs"->List.of(); // Empty unrelated offer pool; native manager remains active.
            case "getModManager"->manager;
            default->m.invoke(white,a);
        });
    }
    static final class Bounty extends BaseCustomBounty {
        final PersonAPI giver=api(PersonAPI.class,(m,a)->switch(m){case "getManOrWoman"->"officer";default->null;});
        int accepted,aborted;
        Bounty(MemoryAPI local){missionId="mcb";isBarEvent=true;interactionMemory=local;}
        void populate(){super.updateInteractionDataImpl();}
        @Override public PersonAPI getPerson(){return giver;}
        @Override public int getCreditsReward(){return 100;}
        @Override public void accept(InteractionDialogAPI d,Map<String,MemoryAPI> map){accepted++;}
        @Override public void abort(){aborted++;}
    }
    static final class Offer extends HubMissionBarEventWrapper {
        Offer(Bounty bounty){super("mcb");mission=bounty;}
    }
    static boolean nativeCondition(String text,CoopBarReturnMemory297Test.View v) throws Exception {
        var type=Class.forName("com.fs.starfarer.campaign.rules.oOOO",true,CoopBarReturnMemory297Test.nativeLoader);
        var expression=type.getConstructor(String.class).newInstance(text);
        return (boolean)type.getMethod("isTrueFor",String.class,InteractionDialogAPI.class,Map.class)
                .invoke(expression,"MCBShowBountyBar",v.dialog,v.map);
    }
    static String detailOption(CoopBarReturnMemory297Test.View v) throws Exception {
        // The native score matcher prefers the conditional row when its condition is true.
        String row=nativeCondition(rows.get("MCBShowBountyBar").getString("conditions"),v)?"MCBShowBountyBar":"MCBShowBounty";
        return rows.get(row).getString("options").split(":",2)[0];
    }
    static Bounty offer(CoopBarReturnMemory297Test.View v) throws Exception {
        v.openTask();var bounty=new Bounty(v.local);bounty.populate();
        assertEquals(Boolean.TRUE,v.local.get("$mcb_barEvent"));assertEquals(0f,v.local.getExpire("$mcb_barEvent"));
        v.local.set("$missionId","mcb"); // Exact native rules assignment has no zero TTL.
        PortsideBarData.getInstance().getEvents().add(new Offer(bounty));new BarEventManager();
        return bounty;
    }
    @Test void oldWhitelistRoutesActualNativeBarBountyIntoTheSilentContactNoop() throws Exception {
        try(var v=new CoopBarReturnMemory297Test.View(new CoopBarReturnMemory297Test.Room(2).host,true,true)){
            var bounty=offer(v);assertEquals("mcb_showIntelBar",detailOption(v));
            v.worldFrame();assertFalse(v.local.contains("$mcb_barEvent"));assertEquals("mcb_showIntel",detailOption(v));
            assertTrue(rows.get("MCBShowBountyShowShips").getString("options").contains("contact_accept:"));
            // Execute both actual native generic callbacks' load-bearing Call command.
            assertFalse(new CallEvent().execute("contactMissionAcceptGeneric",v.dialog,Misc.tokenize("$mHub accept $missionId"),v.map));
            assertFalse(new CallEvent().execute("contactMissionDeclineGeneric",v.dialog,Misc.tokenize("$mHub returnToList"),v.map));
            assertEquals(0,bounty.accepted);assertEquals(0,bounty.aborted);assertSame(v.presentation,v.currentPlugin);
        }
    }
    @TestFactory Collection<DynamicTest> finiteTwoToFourPlayerRolesMarketAndNexCrossing(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=0;seat<count;seat++)for(boolean nex:List.of(false,true))
            for(String market:List.of("npc-market","own-colony","other-colony"))for(boolean accept:List.of(false,true)){
                int size=count,who=seat;tests.add(DynamicTest.dynamicTest(size+"p seat="+who+" nex="+nex+" "+market+" accept="+accept,()->{
                    var room=new CoopBarReturnMemory297Test.Room(size);
                    try(var v=new CoopBarReturnMemory297Test.View(room.players.get(who),true,true)){
                        // The real market UI protector deliberately has no role/ownership/Nex branch.
                        var marketApi=api(com.fs.starfarer.api.campaign.econ.MarketAPI.class,(m,a)->switch(m){
                            case "getId"->market;case "isPlayerOwned"->!market.equals("npc-market");default->null;});
                        v.target=api(SectorEntityToken.class,(m,a)->switch(m){case "getId"->market;
                            case "getMarket"->marketApi;case "getMemoryWithoutUpdate"->v.entity;
                            case "setActivePerson"->{assertNull(a[0]);v.clearedPeople++;v.trace.add("clearActivePerson");yield null;}default->null;});
                        Global.setSettings(nativeSettings(nex));
                        var bounty=offer(v);v.protection.tick(v.sector);v.worldFrame();
                        assertEquals("mcb_showIntelBar",detailOption(v));assertEquals("mcb",v.local.get("$missionId"));
                        assertTrue(rows.get("MCBShowBountyShowShipsBar").getString("options").contains("contact_acceptBar:"));
                        if(accept)assertTrue(new BarCMD().execute("contactMissionAcceptGenericBar",v.dialog,Misc.tokenize("accept $missionId"),v.map));
                        // Actual native return boundary; true avoids random re-generation of the next bar page.
                        v.returnTask();assertEquals(accept?1:0,bounty.accepted);assertEquals(accept?0:1,bounty.aborted);
                        assertEquals(0f,v.local.getExpire("$mcb_barEvent"),"consumed native handle releases its routing lease");
                    }
                }));
            }
        return tests;
    }
    @Test void auditedSelectorsRespectMutationExpiryScopeAndSave() throws Exception {
        try(var v=new CoopBarReturnMemory297Test.View(new CoopBarReturnMemory297Test.Room(2).host,true,false)){
            offer(v);
            for(String key:List.of("$cheapCom_barEvent","$cpc_barEvent","$hijack_barEvent","$proCom_barEvent","$ucb_barEvent"))v.local.set(key,true,0f);
            v.local.set("$unrelated_barEvent",true,0f);v.world.set("$mcb_barEvent",true,0f);
            v.protection.tick(v.sector);v.worldFrame();v.world.advance(.016f);
            assertFalse(v.local.contains("$unrelated_barEvent"));assertFalse(v.world.contains("$mcb_barEvent"));
            for(String key:List.of("$cheapCom_barEvent","$cpc_barEvent","$hijack_barEvent","$proCom_barEvent","$ucb_barEvent"))assertTrue(v.local.getBoolean(key));
            v.local.unset("$cheapCom_barEvent");v.local.set("$cpc_barEvent",false);v.local.set("$proCom_barEvent",true,.01f);
            v.protection.tick(v.sector);v.protection.beforeSave();
            assertFalse(v.local.contains("$cheapCom_barEvent"));assertEquals(-1f,v.local.getExpire("$cpc_barEvent"));
            assertEquals(0f,v.local.getExpire("$mcb_barEvent"));assertTrue(v.local.getExpire("$proCom_barEvent")>0f);
            v.protection.afterSave(v.sector);assertEquals(-1f,v.local.getExpire("$mcb_barEvent"));
            v.protection.release();assertEquals(0f,v.local.getExpire("$mcb_barEvent"));
        }
    }
    @TestFactory Collection<DynamicTest> concurrentPlayersConsumeOnlyTheirOwnRouteLease(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){
            int size=count;tests.add(DynamicTest.dynamicTest(size+"p independent native route leases",()->{
                var room=new CoopBarReturnMemory297Test.Room(size);var views=new ArrayList<CoopBarReturnMemory297Test.View>();
                try{
                    for(var player:room.players){
                        var v=new CoopBarReturnMemory297Test.View(player,true,true);views.add(v);
                        offer(v);v.protection.tick(v.sector);v.worldFrame();assertEquals("mcb_showIntelBar",detailOption(v));
                    }
                    for(int i=0;i<size;i++){
                        views.get(i).returnTask();assertEquals(0f,views.get(i).local.getExpire("$mcb_barEvent"));
                        for(int other=i+1;other<size;other++){
                            var v=views.get(other);v.use();assertEquals(-1f,v.local.getExpire("$mcb_barEvent"));
                            assertEquals("mcb_showIntelBar",detailOption(v),"another player's task cannot change this native route");
                        }
                    }
                }finally{for(var v:views)v.close();}
            }));
        }return tests;
    }
}

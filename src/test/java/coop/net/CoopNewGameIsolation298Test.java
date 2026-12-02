package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.CoopModPlugin;
import coop.campaign.CoopCreditTransfer;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.testing.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** UNEXECUTED S58 draft. Two independent API Sector objects, actual plugin.onNewGame,
 * actual oldPump.advance, and real transport queue disposal/real LiveEngine wallet writes.
 * No native campaign generation, save deserialization or four running game processes claimed.
 */
class CoopNewGameIsolation298Test {
    SettingsAPI settings;SectorAPI sector;final List<CoopNetPump> pumps=new ArrayList<>();
    final List<CoopNetService> services=new ArrayList<>();
    @BeforeEach void before(){settings=Global.getSettings();sector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){for(var n:services)n.shutdown();for(var p:pumps)p.close();
        Global.setSector(sector);Global.setSettings(settings);
        coop.save.CoopSaveCheckpoint.setActive(null);coop.net.CoopStallNotice.setActive(null);
        coop.ui.CoopSessionIntelFeed.uninstall();CoopCreditTransfer.uninstall();}
    static void set(Object target,String key,Object value)throws Exception{
        var f=target.getClass().getDeclaredField(key);f.setAccessible(true);f.set(target,value);
    }
    CoopNetPump oldPump(CoopNetService n){
        var p=new CoopNetPump(n,TestSessions.activeHostSession(),()->1000L,
                ()->new CoopHandshakeManifest("0.98a-RC8","0.2.98","fixture",List.of()),()->false,
                ()->new CoopSeedSync.SeedData(123L,"seed-a","fingerprint-a"),()->"fingerprint-a",()->"seed-a");
        pumps.add(p);services.add(n);return p;
    }
    static CoopModPlugin plugin(CoopNetService n,CoopNetPump p)throws Exception{
        var plugin=new CoopModPlugin();set(plugin,"netService",n);set(plugin,"netPump",p);return plugin;
    }
    static class ObservedNet extends RecordingNetService {
        final List<String> events=new ArrayList<>();BooleanSupplier pumpClosed=()->false;
        int shutdowns;boolean closedDuringShutdown;
        ObservedNet(){super(CoopConnectionRole.HOST);}
        @Override public void send(CoopMessages.Message m){events.add(m.type().name());super.send(m);}
        @Override public void shutdown(){shutdowns++;closedDuringShutdown=pumpClosed.getAsBoolean();events.add("shutdown");super.shutdown();}
    }
    @Test void actualOnNewGameClosesTheOldPumpBeforeAnyLateAdvanceCanTouchNewAssets()throws Exception{
        var old=new World("old",100_000);Global.setSector(old.sector);
        var net=new ObservedNet();var pump=oldPump(net);net.pumpClosed=pump::isDone;
        var plugin=plugin(net,pump);var next=new World("new",7_000);Global.setSector(next.sector);

        plugin.onNewGame();
        // A transport/caller retaining the outgoing script may still issue one late callback.
        net.inbound.add(CoopMessages.creditsGrant("session-a",90L,1000L,"old-inbound-grant",1_000,
                CoopCreditTransfer.REASON_GIFT).withSenderId("guest-player"));
        int writes=net.sent.size();pump.advance(0f);
        assertAll(()->assertTrue(pump.isDone()),()->assertEquals(1,net.inbound.size()),
                ()->assertEquals(writes,net.sent.size()),()->assertEquals(7_000f,next.credits.get()),
                ()->assertEquals(List.of("new-ship"),next.memberIds()),()->assertEquals(100_000f,old.credits.get()));
        assertEquals(List.of("SAVE_CHECKPOINT","SESSION_LEAVE","shutdown"),net.events,
                "checkpoint notice, terminal leave, shutdown; no new-sector fleet/snapshot send");
        assertFalse(net.closedDuringShutdown,"borrowed transport shuts down before composed pump close");
        plugin.onNewGame();pump.advance(0f);
        assertEquals(1,net.shutdowns);assertEquals(writes,net.sent.size());assertEquals(7_000f,next.credits.get());
    }

    @Test void actualOnNewGameRefundsARealPendingLegacyGrantOnlyToTheOutgoingWallet()throws Exception{
        var old=new World("old",100_000);Global.setSector(old.sector);
        var net=new CoopNetService();var pump=oldPump(net);var plugin=plugin(net,pump);
        // Legacy compatibility entry point, real LiveEngine and real queue; no fake wallet.
        var transfer=CoopCreditTransfer.live(new CoopCreditTransfer.Link(){
            public boolean canSend(){return true;}
            public String mintLedgerId(){return "session-a-old-owner-1";}
            public void sendGrant(String ledger,int amount,String reason){net.send(CoopMessages.creditsGrant(
                    "session-a",net.nextSeq(),1000L,ledger,amount,reason));}
        });
        net.setOutboundDiscardListener(transfer);
        assertEquals(CoopCreditTransfer.Result.SENT,transfer.send(25_000));
        assertEquals(75_000f,old.credits.get());assertEquals(1,net.outboundQueueDepth());
        var next=new World("new",7_000);Global.setSector(next.sector);

        plugin.onNewGame();pump.advance(0f);
        assertAll(()->assertEquals(100_000f,old.credits.get(),"outgoing debit is refunded to its owner"),
                ()->assertEquals(7_000f,next.credits.get(),"no outgoing refund enters the new campaign"),
                ()->assertEquals(List.of("new-ship"),next.memberIds()),
                ()->assertFalse(transfer.hasSent("session-a-old-owner-1")),
                ()->assertEquals(0,net.outboundQueueDepth()),()->assertTrue(pump.isDone()));
        plugin.onNewGame();net.shutdown();
        assertEquals(100_000f,old.credits.get());assertEquals(7_000f,next.credits.get());
    }

    @Test void anOldLiveEngineKeepsItsDirectedJournalInItsOriginalSector() {
        var old=new World("old",100_000);Global.setSector(old.sector);
        var engine=new CoopCreditTransfer.LiveEngine();
        engine.creditJournal("player-a").put("send:old","old-directed-record");
        var next=new World("new",7_000);Global.setSector(next.sector);
        engine.creditJournal("player-a").put("send:late","late-directed-record");
        assertEquals(Map.of("send:old","old-directed-record","send:late","late-directed-record"),
                old.persistent.get("coopDirectedCreditsV1:player-a"));
        assertFalse(next.persistent.containsKey("coopDirectedCreditsV1:player-a"));
        assertTrue(engine.addCredits(100));assertEquals(100_100f,old.credits.get());assertEquals(7_000f,next.credits.get());
        var entering=new CoopCreditTransfer.LiveEngine();
        assertTrue(entering.addCredits(200));assertEquals(7_200f,next.credits.get());assertEquals(100_100f,old.credits.get());
    }

    static final class World {
        final MutableValue credits;final Map<String,Object> persistent=new LinkedHashMap<>();
        final Map<String,Object> memory=new LinkedHashMap<>();final List<FleetMemberAPI> ships=new ArrayList<>();
        final SectorAPI sector;
        World(String id,int cash){
            credits=new MutableValue(cash);
            ships.add(api(FleetMemberAPI.class,(m,a)->switch(m){case "getId"->id+"-ship";case "getShipName"->id;default->null;}));
            var data=api(FleetDataAPI.class,(m,a)->switch(m){
                case "getMembersListCopy"->new ArrayList<>(ships);case "getNumMembers"->ships.size();
                case "clear"->{ships.clear();yield null;}case "removeFleetMember"->{ships.remove(a[0]);yield null;}
                case "addFleetMember"->{ships.add((FleetMemberAPI)a[0]);yield null;}default->null;});
            var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->List.of();default->null;});
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->id+"-fleet";
                case "getFleetData"->data;case "getCargo"->cargo;case "isAlive"->true;
                case "getLocation"->new org.lwjgl.util.vector.Vector2f();default->null;});
            var mem=ApiProxies.memory(memory);var listeners=ApiProxies.listenerManager(new ArrayList<>());
            sector=api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;
                case "getPersistentData"->persistent;case "getMemory","getMemoryWithoutUpdate"->mem;
                case "getAllLocations","getStarSystems","getScripts","getTransientScripts","getAllFactions"->List.of();
                case "getListenerManager"->listeners;default->null;});
        }
        List<String> memberIds(){return ships.stream().map(FleetMemberAPI::getId).toList();}
    }
    static <T>T api(Class<T> type,BiFunction<String,Object[],Object> f){return type.cast(Proxy.newProxyInstance(
            type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
                if(m.getName().equals("equals"))return p==a[0];if(m.getName().equals("hashCode"))return System.identityHashCode(p);
                if(m.getName().equals("toString"))return type.getSimpleName();
                Object value=f.apply(m.getName(),a==null?new Object[0]:a);
                return value==null?ProxyDefaults.defaultValue(m.getReturnType()):value;}));}
}

package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import coop.compat.CoopNexMarketCompat;
import coop.net.*;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.lang.reflect.Proxy;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.TestSessions.*;

/** A simulated Prism plugin, not a running Nex campaign; real signatures checked separately. */
class CoopD11BZPrismPipelineTest {
    @TempDir static Path temp;
    static Class<?> fixture;
    @BeforeAll static void buildFixture() throws Exception {
        var source=temp.resolve("exerelin/campaign/submarkets/PrismMarket.java");Files.createDirectories(source.getParent());
        Files.writeString(source,"""
            package exerelin.campaign.submarkets;
            public class PrismMarket extends com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin {
                private final java.util.Set<String> bought=new java.util.TreeSet<>();
                public java.util.List<String> getAlreadyBoughtShips(){return new java.util.ArrayList<>(bought);}
                public void setAlreadyBoughtShips(java.util.Collection<String> ids){bought.clear();bought.addAll(ids);}
                public void addAlreadyBoughtShip(String id){bought.add(id);}
                public void updateCargoPrePlayerInteraction(){setSinceLastCargoUpdate(0);setSinceSWUpdate(0);}
            }
            """);
        Path api=Path.of(BaseSubmarketPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-cp",api.toString(),"-d",temp.toString(),source.toString()));
        var loader=new URLClassLoader(new URL[]{temp.toUri().toURL()},CoopD11BZPrismPipelineTest.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException {
                if(name.equals("exerelin.campaign.submarkets.PrismMarket")) {
                    Class<?> c=findLoadedClass(name);if(c==null)c=findClass(name);if(resolve)resolveClass(c);return c;
                }
                return super.loadClass(name,resolve);
            }
        };
        fixture=loader.loadClass("exerelin.campaign.submarkets.PrismMarket");
    }
    @AfterEach void cleanup(){Global.setSector(null);}
    interface Call {Object get(String method,Object[] args);}
    @SuppressWarnings("unchecked") static <T>T proxy(Class<T> type,Call call){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(p,m,a)->{
        Object value=call.get(m.getName(),a);return value==null?coop.testing.ProxyDefaults.defaultValue(m.getReturnType()):value;});}
    static final class Shop {
        final BaseSubmarketPlugin plugin;
        final Map<String,Integer> wings=new HashMap<>();
        final MarketAPI market;
        final SectorAPI sector;
        Shop()throws Exception {
            plugin=(BaseSubmarketPlugin)fixture.getConstructor().newInstance();
            var data=proxy(FleetDataAPI.class,(n,a)->n.equals("getMembersListCopy")?List.of():null);
            var cargo=proxy(CargoAPI.class,(n,a)->switch(n){
                case "getStacksCopy"->List.of();case "getMothballedShips"->data;
                case "getNumFighters"->wings.getOrDefault((String)a[0],0);
                case "removeFighters"->{wings.merge((String)a[0],-(Integer)a[1],Integer::sum);yield null;}
                default->null;});
            plugin.setCargo(cargo);
            var subref=new java.util.concurrent.atomic.AtomicReference<SubmarketAPI>();
            market=proxy(MarketAPI.class,(n,a)->switch(n){
                case "getId"->"prism";case "hasSubmarket"->CoopNexMarketCompat.PRISM_ID.equals(a[0]);
                case "getSubmarket"->subref.get();case "getSubmarketsCopy"->List.of(subref.get());default->null;});
            var sub=proxy(SubmarketAPI.class,(n,a)->switch(n){
                case "getPlugin"->plugin;case "getSpecId"->CoopNexMarketCompat.PRISM_ID;
                case "getCargo","getCargoNullOk"->cargo;case "getMarket"->market;default->null;});
            subref.set(sub);plugin.init(sub);
            var economy=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")?market:null);
            var persistent=new HashMap<String,Object>();
            sector=proxy(SectorAPI.class,(n,a)->switch(n){case "getEconomy"->economy;case "getPersistentData"->persistent;default->null;});
        }
    }
    @Test void prismOnlyMarketProducesCanonicalSnapshotAndAppliesPurchaseHistoryOnGuest()throws Exception {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());var host=new Shop();Global.setSector(host.sector);
        CoopNexMarketCompat.recordPurchase(host.market,"boss_hull");
        var service=new RecordingNetService(CoopConnectionRole.HOST);var replicator=new CoopCampaignReplicator(service,activeHostSession(),()->1000L);
        replicator.handle(CoopMessages.marketOpen("session-a",1,1000,"prism",CoopMessages.SUBMARKET_ALL,"guest-player"));
        var snapshots=service.sent.stream().filter(m->m.type()==CoopMessages.Type.MARKET_SNAPSHOT).toList();
        assertEquals(1,snapshots.size());assertEquals(1,CoopMessages.requiredPayloadLong(snapshots.get(0),"submarketCount"));
        var guest=new Shop();Global.setSector(guest.sector);CoopNexMarketCompat.recordPurchase(guest.market,"stale");
        new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),activeGuestSession(),()->1000L).handle(snapshots.get(0));
        assertEquals(List.of("boss_hull"),CoopNexMarketCompat.decodeHistory(CoopNexMarketCompat.captureHistory(guest.market)));
    }
    @Test void guestWingPurchaseUpdatesCanonicalStockAndOneTimeHistoryExactlyOnce()throws Exception {
        var host=new Shop();Global.setSector(host.sector);host.wings.put("boss_wing",3);
        var r=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.HOST),activeHostSession(),()->1000L);
        var txn=CoopMessages.marketTxn("session-a",4,1000,"prism",CoopNexMarketCompat.PRISM_ID,"FIGHTER","boss_wing",1,0,"guest-player").withSenderId("guest-player");
        r.handle(txn);r.handle(txn);assertEquals(2,host.wings.get("boss_wing"));
        assertEquals(List.of("boss_wing"),CoopNexMarketCompat.decodeHistory(CoopNexMarketCompat.captureHistory(host.market)));
    }
    @Test void nonexistentWingDoesNotContaminatePurchasedHistory()throws Exception {
        var host=new Shop();Global.setSector(host.sector);
        var r=new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.HOST),activeHostSession(),()->1000L);
        r.handle(CoopMessages.marketTxn("session-a",8,1000,"prism",CoopNexMarketCompat.PRISM_ID,"FIGHTER","missing",1,0,"guest-player").withSenderId("guest-player"));
        assertEquals("[]",CoopNexMarketCompat.captureHistory(host.market));assertTrue(host.wings.isEmpty());
    }
}

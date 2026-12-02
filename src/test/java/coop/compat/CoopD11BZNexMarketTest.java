package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import coop.campaign.CoopStorageUnlock;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BZNexMarketTest {
    // Simulated purchase-history object; actual Prism public signatures are checked separately.
    public static class History {
        final Set<String> ids=new LinkedHashSet<>();
        public List<String> getAlreadyBoughtShips(){return new ArrayList<>(ids);}
        public void setAlreadyBoughtShips(Collection<String> values){ids.clear();ids.addAll(values);}
        public void addAlreadyBoughtShip(String id){ids.add(id);}
    }
    @AfterEach void clear(){Global.setSector(null);}
    @Test void purchasedHullAndWingHistoryRoundTripsWithoutDuplicates() throws Exception {
        var h=new History();CoopNexPublicAccess.invoke(h,"addAlreadyBoughtShip","special_hull");
        CoopNexPublicAccess.invoke(h,"addAlreadyBoughtShip","special_hull");CoopNexPublicAccess.invoke(h,"addAlreadyBoughtShip","special_wing");
        String encoded=CoopNexMarketCompat.encodeHistoryFrom(h);
        assertEquals(List.of("special_hull","special_wing"),CoopNexMarketCompat.decodeHistory(encoded));
        var other=new History();other.ids.add("stale");CoopNexMarketCompat.replaceHistoryOn(other,CoopNexMarketCompat.decodeHistory(encoded));
        assertEquals(h.ids,other.ids);
    }
    @Test void malformedOrOversizedHistoryCannotPartiallyChangeTheNativeSet() throws Exception {
        var h=new History();h.ids.add("keep");
        assertThrows(IllegalArgumentException.class,()->CoopNexMarketCompat.replaceHistoryOn(h,List.of("valid","bad\nline")));
        assertEquals(Set.of("keep"),h.ids);
        assertThrows(IllegalArgumentException.class,()->CoopNexMarketCompat.decodeHistory("{}"));
        assertThrows(IllegalArgumentException.class,()->CoopNexMarketCompat.validateHistory(Collections.nCopies(4097,"a")));
    }
    @Test void optionalHistoryRetainsSnapshotIdentityAndStock() {
        var original=CoopMessages.marketSnapshot("session",7,10,"prism",CoopNexMarketCompat.PRISM_ID,1,"stock").withSenderId("host");
        var message=CoopMessages.withMarketPrismHistory(original,"[\"hull\"]");
        assertEquals(original.type(),message.type());assertEquals(original.senderId(),message.senderId());assertEquals(original.seq(),message.seq());
        assertEquals("stock",CoopMessages.requiredPayloadString(message,"stock"));
        assertEquals(List.of("hull"),CoopNexMarketCompat.decodeHistory(CoopMessages.requiredPayloadString(message,CoopNexMarketCompat.HISTORY_FIELD)));
    }
    @Test void wrongNativePluginCannotBecomeAPrismShop() {
        var market=(MarketAPI)Proxy.newProxyInstance(MarketAPI.class.getClassLoader(),new Class[]{MarketAPI.class},(p,m,a)->m.getName().equals("hasSubmarket")?false:coop.testing.ProxyDefaults.defaultValue(m.getReturnType()));
        assertNull(CoopNexMarketCompat.prism(market));
        assertThrows(IllegalStateException.class,()->CoopNexMarketCompat.captureHistory(market));
    }
    @Test void actualNexFreeStorageIsTemporaryAndNeverWritesPaidUnlockFlags() throws Exception {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        var plugin=(SubmarketPlugin)Class.forName("exerelin.campaign.submarkets.Nex_StoragePlugin").getConstructor().newInstance();
        var owned=new AtomicBoolean(true);var data=new HashMap<String,Object>();
        var subref=new java.util.concurrent.atomic.AtomicReference<SubmarketAPI>();
        var market=(MarketAPI)Proxy.newProxyInstance(MarketAPI.class.getClassLoader(),new Class[]{MarketAPI.class},(p,m,a)->switch(m.getName()){
            case "getId"->"colony";case "isPlayerOwned"->owned.get();case "hasSubmarket"->true;case "getSubmarket"->subref.get();default->coop.testing.ProxyDefaults.defaultValue(m.getReturnType());});
        var sub=(SubmarketAPI)Proxy.newProxyInstance(SubmarketAPI.class.getClassLoader(),new Class[]{SubmarketAPI.class},(p,m,a)->switch(m.getName()){
            case "getMarket"->market;case "getPlugin"->plugin;default->coop.testing.ProxyDefaults.defaultValue(m.getReturnType());});
        subref.set(sub);plugin.init(sub);
        var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPersistentData")?data:coop.testing.ProxyDefaults.defaultValue(m.getReturnType()));
        assertTrue(CoopNexMarketCompat.freeStorage(market));assertTrue(CoopStorageUnlock.isUnlocked(sector,market));
        assertTrue(data.isEmpty());owned.set(false);
        assertFalse(CoopNexMarketCompat.freeStorage(market));assertFalse(CoopStorageUnlock.isUnlocked(sector,market));assertTrue(data.isEmpty());
    }
}

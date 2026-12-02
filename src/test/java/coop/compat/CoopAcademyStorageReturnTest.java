package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyStorageReturnTest {
    final MemoryAPI entityFacts = ApiProxies.memory(new HashMap<>()), marketFacts = ApiProxies.memory(new HashMap<>());
    final Map<String,MemoryAPI> scopes = new HashMap<>(Map.of(MemKeys.LOCAL,entityFacts,MemKeys.MARKET,marketFacts));
    final Set<Object> options = new HashSet<>(Set.of("gaKA_visitStorage6"));
    final AtomicInteger nativeRebuilds = new AtomicInteger(), scopeRefreshes = new AtomicInteger();
    String marketId = "new_maxios";
    Object confirmation;
    com.fs.starfarer.api.characters.PersonAPI contact;
    int marketRefreshes;
    final MarketAPI market = api(MarketAPI.class, (m,a) -> switch (m) {
        case "getId" -> marketId;
        case "getMemory" -> { marketRefreshes++; marketFacts.set("$id",marketId,0f); yield marketFacts; }
        case "getMemoryWithoutUpdate" -> marketFacts;
        default -> null;
    });
    final SectorEntityToken station = api(SectorEntityToken.class, (m,a) -> switch (m) {
        case "getId" -> marketId;
        case "getMarket" -> market;
        case "getActivePerson" -> contact;
        case "getMemoryWithoutUpdate" -> entityFacts;
        case "getMemory" -> entityFacts;
        default -> null;
    });
    final OptionPanelAPI panel = api(OptionPanelAPI.class,(m,a) -> switch (m) {
        case "hasOption" -> options.contains(a[0]);
        case "getOptionDataBeingConfirmed" -> confirmation;
        case "clearOptions" -> { options.clear(); yield null; }
        case "addOption" -> { options.add(a[1]); yield null; }
        default -> null;
    });
    final InteractionDialogAPI dialog = api(InteractionDialogAPI.class,(m,a) -> switch(m) {
        case "getInteractionTarget" -> station;
        case "getOptionPanel" -> panel;
        default -> null;
    });
    final RuleBasedInteractionDialogPluginImpl nativeMarket = new RuleBasedInteractionDialogPluginImpl() {
        public Map<String,MemoryAPI> getMemoryMap() { return scopes; }
        public void updateMemory() { scopeRefreshes.incrementAndGet(); scopes.put(MemKeys.LOCAL,entityFacts); }
        public boolean fireAll(String trigger) {
            assertEquals("PopulateOptions",trigger);
            nativeRebuilds.incrementAndGet();
            options.add("marketOpenCoreUI"); options.add("marketLeave"); return true;
        }
    };
    @Test void militaryBackRegeneratesThePortWhenOnlyLeaveSurvived() {
        marketId = "ancyra_market";
        options.clear();
        options.add("marketLeave");
        CoopStationMarketReturn.ensureMain(dialog,nativeMarket);
        assertEquals(1,marketRefreshes);
        assertEquals(1,nativeRebuilds.get());
        assertTrue(options.contains("marketOpenCoreUI"));
    }

    @Test void genuineTerminalUsesNativeMarketAfterTemporaryFactsExpire() {
        assertTrue(CoopStationMarketReturn.isAcademyMarketReturn(dialog,"gaKA_visitStorage6"));
        scopes.put(MemKeys.LOCAL,marketFacts);
        options.clear(); options.add("nex_special");
        CoopStationMarketReturn.finishAcademyMarketReturn(dialog,nativeMarket);
        assertTrue(options.containsAll(Set.of("marketLeave","marketOpenCoreUI")));
        CoopStationMarketReturn.finishAcademyMarketReturn(dialog,nativeMarket);
        assertEquals(1,nativeRebuilds.get()); assertEquals(1,scopeRefreshes.get());
        assertSame(entityFacts,scopes.get(MemKeys.LOCAL)); assertEquals("main",entityFacts.get("$menuState"));
    }
    @Test void bothFikenhildShuttleExitsRestoreMarketAfterTheirOwnNativeRule() {
        marketId = "fikenhild";
        for (String id : List.of("gaFC_fikenhildLeaveEarly", "gaFC_fikenhildLeaveDone")) {
            assertTrue(CoopStationMarketReturn.isAcademyMarketReturn(dialog,id));
            options.clear();
            options.add("nex_special");
            CoopStationMarketReturn.finishAcademyMarketReturn(dialog,nativeMarket);
            assertTrue(options.containsAll(Set.of("marketOpenCoreUI","marketLeave")));
            CoopStationMarketReturn.finishAcademyMarketReturn(dialog,nativeMarket);
        }
        assertEquals(2,nativeRebuilds.get());
        assertFalse(CoopStationMarketReturn.isAcademyMarketReturn(dialog,"gaFC_fikenhildSiyavongInterruptEnd"));
        assertFalse(CoopStationMarketReturn.isAcademyMarketReturn(dialog,"gaKA_visitStorage6"));
        marketId = "new_maxios";
        assertFalse(CoopStationMarketReturn.isAcademyMarketReturn(dialog,"gaFC_fikenhildLeaveDone"));
    }
    @Test void activeConfirmationIsPreservedWhenShuttleReturns() {
        marketId = "fikenhild";
        assertTrue(CoopStationMarketReturn.isAcademyMarketReturn(dialog,"gaFC_fikenhildLeaveDone"));
        options.clear();
        options.add("originalConfirm");
        confirmation = "originalConfirm";
        CoopStationMarketReturn.finishAcademyMarketReturn(dialog,nativeMarket);
        assertEquals(Set.of("originalConfirm"),options);
        assertEquals(0,scopeRefreshes.get());
    }
    @Test void enteringARealContactRefreshesItsBoundMarketBeforeAnyOptionExists() {
        marketId = "station_kapteyn";
        var facts = ApiProxies.memory(new HashMap<>());
        contact = api(com.fs.starfarer.api.characters.PersonAPI.class,(m,a) ->
                m.equals("getMemoryWithoutUpdate") ? facts : null);
        scopes.put(MemKeys.LOCAL,facts);
        scopes.put(MemKeys.ENTITY,entityFacts);
        options.clear();
        assertFalse(marketFacts.contains("$id"));
        CoopStationMarketReturn.refreshContactMarketFacts(dialog,nativeMarket,station);
        assertEquals("station_kapteyn",marketFacts.get("$id"));
        assertEquals(1,marketRefreshes);
        assertTrue(options.isEmpty());
        assertEquals(0,nativeRebuilds.get());
        scopes.put(MemKeys.LOCAL,entityFacts);
        CoopStationMarketReturn.refreshContactMarketFacts(dialog,nativeMarket,station);
        scopes.put(MemKeys.LOCAL,facts);
        scopes.put(MemKeys.MARKET,entityFacts);
        CoopStationMarketReturn.refreshContactMarketFacts(dialog,nativeMarket,station);
        scopes.put(MemKeys.MARKET,marketFacts);
        contact=null;
        CoopStationMarketReturn.refreshContactMarketFacts(dialog,nativeMarket,station);
        assertEquals(1,marketRefreshes);
    }
    @Test void earlierRewardAndForeignMarketCannotEnterTheReturnPath() {
        assertFalse(CoopStationMarketReturn.isAcademyMarketReturn(dialog,"gaKA_visitStorage5"));
        var another = api(MarketAPI.class,(m,a) -> m.equals("getId") ? "port_tse" : null);
        var target = api(SectorEntityToken.class,(m,a) -> m.equals("getMarket") ? another : null);
        var other = api(InteractionDialogAPI.class,(m,a) -> m.equals("getInteractionTarget") ? target : null);
        assertFalse(CoopStationMarketReturn.isAcademyMarketReturn(other,"gaKA_visitStorage6"));
        assertFalse(entityFacts.contains("$menuState")); assertEquals(0,nativeRebuilds.get());
    }
}

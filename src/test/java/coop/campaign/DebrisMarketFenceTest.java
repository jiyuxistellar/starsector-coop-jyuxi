package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.handshake.CoopChecksum;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class DebrisMarketFenceTest {
    private static final String HOLD = "coop.guestSnapshots.debrisHold.v1";
    private final CoopCommodityCheckoutTest fixture = new CoopCommodityCheckoutTest();
    @AfterEach void reset() { fixture.restore(); }

    @Test void marketGateLeavesTheExitAloneAndReleasesTrade() {
        var room = new CoopCommodityCheckoutTest.Room(Submarkets.SUBMARKET_OPEN);
        var save = room.first.world.save;
        var enabled = new LinkedHashMap<String,Boolean>();
        var options = proxy(OptionPanelAPI.class,(m,a) -> {
            if ("hasOption".equals(m)) return true;
            if ("setEnabled".equals(m)) enabled.put((String)a[0],(Boolean)a[1]);
            return null;
        });
        var dialog = proxy(InteractionDialogAPI.class,(m,a) -> "getOptionPanel".equals(m) ? options : null);
        var ui = proxy(CampaignUIAPI.class,(m,a) -> "getCurrentInteractionDialog".equals(m) ? dialog : null);
        Global.setSector(proxy(SectorAPI.class,(m,a) -> switch (m) {
            case "getPersistentData" -> save;
            case "getCampaignUI" -> ui;
            default -> null;
        }));
        save.put(HOLD,"unreadable");
        room.first.rep.tickMarketSyncGate();
        assertEquals(false,enabled.get("marketOpenCargo"));
        assertEquals(false,enabled.get("marketOpenRefit"));
        assertNull(enabled.get("marketLeave"));
        save.remove(HOLD);
        room.first.rep.tickMarketSyncGate();
        assertEquals(true,enabled.get("marketOpenCargo"));
        assertEquals(true,enabled.get("marketOpenRefit"));
        assertNull(enabled.get("marketLeave"));
    }

    @Test void alreadyReportedLocalTradeIsParkedAcrossControllerRestart() {
        var room = new CoopCommodityCheckoutTest.Room(Submarkets.SUBMARKET_OPEN);
        var a = room.first;
        a.world.save.put(HOLD,"unreadable");
        a.nativeTrade(Map.of("supplies",2f),Map.of(),-100f);
        assertTrue(a.net.take().isEmpty());
        a = a.reload();
        Global.setSector(a.world.sector);
        a.rep.tickMarketSyncGate();
        assertTrue(a.net.take().isEmpty());
        a.world.save.remove(HOLD);
        a.rep.tickMarketSyncGate();
        room.forward(a,room.host);
        assertEquals(3f,room.host.world.shelf.amounts.get("supplies"));
        assertEquals(400f,a.world.hold.wallet.get());
        assertEquals(2f,a.world.hold.amounts.get("supplies"));
    }

    @Test void hostStopsDelayedOrderOnlyForHeldPlayerThenReplaysItOnce() {
        var room = new CoopCommodityCheckoutTest.Room(Submarkets.SUBMARKET_OPEN);
        var a = room.first;
        var b = room.second;
        var h = room.host;
        a.nativeTrade(Map.of("supplies",2f),Map.of(),-100f);
        var delayed = a.net.take().get(0);
        var row = Map.of("owner","A","state","PREPARED");
        var key = "coop.career.debrisOperations.v1";
        h.world.save.put(key,Map.of("op",json(Map.of("data",row,"hash",CoopChecksum.sha256Text(json(row))))));
        room.deliver(delayed,h);
        assertTrue(h.net.take().isEmpty());
        assertEquals(5f,h.world.shelf.amounts.get("supplies"));
        b.nativeTrade(Map.of("supplies",1f),Map.of(),-50f);
        room.forward(b,h);
        assertEquals(4f,h.world.shelf.amounts.get("supplies"));
        h.world.save.remove(key);
        room.deliver(delayed,h);
        room.deliver(delayed,h);
        assertEquals(2f,h.world.shelf.amounts.get("supplies"));
        assertEquals(400f,a.world.hold.wallet.get());
        assertEquals(450f,b.world.hold.wallet.get());
    }
}

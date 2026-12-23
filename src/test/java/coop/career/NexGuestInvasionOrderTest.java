package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel.OffensiveOutcome;
import exerelin.campaign.intel.invasion.InvasionIntel;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGuestInvasionOrderTest {
    private static final String ORDER_A = "10000000-1000-4000-8000-000000000001";
    private static final String ORDER_B = "10000000-1000-4000-8000-000000000002";

    @Test void anUnlaunchedOrderCanBeWithdrawnBeforeOrWhileTheOriginalFeeIsInFlight() {
        try (var f = new World()) {
            f.order(ORDER_A,"A","hegemony",400,200,60_000,"PAYING","");
            f.order(ORDER_B,"B","tritachyon",800,300,105_000,"PAYING","");
            var a = f.card("A");
            var b = f.card("B");
            String withdraw = a.choices().stream().filter(choice -> choice.id().equals("CANCEL_UNSTARTED"))
                    .findFirst().orElseThrow().id();
            assertEquals("本人委任不可用",f.invasions.execute("B",a,withdraw));
            f.invasions.execute("A",a,withdraw);
            assertEquals("CANCELLED",f.card("A").state());
            assertFalse(f.book.isQueued(f.fee(ORDER_A)));

            f.book.queue(new CareerTransfers.Effect(f.fee(ORDER_B),"B","CREDITS","","",-105_000));
            f.invasions.execute("B",b,withdraw);
            assertEquals("CANCELLING",f.card("B").state());
            f.book.acknowledge("A",f.fee(ORDER_B),"APPLIED");
            f.reopen();
            f.invasions.advance();
            assertEquals("CANCELLING",f.card("B").state());
            assertTrue(f.runs.isEmpty());

            f.book.acknowledge("B",f.fee(ORDER_B),"APPLIED");
            f.invasions.advance();
            f.invasions.advance();
            var refund = f.book.pending("B").get(0);
            assertEquals(105_000,refund.quantity());
            assertTrue(refund.id().endsWith(".refund"));
            assertTrue(f.book.pending("A").isEmpty());
            assertTrue(f.runs.isEmpty());
            f.book.acknowledge("B",refund.id(),"APPLIED");
            f.reopen();
            f.invasions.advance();
            assertEquals("REFUNDED",f.card("B").state());
            assertTrue(f.book.pending("B").isEmpty());
        }
    }

    @Test void twoOriginalNativeInvasionsKeepTheirOwnSponsorStageAndRefundAfterReload() throws Exception {
        try (var f = new World()) {
            f.order(ORDER_A,"A","hegemony",400,200,60_000,"ACTIVE","route-a");
            f.order(ORDER_B,"B","tritachyon",800,300,105_000,"ACTIVE","route-b");
            f.nativeOutcome(ORDER_A,"route-a",1,OffensiveOutcome.MARKET_NO_LONGER_EXISTS);
            f.nativeOutcome(ORDER_B,"route-b",2,OffensiveOutcome.NOT_ENOUGH_REACHED);
            assertTrue(f.card("A").detail().contains("hegemony"));
            assertTrue(f.card("A").detail().contains("400 舰队点数"));
            assertTrue(f.card("B").detail().contains("tritachyon"));
            assertTrue(f.card("B").detail().contains("800 舰队点数"));
            f.reopen();
            f.invasions.advance();
            f.invasions.advance();
            assertEquals(List.of(60_000),f.book.pending("A").stream().map(CareerTransfers.Effect::quantity).toList());
            assertEquals(List.of(70_350),f.book.pending("B").stream().map(CareerTransfers.Effect::quantity).toList());
            assertTrue(f.book.pending("H").isEmpty());
            f.invasions.advance();
            assertEquals(1,f.book.pending("A").size());
            assertEquals(1,f.book.pending("B").size());
        }
    }

    private static final class World implements AutoCloseable {
        final SectorAPI previous = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final Map<String,Object> save = new LinkedHashMap<>();
        final Map<String,RaidIntel> runs = new LinkedHashMap<>();
        final Map<String,MarketAPI> targets = new LinkedHashMap<>();
        final Map<String,MarketAPI> sources = new LinkedHashMap<>();
        final MarketAPI market = proxy(MarketAPI.class,(name,args) -> switch (name) {
            case "getId", "getName" -> "original-market";
            case "getFactionId" -> "pirates";
            case "isInEconomy" -> true;
            default -> null;
        });
        final SectorAPI sector;
        CareerTransfers book;
        NexGuestInvasions invasions;

        World() {
            var mods = proxy(ModManagerAPI.class,(name,args) -> switch (name) {
                case "isModEnabled" -> true;
                case "getModSpec" -> proxy(ModSpecAPI.class,(method,values) -> "getVersion".equals(method) ? switch ((String)args[0]) {
                    case "nexerelin" -> "0.12.2d";
                    case "lw_lazylib" -> "3.0.0";
                    case "MagicLib" -> "1.5.6";
                    default -> null;
                } : null);
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> switch (name) {
                case "getModManager" -> mods;
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            var economy = proxy(EconomyAPI.class,(name,args) -> switch (name) {
                case "getMarket" -> "original-market".equals(args[0]) ? market : null;
                case "getMarketsCopy" -> List.of();
                default -> null;
            });
            sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
            save.put("coop.nex.guestInvasions.native.v1",runs);
            save.put("coop.nex.guestInvasions.target.v1",targets);
            save.put("coop.nex.guestInvasions.source.v1",sources);
            reopen();
        }

        void reopen() {
            book = new CareerTransfers(save,"H");
            invasions = new NexGuestInvasions(sector,"H",book);
        }

        void order(String id,String actor,String sponsor,int fp,int marines,int fee,String phase,String route) {
            CareerBoard.table(save,"nex.guestInvasions").put(id,json(Map.ofEntries(
                    Map.entry("id",id),Map.entry("actor",actor),Map.entry("sponsor",sponsor),
                    Map.entry("source","original-port"),Map.entry("target","original-market"),Map.entry("defender","pirates"),
                    Map.entry("fee",fee),Map.entry("state",phase),Map.entry("outcome",""),
                    Map.entry("refund",0),Map.entry("route",route),Map.entry("fp",fp),Map.entry("marines",marines))));
            targets.put(id,market);
        }

        void nativeOutcome(String id,String route,int stage,OffensiveOutcome outcome) throws Exception {
            var authority = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            authority.setAccessible(true);
            var intel = (InvasionIntel)((sun.misc.Unsafe)authority.get(null)).allocateInstance(InvasionIntel.class);
            NativeContactProductionLifecycleTest.field(BaseIntelPlugin.class,intel,"ended",true);
            NativeContactProductionLifecycleTest.field(RaidIntel.class,intel,"currentStage",stage);
            NativeContactProductionLifecycleTest.field(RaidIntel.class,intel,"sid",route);
            NativeContactProductionLifecycleTest.field(OffensiveFleetIntel.class,intel,"outcome",outcome);
            NativeContactProductionLifecycleTest.field(OffensiveFleetIntel.class,intel,"target",market);
            runs.put(id,intel);
        }

        String fee(String id) { return NexGuestInvasions.PREFIX + id + ".fee"; }

        CareerBoard.Card card(String player) {
            return invasions.cards(player).stream().filter(row -> row.id().startsWith(NexGuestInvasions.PREFIX + "order."))
                    .findFirst().orElseThrow();
        }

        @Override public void close() {
            Global.setSector(previous);
            Global.setSettings(previousSettings);
        }
    }
}

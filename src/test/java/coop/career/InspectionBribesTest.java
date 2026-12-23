package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.events.HegemonyHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIActionStage;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIOrdersInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import coop.net.CoopJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.BRIBE;
import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.COMPLY;
import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.RESIST;
import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.HegemonyInspectionOutcome.BRIBED;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class InspectionBribesTest {
    private static final String EVENT = "stock-inspection";
    private SectorAPI previous;

    @BeforeEach void rememberSector() { previous = Global.getSector(); }
    @AfterEach void restoreSector() { Global.setSector(previous); }

    @Test void oneAuthenticatedPayerFundsTheStockOrderAndItsActualArrival() throws Exception {
        var f = new Fixture();
        var card = f.card();
        int quote = (int) (1.5 * HIOrdersInteractionDialogPluginImpl.BRIBE_MULT);
        assertEquals("支付 " + quote + " 信用点和 1 故事点", card.choices().get(0).label());
        assertEquals("贿赂申请已记录，等待本人费用回执", f.apply("A", "offer", card));
        assertEquals("可用操作已变化，请刷新", f.apply("B", "race", card));
        assertEquals("贿赂申请已记录，等待本人费用回执", f.apply("A", "offer", card));
        f.tick();
        var money = f.debit("CREDITS");
        var story = f.debit("STORY");
        assertEquals(-quote, money.quantity());
        assertEquals(-1, story.quantity());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertTrue(f.transfers.pending("host").isEmpty());
        f.transfers.acknowledge("B", money.id(), "APPLIED");
        assertEquals("PENDING", f.transfers.status(money.id()));
        f.ack(money, "APPLIED");
        f.tick();
        assertEquals(COMPLY, f.intel.getOrders());
        f.ack(story, "APPLIED");
        f.reload();
        f.tick();
        f.tick();
        assertEquals(BRIBE, f.intel.getOrders());
        assertEquals(quote, f.intel.getInvestedCredits());
        assertEquals("A", f.card().owner());
        assertEquals("已下达贿赂命令", f.card().state());
        assertTrue(f.card().choices().isEmpty());
        assertNull(f.intel.getOutcome());
        f.action.performRaid(null, f.target);
        assertEquals(BRIBED, f.intel.getOutcome());
        assertFalse(f.action.canRaid(null, f.target));
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test void refundsOnlyConfirmedDebitsAndAllowsASecondPayerAfterCleanRefund() throws Exception {
        var f = new Fixture();
        f.apply("A", "offer", f.card());
        f.tick();
        var paid = f.debit("CREDITS");
        f.ack(paid, "APPLIED");
        f.ack(f.debit("STORY"), "REFUSED");
        f.intel.setOrders(RESIST);
        f.tick();
        var refund = f.transfers.pending("A").get(0);
        assertEquals("CREDITS", refund.kind());
        assertEquals(-paid.quantity(), refund.quantity());
        assertEquals("退回本人已付费用", f.card().state());
        f.reload();
        f.ack(refund, "APPLIED");
        f.tick();
        assertEquals("未成交，可重新提议", f.card().state());
        assertEquals(RESIST, f.intel.getOrders());
        assertEquals(0, f.intel.getInvestedCredits());
        assertEquals("贿赂申请已记录，等待本人费用回执", f.apply("B", "retry", f.card()));
        f.tick();
        assertTrue(f.transfers.pending("A").isEmpty());
        assertEquals(2, f.transfers.pending("B").size());
        assertTrue(f.transfers.pending("B").stream().noneMatch(effect -> effect.id().equals(paid.id())));
    }

    @Test void revalidatesQuoteAndColonyBeforeAnyCharge() throws Exception {
        for (boolean priceChange : List.of(true, false)) {
            var f = new Fixture();
            assertEquals("贿赂申请已记录，等待本人费用回执", f.apply("A", "offer", f.card()));
            if (priceChange) f.attempts++;
            else f.canonicalMarket = f.origin;
            f.tick();
            assertTrue(f.transfers.pending("A").isEmpty());
            assertEquals(COMPLY, f.intel.getOrders());
            assertEquals("REFUNDED", f.row().get("phase"));
        }
    }

    @Test void interruptedInvestmentFinishesOnceOrRollsBackAfterArrival() throws Exception {
        for (boolean arrives : List.of(false, true)) {
            var f = new Fixture();
            f.apply("A", "offer", f.card());
            f.tick();
            var debit = f.debit("CREDITS");
            f.ack(debit, "APPLIED");
            f.ack(f.debit("STORY"), "APPLIED");
            var saved = f.row();
            saved.put("phase", "APPLYING");
            f.journal().put(EVENT, json(saved));
            f.intel.setInvestedCredits(-debit.quantity());
            if (arrives) f.intel.setEnteredSystem(true);
            f.reload();
            f.tick();
            f.tick();
            if (arrives) {
                assertEquals(COMPLY, f.intel.getOrders());
                assertEquals(0, f.intel.getInvestedCredits());
                assertEquals(List.of(1, -debit.quantity()), f.transfers.pending("A").stream()
                        .map(CareerTransfers.Effect::quantity).sorted().toList());
                assertEquals("REFUNDING", f.row().get("phase"));
            } else {
                assertEquals(BRIBE, f.intel.getOrders());
                assertEquals(-debit.quantity(), f.intel.getInvestedCredits());
                assertTrue(f.transfers.pending("A").isEmpty());
                assertEquals("APPLIED", f.row().get("phase"));
            }
        }
    }

    @Test void completedNativeOrderRequiresTheSavedInvestmentMarkerToAttributeIt() throws Exception {
        for (String phase : List.of("APPLYING", "INVESTED")) {
            var f = new Fixture();
            f.apply("A", "offer", f.card());
            f.tick();
            var debit = f.debit("CREDITS");
            f.ack(debit, "APPLIED");
            f.ack(f.debit("STORY"), "APPLIED");
            var saved = f.row();
            saved.put("phase", phase);
            f.journal().put(EVENT, json(saved));
            f.intel.setOrders(BRIBE);
            f.intel.setInvestedCredits(-debit.quantity());
            f.reload();
            f.tick();
            assertEquals(phase.equals("INVESTED") ? "APPLIED" : "REVIEW", f.row().get("phase"));
            assertTrue(f.transfers.pending("A").isEmpty());
            if (phase.equals("INVESTED")) {
                assertTrue(f.card().choices().isEmpty());
            } else {
                assertEquals(List.of("RECHECK"),f.card().choices().stream().map(CareerBoard.Choice::id).toList());
                assertTrue(f.board.view("B").get(0).choices().isEmpty());
                assertEquals("等待原检查命令的执行凭据",f.bribes.recheck(EVENT,"A",f.intel));
                assertEquals("REVIEW",f.row().get("phase"));
                assertEquals(-debit.quantity(),f.intel.getInvestedCredits());
            }
        }
    }

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final HegemonyInspectionIntel intel;
        final HIActionStage action;
        final MarketAPI target, origin;
        final SectorAPI sector;
        MarketAPI canonicalMarket;
        int attempts = 1;
        CareerTransfers transfers;
        CareerBoard board;
        InspectionBribes bribes;

        Fixture() throws Exception {
            var hegemony = faction(Factions.HEGEMONY);
            target = market("original-colony", faction(Factions.PLAYER));
            origin = market("origin", hegemony);
            canonicalMarket = target;
            var economy = proxy(EconomyAPI.class, (name, args) -> name.equals("getMarket") ? canonicalMarket : null);
            var memory = proxy(MemoryAPI.class, (name, args) -> {
                if (name.equals("contains")) return false;
                if (!name.equals("getInt")) return null;
                assertEquals(HegemonyHostileActivityFactor.INSPECTION_ATTEMPTS, args[0]);
                return attempts;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getEconomy" -> economy;
                case "getPlayerMemoryWithoutUpdate", "getMemoryWithoutUpdate" -> memory;
                case "getPersistentData" -> saved;
                default -> null;
            });
            Global.setSector(sector);
            var access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            intel = (HegemonyInspectionIntel) ((sun.misc.Unsafe) access.get(null)).allocateInstance(HegemonyInspectionIntel.class);
            action = new HIActionStage(intel, target);
            setField("action", action);
            setField("target", target);
            setField("from", origin);
            setField("faction", hegemony);
            setField("stages", Arrays.asList(null, null, action));
            setField("failStage", -1);
            setField("sid", "original-route");
            intel.setOrders(COMPLY);
            reload();
        }

        void reload() {
            transfers = new CareerTransfers(saved, "campaign");
            bribes = new InspectionBribes(sector, new InspectionOrders(sector, "host", Map::of), transfers);
            board = new CareerBoard(saved, new CareerBoard.Actions() {
                public List<CareerBoard.Card> view(String player) { return bribes.cards(player,Map.of(EVENT, intel)); }
                public String execute(String player, CareerBoard.Card card, String choice) { return bribes.request(EVENT, player, intel); }
            });
        }

        CareerBoard.Card card() { return board.view("A").get(0); }
        String apply(String actor, String request, CareerBoard.Card card) { return board.apply(actor, request, card.id(), card.revision(), "BRIBE"); }
        void tick() { bribes.advance(Map.of(EVENT, intel)); }
        CareerTransfers.Effect debit(String kind) {
            return transfers.pending("A").stream().filter(effect -> effect.kind().equals(kind) && effect.quantity() < 0)
                    .findFirst().orElseThrow();
        }
        void ack(CareerTransfers.Effect effect, String status) { transfers.acknowledge(effect.player(), effect.id(), status); }
        Map<String, String> journal() { return CareerBoard.table(saved, "inspectionBribes"); }
        Map<String, Object> row() { return CoopJson.parseObject(journal().get(EVENT)); }

        void setField(String name, Object value) throws Exception {
            for (Class<?> type = intel.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    var field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    field.set(intel, value);
                    return;
                } catch (NoSuchFieldException absent) {
                    // Continue to the stock superclass.
                }
            }
            throw new NoSuchFieldException(name);
        }
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "isHostileTo" -> false;
            default -> null;
        });
    }

    private static MarketAPI market(String id, FactionAPI faction) {
        var system = proxy(StarSystemAPI.class, (name, args) -> null);
        var entity = proxy(SectorEntityToken.class, (name, args) -> name.equals("getId") ? id + "-entity" : null);
        return proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getFaction" -> faction;
            case "getFactionId" -> faction.getId();
            case "getStarSystem" -> system;
            case "getPrimaryEntity" -> entity;
            case "isInEconomy", "isPlayerOwned" -> true;
            case "isPlanetConditionMarketOnly" -> false;
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> answer.apply(method.getName(), args);
                }));
    }
}

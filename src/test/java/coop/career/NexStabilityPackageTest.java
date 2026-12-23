package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_StabilizePackage;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexStabilityPackageTest {
    @Test void theAuthorizedPackageSurvivesLostDockUiAndAChangedOfficialRefundsOnlyTheOtherPayer() throws Exception {
        try (var world = new NexFleetDispatchFixture()) {
            var first = world.port("original", Factions.HEGEMONY, 4, true);
            var second = world.port("second", Factions.TRITACHYON, 5, true);
            world.unrest.get(first).setPenalty(8);
            world.unrest.get(second).setPenalty(9);
            int originalRelief = Nex_StabilizePackage.getStabilizePackageEffect(first);
            installOfficial(world, first, "official-a");
            installOfficial(world, second, "official-b");
            var a = new Payer("A", first);
            var b = new Payer("B", second);
            var dock = new HashMap<String, String>();
            dock.put("A", first.getId());
            dock.put("B", second.getId());
            var book = new CareerTransfers(world.save, "host");
            var desk = new NexStabilityPackages(world.sector, (person, port) -> port.equals(dock.get(person)), book);
            desk.visit("A", Map.of("dockMarket", first.getId(), "stabilityOfficial", "official-a"));
            desk.visit("B", Map.of("dockMarket", second.getId(), "stabilityOfficial", "official-b"));
            var aid = desk.cards("A").get(0);
            var changed = desk.cards("B").get(0);
            assertNotEquals(aid.detail(), changed.detail());
            assertEquals("港口、官员或报价已变化", desk.execute("B", aid, "deliver"));
            assertEquals("正在核对本人货舱与星币", desk.execute("A", aid, "deliver"));
            assertEquals("正在核对本人货舱与星币", desk.execute("B", changed, "deliver"));
            desk.advance();
            var aCosts = book.pending("A");
            var bCosts = book.pending("B");
            assertTrue(aCosts.stream().anyMatch(e -> "CREDITS".equals(e.kind()) && e.quantity() == -Nex_StabilizePackage.getNeededCredits(first)));
            assertTrue(bCosts.stream().anyMatch(e -> "CREDITS".equals(e.kind()) && e.quantity() == -Nex_StabilizePackage.getNeededCredits(second)));
            aCosts.forEach(effect -> a.pay(book, effect));
            var prepaid = bCosts.stream().filter(e -> "CREDITS".equals(e.kind())).findFirst().orElseThrow();
            b.pay(book, prepaid);
            world.marketOwners.put(second, Factions.DIKTAT);
            bCosts.stream().filter(e -> e != prepaid).forEach(e -> book.acknowledge("B", e.id(), "REFUSED"));

            dock.clear();
            CoopGuestMirrorHandle.clear();
            var reopened = new NexStabilityPackages(world.sector, (person, port) -> false, new CareerTransfers(world.save, "host"));
            reopened.advance();
            assertEquals(8 - originalRelief, world.unrest.get(first).getPenalty());
            assertEquals(9, world.unrest.get(second).getPenalty());
            assertTrue(first.getMemoryWithoutUpdate().getBoolean(Nex_StabilizePackage.MEMORY_KEY_RECENT));
            assertFalse(second.getMemoryWithoutUpdate().getBoolean(Nex_StabilizePackage.MEMORY_KEY_RECENT));
            var standing = book.pending("A");
            assertEquals(2, standing.size());
            assertTrue(standing.stream().allMatch(e -> NexStabilityPackages.REP.equals(e.kind()) && e.payload().contains("official-a")));
            var refund = book.pending("B");
            assertEquals(1, refund.size());
            assertEquals(-prepaid.quantity(), refund.get(0).quantity());
            b.pay(book, refund.get(0));
            reopened.advance();
            reopened.advance();
            assertTrue(book.pending("H").isEmpty());
            assertTrue(book.pending("B").isEmpty());
            assertEquals(300_000f, b.credits.get());
            assertEquals(300_000f - Nex_StabilizePackage.getNeededCredits(first), a.credits.get());
            assertEquals(8 - originalRelief, world.unrest.get(first).getPenalty());
        }
    }

    private static void installOfficial(NexFleetDispatchFixture world, MarketAPI market, String id) {
        var faction = market.getFaction();
        var official = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getMarket" -> market;
            case "getFaction" -> faction;
            case "getPostId" -> Ranks.POST_ADMINISTRATOR;
            default -> null;
        });
        world.peopleAtPort.put(market,List.of(official));
    }

    private static final class Payer {
        final String id;
        final MutableValue credits = new MutableValue(300_000f);
        final Map<String, Float> goods = new HashMap<>();
        final CampaignFleetAPI fleet;
        final CareerTransfers local = new CareerTransfers(new HashMap<>(), "personal");

        Payer(String id, MarketAPI market) {
            this.id = id;
            var cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> credits;
                case "getCommodityQuantity" -> goods.getOrDefault(args[0], 10_000f);
                case "removeCommodity" -> { goods.put((String)args[0],goods.getOrDefault(args[0],10_000f)-(Float)args[1]); yield null; }
                case "addCommodity" -> { goods.put((String)args[0],goods.getOrDefault(args[0],10_000f)+(Float)args[1]); yield null; }
                default -> null;
            });
            var roster = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of() : null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> roster;
                case "getContainingLocation" -> market.getContainingLocation();
                case "getLocation" -> market.getPrimaryEntity().getLocation();
                case "isAlive" -> true;
                default -> null;
            });
            CoopGuestMirrorHandle.publish(id, fleet);
        }

        void pay(CareerTransfers host,CareerTransfers.Effect effect) {
            assertEquals("APPLIED",local.apply(id,effect,fleet));
            host.acknowledge(id,effect.id(),"APPLIED");
        }
    }
}

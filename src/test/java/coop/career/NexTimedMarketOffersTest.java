package coop.career;

import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.colony.CoopColonyProvenance;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.econ.TributeCondition;
import exerelin.campaign.intel.diplomacy.AllianceOfferIntel;
import exerelin.campaign.intel.diplomacy.RequestMarketIntel;
import exerelin.campaign.intel.diplomacy.TributeIntel;
import exerelin.campaign.intel.missions.ConquestMissionIntel;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.career.NexTimedDiplomacyTest.*;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexTimedMarketOffersTest {
    @Test void twoOriginalAlliancesAreMergedOnlyByTheFactionRulerAndOnlyOnce() throws Exception {
        try (var f = new Fixture()) {
            var left = new NexCollectivePeaceTest.CaseAlliance("First", RECIPIENT, FRIEND);
            var right = new NexCollectivePeaceTest.CaseAlliance("Second", SPONSOR, OTHER);
            left.createIntel(RECIPIENT, FRIEND);
            right.createIntel(SPONSOR, OTHER);
            var manager = new NexCollectivePeaceTest.CaseManager();
            manager.add(f.save, left);
            manager.add(f.save, right);

            var offer = new AllianceOfferIntel(SPONSOR, left, right);
            offer.init();
            var ruler = f.card("H", "结盟或合并联盟");
            var observer = f.card("A", "结盟或合并联盟");
            assertEquals("这份提案不属于本人势力", f.board.act("B", ruler, "accept"));
            assertEquals("已登记本人的外交意见", f.board.act("A", observer, "yes"));
            assertEquals(Set.of(RECIPIENT, FRIEND), left.getMembersCopy());
            f.reload();
            assertEquals(ruler.id(), f.card("H", "结盟或合并联盟").id());
            assertEquals("房主已答复提案", f.board.act("H", ruler, "accept"));
            assertEquals(1, offer.getState());
            assertEquals(Set.of(RECIPIENT, FRIEND, SPONSOR, OTHER), left.getMembersCopy());
            assertTrue(right.getMembersCopy().isEmpty());
            for (String faction : left.getMembersCopy()) assertSame(left, AllianceManager.getFactionAlliance(faction));
            assertEquals("提案已到期或结案", f.board.act("H", ruler, "accept"));
        }
    }

    @Test void tributeIncomeAndTheStandingPenaltyGoOnlyWithTheOwnersOriginalMarket() throws Exception {
        try (var f = new Fixture()) {
            var alpha = new Port(f, "alpha", "A");
            var beta = new Port(f, "beta", "B");
            var first = new TributeIntel(SPONSOR, alpha.market);
            var second = new TributeIntel(SPONSOR, beta.market);
            first.init();
            second.init();
            var start = f.card("B", "殖民地贡赋");
            assertEquals(beta.market.getId(), start.target());
            assertEquals("这份提案不属于本人势力", f.board.act("A", start, "accept"));
            assertEquals("本人已答复原生提案", f.board.act("B", start, "accept"));
            assertEquals(1, second.getState());
            assertEquals(.8f, beta.income.getModifiedValue(), .0001f);
            assertEquals(1f, alpha.income.getModifiedValue(), .0001f);
            assertEquals(0, first.getState());

            f.reload();
            var ongoing = f.card("B", "殖民地贡赋");
            assertEquals(List.of("cancelTribute"), ongoing.choices().stream().map(CareerBoard.Choice::id).toList());
            assertEquals("提案已到期或结案", f.board.act("B", start, "accept"));
            assertEquals("本人已答复原生提案", f.board.act("B", ongoing, "cancelTribute"));
            assertEquals(-1, second.getState());
            assertTrue(TributeIntel.hasRejectedTribute(SPONSOR, beta.market));
            assertFalse(TributeIntel.hasRejectedTribute(SPONSOR, alpha.market));
            assertEquals(1f, beta.income.getModifiedValue(), .0001f);
            f.reload();
            var transfers = new CareerTransfers(f.save, "H");
            assertEquals(1, transfers.pending("B").size());
            assertEquals(PersonalStoryStanding.KIND, transfers.pending("B").get(0).kind());
            assertTrue(transfers.pending("A").isEmpty());
            assertTrue(transfers.pending("H").isEmpty());
        }
    }

    @Test void anotherSeatMayRecommendButOnlyTheProvenOwnerCanTransferAndReceiveCompensation() throws Exception {
        try (var f = new Fixture()) {
            f.commissions.remove("A");
            var alpha = new Port(f, "alpha", "A");
            var beta = new Port(f, "beta", "B");
            var refused = new RequestMarketIntel(alpha.market, OTHER);
            var approved = new RequestMarketIntel(beta.market, SPONSOR);
            refused.init();
            approved.init();
            var own = f.card("B", "请求移交市场");
            assertEquals("beta", own.target());
            assertEquals("这份提案不属于本人势力", f.board.act("A", own, "accept"));
            assertEquals("已登记本人的外交意见", f.board.act("A", own, "yes"));
            assertEquals(Factions.PLAYER, beta.faction);
            var first = f.board.cards("A").stream().filter(c -> "alpha".equals(c.target())).findFirst().orElseThrow();
            assertEquals("本人已答复原生提案", f.board.act("A", first, "reject"));
            assertEquals(-1, refused.getState());
            assertEquals(Factions.PLAYER, alpha.faction);

            var expected = ConquestMissionIntel.calculateReward(beta.market, true);
            assertTrue(expected > 0);
            f.reload();
            assertEquals(own.id(), f.card("B", "请求移交市场").id());
            assertEquals("本人已答复原生提案", f.board.act("B", own, "accept"));
            assertEquals(1, approved.getState());
            assertEquals(SPONSOR, beta.faction);
            assertEquals(SPONSOR, beta.entityFaction);
            assertFalse(beta.market.isPlayerOwned());
            assertNull(CoopColonyProvenance.owner(beta.market));
            assertEquals("A", CoopColonyProvenance.owner(alpha.market));
            f.reload();
            assertEquals("提案已到期或结案", f.board.act("B", own, "accept"));
            var transfers = new CareerTransfers(f.save, "H");
            assertEquals(2, transfers.pending("B").size());
            assertEquals(expected, transfers.pending("B").stream().filter(t -> "CREDITS".equals(t.kind())).findFirst().orElseThrow().quantity());
            assertTrue(transfers.pending("A").isEmpty());
            assertTrue(transfers.pending("H").isEmpty());
        }
    }

    private static final class Port {
        final MarketAPI market;
        final MutableStat income = new MutableStat(1f);
        final Map<String, MarketConditionAPI> conditions = new HashMap<>();
        final Set<String> submarkets = new HashSet<>();
        String faction = Factions.PLAYER;
        String entityFaction = Factions.PLAYER;
        boolean playerOwned = true;

        Port(Fixture f, String id, String owner) {
            var local = memory(new HashMap<>());
            var regionMemory = memory(new HashMap<>(Map.of(MemFlags.CLAIMING_FACTION, SPONSOR)));
            var region = proxy(LocationAPI.class, (key, args) -> "getMemoryWithoutUpdate".equals(key) ? regionMemory : null);
            MarketAPI[] reference = new MarketAPI[1];
            var entity = proxy(SectorEntityToken.class, (key, args) -> switch (key) {
                case "getMarket" -> reference[0];
                case "getContainingLocation" -> region;
                case "setFaction" -> { entityFaction = (String) args[0]; yield null; }
                case "getMemoryWithoutUpdate" -> local;
                default -> null;
            });
            var comm = proxy(CommDirectoryAPI.class, (key, args) -> "getEntriesCopy".equals(key) ? List.of() : null);
            var tariff = new MutableStat(.3f);
            market = proxy(MarketAPI.class, (key, args) -> switch (key) {
                case "getId", "getName" -> id;
                case "getFaction" -> f.factions.get(faction);
                case "getFactionId" -> faction;
                case "setFactionId" -> { faction = (String) args[0]; yield null; }
                case "isPlayerOwned" -> playerOwned;
                case "setPlayerOwned" -> { playerOwned = (Boolean) args[0]; yield null; }
                case "getMemoryWithoutUpdate" -> local;
                case "getPrimaryEntity" -> entity;
                case "getConnectedEntities" -> new HashSet<>(Set.of(entity));
                case "getCommDirectory" -> comm;
                case "getSize" -> 4;
                case "getStabilityValue" -> 10f;
                case "isInEconomy" -> true;
                case "getNetIncome" -> 500f * income.getModifiedValue();
                case "getIncomeMult" -> income;
                case "getTariff" -> tariff;
                case "getIndustries", "getSubmarketsCopy" -> List.of();
                case "hasCondition" -> conditions.containsKey(args[0]);
                case "getCondition", "getSpecificCondition" -> conditions.get(args[0]);
                case "addCondition" -> {
                    var conditionId = (String) args[0];
                    if (TributeCondition.CONDITION_ID.equals(conditionId)) {
                        var plugin = new TributeCondition();
                        var condition = proxy(MarketConditionAPI.class, (field, unused) -> "getPlugin".equals(field) ? plugin : null);
                        conditions.put(conditionId, condition);
                        plugin.init(reference[0], condition);
                        plugin.apply(conditionId);
                    }
                    yield conditionId;
                }
                case "removeCondition" -> {
                    var removed = conditions.remove(args[0]);
                    if (removed != null) removed.getPlugin().unapply((String) args[0]);
                    yield null;
                }
                case "hasSubmarket" -> submarkets.contains(args[0]);
                case "getSubmarket" -> submarkets.contains(args[0]) ? proxy(SubmarketAPI.class, (name, unused) -> null) : null;
                case "addSubmarket" -> { submarkets.add((String) args[0]); yield null; }
                case "removeSubmarket" -> { submarkets.remove(args[0]); yield null; }
                default -> null;
            });
            reference[0] = market;
            CoopColonyProvenance.record(market, owner);
            f.markets.put(id, market);
        }
    }
}

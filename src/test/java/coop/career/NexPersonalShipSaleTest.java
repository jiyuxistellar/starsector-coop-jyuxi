package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.plog.PlaythroughLog;
import com.fs.starfarer.api.impl.campaign.plog.SModRecord;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.missions.BuyShip;
import exerelin.utilities.NexConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexPersonalShipSaleTest {
    @ParameterizedTest
    @CsvSource({"AFTER_REMOVAL,false", "AFTER_CORE,false", "AFTER_BONUS,false", "AFTER_REMOVAL,true"})
    void acceptedNativeOrderRecoversTheExactShipPriceCoreAndSModRefund(Fault fault, boolean fullPoints) throws Exception {
        try (var a = new SaleWorld(fault, true, fullPoints)) {
            assertTrue(NexPersonalShipSale.currentQuote(a.sector, "A", a.dialog, a.scopes));
            a.quoteScope.set("$nex_bShip_price", "1");
            assertFalse(NexPersonalShipSale.currentQuote(a.sector, "A", a.dialog, a.scopes));
            a.quoteScope.set("$nex_bShip_price", Misc.getWithDGS(20000));
            a.offer.accept(a.dialog, a.scopes);
            assertTrue(NexPersonalShipSale.settle(a.sector, "A", a.dialog, a.scopes));
            assertEquals(List.of(a.escort), a.roster);
            assertEquals(1, a.removals);
            assertFalse(a.orderBook().isEmpty());
            a.reload();
            NexPersonalShipSale.advance(a.sector, "B");
            assertFalse(a.orderBook().isEmpty());
            NexPersonalShipSale.advance(a.sector, "A");
            NexPersonalShipSale.advance(a.sector, "A");
            assertTrue(a.orderBook().isEmpty());
            assertEquals(70000f, a.wallet.get());
            assertEquals(1f, a.cores);
            assertEquals(fullPoints ? 7 : 6, a.points);
            assertEquals(fullPoints ? 200L : 1200L, a.bonus);
            assertEquals(1, a.removals);
            assertEquals(2, a.standingAwards);
            assertFalse(NexPersonalShipSale.currentQuote(a.sector, "A", a.dialog, a.scopes));
        }
    }

    @Test void refusedPaymentReturnsTheOriginalHullAndKeepsTheOtherPlayersShipAndOfficer() throws Exception {
        try (var a = new SaleWorld(Fault.INVALID_WALLET, false, false)) {
            var rival = member("shared-hull-id", false);
            var rivalFleet = fleet(List.of(rival, member("other-escort", false)));
            assertTrue(NexPersonalShipSale.currentQuote(a.sector, "A", a.dialog, a.scopes));
            a.quoteScope.set("$nex_bShip_member", rival);
            assertFalse(NexPersonalShipSale.currentQuote(a.sector, "A", a.dialog, a.scopes));
            a.quoteScope.set("$nex_bShip_member", a.ship);
            a.offer.accept(a.dialog, a.scopes);
            NexPersonalShipSale.settle(a.sector, "A", a.dialog, a.scopes);
            assertEquals(1, a.removals);
            assertEquals(1, a.returns);
            assertTrue(a.roster.stream().anyMatch(ship -> ship == a.ship));
            assertSame(a.captain, a.ship.getCaptain());
            assertSame(rival, rivalFleet.getFleetData().getMembersListCopy().get(0));
            assertEquals(0, a.standingAwards);
            assertEquals(5, a.points);
            assertEquals(200L, a.bonus);
            assertEquals(0f, a.cores);
            assertTrue(a.orderBook().isEmpty());
        }
    }

    @Test void aHumanOfficerRemainsInTheSellingPlayersRosterWithoutAnAICoreRefund() throws Exception {
        try (var b = new SaleWorld(null, false, false)) {
            b.offer.accept(b.dialog, b.scopes);
            assertTrue(NexPersonalShipSale.settle(b.sector, "B", b.dialog, b.scopes));
            assertEquals(List.of(b.escort), b.roster);
            assertSame(b.captain, b.fleet.getFleetData().getOfficersCopy().get(0).getPerson());
            assertEquals(70000f, b.wallet.get());
            assertEquals(0f, b.cores);
            assertTrue(b.orderBook().isEmpty());
        }
    }

    @Test void aMatchingFleetIdOnAnyOtherSeatDoesNotMakeThePickedShipSellable() {
        Map<String, FleetMemberAPI> originals = new LinkedHashMap<>();
        for (String seat : List.of("H", "A", "B", "C")) originals.put(seat, member("same-saved-ship-id", false));
        var extra = member("escort", false);
        for (var entry : originals.entrySet()) {
            var roster = fleet(List.of(entry.getValue(), extra));
            for (var selected : originals.entrySet())
                assertEquals(entry.getKey().equals(selected.getKey()), NexPersonalShipSale.ownsExactShip(roster, selected.getValue()));
            assertFalse(NexPersonalShipSale.ownsExactShip(fleet(List.of(extra, member("reserve", false))), entry.getValue()));
            assertFalse(NexPersonalShipSale.ownsExactShip(fleet(List.of(entry.getValue())), entry.getValue()));
            assertFalse(NexPersonalShipSale.ownsExactShip(fleet(List.of(entry.getValue(), member("same-saved-ship-id", false))), entry.getValue()));
        }
        var wing = member("fighter", true);
        assertFalse(NexPersonalShipSale.ownsExactShip(fleet(List.of(wing, extra)), wing));
    }

    private static FleetMemberAPI member(String id, boolean fighter) {
        return proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "isFighterWing" -> fighter;
            default -> null;
        });
    }

    private static CampaignFleetAPI fleet(List<FleetMemberAPI> members) {
        var cargo = proxy(CargoAPI.class, (name, args) -> null);
        var data = proxy(FleetDataAPI.class, (name, args) -> name.equals("getMembersListCopy") ? members : null);
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getCargo" -> cargo;
            case "getNumShips" -> members.size();
            case "getFleetData" -> data;
            default -> null;
        });
    }

    private enum Fault { AFTER_REMOVAL, AFTER_CORE, AFTER_BONUS, INVALID_WALLET }

    private static final class SaleWorld implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final com.fs.starfarer.api.FactoryAPI previousFactory = Global.getFactory();
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI campaignFlags = ApiProxies.memory(new HashMap<>());
        final MemoryAPI quoteScope = ApiProxies.memory(new HashMap<>());
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.LOCAL, quoteScope);
        final MutableValue wallet = new MutableValue(50000);
        final List<FleetMemberAPI> roster = new ArrayList<>();
        final FleetMemberAPI ship, escort;
        final PersonAPI captain;
        final CampaignFleetAPI fleet;
        final MutableCharacterStatsAPI stats;
        final BuyShip offer;
        final InteractionDialogAPI dialog;
        final float priorPrice;
        final boolean priorFullPoints;
        SectorAPI sector;
        Fault fault;
        float cores;
        int points = 5, removals, returns, standingAwards;
        long bonus = 200;

        SaleWorld(Fault fault, boolean aiCore, boolean fullPoints) throws Exception {
            this.fault = fault;
            var config = new JSONObject().put("builtInFactions", new JSONArray()).put("events", new JSONArray())
                    .put("industries", new JSONObject()).put("conditions", new JSONObject());
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "loadJSON", "getMergedJSONForMod" -> config;
                case "getJSONArray", "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getColor" -> Color.WHITE;
                case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (key, unused) -> "beta_core");
                default -> null;
            }));
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            priorPrice = NexConfig.buyShipBasePriceMult;
            priorFullPoints = NexConfig.buyShipRefundFullSP;
            NexConfig.buyShipBasePriceMult = 1.6f;
            NexConfig.buyShipRefundFullSP = fullPoints;
            captain = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "isAICore" -> aiCore;
                case "getAICoreId" -> "beta_core";
                case "getMemoryWithoutUpdate" -> campaignFlags;
                default -> null;
            });
            ship = originalShip("shared-hull-id", captain);
            escort = originalShip("escort", captain);
            roster.add(ship);
            roster.add(escort);
            var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                case "getCredits" -> wallet;
                case "getCommodityQuantity" -> cores;
                case "addCommodity" -> {
                    assertEquals("beta_core", args[0]);
                    cores += (Float) args[1];
                    interrupt(Fault.AFTER_CORE);
                    yield null;
                }
                default -> null;
            });
            var officer = proxy(OfficerDataAPI.class, (method, args) -> method.equals("getPerson") ? captain : null);
            var data = proxy(FleetDataAPI.class, (method, args) -> switch (method) {
                case "getMembersListCopy", "getMembersListWithFightersCopy" -> List.copyOf(roster);
                case "getOfficersCopy" -> aiCore ? List.of() : List.of(officer);
                case "removeFleetMember" -> {
                    assertSame(ship, args[0]);
                    assertTrue(roster.remove(args[0]));
                    removals++;
                    if (this.fault == Fault.INVALID_WALLET) wallet.set(Float.POSITIVE_INFINITY);
                    interrupt(Fault.AFTER_REMOVAL);
                    yield null;
                }
                case "addFleetMember" -> { roster.add((FleetMemberAPI) args[0]); returns++; yield null; }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "same-saved-fleet";
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                case "getNumShips" -> roster.size();
                default -> null;
            });
            stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
                case "getStoryPoints" -> points;
                case "addStoryPoints" -> { points += (Integer) args[0]; yield null; }
                case "getBonusXp" -> bonus;
                case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 4000L;
                case "addBonusXP" -> { bonus += (Long) args[0]; interrupt(Fault.AFTER_BONUS); yield null; }
                default -> null;
            });
            reload();
            var paidMods = new SModRecord(ship);
            paidMods.setSmods(List.of("hardenedshields", "armoredweapons"));
            paidMods.setBonusXPFractionGained(.75f);
            PlaythroughLog.getInstance().addSModsInstalled(paidMods);
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "independent" : null);
            var market = proxy(MarketAPI.class, (method, args) -> method.equals("getFaction") ? faction : null);
            var buyer = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getMarket" -> market;
                case "getFaction" -> faction;
                default -> null;
            });
            var port = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getMarket" -> market;
                case "getActivePerson" -> buyer;
                default -> null;
            });
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> method.equals("getInteractionTarget") ? port : null);
            offer = new BuyShip();
            offer.setMissionId("nex_bShip");
            offer.setPersonOverride(buyer);
            offer.setPostingLocation(port);
            offer.setRepRewardPerson(.04f);
            var member = BuyShip.class.getDeclaredField("member");
            member.setAccessible(true);
            member.set(offer, ship);
            quoteScope.set("$missionId", "nex_bShip");
            quoteScope.set("$nex_bShip_member", ship);
            quoteScope.set("$nex_bShip_ref2", offer);
            quoteScope.set("$nex_bShip_price", Misc.getWithDGS(20000));
        }

        private static FleetMemberAPI originalShip(String id, PersonAPI captain) {
            var hull = proxy(ShipHullSpecAPI.class, (method, args) -> "getManufacturer".equals(method) ? "Tri-Tachyon" : null);
            var variant = proxy(ShipVariantAPI.class, (method, args) -> "getHullSpec".equals(method) ? hull : null);
            return proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getCaptain" -> captain;
                case "getVariant" -> variant;
                case "getHullSpec" -> hull;
                case "getBaseBuyValue" -> 12500f;
                default -> null;
            });
        }

        void reload() {
            var clock = proxy(CampaignClockAPI.class, (method, args) -> method.equals("getTimestamp") ? 100L : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> campaignFlags;
                case "getPlayerFleet" -> fleet;
                case "getPlayerStats" -> stats;
                case "getClock" -> clock;
                case "getListenerManager" -> ApiProxies.listenerManager(new ArrayList<>());
                case "adjustPlayerReputation" -> { standingAwards++; yield null; }
                default -> null;
            });
            Global.setSector(sector);
        }

        Map<String, String> orderBook() { return CareerBoard.table(save, "nexPersonalShipSaleOrders"); }

        private void interrupt(Fault point) {
            if (fault != point) return;
            fault = null;
            throw new IllegalStateException(point.name());
        }

        @Override public void close() {
            NexConfig.buyShipBasePriceMult = priorPrice;
            NexConfig.buyShipRefundFullSP = priorFullPoints;
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
            Global.setSector(previousSector);
        }
    }
}

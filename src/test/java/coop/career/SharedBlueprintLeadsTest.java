package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class SharedBlueprintLeadsTest {
    private final SectorAPI oldSector = Global.getSector();
    private final SettingsAPI oldSettings = Global.getSettings();
    private final FactoryAPI oldFactory = Global.getFactory();
    private static final List<String> SEATS = List.of("H", "A", "B", "C");

    @AfterEach void restore() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
    }

    @TestFactory Stream<DynamicTest> theNativeSearchAndOriginalPurchaseCanUseAnySeats() {
        return SEATS.stream().flatMap(buyer -> SEATS.stream().map(finder ->
                DynamicTest.dynamicTest("buyer " + buyer + " / finder " + finder, () -> {
                    var world = new World();
                    try {
                        var quote = world.quote("original", 0, false);
                        var purchase = packet("BUY", quote.id(), quote.wire());
                        assertEquals("RECORDED", world.authority.authority(buyer, world.remote, purchase).get("decision"));
                        assertEquals(1, world.intel.size());
                        assertEquals(BlueprintIntel.Stage.GET_ITEM, world.intel.get(0).getCurrentStage());
                        assertTrue(world.transfers.pending(buyer).isEmpty());
                        assertEquals("RECORDED", world.authority.authority(buyer, world.remote, purchase).get("decision"));
                        assertEquals(1, world.intel.size());
                        var finderSave = new World(world, finder, body -> {});
                        var witness = finderSave.authority.authority(finder, world.remote, finderSave.visit("original"));
                        assertEquals("WAIT", witness.get("decision"));
                        var rejected = world.authority.authority(finder, world.near,
                                packet("FIND", "original", new SharedBlueprintLeads.Find("original", "stranger", "SALVAGE", false).wire()));
                        assertEquals("DENIED", rejected.get("decision"));

                        List<Map<String, Object>> collected = new ArrayList<>();
                        finderSave = new World(world, finder, collected::add);
                        var finderDialog = world.dialog(world.site);
                        finderSave.authority.seek(finderDialog);
                        assertEquals("RECORDED", world.authority.authority(finder, world.near, collected.get(0)).get("decision"));
                        finderSave.authority.salvaged(finderDialog);
                        assertEquals("RECORDED", world.authority.authority(finder, world.remote, collected.get(1)).get("decision"));
                        assertEquals(BlueprintIntel.Stage.COMPLETED, world.intel.get(0).getCurrentStage());
                        assertEquals("RECORDED", world.authority.authority(finder, world.near, collected.get(1)).get("decision"));
                        for (String seat : SEATS) {
                            if (!seat.equals(finder)) {
                                var rival = new SharedBlueprintLeads.Find("original", seat, "SALVAGE", false);
                                assertEquals("RECORDED", world.authority.authority(seat, world.near, packet("FIND", "original", rival.wire())).get("decision"));
                                assertTrue(world.transfers.pending(seat).isEmpty());
                            }
                        }
                        var effect = world.transfers.pending(finder).get(0);
                        var units = new AtomicInteger();
                        var cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
                            case "getQuantity" -> (float) units.get();
                            case "addSpecial" -> {
                                units.addAndGet(((Number) args[1]).intValue());
                                yield null;
                            }
                            default -> null;
                        });
                        var fleetData = proxy(FleetDataAPI.class, (name, args) -> null);
                        var fleet = proxy(CampaignFleetAPI.class, (name,args) -> switch (name) {
                            case "getCargo" -> cargo;
                            case "getFleetData" -> fleetData;
                            default -> null;
                        });
                        assertEquals(Items.WEAPON_BP, effect.item());
                        assertEquals("blueprint-gun", effect.payload());
                        assertEquals("APPLIED", finderSave.transfers.apply(finder, effect, fleet));
                        assertEquals("APPLIED", new CareerTransfers(finderSave.save, finder).apply(finder, effect, fleet));
                        assertEquals(1, units.get());
                        var cold = new SharedBlueprintLeads(world.sector, "H", true, world.transfers, body -> {});
                        cold.advance();
                        assertEquals(List.of(effect), world.transfers.pending(finder));
                        world.transfers.acknowledge(finder, effect.id(), "APPLIED");
                        assertEquals("蓝图已进入本人货舱", cold.cards(finder).get(0).state());
                        assertFalse(cold.snapshots(buyer, world.remote).isEmpty());
                        assertFalse(cold.snapshots("late-join", world.near).isEmpty());
                    } finally { restore(); }
                })));
    }

    @Test void competitionUsesTheOriginalTypesAndOneRangeTriggerPerFleet() {
        var world = new World();
        var quote = world.quote("original", 3, true);
        var canonical = NativeBlueprintLead.worldCopy(world.sector, quote, world.site);
        var triggers = canonical.getTriggers();
        assertEquals(4, triggers.size());
        var factions = triggers.stream().flatMap(trigger -> trigger.getActions().stream())
                .filter(HubMissionWithTriggers.CreateFleetAction.class::isInstance)
                .map(HubMissionWithTriggers.CreateFleetAction.class::cast).map(action -> action.params.factionId).toList();
        assertEquals(List.of("scavengers", "scavengers", "scavengers", "mercenary"), factions);
        assertTrue(triggers.stream().allMatch(trigger -> trigger.getStages().contains(BlueprintIntel.Stage.GET_ITEM)
                && !(trigger.getCondition() instanceof BaseHubMission.InHyperRangeOfEntityChecker)));
        assertEquals("original", NativeBlueprintLead.legacySite(canonical).getId());
    }

    @Test void anAlreadySearchedSiteRefundsTheBuyerAndARecoveredWreckDoesNotPayTwice() {
        var world = new World();
        List<Map<String, Object>> packets = new ArrayList<>();
        var buyer = world.quote("original", 0, false);
        assertEquals("RECORDED", world.authority.authority("C", world.remote,
                packet("BUY", buyer.id(), buyer.wire())).get("decision"));
        var offlineFinder = new World(world, "A", packets::add);
        var wrong = world.dialog(world.other);
        offlineFinder.authority.reportShipsRecovered(List.of(proxy(FleetMemberAPI.class, (name, args) -> null)), wrong);
        world.authority.authority("A", world.near, packets.remove(0));
        assertTrue(world.transfers.pending("A").isEmpty());
        var right = world.dialog(world.site);
        offlineFinder.authority.reportShipsRecovered(List.of(proxy(FleetMemberAPI.class, (name, args) -> null)), right);
        world.authority.authority("A", world.near, packets.get(0));
        var extra = world.quote("original", 0, false);
        assertEquals("RECORDED", world.authority.authority("B", world.remote, packet("BUY", extra.id(), extra.wire())).get("decision"));
        assertEquals(List.of(extra.refund("B")), world.transfers.pending("B"));
        assertEquals(List.of(buyer.reward("A")), world.transfers.pending("A"));
        world.authority.authority("B", world.near,
                packet("FIND", "original", new SharedBlueprintLeads.Find("original", "B", "SHIP", true).wire()));
        world.authority.advance();
        assertEquals(List.of(extra.refund("B")), world.transfers.pending("B"));
        assertEquals(List.of(buyer.reward("A")), world.transfers.pending("A"));
    }

    @Test void theOriginalPlanetRuinsUseTheirOwnCompletionAndRemainInTheSystem() {
        var world = new World();
        var quote = world.quote("ruin", 0, false);
        assertEquals("RECORDED", world.authority.authority("A", world.remote, packet("BUY", quote.id(), quote.wire())).get("decision"));
        assertTrue(world.transfers.pending("A").isEmpty());
        List<Map<String, Object>> packets = new ArrayList<>();
        var scout = new World(world, "B", packets::add);
        var ruin = world.dialog(world.ruin);
        scout.authority.seek(ruin);
        world.authority.authority("B", world.near, packets.get(0));
        scout.authority.salvaged(ruin);
        var wrong = new SharedBlueprintLeads.Find("ruin", "B", "SALVAGE", false);
        assertEquals("DENIED", world.authority.authority("B", world.near, packet("FIND", "ruin", wrong.wire())).get("decision"));
        assertEquals("RECORDED", world.authority.authority("B", world.remote, packets.get(1)).get("decision"));
        assertTrue(world.ruin.getMarket().getMemoryWithoutUpdate().getBoolean("$ruinsExplored"));
        assertTrue(world.ruin.isAlive());
        assertEquals(List.of(quote.reward("B")), world.transfers.pending("B"));
    }

    @Test void anOriginallyValidLeadRefundsOnlyItsBuyerAfterTheExactUnvisitedWreckExpires() {
        var world = new World();
        var quote = world.quote("original", 0, false);
        var purchase = packet("BUY", quote.id(), quote.wire());
        assertEquals("RECORDED", world.authority.authority("A", world.remote, purchase).get("decision"));
        var nativeMission = world.intel.get(0);
        assertEquals(BlueprintIntel.Stage.GET_ITEM, nativeMission.getCurrentStage());

        var restored = new SharedBlueprintLeads(world.sector, "H", true, world.transfers, body -> {});
        world.hideOriginal = true;
        restored.advance();
        assertTrue(world.transfers.pending("A").isEmpty());
        assertEquals(BlueprintIntel.Stage.GET_ITEM, nativeMission.getCurrentStage());

        world.expiredOriginal = true;
        restored.advance();
        restored.advance();
        assertNotNull(nativeMission.getResult());
        assertFalse(nativeMission.getResult().success);
        var refund = quote.refund("A");
        assertEquals(List.of(refund), world.transfers.pending("A"));
        assertEquals("RECORDED", restored.authority("A", world.remote, purchase).get("decision"));
        var payer = new CareerAssetCheckpointTest.Assets("A", 10_000);
        assertEquals("REFUSED", payer.transfers.apply("B", refund, payer.fleet));
        assertEquals("APPLIED", payer.transfers.apply("A", refund, payer.fleet));
        assertEquals("APPLIED", new CareerTransfers(payer.save, "local").apply("A", refund, payer.fleet));
        assertEquals(20_000f, payer.wallet.get());
        assertTrue(world.transfers.pending("B").isEmpty());
        assertTrue(world.transfers.pending("H").isEmpty());
    }

    @Test void aPreviouslyWitnessedSearchCanStillDeliverItsLateFindAfterTheWreckIsGone() {
        var world = new World();
        var quote = world.quote("original", 3, true);
        assertEquals("RECORDED", world.authority.authority("A", world.remote,
                packet("BUY", quote.id(), quote.wire())).get("decision"));
        assertEquals("RECORDED", world.authority.authority("B", world.near, world.visit("original")).get("decision"));
        world.expiredOriginal = true;
        world.hideOriginal = true;
        var restored = new SharedBlueprintLeads(world.sector, "H", true, world.transfers, body -> {});
        restored.advance();
        assertEquals(BlueprintIntel.Stage.GET_ITEM, world.intel.get(0).getCurrentStage());
        assertTrue(world.transfers.pending("A").isEmpty());

        var unexpected = new SharedBlueprintLeads.Find("original", "C", "SALVAGE", true);
        assertEquals("WAIT", restored.authority("C", world.remote, packet("FIND", "original", unexpected.wire())).get("decision"));
        var late = new SharedBlueprintLeads.Find("original", "B", "SALVAGE", true);
        assertEquals("RECORDED", restored.authority("B", world.remote, packet("FIND", "original", late.wire())).get("decision"));
        restored.advance();
        assertEquals(BlueprintIntel.Stage.COMPLETED, world.intel.get(0).getCurrentStage());
        assertEquals(List.of(quote.reward("B")), world.transfers.pending("B"));
        assertTrue(world.transfers.pending("A").isEmpty());
        assertTrue(world.transfers.pending("C").isEmpty());
    }

    @TestFactory Stream<DynamicTest> eachStockBlueprintCategoryDeliversTheOriginalSpecialItem() {
        return Map.of(Items.FIGHTER_BP, "blueprint-wing", Items.WEAPON_BP, "blueprint-gun", Items.SHIP_BP, "blueprint-hull")
                .entrySet().stream().map(asset -> DynamicTest.dynamicTest(asset.getKey(), () -> {
                    var world = new World();
                    try {
                        var quote = world.quote("original", asset.getKey(), asset.getValue(), 1, true);
                        assertEquals("RECORDED", world.authority.authority("A", world.remote,
                                packet("BUY", quote.id(), quote.wire())).get("decision"));
                        assertEquals("RECORDED", world.authority.authority("B", world.near, world.visit("original")).get("decision"));
                        var found = new SharedBlueprintLeads.Find("original", "B", "SALVAGE", false);
                        assertEquals("RECORDED", world.authority.authority("B", world.near, packet("FIND", "original", found.wire())).get("decision"));
                        var effect = world.transfers.pending("B").get(0);
                        var recovered = new ArrayList<SpecialItemData>();
                        var hold = proxy(CargoAPI.class, (name, args) -> switch (name) {
                            case "getQuantity" -> (float) recovered.stream().filter(item -> item.equals(args[1])).count();
                            case "addSpecial" -> { recovered.add((SpecialItemData) args[0]); yield null; }
                            default -> null;
                        });
                        var members = proxy(FleetDataAPI.class, (name, args) -> null);
                        var fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                            case "getCargo" -> hold;
                            case "getFleetData" -> members;
                            default -> null;
                        });
                        var local = new CareerTransfers(new HashMap<>(), "B");
                        assertEquals("APPLIED", local.apply("B", effect, fleet));
                        assertEquals("APPLIED", local.apply("B", effect, fleet));
                        assertEquals(List.of(new SpecialItemData(asset.getKey(), asset.getValue())), recovered);
                        assertTrue(world.transfers.pending("A").isEmpty());
                    } finally { restore(); }
                }));
    }

    private static Map<String, Object> packet(String action, String id, Map<String, Object> fields) {
        var out = new LinkedHashMap<>(fields);
        out.put("action", action);
        out.put("request", action + "." + CareerBoard.hash(id));
        return out;
    }

    private static final class World {
        final Map<String, Object> save = new HashMap<>();
        final List<BlueprintIntel> intel = new ArrayList<>();
        final MarketAPI market = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId" -> "market";
            case "getFactionId" -> "pirates";
            default -> null;
        });
        final SectorEntityToken center = center();
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getId" -> "system";
            case "getName" -> "Original System";
            case "getLocation", "getLocationInHyperspace" -> new Vector2f();
            case "getCenter" -> center;
            default -> null;
        });
        final FactionAPI pirates = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? "pirates" : null);
        boolean hideOriginal, expiredOriginal;
        final SectorEntityToken site = wreck("original"), other = wreck("other");
        final PlanetAPI ruin = ruins();
        final CampaignFleetAPI near = fleet(0), remote = fleet(100_000);
        final SectorAPI sector;
        final CareerTransfers transfers;
        final SharedBlueprintLeads authority;

        World() { this(null, "H", body -> {}); }

        World(World campaign, String player, Consumer<Map<String, Object>> delivery) {
            var world = campaign == null ? this : campaign;
            var intelManager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "addIntel" -> { intel.add((BlueprintIntel) args[0]); yield null; }
                case "getIntel" -> List.copyOf(intel);
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (name, args) -> "getMarket".equals(name) ? world.market : null);
            var listeners = proxy(ListenerManagerAPI.class, (name, args) -> "getListeners".equals(name) ? List.of() : null);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getFaction" -> world.pirates;
                case "getPlayerFleet" -> campaign == null ? world.remote : world.near;
                case "getIntelManager" -> intelManager;
                case "getListenerManager" -> listeners;
                case "getEntityById" -> switch ((String) args[0]) {
                    case "original" -> world.hideOriginal ? null : world.site;
                    case "other" -> world.other;
                    case "ruin" -> world.ruin;
                    default -> null;
                };
                default -> null;
            });
            var weapon = proxy(WeaponSpecAPI.class, (name, args) -> switch (name) {
                case "getBaseValue" -> 4_000f;
                case "getWeaponId" -> "blueprint-gun";
                case "getWeaponName" -> "Blueprint weapon";
                case "hasTag" -> Items.TAG_RARE_BP.equals(args[0]);
                default -> null;
            });
            var wing = proxy(FighterWingSpecAPI.class, (name, args) -> switch (name) {
                case "getBaseValue" -> 4_000f;
                case "hasTag" -> Items.TAG_RARE_BP.equals(args[0]);
                default -> null;
            });
            var hull = proxy(ShipHullSpecAPI.class, (name, args) -> switch (name) {
                case "getBaseValue" -> 4_000f;
                case "hasTag" -> Items.TAG_RARE_BP.equals(args[0]);
                default -> null;
            });
            var person = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getMarket" -> world.market;
                case "getFaction" -> world.pirates;
                case "getImportance" -> PersonImportance.MEDIUM;
                case "getMemoryWithoutUpdate" -> memory(new HashMap<>());
                default -> null;
            });
            Global.setSector(campaign == null ? sector : world.sector);
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getColor" -> Color.WHITE;
                case "getWeaponSpec" -> "blueprint-gun".equals(args[0]) ? weapon : null;
                case "getFighterWingSpec" -> "blueprint-wing".equals(args[0]) ? wing : null;
                case "getHullSpec" -> "blueprint-hull".equals(args[0]) ? hull : null;
                case "getUnitsPerLightYear" -> 1000f;
                default -> null;
            }));
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> "createPerson".equals(name) ? person : null));
            transfers = new CareerTransfers(save, player);
            authority = new SharedBlueprintLeads(sector, player, campaign == null, transfers, delivery);
        }

        SharedBlueprintLeads.Quote quote(String target, int scavengers, boolean mercenary) {
            return quote(target, Items.WEAPON_BP, "blueprint-gun", scavengers, mercenary);
        }

        SharedBlueprintLeads.Quote quote(String target, String type, String item, int scavengers, boolean mercenary) {
            return new SharedBlueprintLeads.Quote(UUID.randomUUID().toString(), target, "system", "market",
                    "pirates", type, item, 10_000, 0, 0,
                    PersonImportance.MEDIUM, scavengers, mercenary, false);
        }

        Map<String,Object> visit(String target) {
            return packet("VISIT", target, Map.of("site", target));
        }

        InteractionDialogAPI dialog(SectorEntityToken target) {
            return proxy(InteractionDialogAPI.class, (name, args) -> "getInteractionTarget".equals(name) ? target : null);
        }

        private CampaignFleetAPI fleet(float distance) {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(distance, 0);
                default -> null;
            });
        }

        private SectorEntityToken center() {
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation" -> system;
                default -> null;
            });
        }

        private SectorEntityToken wreck(String id) {
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "isAlive" -> !"original".equals(id) || !expiredOriginal;
                case "isExpired" -> "original".equals(id) && expiredOriginal;
                case "getId" -> id;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation", "getStarSystem" -> system;
                case "getCustomEntityType" -> Entities.WRECK;
                case "hasTag" -> Tags.SALVAGEABLE.equals(args[0]) || Tags.WRECK.equals(args[0]);
                default -> null;
            });
        }

        private PlanetAPI ruins() {
            var flags = memory(new HashMap<>());
            var condition = proxy(MarketConditionAPI.class, (name, args) -> "getId".equals(name) ? Conditions.RUINS_SCATTERED : null);
            var ruinMarket = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "isPlanetConditionMarketOnly" -> true;
                case "hasCondition" -> Conditions.RUINS_SCATTERED.equals(args[0]);
                case "getCondition" -> Conditions.RUINS_SCATTERED.equals(args[0]) ? condition : null;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            return proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId" -> "ruin";
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation", "getStarSystem" -> system;
                case "getMarket" -> ruinMarket;
                default -> null;
            });
        }
    }
}

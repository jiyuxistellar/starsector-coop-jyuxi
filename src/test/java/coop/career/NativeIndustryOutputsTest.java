package coop.career;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.CargoAPI.CargoItemType;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreScript;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.fs.starfarer.api.impl.campaign.econ.impl.TechMining;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.procgen.DropGroupRow;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.MutableValue;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeIndustryOutputsTest {
    private final SettingsAPI previousSettings = Global.getSettings();
    private final FactoryAPI previousFactory = Global.getFactory();
    private final SectorAPI previousSector = Global.getSector();

    @AfterEach void restore() {
        Global.setSettings(previousSettings);
        Global.setFactory(previousFactory);
        Global.setSector(previousSector);
    }

    @Test void nativeMonthlyProductionReservesOnlyThePaidMineBatchAndDeliversItsExactStacksOnce() {
        var f = new Fixture();
        var legacy = f.mine.miner();
        var quote = f.quote("B", "mine");
        assertTrue(quote.detail().contains("下一批非空原生采掘实物"));
        assertEquals(TechMining.class, legacy.getClass());
        legacy.setBuildCostOverride(12345f);
        assertEquals("这份产业行动属于其他玩家", f.investments.execute("C", quote, "IMPROVE"));
        assertEquals("个人投资已登记，等待故事点支付", f.investments.execute("B", quote, "IMPROVE"));
        assertTrue(f.investments.cards("B").stream().noneMatch(card -> NativeIndustryOutputs.handles(card.id())));
        f.investments.advance();
        var fee = f.transfers.pending("B").get(0);
        assertEquals(-2, fee.quantity());
        assertEquals("APPLIED", f.transfers.apply("B", fee, f.fleet));
        f.transfers.acknowledge("B", fee.id(), "APPLIED");
        f.reload();
        f.investments.advance();
        assertEquals(8, f.points);
        assertEquals("等待下一批原生实物", f.output("B").state());
        var stockAdopted = assertInstanceOf(CoopTechMining.class, f.mine.miner());
        assertEquals(12345f, stockAdopted.getBuildCost());
        assertSame(f.mine.market, stockAdopted.getMarket());
        assertSame(legacy.getIncome(), stockAdopted.getIncome());
        assertTrue(stockAdopted.isImproved());
        assertEquals(1, f.pluginCreations);
        assertFalse(f.mine.immigrationRegistrations.contains(legacy));
        assertTrue(f.mine.immigrationRegistrations.contains(stockAdopted));
        assertEquals(1.25f, f.mine.effectiveness.getModifiedValue());

        f.reload();
        f.investments.advance();
        assertSame(stockAdopted, f.mine.miner());
        assertEquals(1, f.pluginCreations);
        var restored = f.mine.restore(stockAdopted);
        f.reload();
        f.investments.advance();
        assertEquals(stockAdopted.investmentId(), restored.investmentId());
        assertEquals(12345f, restored.getBuildCost());
        assertTrue(restored.isImproved());
        assertEquals("等待下一批原生实物", f.output("B").state());

        f.produce();
        assertEquals(4, f.nativeCargos.size());
        var personal = f.nativeCargos.get(1);
        var publicOutput = f.nativeCargos.get(2);
        assertFalse(personal.items.isEmpty());
        assertFalse(publicOutput.items.isEmpty());
        assertEquals(publicOutput.items, f.warehouse.items, "same-title output from the other mine must remain public");
        assertTrue(personal.items.keySet().stream().anyMatch(asset -> asset.type == CargoItemType.SPECIAL));
        assertEquals(0.8f, restored.getTechMiningMult(), "the original native depletion advances once");
        f.reload();
        var ready = f.output("B");
        assertEquals("实物待领取", ready.state());
        assertTrue(ready.detail().contains("gathering"));
        assertTrue(f.investments.cards("A").stream().noneMatch(card -> NativeIndustryOutputs.handles(card.id())));
        assertTrue(f.investments.cards("C").stream().noneMatch(card -> NativeIndustryOutputs.handles(card.id())));
        assertEquals("这份产业行动属于其他玩家", f.investments.execute("A", ready, "CLAIM_OUTPUT"));
        assertEquals("已登记本批原生实物领取", f.investments.execute("B", ready, "CLAIM_OUTPUT"));
        f.reload();
        f.investments.advance();
        var delivery = f.transfers.pending("B");
        assertEquals(personal.items.size(), delivery.size());
        assertTrue(f.transfers.pending("A").isEmpty());
        for (var effect : delivery) {
            assertEquals("REFUSED", f.transfers.apply("A", effect, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("B", effect, f.fleet));
            assertEquals("APPLIED", new CareerTransfers(f.save, "industry-test").apply("B", effect, f.fleet));
            f.transfers.acknowledge("B", effect.id(), "APPLIED");
        }
        f.investments.advance();
        assertEquals(personal.items, f.playerCargo.items);
        assertEquals("实物已领取", f.output("B").state());
        assertEquals("产物领取已变化", f.investments.execute("B", ready, "CLAIM_OUTPUT"));

        Map<Asset, Float> previous = Map.copyOf(f.warehouse.items);
        f.produce();
        assertEquals(4, f.nativeCargos.size());
        var expected = new LinkedHashMap<>(previous);
        f.nativeCargos.get(1).items.forEach((asset, quantity) -> expected.merge(asset, quantity, Float::sum));
        f.nativeCargos.get(3).items.forEach((asset, quantity) -> expected.merge(asset, quantity, Float::sum));
        assertEquals(expected, f.warehouse.items, "both native mines return to the gathering point after the one-batch agreement");
        assertTrue(f.transfers.pending("B").isEmpty());
    }

    @Test void twoInvestorsRecoverOnlyTheirOwnNativeBatchAfterTheSameMonth() {
        var f = new Fixture();
        var first = f.quote("B", "mine");
        var second = f.quote("A", "other-mine");
        assertEquals("个人投资已登记，等待故事点支付", f.investments.execute("B", first, "IMPROVE"));
        assertEquals("个人投资已登记，等待故事点支付", f.investments.execute("A", second, "IMPROVE"));
        f.investments.advance();
        f.pay("B");
        f.reload();
        f.investments.advance();
        assertTrue(f.mine.miner().isImproved());
        assertFalse(f.other.miner().isImproved());
        f.pay("A");
        f.reload();
        f.investments.advance();
        assertEquals(8, f.points);
        assertEquals(8, f.otherPoints);
        var firstMiner = f.mine.restore(assertInstanceOf(CoopTechMining.class, f.mine.miner()));
        var secondMiner = f.other.restore(assertInstanceOf(CoopTechMining.class, f.other.miner()));
        assertNotEquals(firstMiner.investmentId(), secondMiner.investmentId());
        f.reload();

        f.produce();
        assertEquals(3, f.nativeCargos.size());
        var firstBatch = Map.copyOf(f.nativeCargos.get(1).items);
        var secondBatch = Map.copyOf(f.nativeCargos.get(2).items);
        assertFalse(firstBatch.isEmpty());
        assertFalse(secondBatch.isEmpty());
        assertTrue(f.warehouse.items.isEmpty());
        f.reload();
        var firstOutput = f.output("B");
        var secondOutput = f.output("A");
        assertEquals("mine", firstOutput.target());
        assertEquals("other-mine", secondOutput.target());
        assertEquals("这份产业行动属于其他玩家", f.investments.execute("A", firstOutput, "CLAIM_OUTPUT"));
        assertEquals("已登记本批原生实物领取", f.investments.execute("B", firstOutput, "CLAIM_OUTPUT"));
        assertEquals("已登记本批原生实物领取", f.investments.execute("A", secondOutput, "CLAIM_OUTPUT"));
        f.investments.advance();
        f.receive("A", f.otherFleet);
        assertTrue(f.playerCargo.items.isEmpty());
        f.reload();
        f.receive("B", f.fleet);
        f.investments.advance();
        assertEquals(firstBatch, f.playerCargo.items);
        assertEquals(secondBatch, f.otherCargo.items);
        assertEquals("实物已领取", f.output("A").state());
        assertEquals("实物已领取", f.output("B").state());
        f.produce();
        assertFalse(f.warehouse.items.isEmpty());
        assertEquals(firstBatch, f.playerCargo.items);
        assertEquals(secondBatch, f.otherCargo.items);
        assertTrue(f.transfers.pending("A").isEmpty());
        assertTrue(f.transfers.pending("B").isEmpty());
    }

    @Test void installationPreservesAnOptionalModPluginAndStockDisruptionKey() {
        var f = new Fixture();
        assertEquals(CoopTechMining.class.getName(), f.plugin);
        var fresh = assertInstanceOf(CoopTechMining.class, f.mine.miner().getSpec().getNewPluginInstance(f.mine.market));
        assertEquals(f.mine.miner().getDisruptedKey(), fresh.getDisruptedKey());
        assertNull(fresh.investmentId());
        f.plugin = "other.CompatibleTechMining";
        CoopTechMining.install();
        assertEquals("other.CompatibleTechMining", f.plugin);
        assertFalse(f.quote("B", "other-mine").detail().contains("实物"));
    }

    private record Asset(CargoItemType type, Object data) { }

    private static final class Bag {
        final Map<Asset, Float> items = new LinkedHashMap<>();
        final MutableValue credits = new MutableValue(30000);
        final FleetDataAPI fleetData = api(FleetDataAPI.class, (m,a) -> "getMembersListCopy".equals(m) ? List.of() : null);
        final CargoAPI cargo;

        Bag(boolean wallet) {
            if (!wallet) credits.set(0f);
            cargo = api(CargoAPI.class, (m,a) -> switch (m) {
                case "getCredits" -> credits;
                case "isEmpty" -> items.isEmpty();
                case "getMothballedShips" -> fleetData;
                case "getCommodityQuantity" -> count(CargoItemType.RESOURCES, a[0]);
                case "getNumWeapons" -> (int) count(CargoItemType.WEAPONS, a[0]);
                case "getNumFighters" -> (int) count(CargoItemType.FIGHTER_CHIP, a[0]);
                case "getQuantity" -> count((CargoItemType) a[0], a[1]);
                case "addCommodity" -> { add(CargoItemType.RESOURCES, a[0], a[1]); yield null; }
                case "addWeapons" -> { add(CargoItemType.WEAPONS, a[0], a[1]); yield null; }
                case "addFighters" -> { add(CargoItemType.FIGHTER_CHIP, a[0], a[1]); yield null; }
                case "addSpecial" -> { add(CargoItemType.SPECIAL, a[0], a[1]); yield null; }
                case "addSupplies" -> { add(CargoItemType.RESOURCES, Commodities.SUPPLIES, a[0]); yield null; }
                case "addFuel" -> { add(CargoItemType.RESOURCES, Commodities.FUEL, a[0]); yield null; }
                case "addCrew" -> { add(CargoItemType.RESOURCES, Commodities.CREW, a[0]); yield null; }
                case "addItems" -> { add((CargoItemType) a[0], a[1], a[2]); yield null; }
                case "addAll" -> {
                    for (var stack : ((CargoAPI) a[0]).getStacksCopy()) add(stack.getType(), stack.getData(), stack.getSize());
                    yield null;
                }
                case "getStacksCopy" -> items.entrySet().stream().map(e -> stack(e.getKey(), e.getValue())).toList();
                default -> null;
            });
        }

        private float count(CargoItemType type, Object data) { return items.getOrDefault(new Asset(type, data), 0f); }

        private void add(CargoItemType type, Object data, Object amount) {
            float number = ((Number) amount).floatValue();
            if (number != 0f) items.merge(new Asset(type, data), number, Float::sum);
        }
    }

    private static CargoStackAPI stack(Asset asset, float size) {
        return api(CargoStackAPI.class, (m,a) -> switch (m) {
            case "getData" -> asset.data;
            case "getType" -> asset.type;
            case "getSize" -> size;
            case "getSpecialDataIfSpecial" -> asset.type == CargoItemType.SPECIAL ? asset.data : null;
            case "getPlugin" -> api(SpecialItemPlugin.class, (n,b) -> "getPrice".equals(n) ? 1000 : null);
            default -> null;
        });
    }

    private static final class Mine {
        final MutableStat effectiveness = new MutableStat(1f);
        final List<Industry> industries = new ArrayList<>();
        final List<Object> immigrationRegistrations = new ArrayList<>();
        final MarketAPI market;

        Mine(String id, TechMining miner, PersonAPI admin, Bag warehouse) {
            if (miner != null) industries.add(miner);
            var values = new HashMap<String, Object>();
            var memory = api(MemoryAPI.class, (m,a) -> switch (m) {
                case "set" -> { values.put((String) a[0], a[1]); yield null; }
                case "get", "getFloat" -> values.get(a[0]);
                case "contains" -> values.containsKey(a[0]);
                default -> null;
            });
            var dynamic = api(DynamicStatsAPI.class, (m,a) -> switch (m) {
                case "getStat" -> effectiveness;
                case "getMod" -> new StatBonus();
                default -> null;
            });
            var stats = api(MutableMarketStatsAPI.class, (m,a) -> "getDynamic".equals(m) ? dynamic : null);
            market = api(MarketAPI.class, (m,a) -> switch (m) {
                case "getId", "getName" -> id;
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getSize" -> 4;
                case "getStats" -> stats;
                case "getIncomeMult", "getUpkeepMult" -> new MutableStat(1f);
                case "getAdmin" -> admin;
                case "getMemoryWithoutUpdate" -> memory;
                case "getIndustry" -> Industries.TECHMINING.equals(a[0]) ? miner() : null;
                case "getIndustries" -> industries;
                case "hasCondition" -> Conditions.RUINS_VAST.equals(a[0]);
                case "reapplyIndustries" -> { industries.forEach(Industry::apply); yield null; }
                case "addTransientImmigrationModifier" -> { if (!immigrationRegistrations.contains(a[0])) immigrationRegistrations.add(a[0]); yield null; }
                case "removeTransientImmigrationModifier" -> { immigrationRegistrations.remove(a[0]); yield null; }
                case "getSubmarket" -> warehouse == null ? null
                        : api(SubmarketAPI.class, (n,b) -> "getCargo".equals(n) ? warehouse.cargo : null);
                default -> null;
            });
            if (miner != null) {
                miner.init(Industries.TECHMINING, market);
                miner.apply();
            }
        }

        TechMining miner() { return industries.isEmpty() ? null : (TechMining) industries.get(0); }

        CoopTechMining restore(CoopTechMining source) {
            var xml = new XStream(new DomDriver());
            xml.allowTypes(new Class<?>[]{CoopTechMining.class});
            // The proxy market is rebuilt by the fixture; persist the same industry fields as the game.
            xml.omitField(BaseIndustry.class, "market");
            source.doPreSaveCleanup();
            String saved = xml.toXML(source);
            source.doPostSaveRestore();
            var restored = (CoopTechMining) xml.fromXML(saved);
            restored.init(Industries.TECHMINING, market);
            restored.doPostSaveRestore();
            source.unapply();
            industries.set(0, restored);
            restored.apply();
            return restored;
        }
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final List<Bag> nativeCargos = new ArrayList<>();
        final Bag playerCargo = new Bag(true);
        final Bag otherCargo = new Bag(true);
        final Bag warehouse = new Bag(false);
        final CampaignFleetAPI fleet = fleet(playerCargo);
        final CampaignFleetAPI otherFleet = fleet(otherCargo);
        final Mine mine;
        final Mine other;
        final SectorAPI sector;
        CareerTransfers transfers;
        NativeIndustryInvestments investments;
        String plugin = TechMining.class.getName();
        String localPlayer = "B";
        int points = 10;
        int otherPoints = 10;
        int pluginCreations;

        Fixture() {
            Global.setSettings(ApiProxies.whiteSettings());
            var spec = api(IndustrySpecAPI.class, (m,a) -> switch (m) {
                case "getId" -> Industries.TECHMINING;
                case "getName" -> "Tech-Mining";
                case "getPluginClass" -> plugin;
                case "setPluginClass" -> { plugin = (String) a[0]; yield null; }
                case "getNewPluginInstance" -> {
                    pluginCreations++;
                    TechMining industry = CoopTechMining.class.getName().equals(plugin) ? new CoopTechMining() : new TechMining();
                    industry.init(Industries.TECHMINING, (MarketAPI) a[0]);
                    yield industry;
                }
                default -> null;
            });
            var commodity = api(CommoditySpecAPI.class, (m,a) -> "getBasePrice".equals(m) ? 100f : null);
            var definitions = new ArrayList<DropGroupRow>();
            for (String group : List.of("blueprints_low", "rare_tech_low", "ai_cores3", "any_hullmod_low", "weapons2")) {
                definitions.add(new DropGroupRow(DropGroupRow.NOTHING, group, 1f));
            }
            definitions.add(new DropGroupRow(Commodities.SUPPLIES, "basic", 1f));
            definitions.add(new DropGroupRow("item_modspec:converted_hangar", "techmining_first_find", 1f));
            Global.setSettings(api(SettingsAPI.class, (m,a) -> switch (m) {
                case "getColor" -> Color.WHITE;
                case "getInt" -> 2;
                case "getFloat" -> "techMiningDecay".equals(a[0]) ? 0.8f : 0f;
                case "getIndustrySpec" -> spec;
                case "getCommoditySpec" -> commodity;
                case "getAllSpecs" -> definitions;
                default -> null;
            }));
            CoopTechMining.install();
            Global.setFactory(api(FactoryAPI.class, (m,a) -> switch (m) {
                case "createCargo" -> {
                    var bag = new Bag(false);
                    nativeCargos.add(bag);
                    yield bag.cargo;
                }
                case "createCargoStack" -> stack(new Asset((CargoItemType) a[0], a[1]), 0);
                case "createEmptyFleet" -> fleet;
                default -> null;
            }));
            var stats = api(MutableCharacterStatsAPI.class, (m,a) -> switch (m) {
                case "getStoryPoints" -> localPlayer.equals("A") ? otherPoints : points;
                case "spendStoryPoints" -> {
                    if (localPlayer.equals("A")) otherPoints -= (int) a[0]; else points -= (int) a[0];
                    yield null;
                }
                case "getDynamic" -> api(DynamicStatsAPI.class, (n,b) -> null);
                default -> null;
            });
            var admin = api(PersonAPI.class, (m,a) -> "getStats".equals(m) ? stats : null);
            mine = new Mine("mine", new TechMining(), admin, null);
            other = new Mine("other-mine", new TechMining(), admin, null);
            var gathering = new Mine("gathering", null, admin, warehouse);
            var markets = List.of(mine.market, other.market, gathering.market);
            var economy = api(EconomyAPI.class, (m,a) -> switch (m) {
                case "getMarketsCopy" -> markets;
                case "getMarket" -> markets.stream().filter(market -> market.getId().equals(a[0])).findFirst().orElse(null);
                case "getCommoditySpec" -> commodity;
                default -> null;
            });
            var production = api(FactionProductionAPI.class, (m,a) -> switch (m) {
                case "getCurrent" -> List.of();
                case "getGatheringPoint" -> gathering.market;
                default -> null;
            });
            var faction = api(FactionAPI.class, (m,a) -> switch (m) {
                case "getProduction" -> production;
                case "getDoctrine" -> api(FactionDoctrineAPI.class, (n,b) -> null);
                default -> null;
            });
            sector = api(SectorAPI.class, (m,a) -> switch (m) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> fleet;
                case "getPlayerPerson" -> admin;
                case "getPlayerFaction", "getFaction" -> faction;
                case "getIntelManager" -> api(IntelManagerAPI.class, (n,b) -> null);
                case "getPluginPicker" -> api(PluginPickerAPI.class, (n,b) -> null);
                default -> null;
            });
            Global.setSector(sector);
            reload();
        }

        private static CampaignFleetAPI fleet(Bag bag) {
            return api(CampaignFleetAPI.class, (m,a) -> switch (m) {
                case "getCargo" -> bag.cargo;
                case "getFleetData" -> bag.fleetData;
                default -> null;
            });
        }

        void pay(String owner) {
            localPlayer = owner;
            var fee = transfers.pending(owner).get(0);
            assertEquals(-2, fee.quantity());
            assertEquals("APPLIED", transfers.apply(owner, fee, owner.equals("A") ? otherFleet : fleet));
            assertEquals("APPLIED", new CareerTransfers(save, "industry-test").apply(owner, fee,
                    owner.equals("A") ? otherFleet : fleet));
            transfers.acknowledge(owner, fee.id(), "APPLIED");
        }

        void receive(String owner, CampaignFleetAPI destination) {
            var delivery = transfers.pending(owner);
            assertFalse(delivery.isEmpty());
            for (var effect : delivery) {
                assertEquals("APPLIED", transfers.apply(owner, effect, destination));
                assertEquals("APPLIED", new CareerTransfers(save, "industry-test").apply(owner, effect, destination));
                transfers.acknowledge(owner, effect.id(), "APPLIED");
            }
        }

        void reload() {
            transfers = new CareerTransfers(save, "industry-test");
            investments = new NativeIndustryInvestments(sector, transfers, (player, market) -> true);
        }

        void produce() {
            nativeCargos.clear();
            new CoreScript().doCustomProduction();
        }

        CareerBoard.Card quote(String player, String market) {
            return investments.cards(player).stream().filter(card -> card.id().startsWith("industry.quote.")
                    && card.target().equals(market)).findFirst().orElseThrow();
        }

        CareerBoard.Card output(String player) {
            return investments.cards(player).stream().filter(card -> NativeIndustryOutputs.handles(card.id())).findFirst().orElseThrow();
        }
    }

    private static <T> T api(Class<T> type, BiFunction<String,Object[],Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self,m,args) -> {
            if ("equals".equals(m.getName())) return self == args[0];
            if ("hashCode".equals(m.getName())) return System.identityHashCode(self);
            var answer = answers.apply(m.getName(), args);
            return answer == null ? ProxyDefaults.defaultValue(m.getReturnType()) : answer;
        }));
    }
}

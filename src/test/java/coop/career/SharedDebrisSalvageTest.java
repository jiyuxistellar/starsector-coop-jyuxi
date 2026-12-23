package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class SharedDebrisSalvageTest {
    private final SettingsAPI settingsBeforeTest = Global.getSettings();

    @BeforeEach void installSettings() { Global.setSettings(coop.testing.ApiProxies.whiteSettings()); }

    @AfterEach void restoreSettings() { Global.setSettings(settingsBeforeTest); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void theNativeAccidentAndLootResumeAtTheirOwnCheckpoints(boolean interruptAfterDebit) throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        var oldSound = Global.getSoundPlayer();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id", Entities.DEBRIS_FIELD_SHARED)
                    .put("stationRole", "").put("xpSalvage", 0f));
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getColor" -> java.awt.Color.WHITE;
                case "getSpec" -> spec;
                default -> null;
            }));
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> "createCargo".equals(name) ? new Hold().cargo : null));
            Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (name, args) -> null));
            var world = new World();
            long seed = java.util.stream.LongStream.range(1, 10_000)
                    .filter(value -> Misc.getRandom(value, 175).nextFloat() < .4f).findFirst().orElseThrow();
            world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, seed);
            var hold = new Hold();
            hold.goods.put(Commodities.CREW, 500f);
            hold.goods.put(Commodities.HEAVY_MACHINERY, 500f);
            hold.interruptAfterLoss = interruptAfterDebit;
            var save = world.sector.getPersistentData();
            var sector = nativeSector(save, world.location, hold);
            Global.setSector(sector);
            var flags = memory(new HashMap<>(Map.of(MemFlags.SALVAGE_DEBRIS_FIELD, world.field,
                    MemFlags.SALVAGE_SEED, seed + 500L)));
            var drop = new Hold();
            drop.goods.put(Commodities.FUEL, .1f);
            drop.goods.put(Commodities.SUPPLIES, 2.75f);
            BaseSalvageSpecial.addExtraSalvage(drop.cargo, flags, -1);
            var target = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
                case "getMemoryWithoutUpdate" -> flags;
                case "getDropRandom", "getDropValue" -> List.of();
                default -> null;
            });
            var menu = proxy(OptionPanelAPI.class, (name, args) -> null);
            var text = proxy(TextPanelAPI.class, (name, args) -> null);
            var visual = proxy(VisualPanelAPI.class, (name, args) -> {
                assertNotEquals("showLoot", name, "the generated stock cargo belongs to the durable personal receipt");
                return null;
            });
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> target;
                case "getOptionPanel" -> menu;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                default -> null;
            });
            SharedDebrisSalvage.Route route = request -> world.salvage.authority("A", world.fleet, request);
            var scopes = Map.of(MemKeys.ENTITY, flags);
            var first = new SharedDebrisSalvage(sector, "A", () -> 0);
            first.execute(dialog, scopes, "salPerform", route);
            assertEquals(1_000f, hold.resources());
            first.execute(dialog, scopes, "salSalvage", route);
            float afterAccident = hold.resources();
            assertTrue(afterAccident < 1_000f, "original accident deducted materials");
            assertFalse(world.field.isScavenged());
            assertEquals(seed, flags.getLong(MemFlags.SALVAGE_SEED));
            first.flush(route);
            assertEquals("DENIED", world.operation("B", UUID.randomUUID().toString(), "CLAIM", "").get("decision"));

            var reopened = new SharedDebrisSalvage(sector, "A", () -> 1);
            reopened.execute(dialog, scopes, "salSalvage", route);
            if (interruptAfterDebit) {
                assertEquals(afterAccident, hold.resources(), "an uncertain old deduction cannot be charged twice");
                assertFalse(world.field.isScavenged());
                assertTrue(WreckLootReceipts.cards(sector, new CareerTransfers(save, "room"), "A").isEmpty());
                reopened.execute(dialog, scopes, "coopDebrisCancel", route);
                assertEquals("DENIED", world.operation("B", UUID.randomUUID().toString(), "CLAIM", "").get("decision"));
                // Simulate the upgrade of a real interrupted pre-guard operation. No cargo or A-side cache on H.
                var oldH = CareerBoard.table(save,"sharedDebris");
                String fieldKey=oldH.keySet().iterator().next();
                var oldRecord=coop.net.CoopJson.parseObject(oldH.get(fieldKey));
                assertEquals("WRITING",oldRecord.get("state"));
                var onlyHost = new World();
                var hRows=CareerBoard.table(onlyHost.sector.getPersistentData(),"sharedDebris");
                hRows.put(fieldKey,oldH.get(fieldKey));
                var guard=new DebrisReconciliation(onlyHost.sector,"H",()->800_000L);
                guard.reconcileAuthority();
                var preserved=coop.net.CoopJson.parseObject(hRows.get(fieldKey));
                assertEquals("RECONCILING",preserved.get("state"));
                assertEquals(oldRecord.get("nonce"),preserved.get("operationId"));
                assertEquals("A",preserved.get("owner"));
                assertEquals(oldRecord.get("cursor"),preserved.get("cursor"));
                var later=new LinkedHashMap<>(oldRecord);
                later.put("verb","CANCEL");
                assertEquals("REVIEW",guard.authority("A",later).get("decision"));
                later.put("nonce",UUID.randomUUID().toString());
                later.put("verb","CLAIM");
                assertEquals("DENIED",guard.authority("B",later).get("decision"));
                assertEquals(afterAccident,hold.resources());
                assertFalse(world.field.isScavenged());
                System.out.println("B16 legacy post-debit preserved on H alone "+preserved+" A="+hold.goods+" B=DENIED");
                return;
            }
            assertTrue(world.field.isScavenged());
            assertEquals(0f, world.field.getParams().density);
            assertEquals(afterAccident, hold.resources());
            assertEquals("TAKEN", world.operation("B", UUID.randomUUID().toString(), "CLAIM", "").get("decision"));
            var transfers = new CareerTransfers(save, "room");
            var cards = WreckLootReceipts.cards(sector, transfers, "A");
            assertEquals(2, cards.size());
            assertTrue(WreckLootReceipts.cards(sector, transfers, "B").isEmpty());
            assertEquals("打捞物资已入舱", WreckLootReceipts.claim(sector, transfers, "A", cards.get(0), "CLAIM"));
            var archived = WreckLootReceipts.portable(sector, "A");
            var recovered = new LinkedHashMap<String, Object>();
            var reloadedSector = nativeSector(recovered, world.location, hold);
            WreckLootReceipts.restore(reloadedSector, "A", archived).run();
            var resumed = new CareerTransfers(recovered, "room");
            assertEquals(List.of(cards.get(1)), WreckLootReceipts.cards(reloadedSector, resumed, "A"));
            cards.forEach(card -> WreckLootReceipts.claim(reloadedSector, resumed, "A", card, "CLAIM"));
            assertEquals(.1f, hold.goods.get(Commodities.FUEL));
            assertEquals(2.75f, hold.goods.get(Commodities.SUPPLIES));
            assertTrue(WreckLootReceipts.cards(reloadedSector, resumed, "A").isEmpty());
        } finally {
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
            Global.setSoundPlayer(oldSound);
        }
    }

    static SectorAPI nativeSector(Map<String, Object> save, LocationAPI location, Hold hold) {
        var dynamic = proxy(DynamicStatsAPI.class, (name, args) -> switch (name) {
            case "getValue" -> 1f;
            case "getStat" -> new MutableStat(0f);
            default -> null;
        });
        var stats = proxy(MutableFleetStatsAPI.class, (name, args) -> switch (name) {
            case "getDynamic" -> dynamic;
            case "getDetectedRangeMod" -> new StatBonus();
            default -> null;
        });
        var fleetData = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of() : null);
        var fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getCargo" -> hold.cargo;
            case "getStats" -> stats;
            case "getFleetData" -> fleetData;
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            default -> null;
        });
        var faction = proxy(FactionAPI.class, (name, args) -> "getColor".equals(name) ? java.awt.Color.WHITE : null);
        var commodity = proxy(CommoditySpecAPI.class, (name, args) -> switch (name) {
            case "getLowerCaseName" -> "salvage material";
            case "getBasePrice" -> 50f;
            default -> null;
        });
        var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
            case "getCommoditySpec" -> commodity;
            case "getMarketsCopy" -> List.of();
            default -> null;
        });
        var listeners = proxy(ListenerManagerAPI.class, (name, args) -> "getListeners".equals(name) ? List.of() : null);
        var rules = proxy(RulesAPI.class, (name, args) -> null);
        return proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerFleet" -> fleet;
            case "getPlayerFaction" -> faction;
            case "getEconomy" -> economy;
            case "getListenerManager" -> listeners;
            case "getRules" -> rules;
            case "getPersistentData" -> save;
            case "getAllLocations" -> List.of(location);
            default -> null;
        });
    }

    static final class Hold {
        final Map<String, Float> goods = new LinkedHashMap<>();
        final MutableValue credits = new MutableValue(0f);
        boolean interruptAfterLoss;
        boolean interruptAfterDeposit;
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getCredits" -> credits;
            case "createCopy" -> {
                var copy = new Hold();
                copy.goods.putAll(goods);
                copy.credits.set(credits.get());
                yield copy.cargo;
            }
            case "addFromStack", "removeStack" -> {
                CargoStackAPI stack = (CargoStackAPI)args[0];
                goods.merge(stack.getCommodityId(), ("addFromStack".equals(name) ? 1 : -1) * stack.getSize(), Float::sum);
                goods.values().removeIf(value -> value == 0f);
                yield null;
            }
            case "getCrew" -> goods.getOrDefault(Commodities.CREW, 0f).intValue();
            case "getCommodityQuantity" -> goods.getOrDefault((String) args[0], 0f);
            case "getQuantity" -> goods.getOrDefault((String) args[1], 0f);
            case "getStacksCopy" -> goods.entrySet().stream().filter(item -> item.getValue() > 0).map(item ->
                    proxy(CargoStackAPI.class, (key, ignored) -> switch (key) {
                        case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                        case "getCommodityId", "getData" -> item.getKey();
                        case "isCommodityStack" -> true;
                        case "getSize" -> item.getValue();
                        default -> null;
                    })).toList();
            case "addCommodity" -> {
                goods.merge((String) args[0], (Float) args[1], Float::sum);
                if (interruptAfterDeposit) {
                    interruptAfterDeposit = false;
                    throw new IllegalStateException("offline interruption after the return deposit");
                }
                yield null;
            }
            case "addItems" -> { goods.merge((String) args[1], (Float) args[2], Float::sum); yield null; }
            case "removeCommodity" -> {
                goods.merge((String) args[0], -(Float) args[1], Float::sum);
                if (interruptAfterLoss) {
                    interruptAfterLoss = false;
                    throw new IllegalStateException("offline interruption after the native asset debit");
                }
                yield null;
            }
            case "addCrew" -> { goods.merge(Commodities.CREW, ((Integer) args[0]).floatValue(), Float::sum); yield null; }
            case "removeCrew" -> { goods.merge(Commodities.CREW, -((Integer) args[0]).floatValue(), Float::sum); yield null; }
            case "addAll" -> {
                for (var stack : ((CargoAPI) args[0]).getStacksCopy()) goods.merge(stack.getCommodityId(), stack.getSize(), Float::sum);
                yield null;
            }
            case "isEmpty" -> goods.values().stream().noneMatch(value -> value > 0);
            default -> null;
        });

        float resources() { return goods.get(Commodities.CREW) + goods.get(Commodities.HEAVY_MACHINERY); }
    }

    @Test void oneSeatClaimsTheLiveFieldAndTheOtherSeatsReceiveItsConsumedCursor() {
        for (String winner : List.of("H", "A", "B", "C")) {
            var world = new World();
            String nonce = UUID.randomUUID().toString();
            var start = world.operation(winner, nonce, "CLAIM", "");
            assertEquals("GRANTED", start.get("decision"));
            assertEquals(new SharedDebrisSalvage.Cursor(.75f, 41L, false), SharedDebrisSalvage.Cursor.read((String) start.get("cursor")));
            var otherSeats = List.of("H", "A", "B", "C").stream().filter(id -> !winner.equals(id)).toList();
            for (var player : otherSeats) assertEquals("DENIED", world.operation(player, UUID.randomUUID().toString(), "CLAIM", "").get("decision"));
            assertEquals("AUTHORIZED", world.operation(winner, nonce, "BEGIN", "").get("decision"));
            var invalid = new SharedDebrisSalvage.Cursor(.25f, 77L, true);
            assertEquals("REVIEW", world.operation(winner, nonce, "FINISH", invalid.wire()).get("decision"));
            assertFalse(world.field.isScavenged());
            var finish = new SharedDebrisSalvage.Cursor(0f, 93L, true);
            assertEquals("DONE", world.operation(winner, nonce, "FINISH", finish.wire()).get("decision"));
            assertEquals("DONE", world.operation(winner, nonce, "FINISH", finish.wire()).get("decision"));
            for (var player : otherSeats) {
                assertEquals("TAKEN", world.operation(player, UUID.randomUUID().toString(), "CLAIM", "").get("decision"));
                var replica = new World();
                world.salvage.snapshots(world.location).forEach(replica.salvage::applySnapshot);
                assertTrue(replica.field.isScavenged());
                assertEquals(0f, replica.field.params.density);
                assertEquals(93L, replica.field.getEntity().getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED));
            }
        }
    }

    @Test void anUnstartedGrantCanExpireWithoutAcceptingTheOldCursor() {
        var world = new World();
        String a = UUID.randomUUID().toString(), b = UUID.randomUUID().toString();
        assertEquals("GRANTED", world.operation("A", a, "CLAIM", "").get("decision"));
        world.now = SalvageReservations.expiresAt(0);
        assertEquals("GRANTED", world.operation("B", b, "CLAIM", "").get("decision"));
        assertEquals("CANCELLED", world.operation("A", a, "BEGIN", "").get("decision"));
        assertEquals("AUTHORIZED", world.operation("B", b, "BEGIN", "").get("decision"));
    }

    @Test void aLateSeatReceivesTheHundredAndTwentyNinthSearchedField() {
        var sender = new World(129);
        var replica = new World(129);
        sender.fields.forEach(field -> {
            field.setScavenged(true);
            field.params.density = .125f;
            field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, 104L);
        });
        var pages = sender.salvage.snapshots(sender.location);
        assertEquals(2,pages.size());
        replica.salvage.applySnapshot(pages.get(0));
        assertFalse(replica.fields.get(128).isScavenged());
        replica.salvage.applySnapshot(pages.get(1));
        assertTrue(replica.fields.get(128).isScavenged());
        for (var field : replica.fields) {
            assertEquals(.125f,field.params.density);
            assertEquals(104L,field.getEntity().getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED));
        }
    }

    @Test void anOldStartedReservationCanSettleFromTheOriginalNativeCursor() {
        var world = new World();
        String nonce = UUID.randomUUID().toString();
        assertEquals("GRANTED", world.operation("A", nonce, "CLAIM", "").get("decision"));
        assertEquals("AUTHORIZED", world.operation("A", nonce, "BEGIN", "").get("decision"));
        world.salvage.reconcileAuthority();
        assertEquals("DENIED", world.operation("B", UUID.randomUUID().toString(), "CLAIM", "").get("decision"));
        world.field.setScavenged(true);
        world.field.params.density = 0f;
        world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, 389L);
        world.salvage.reconcileAuthority();
        assertEquals("TAKEN", world.operation("C", UUID.randomUUID().toString(), "CLAIM", "").get("decision"));
        var recovered = world.operation("A", nonce, "CLAIM", "");
        assertEquals("DONE", recovered.get("decision"));
        assertEquals(new SharedDebrisSalvage.Cursor(0f, 389L, true),
                SharedDebrisSalvage.Cursor.read((String) recovered.get("cursor")));
    }

    static final class World {
        String originalId="debris";
        DebrisFieldTerrainPlugin field;
        final AtomicReference<DebrisFieldTerrainPlugin> first=new AtomicReference<>();
        final org.lwjgl.util.vector.Vector2f center=new org.lwjgl.util.vector.Vector2f();
        void generated(float width,float density) {
            var old=field.getEntity();
            var p=new DebrisFieldTerrainPlugin.DebrisFieldParams(width,density,1e7f,0f);
            p.source=DebrisFieldTerrainPlugin.DebrisFieldSource.GEN;
            p.baseDensity=1f;
            field=new DebrisFieldTerrainPlugin();
            field.init("debris_field",old,p);
            first.set(field);
            fields.set(0,field);
        }
        final java.util.ArrayList<DebrisFieldTerrainPlugin> fields = new java.util.ArrayList<>();
        final java.util.List<SalvageEntityGenDataSpec.DropData> terrainValue = new java.util.ArrayList<>();
        final java.util.List<SalvageEntityGenDataSpec.DropData> terrainRandom = new java.util.ArrayList<>();
        final java.util.List<CampaignFleetAPI> nearby=new java.util.ArrayList<>();
        final LocationAPI location;
        final SharedDebrisSalvage salvage;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        long now;
        void failAfterScavenged() { ((Field)field).failAfterScavenged = true; }

        World() { this(1); }

        World(int count) {
            var terrains = new java.util.ArrayList<CampaignTerrainAPI>();
            location = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getFleets" -> List.copyOf(nearby);
                case "getCustomEntities", "getEntitiesWithTag", "getAllEntities", "getPlanets", "getAsteroids", "getStations" -> List.of();
                case "getId" -> "system";
                case "getTerrainCopy" -> List.copyOf(terrains);
                default -> null;
            });
            for (int i = 0; i < count; i++) {
                var debris = i==0?first:new AtomicReference<DebrisFieldTerrainPlugin>();
                // Timed cargo in the ordinary slot must use the real RC8 expiry semantics.
                var flags = new com.fs.starfarer.campaign.rules.Memory();
                flags.set(MemFlags.SALVAGE_SEED, 41L);
                String id = i == 0 ? "debris" : "debris-" + i;
                var terrain = proxy(CampaignTerrainAPI.class, (name, args) -> switch (name) {
                    case "getId" -> id.equals("debris")?originalId:id;
                    case "isAlive" -> true;
                    case "getContainingLocation" -> location;
                    case "getPlugin" -> debris.get();
                    case "getLocation" -> center;
                    case "getDropValue" -> terrainValue;
                    case "getDropRandom" -> terrainRandom;
                    case "getMemoryWithoutUpdate", "getMemory" -> flags;
                    default -> null;
                });
                var field = new Field(terrain);
                debris.set(field);
                fields.add(field);
                terrains.add(terrain);
            }
            field = fields.get(0);
            var save = new HashMap<String, Object>();
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getAllLocations" -> List.of(location);
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                default -> null;
            });
            salvage = new SharedDebrisSalvage(sector, "H", () -> now);
        }

        Map<String, Object> operation(String player, String nonce, String verb, String cursor) {
            return salvage.authority(player, fleet, Map.of("location", "system", "field", "debris", "nonce", nonce, "verb", verb, "cursor", cursor));
        }
    }

    private static final class Field extends DebrisFieldTerrainPlugin {
        private boolean failAfterScavenged;
        @Override public void setScavenged(Boolean value) {
            super.setScavenged(value);
            if (failAfterScavenged) {
                failAfterScavenged = false;
                throw new IllegalStateException("cut after setting scavenged");
            }
        }
        Field(CampaignTerrainAPI terrain) {
            entity = terrain;
            params = new DebrisFieldParams(750f, .75f, 30f, 4f);
        }
        @Override public boolean containsEntity(SectorEntityToken test) { return true; }
    }
}

package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.listeners.ObjectiveEventListener;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.BaseCampaignObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.NavBuoyEntityPlugin;
import com.fs.starfarer.api.impl.campaign.SensorArrayEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.campaign.CoopObjectiveCondition;
import coop.campaign.CoopWorldEntitySpawn;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class FacilityOperationsJourneyTest {
    private static final List<String> TYPES = List.of(Entities.COMM_RELAY_MAKESHIFT,Entities.NAV_BUOY_MAKESHIFT,
            Entities.SENSOR_ARRAY_MAKESHIFT);

    @Test void nativeFacilityDisruptionAndRestorationUseTheOriginalRemainingTime() {
        var settings = Global.getSettings();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            for (String type : TYPES) {
                var origin = new CareerFacilityConstructionTest.World();
                var guest = new CareerFacilityConstructionTest.World();
                var source = facility(origin,type,"field");
                var copy = facility(guest,type,"field");
                guest.verifyNativeBonus(copy,type);
                boolean relay = copy.hasTag(Tags.COMM_RELAY);
                var original = (BaseCampaignObjectivePlugin)source.getCustomPlugin();
                var observed = (BaseCampaignObjectivePlugin)copy.getCustomPlugin();
                if (relay) {
                    source.getMemoryWithoutUpdate().set(MemFlags.OBJECTIVE_NON_FUNCTIONAL,true,6f);
                    copy.getMemoryWithoutUpdate().set(BaseCampaignObjectivePlugin.HACKED,true,12f);
                    assertTrue(CoopAcademyRuinsMission.inCommRange(guest.sector,guest.player));
                } else {
                    original.setHacked(true,13f);
                    original.setReset(true,6f);
                }
                String payload = CoopObjectiveCondition.capture(source,origin.clock).encode();
                guest.day += 2;
                var state = CoopObjectiveCondition.decode(payload);
                state.apply(copy,guest.clock);
                String impaired = relay ? MemFlags.OBJECTIVE_NON_FUNCTIONAL : BaseCampaignObjectivePlugin.RESET;
                assertEquals(4f,copy.getMemoryWithoutUpdate().getExpire(impaired));
                assertTrue(observed.isHacked());
                if (relay) assertFalse(CoopAcademyRuinsMission.inCommRange(guest.sector,guest.player));
                if (copy.getCustomPlugin() instanceof NavBuoyEntityPlugin nav) {
                    guest.navigation.unmodifyFlat("nav_buoy");
                    nav.advance(1f);
                    assertNull(guest.navigation.getFlatBonus("nav_buoy"));
                }
                if (copy.getCustomPlugin() instanceof SensorArrayEntityPlugin sensor) {
                    sensor.advance(1f);
                    assertTrue(sensor.isReset());
                    assertEquals(SensorArrayEntityPlugin.SENSOR_BONUS_MAKESHIFT,guest.sensors.getFlatBonus("sensor_array").value);
                }
                guest.day += 3;
                state.apply(copy,guest.clock);
                assertEquals(1f,copy.getMemoryWithoutUpdate().getExpire(impaired));
                origin.day += 6;
                guest.day += 1;
                CoopObjectiveCondition.decode(CoopObjectiveCondition.capture(source,origin.clock).encode()).apply(copy,guest.clock);
                assertFalse(copy.getMemoryWithoutUpdate().getBoolean(impaired));
                guest.verifyNativeBonus(copy,type);
                if (relay) {
                    assertTrue(CoopAcademyRuinsMission.inCommRange(guest.sector,guest.player));
                    assertTrue(observed.isHacked());
                }
            }
        } finally { Global.setSettings(settings); }
    }

    @Test void oneDismantlerGetsTheNativeMaterialsAndAColdObserverCannotResurrectTheFacility() {
        var oldSector = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class,(method,args) -> "createCargo".equals(method) ? new Loot().cargo : null));
            for (String type : TYPES) verifyDismantling(type);
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static void verifyDismantling(String type) {
        var host = new CareerFacilityConstructionTest.World();
        var guest = new CareerFacilityConstructionTest.World();
        String id = CareerFacilityConstruction.PREFIX + UUID.randomUUID();
        var authority = facility(host,type,id);
        var owing = facility(guest,type,id);
        var notifications = new AtomicInteger();
        host.objectiveListeners.add(proxy(ObjectiveEventListener.class,(method,args) -> {
            if ("reportObjectiveDestroyed".equals(method) && args[0] == authority) notifications.incrementAndGet();
            return null;
        }));
        var visual = proxy(VisualPanelAPI.class,(method,args) -> {
            if ("showLoot".equals(method)) fail("Facility salvage must first save the original material batch");
            return null;
        });
        var dialog = proxy(InteractionDialogAPI.class,(method,args) -> switch (method) {
            case "getInteractionTarget" -> owing;
            case "getVisualPanel" -> visual;
            case "getTextPanel" -> proxy(TextPanelAPI.class,(key,ignored) -> null);
            case "getOptionPanel" -> proxy(OptionPanelAPI.class,(key,ignored) -> null);
            default -> null;
        });
        Global.setSector(guest.sector);
        var contested = new SharedWreckSalvage.Attempt(SharedFacilitySalvage.key(authority),UUID.randomUUID().toString(),SharedFacilitySalvage.OPTION);
        SharedWreckSalvage.Route route = (attempt,verb) -> {
            Global.setSector(host.sector);
            try {
                var result = SharedWreckSalvage.arbitrate(host.sector,"B",host.player,attempt,verb,5000);
                if ("CLAIM".equals(verb)) assertEquals("DENIED",SharedWreckSalvage.arbitrate(host.sector,"C",host.player,contested,"CLAIM",5000));
                return result;
            } finally { Global.setSector(guest.sector); }
        };
        assertTrue(SharedWreckSalvage.matches(guest.sector,dialog,SharedFacilitySalvage.OPTION));
        SharedWreckSalvage.execute(guest.sector,"B",dialog,Map.of(MemKeys.ENTITY,owing.getMemoryWithoutUpdate()),SharedFacilitySalvage.OPTION,route);
        assertNull(guest.sector.getEntityById(id));
        assertNull(host.sector.getEntityById(id));
        assertEquals(1,notifications.get());
        var restored = host.location.getEntitiesWithTag(Tags.STABLE_LOCATION);
        assertEquals(1,restored.size());
        assertEquals(owing.getLocation(),restored.get(0).getLocation());
        assertTrue(restored.get(0).getMemoryWithoutUpdate().getBoolean(MemFlags.RECENTLY_SALVAGED));

        var transfer = new CareerTransfers(guest.save,"B");
        var loot = WreckLootReceipts.cards(guest.sector,transfer,"B");
        assertEquals(3,loot.size());
        assertTrue(WreckLootReceipts.cards(guest.sector,transfer,"A").isEmpty());
        assertTrue(WreckLootReceipts.cards(host.sector,new CareerTransfers(host.save,"H"),"H").isEmpty());
        var archive = CoopJson.parseObject(CoopNexCommandLedger.json(WreckLootReceipts.portable(guest.sector,"B")));
        var cold = new CareerFacilityConstructionTest.World();
        WreckLootReceipts.restore(cold.sector,"B",archive).run();
        Global.setSector(cold.sector);
        var claims = new CareerTransfers(cold.save,"B");
        for (var card : WreckLootReceipts.cards(cold.sector,claims,"B")) {
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(cold.sector,claims,"B",card,"CLAIM"));
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(cold.sector,claims,"B",card,"CLAIM"));
        }
        assertEquals(107f,cold.inventory.get(Commodities.HEAVY_MACHINERY));
        assertEquals(115f,cold.inventory.get(Commodities.METALS));
        assertEquals(102f,cold.inventory.get(Commodities.RARE_METALS));

        var late = new CareerFacilityConstructionTest.World();
        var oldConstruction = new CoopWorldEntitySpawn(id,type,"facility-system",50,70,0,0,Map.of(),Factions.PLAYER,
                "original-stable-point",CoopWorldEntitySpawn.Orbit.NONE);
        Global.setSector(late.sector);
        CareerFacilityConstruction.applySnapshot(late.sector,oldConstruction,new CoopObjectiveCondition(0,0,0,0,0));
        var destruction = SharedFacilitySalvage.snapshot(host.sector,host.player);
        assertEquals(1,destruction.size());
        SharedFacilitySalvage.apply(late.sector,destruction.get(0));
        CareerFacilityConstruction.applySnapshot(late.sector,oldConstruction,new CoopObjectiveCondition(0,0,0,0,0));
        SharedFacilitySalvage.apply(late.sector,destruction.get(0));
        assertNull(late.sector.getEntityById(id));
        assertEquals(1,late.location.getEntitiesWithTag(Tags.STABLE_LOCATION).size());
        if (Entities.COMM_RELAY_MAKESHIFT.equals(type)) assertFalse(CoopAcademyRuinsMission.inCommRange(late.sector,late.player));
        var restoredSite = late.location.getEntitiesWithTag(Tags.STABLE_LOCATION).get(0);
        var rebuilt = new CoopWorldEntitySpawn(CareerFacilityConstruction.PREFIX + UUID.randomUUID(),type,"facility-system",
                50,70,0,0,Map.of(),Factions.PLAYER,CareerFacilityConstruction.key(restoredSite),CoopWorldEntitySpawn.Orbit.NONE);
        CareerFacilityConstruction.applySnapshot(late.sector,rebuilt,new CoopObjectiveCondition(0,0,0,0,0));
        SharedFacilitySalvage.apply(late.sector,destruction.get(0));
        assertEquals(1,late.entities.size());
        assertNotNull(late.sector.getEntityById(rebuilt.coopEntityId()));
    }

    private static SectorEntityToken facility(CareerFacilityConstructionTest.World world,String type,String id) {
        world.location.removeEntity(world.site);
        var out = world.add(id,type,Factions.PLAYER);
        out.setLocation(50f,70f);
        return out;
    }

    private static final class Loot {
        final Map<String,Float> quantities = new LinkedHashMap<>();
        final CargoAPI cargo = proxy(CargoAPI.class,(method,args) -> switch (method) {
            case "addCommodity" -> { quantities.put((String)args[0],(Float)args[1]); yield null; }
            case "getStacksCopy" -> quantities.entrySet().stream().map(item -> proxy(CargoStackAPI.class,(key,ignored) -> switch (key) {
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "getData", "getCommodityId" -> item.getKey();
                case "getSize" -> item.getValue();
                default -> null;
            })).toList();
            default -> null;
        });
    }
}

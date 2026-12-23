package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.shared.WormholeManager;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerWormholeAnchorsTest {
    @Test void localDeploymentConsumesTheNamedAnchorAndExactlyOneFuelPayment() {
        var originalSector = Global.getSector();
        var world = new World();
        var original = WormholeManager.createWormholeAnchor("foxtrot","Foxtrot");
        var amount = new AtomicInteger(1);
        var fuel = new AtomicInteger(290);
        var refuseFuelWrite = new AtomicBoolean(true);
        var stack = proxy(CargoStackAPI.class,(name,args) -> switch (name) {
            case "isSpecialStack" -> true;
            case "getSize" -> (float)amount.get();
            case "getSpecialDataIfSpecial" -> original;
            default -> null;
        });
        var inventory = proxy(CargoAPI.class,(name,args) -> switch (name) {
            case "getStacksCopy" -> List.of(stack);
            case "getQuantity" -> original.equals(args[1]) ? (float)amount.get() : 0f;
            case "getFuel" -> (float)fuel.get();
            case "removeItems" -> { amount.decrementAndGet(); yield null; }
            case "removeCommodity" -> {
                if (refuseFuelWrite.getAndSet(false)) throw new IllegalStateException("offline stop after original anchor moved");
                fuel.addAndGet(-((Number)args[1]).intValue()); yield null;
            }
            case "addSpecial" -> { amount.incrementAndGet(); yield null; }
            case "addCommodity" -> { fuel.addAndGet(((Number)args[1]).intValue()); yield null; }
            default -> null;
        });
        var options = proxy(OptionPanelAPI.class,(name,args) -> "hasOption".equals(name));
        var encounter = proxy(InteractionDialogAPI.class,(name,args) -> switch (name) {
            case "getInteractionTarget" -> world.stable;
            case "getOptionPanel" -> options;
            default -> null;
        });
        var ui = proxy(CampaignUIAPI.class,(name,args) -> "getCurrentInteractionDialog".equals(name) ? encounter : null);
        var data = proxy(FleetDataAPI.class,(name,args) -> null);
        var fleet = proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
            case "getCargo" -> inventory;
            case "getFleetData" -> data;
            default -> null;
        });
        var save = new java.util.concurrent.atomic.AtomicReference<Map<String,Object>>(world.save);
        var sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
            case "getPlayerFleet" -> fleet;
            case "getCampaignUI" -> ui;
            case "getMemoryWithoutUpdate" -> world.global;
            case "getPlayerMemoryWithoutUpdate" -> world.playerMemory;
            case "getPersistentData" -> save.get();
            default -> null;
        });
        String id = "wormhole.88888888-1888-4888-8888-888888888888.";
        var actual = new CareerTransfers.Effect(id+"debit","B",CareerWormholeAnchors.KIND,"stable",json(List.of(original.getData(),0,100)),-1);
        var compensation = new CareerTransfers.Effect(id+"refund","B",CareerWormholeAnchors.KIND,"stable",actual.payload(),1);
        try {
            Global.setSector(sector);
            var transfers = new CareerTransfers(world.save,"B");
            assertEquals("REFUSED",transfers.apply("A",actual,fleet));
            assertEquals("WAIT",transfers.apply("B",actual,fleet));
            assertEquals(0,amount.get());
            assertEquals(290,fuel.get());
            var archive = CoopJson.parseObject(json(CareerAssetCheckpoint.portable(sector,"B")));
            save.set(new HashMap<>());
            CareerAssetCheckpoint.prepareRestore(sector,"B",CareerAssetCheckpoint.validate(archive,"B")).run();
            transfers = new CareerTransfers(save.get(),"B");
            assertEquals("APPLIED",transfers.apply("B",actual,fleet));
            assertEquals("APPLIED",transfers.apply("B",actual,fleet));
            assertEquals(0,amount.get());
            assertEquals(190,fuel.get());
            assertEquals("APPLIED",transfers.apply("B",compensation,fleet));
            assertEquals("APPLIED",transfers.apply("B",compensation,fleet));
            assertEquals(1,amount.get());
            assertEquals(290,fuel.get());
        } finally { Global.setSector(originalSector); }
    }

    @Test void onlyThePayerCanRecoverTheNativeAnchorAndItsOriginalStableLocation() {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try {
            CoopGuestMirrorHandle.clear();
            var world = new World();
            Global.setSector(world.sector);
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> null));
            Global.setFactory(proxy(FactoryAPI.class,(name,args) -> "createJumpPoint".equals(name)
                    ? world.entity(JumpPointAPI.class,"first-local-id",false) : null));
            for (String guest : List.of("A","B","C")) CoopGuestMirrorHandle.publish(guest,world.fleet());
            var anchor = WormholeManager.createWormholeAnchor("foxtrot","Foxtrot");
            var transfers = new CareerTransfers(world.save,"H");
            var anchors = new CareerWormholeAnchors(world.sector,"H",transfers);
            for (String guest : List.of("A","B","C")) anchors.observe(guest,Map.of("wormholeAnchorVisit",List.of("stable",List.of(anchor.getData()),1,"")));
            assertTrue(anchors.cards("H").isEmpty());
            var offer = anchors.cards("C").get(0);
            assertEquals("虫洞锚、原地点或归属已变化",anchors.execute("A",offer,"deploy"));
            assertEquals("已登记原锚部署与个人燃料",anchors.execute("C",offer,"deploy"));
            assertTrue(anchors.cards("B").isEmpty());
            anchors.advance();
            var charge = transfers.pending("C").get(0);
            transfers.acknowledge("A",charge.id(),"APPLIED");
            anchors.advance();
            assertNull(WormholeManager.get().getDeployed("foxtrot"));
            world.playerMemory.set(WormholeManager.GOT_WORMHOLE_CALIBRATION_DATA,false);
            transfers.acknowledge("C",charge.id(),"APPLIED");
            anchors = new CareerWormholeAnchors(world.sector,"H",transfers);
            anchors.advance();
            var point = WormholeManager.get().getDeployed("foxtrot").jumpPoint;
            assertTrue(point.getId().startsWith("coop_wormhole_"));
            assertEquals(List.of(point),world.entities);
            assertTrue(CareerWormholeAnchors.detachedStableLocation(world.sector,"stable"));
            assertFalse(world.playerMemory.getBoolean(WormholeManager.GOT_WORMHOLE_CALIBRATION_DATA));
            assertFalse(point.getMemoryWithoutUpdate().getBoolean(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY));
            var order = point.getMemoryWithoutUpdate().getString(CareerWormholeAnchors.MANAGED);
            assertTrue(json(anchors.snapshot()).contains(order));
            for (String guest : List.of("A","B","C")) anchors.observe(guest,Map.of("wormholeAnchorVisit",List.of("",List.of(),0,order)));
            assertTrue(anchors.cards("A").isEmpty());
            assertTrue(anchors.cards("B").isEmpty());
            var removal = anchors.cards("C").get(0);
            assertEquals("已登记本人回收原锚",anchors.execute("C",removal,"recover"));
            anchors.advance();
            anchors.advance();
            var recovery = transfers.pending("C").get(0);
            assertTrue(recovery.id().endsWith(".return"));
            assertEquals(1,recovery.quantity());
            assertEquals(List.of(world.stable),world.entities);
            assertFalse(CareerWormholeAnchors.detachedStableLocation(world.sector,"stable"));
            assertNull(WormholeManager.get().getDeployed("foxtrot"));
            for (String other : List.of("H","A","B")) assertTrue(transfers.pending(other).isEmpty());
            transfers.acknowledge("C",recovery.id(),"APPLIED");
            anchors.advance();
            anchors.advance();
            assertTrue(transfers.pending("C").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
            Global.setSector(oldSector);
        }
    }

    @Test void anUncalibratedGuestCannotBorrowTheHostsCalibration() {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try {
            var world = new World();
            Global.setSector(world.sector);
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class,(name,args) -> "createJumpPoint".equals(name)
                    ? world.entity(JumpPointAPI.class,"native-uncalibrated",false) : null));
            world.playerMemory.set(WormholeManager.GOT_WORMHOLE_CALIBRATION_DATA,true);
            CoopGuestMirrorHandle.publish("B",world.fleet());
            var original = WormholeManager.createWormholeAnchor("unstable-foxtrot","Foxtrot");
            var transfers = new CareerTransfers(world.save,"H");
            var anchors = new CareerWormholeAnchors(world.sector,"H",transfers);
            anchors.observe("B",Map.of("wormholeAnchorVisit",List.of("stable",List.of(original.getData()),0,"")));
            assertEquals("已登记原锚部署与个人燃料",anchors.execute("B",anchors.cards("B").get(0),"deploy"));
            anchors.advance();
            transfers.acknowledge("B",transfers.pending("B").get(0).id(),"APPLIED");
            anchors.advance();
            var point = WormholeManager.get().getDeployed("unstable-foxtrot").jumpPoint;
            assertTrue(point.getMemoryWithoutUpdate().getBoolean(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY));
            assertTrue(world.playerMemory.getBoolean(WormholeManager.GOT_WORMHOLE_CALIBRATION_DATA));
            assertEquals(world.stable.getLocation(), point.getLocation());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
            Global.setSector(oldSector);
        }
    }

    @Test void aGuestCanSelectAnAnchorBeyondTheOldCargoReportLimit() {
        var oldSector = Global.getSector();
        var world = new World();
        try {
            Global.setSector(world.sector);
            CoopGuestMirrorHandle.publish("C", world.fleet());
            var stacks = new ArrayList<CargoStackAPI>();
            for (int i = 0; i < 300; i++) {
                String id = "a" + String.format(java.util.Locale.ROOT, "%03d", i);
                var item = WormholeManager.createWormholeAnchor(id, id);
                stacks.add(proxy(CargoStackAPI.class, (name, args) -> switch (name) {
                    case "isSpecialStack" -> true;
                    case "getSize" -> 1f;
                    case "getSpecialDataIfSpecial" -> item;
                    default -> null;
                }));
            }
            var cargo = proxy(CargoAPI.class, (name, args) -> "getStacksCopy".equals(name) ? stacks : null);
            var fleet = proxy(CampaignFleetAPI.class, (name, args) -> "getCargo".equals(name) ? cargo : null);
            var options = proxy(OptionPanelAPI.class, (name, args) -> "hasOption".equals(name));
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> world.stable;
                case "getOptionPanel" -> options;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (name, args) -> "getCurrentInteractionDialog".equals(name) ? dialog : null);
            var guest = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getCampaignUI" -> ui;
                case "getPlayerFleet" -> fleet;
                case "getPlayerMemoryWithoutUpdate" -> world.playerMemory;
                default -> null;
            });
            var host = new CareerWormholeAnchors(world.sector, "H", new CareerTransfers(world.save, "H"));
            var pages = new ArrayList<Map<String, Object>>();
            var sync = new HashMap<String, Object>(Map.of("kind", "SYNC"));
            CareerWormholeAnchors.write(guest, sync, pages::add);
            assertEquals(5, pages.size());
            host.observe("C", sync);
            host.observeInventoryPage("C", pages.get(1));
            assertTrue(host.cards("C").isEmpty());
            pages.forEach(page -> host.observeInventoryPage("C", page));
            assertEquals(300, host.cards("C").size());
            assertTrue(host.cards("A").isEmpty());
            var offer = host.cards("C").stream().filter(card -> card.title().contains("a299")).findFirst().orElseThrow();
            var action = new HashMap<String, Object>(Map.of("kind", "ACT", "id", offer.id()));
            CareerWormholeAnchors.write(guest, action, page -> fail("selection should contain only its exact anchor"));
            host.observe("C", action);
            assertEquals("已登记原锚部署与个人燃料", host.execute("C", offer, "deploy"));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
        }
    }

    private static final class World {
        final Map<String,Object> save = new HashMap<>();
        final List<SectorEntityToken> entities = new ArrayList<>();
        final MemoryAPI global = memory(), playerMemory = memory();
        final LocationAPI location = proxy(LocationAPI.class,(method,args) -> switch (method) {
            case "addEntity" -> { entities.add((SectorEntityToken) args[0]); yield null; }
            case "removeEntity" -> { entities.remove(args[0]); yield null; }
            case "getEntitiesWithTag" -> entities.stream().filter(entity -> entity.hasTag((String)args[0])).toList();
            case "addCustomEntity" -> {
                var added = entity(CustomCampaignEntityAPI.class,"new-native-stable",true);
                entities.add(added);
                yield added;
            }
            default -> null;
        });
        final SectorEntityToken stable = entity(SectorEntityToken.class,"stable",true);
        final CampaignFleetAPI host = fleet();
        final SectorAPI sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> global;
            case "getPlayerMemoryWithoutUpdate" -> playerMemory;
            case "getPersistentData" -> save;
            case "getPlayerFleet" -> host;
            case "getEntityById" -> entities.stream().filter(entity -> entity.getId().equals(args[0])).findFirst().orElse(null);
            default -> null;
        });

        World() {
            entities.add(stable);
            stable.getMemoryWithoutUpdate().set(WormholeManager.LIMBO_STABLE_LOCATION,true);
        }

        private <T extends SectorEntityToken> T entity(Class<T> type,String seed,boolean stable) {
            var mem = memory();
            var id = new java.util.concurrent.atomic.AtomicReference<>(seed);
            return proxy(type,(name,args) -> switch (name) {
                case "getId" -> id.get();
                case "setId" -> { id.set((String)args[0]); yield null; }
                case "isAlive" -> true;
                case "getMemoryWithoutUpdate" -> mem;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(10,10);
                case "hasTag" -> stable && Tags.STABLE_LOCATION.equals(args[0]);
                default -> null;
            });
        }

        private CampaignFleetAPI fleet() { return entity(CampaignFleetAPI.class,"player",false); }
    }

    private static MemoryAPI memory() {
        var values = new HashMap<String,Object>();
        return proxy(MemoryAPI.class,(method,args) -> switch (method) {
            case "get", "getString" -> values.get(args[0]);
            case "set" -> { values.put((String)args[0],args[1]); yield null; }
            case "getBoolean" -> Boolean.TRUE.equals(values.get(args[0]));
            case "unset" -> { values.remove(args[0]); yield null; }
            default -> null;
        });
    }
}

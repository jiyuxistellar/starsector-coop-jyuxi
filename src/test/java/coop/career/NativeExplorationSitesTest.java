package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.Cryorevival;
import com.fs.starfarer.api.impl.campaign.econ.impl.PopulationAndInfrastructure;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.intel.misc.CryosleeperIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.HypershuntIntel;
import coop.campaign.CoopExplorationDefenders;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeExplorationSitesTest {
    @Test void nativeCryorevivalAndCoronalTapUseTheRecoveredOriginalSites() {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getColor" -> java.awt.Color.WHITE;
            case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2_000f : 0f;
            default -> null;
        }));
        try {
            var host = new World();
            var explorer = new World();
            Global.setSector(explorer.sector);
            new CryosleeperIntel(explorer.cryosleeper, null);
            new HypershuntIntel(explorer.shunt, null);
            var discovery = explorer.snapshot();
            Global.setSector(host.sector);
            host.position.set(100_000f, 0f);
            assertTrue(NativeExplorationSites.authority(host.sector, host.fleet, discovery).isEmpty());
            assertTrue(host.intel.isEmpty());
            host.position.set(0f, 0f);
            NativeExplorationSites.authority(host.sector, host.fleet, discovery);
            assertSame(host.cryosleeper, CryosleeperIntel.getCryosleeperIntel(host.cryosleeper).getEntity());
            assertSame(host.shunt, HypershuntIntel.getHypershuntIntel(host.shunt).getEntity());
            assertNull(Cryorevival.getNearestCryosleeper(new Vector2f(), true));
            assertNull(PopulationAndInfrastructure.getNearestCoronalTap(new Vector2f(), true));

            host.finishDefender(host.cryosleeper);
            host.finishDefender(host.shunt);
            var cleared = NativeExplorationSites.authority(host.sector, host.fleet, discovery);
            assertEquals(Map.of("C:cryo",7,"H:shunt",3),cleared.get("knownAncientSites"));
            assertSame(host.cryosleeper,Cryorevival.getNearestCryosleeper(new Vector2f(),true).one);
            assertTrue(Cryorevival.getDistancePopulationMult(new Vector2f(2_000f,0f))>0f);
            assertEquals(0f,Cryorevival.getDistancePopulationMult(new Vector2f(40_000f,0f)));

            var room = new CareerTransfers(host.save,"room");
            var repair = new HypershuntRepairs(host.sector,room,actor -> "B".equals(actor) ? host.fleet : null);
            var order = repair.cards("B").get(0);
            assertEquals("设施、执行人或位置已变化",repair.execute("A",order,"REPAIR"));
            assertEquals("已登记本人交付，正在核对材料",repair.execute("B",order,"REPAIR"));
            var effect = room.pending("B").get(0);
            String ticket = (String)room.transport(effect).get("assetAuthority");
            Global.setSector(explorer.sector);
            NativeExplorationSites.apply(explorer.sector,cleared);
            explorer.interruptAfterMetals = true;
            var personal = new CareerTransfers(explorer.save,"room");
            assertEquals("REVIEW",personal.applyHosted("B",effect,ticket,explorer.fleet));
            assertEquals(5_000f,explorer.goods.get(Commodities.METALS));
            assertEquals(7_000f,explorer.goods.get(Commodities.RARE_METALS));
            var partial = CareerAssetCheckpoint.validate(CareerAssetCheckpoint.portableLedger(explorer.sector,"B"),"B");
            assertEquals(0,room.acceptCheckpoint("B",partial));
            assertTrue(HypershuntRepairs.open(host.shunt));

            var restored = new World();
            restored.goods.putAll(explorer.goods);
            CareerAssetCheckpoint.prepareRestore(restored.sector,"B",partial).run();
            Global.setSector(restored.sector);
            var retry = new CareerTransfers(restored.save,"room");
            assertEquals("APPLIED",retry.applyHosted("B",effect,ticket,restored.fleet));
            assertEquals("APPLIED",retry.applyHosted("B",effect,ticket,restored.fleet));
            assertEquals(5_000f,restored.goods.get(Commodities.METALS));
            assertEquals(2_000f,restored.goods.get(Commodities.RARE_METALS));
            assertEquals(25_000f,host.goods.get(Commodities.METALS));
            assertEquals(1,room.acceptCheckpoint("B",CareerAssetCheckpoint.portableLedger(restored.sector,"B")));
            Global.setSector(host.sector);
            repair.advance();
            assertTrue(host.shunt.getMemoryWithoutUpdate().getBoolean("$usable"));
            assertEquals(5f,host.shunt.getMemoryWithoutUpdate().getExpire("$beingRepaired"));
            assertSame(host.shunt,PopulationAndInfrastructure.getNearestCoronalTap(new Vector2f(),true).one);

            var late = new World();
            Global.setSector(late.sector);
            NativeExplorationSites.apply(late.sector,host.snapshot());
            assertSame(late.cryosleeper,Cryorevival.getNearestCryosleeper(new Vector2f(),true).one);
            assertSame(late.shunt,PopulationAndInfrastructure.getNearestCoronalTap(new Vector2f(),true).one);
            assertEquals(5f,late.shunt.getMemoryWithoutUpdate().getExpire("$beingRepaired"));
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    private static final class World {
        final Map<String,Object> save = new LinkedHashMap<>();
        final Map<String,Float> goods = new HashMap<>(Map.of(Commodities.METALS,25_000f,Commodities.RARE_METALS,7_000f));
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final Vector2f position = new Vector2f();
        final MemoryAPI playerMemory = ApiProxies.memory(new HashMap<>());
        final LocationAPI location = proxy(LocationAPI.class,(name,args)->"getId".equals(name)?"landmark-system":null);
        final SectorEntityToken cryosleeper = landmark("cryo",Entities.DERELICT_CRYOSLEEPER);
        final SectorEntityToken shunt = landmark("shunt",Entities.CORONAL_TAP);
        boolean interruptAfterMetals;

        final CargoAPI cargo = proxy(CargoAPI.class,(name,args)->switch (name) {
            case "getCrew" -> 1_000;
            case "getCommodityQuantity" -> goods.getOrDefault(args[0],0f);
            case "removeCommodity", "addCommodity" -> {
                goods.merge((String)args[0],(Float)args[1]*("removeCommodity".equals(name)?-1:1),Float::sum);
                if (interruptAfterMetals && Commodities.METALS.equals(args[0])) {
                    interruptAfterMetals = false;
                    throw new IllegalStateException("offline interruption after the original metal debit");
                }
                yield null;
            }
            default -> null;
        });
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class,(name,args)->switch (name) {
            case "isAlive" -> true;
            case "getCargo" -> cargo;
            case "getFleetData" -> proxy(FleetDataAPI.class,(method,values)->null);
            case "getLocation", "getLocationInHyperspace" -> position;
            case "getContainingLocation" -> location;
            default -> null;
        });
        final IntelManagerAPI intelManager = proxy(IntelManagerAPI.class,(name,args)->switch (name) {
            case "addIntel" -> {
                var entry=(IntelInfoPlugin)args[0];
                entry.setPlayerVisibleTimestamp(0L);
                intel.add(entry);
                yield null;
            }
            case "getIntel" -> intel.stream().filter(((Class<?>)args[0])::isInstance).toList();
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class,(name,args)->switch (name) {
            case "getPersistentData" -> save;
            case "getPlayerFleet" -> fleet;
            case "getPlayerMemoryWithoutUpdate" -> playerMemory;
            case "getIntelManager" -> intelManager;
            case "getAllLocations" -> List.of(location);
            case "getEntityById" -> "cryo".equals(args[0])?cryosleeper:"shunt".equals(args[0])?shunt:null;
            default -> null;
        });

        private SectorEntityToken landmark(String id,String type) {
            Map<String,Object> flags = new HashMap<>(Map.of("$hasDefenders",true));
            Map<String,Float> timers = new HashMap<>();
            var defenseMemory = ApiProxies.memory(new HashMap<>());
            var defender = proxy(CampaignFleetAPI.class,(name,args)->"getMemoryWithoutUpdate".equals(name)?defenseMemory:null);
            flags.put("$defenderFleet",defender);
            var memory = proxy(MemoryAPI.class,(name,args)->switch(name) {
                case "get", "getFleet" -> flags.get(args[0]);
                case "contains" -> flags.containsKey(args[0]);
                case "getBoolean" -> Boolean.TRUE.equals(flags.get(args[0]));
                case "getExpire" -> timers.getOrDefault(args[0],0f);
                case "set" -> {
                    flags.put((String)args[0],args[1]);
                    if (args.length==3) timers.put((String)args[0],((Number)args[2]).floatValue());
                    yield null;
                }
                case "unset" -> {flags.remove(args[0]);timers.remove(args[0]);yield null;}
                default -> null;
            });
            return proxy(CustomCampaignEntityAPI.class,(name,args)->switch (name) {
                case "getId", "getName" -> id;
                case "getCustomEntityType" -> type;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> memory;
                case "isAlive" -> true;
                default -> null;
            });
        }

        void finishDefender(SectorEntityToken origin) {
            String key = CoopExplorationDefenders.PREFIX + origin.getId();
            var defender = CoopExplorationDefenders.resolve(sector,key);
            assertNotNull(defender);
            assertTrue(CoopExplorationDefenders.markDefeated(sector,key,defender));
        }

        Map<String,Object> snapshot() {
            var snapshot = new LinkedHashMap<String,Object>();
            NativeExplorationSites.write(sector,snapshot);
            return snapshot;
        }
    }
}

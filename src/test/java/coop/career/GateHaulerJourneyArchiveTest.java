package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainPlugin;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.entities.GateHaulerEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateHaulerIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateHaulerIntel.GateHaulerAction;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateHaulerCMD;
import com.fs.starfarer.api.util.CampaignEntityMovementUtil;
import coop.career.fixtures.CareerEngineFixture;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class GateHaulerJourneyArchiveTest {
    @Test void theOriginalShipUsesOnePaymentAndBuildsOneGateAtTheOrderedSystem() {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class, (name,args) -> switch (name) {
                case "getColor" -> Color.WHITE;
                case "getUnitsPerLightYear" -> 2000f;
                case "getFloat" -> 2000f;
                default -> null;
            }));
            var authority = new World();
            var origin = authority.origin;
            var destination = authority.destination;
            authority.ship = origin.add("native-hauler", Entities.DERELICT_GATEHAULER, new Vector2f(20f, 0f));
            var payer = new Player(origin, 2 * GateHaulerCMD.ACTIVATION_COST);
            var observer = new Player(origin, 2 * GateHaulerCMD.ACTIVATION_COST);
            CoopGuestMirrorHandle.publish("B",payer.fleet);
            CoopGuestMirrorHandle.publish("C",observer.fleet);
            Global.setSector(authority.sector);
            var hostTransfers = new CareerTransfers(authority.save,"H");
            var host = new CareerGateHauler(authority.sector,"H",hostTransfers);
            assertEquals("已完成原版运输船评估", host.execute("B",host.cards("B").get(0),"SURVEY"));
            host.execute("B",host.cards("B").get(0),"ACTIVATE");
            host.advance();
            var charge = hostTransfers.pending("B").get(0);
            var localSave = new HashMap<String,Object>();
            var local = new CareerTransfers(localSave,"B");
            String ticket = (String)hostTransfers.transport(charge).get("assetAuthority");
            assertNotNull(ticket);
            assertEquals("REVIEW", local.applyHosted("C",charge,ticket,observer.fleet));
            assertEquals("APPLIED", local.applyHosted("B",charge,ticket,payer.fleet));
            var debitArchive = CoopJson.parseObject(CoopNexCommandLedger.json(CareerAssetCheckpoint.portableLedger(
                    CareerEngineFixture.sector(localSave,new ArrayList<>()),"B")));
            var cold = new HashMap<String,Object>();
            CareerAssetCheckpoint.prepareRestore(CareerEngineFixture.sector(cold,new ArrayList<>()),"B",
                    CareerAssetCheckpoint.validate(debitArchive,"B")).run();
            assertEquals("APPLIED", new CareerTransfers(cold,"B").applyHosted("B",charge,ticket,payer.fleet));
            assertEquals(GateHaulerCMD.ACTIVATION_COST,payer.rareMetals);
            assertEquals(GateHaulerCMD.ACTIVATION_COST * 2,observer.rareMetals);
            assertEquals(0,hostTransfers.acceptCheckpoint("C",debitArchive));
            assertEquals(1,hostTransfers.acceptCheckpoint("B",debitArchive));
            host.advance();
            authority.ship.memory.unset("$activating");
            var intel = GateHaulerIntel.get(authority.ship.api);
            assertNotNull(intel);
            assertEquals("原运输船已按新航点启航", host.execute("B",host.cards("B").get(0),
                    "SAIL." + CareerBoard.hash("destination")));
            assertEquals(GateHaulerAction.OUTBOUND,intel.getAction());
            var replica = new World();
            CareerGateHauler.apply(replica.sector,host.snapshot());
            assertSame(replica.origin.api,replica.sector.getEntityById("native-hauler").getContainingLocation());
            authority.ship.position.set(43000f,0f);
            authority.ship.velocity.set(GateHaulerEntityPlugin.MAX_SPEED,0f);
            intel.advance(21f);
            assertEquals(GateHaulerAction.DEEP_SPACE_TRANSIT,intel.getAction());
            CareerGateHauler.apply(replica.sector,host.snapshot());
            assertNull(replica.sector.getEntityById("native-hauler"));
            origin.api.removeEntity(authority.ship.api); // The engine removes the stock faded entity between frames.

            host = new CareerGateHauler(authority.sector,"H",new CareerTransfers(authority.save,"H"));
            intel.advance(intel.computeTransitDays(destination.api) + 1f);
            assertEquals(GateHaulerAction.INBOUND,intel.getAction());
            assertSame(destination.api,authority.ship.api.getContainingLocation());
            CareerGateHauler.apply(replica.sector,host.snapshot());
            assertSame(replica.destination.api,replica.sector.getEntityById("native-hauler").getContainingLocation());
            authority.ship.position.set(destination.parking.position);
            authority.ship.velocity.set(0f,0f);
            intel.advance(1f);
            assertNull(intel.getAction());
            payer.system = destination;
            payer.position.set(authority.ship.position);
            String deploy = "DEPLOY." + CareerBoard.hash("destination-stable");
            assertEquals("已确认在原版稳定点部署，等待运输船完成作业",host.execute("B",host.cards("B").get(0),deploy));
            assertEquals(GateHaulerAction.DEPLOYING,intel.getAction());
            authority.ship.position.set(destination.stable.position);
            intel.advance(2f);
            assertNotNull(authority.ship.api.getOrbit());
            intel.advance(2f);
            host.advance();
            var gate = destination.api.getEntityById("stock-gate");
            assertNotNull(gate);
            assertEquals(destination.stable.position,gate.getLocation());
            assertTrue(destination.memory.getBoolean("$deployedGateHaulerHere"));
            assertTrue(intel.isEnded());
            assertNull(origin.api.getEntityById(gate.getId()));

            var restored = new World();
            var payload = CoopJson.parseObject(CoopNexCommandLedger.json(host.snapshot()));
            CareerGateHauler.apply(replica.sector,payload);
            CareerGateHauler.apply(restored.sector,payload);
            CareerGateHauler.apply(restored.sector,payload);
            for (var world : List.of(replica,restored)) {
                assertEquals(destination.stable.position,world.destination.api.getEntityById(gate.getId()).getLocation());
                assertEquals(1,world.destination.entities.values().stream().filter(node -> Entities.INACTIVE_GATE.equals(node.type)).count());
                assertNull(world.sector.getEntityById("native-hauler"));
                assertNull(world.sector.getEntityById("destination-stable"));
                assertNotNull(world.sector.getEntityById("origin-stable"));
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    private static final class World {
        final Map<String,Object> save = new HashMap<>();
        final Star origin = new Star("origin",0f);
        final Star destination = new Star("destination",8000f);
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final SectorAPI base = CareerEngineFixture.sector(save,intel);
        final Player host = new Player(origin,0);
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class,(name,args) -> "convertToDays".equals(name) ? args[0] : null);
        final SectorAPI sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getIntelManager" -> base.getIntelManager();
            case "getPlayerFleet" -> host.fleet;
            case "getClock" -> clock;
            case "getPlayerMemoryWithoutUpdate" -> host.memory;
            case "getStarSystems" -> List.of(origin.api,destination.api);
            case "getStarSystem" -> "origin".equals(args[0]) ? origin.api : "destination".equals(args[0]) ? destination.api : null;
            case "getEntityById" -> {
                var first = origin.api.getEntityById((String)args[0]);
                yield first != null ? first : destination.api.getEntityById((String)args[0]);
            }
            default -> null;
        });
        Node ship;
    }

    private static final class Player {
        Star system;
        int rareMetals;
        final Vector2f position = new Vector2f();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final FleetDataAPI data = proxy(FleetDataAPI.class,(name,args) -> null);
        final CargoAPI cargo = proxy(CargoAPI.class,(name,args) -> switch (name) {
            case "getCommodityQuantity" -> Commodities.RARE_METALS.equals(args[0]) ? (float)rareMetals : 0f;
            case "removeCommodity" -> { rareMetals -= ((Number)args[1]).intValue(); yield null; }
            default -> null;
        });
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
            case "getCargo" -> cargo;
            case "getFleetData" -> data;
            case "getContainingLocation" -> system.api;
            case "getLocation" -> position;
            case "isAlive" -> true;
            default -> null;
        });
        Player(Star system, int rareMetals) { this.system=system; this.rareMetals=rareMetals; }
    }

    private static final class Star {
        final String id;
        final Vector2f position;
        final Map<String,Node> entities = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final StarSystemAPI api = proxy(StarSystemAPI.class,this::answer);
        final Node anchor;
        final Node stable;
        Node parking;

        Star(String id,float x) {
            this.id=id;
            position=new Vector2f(x,0f);
            anchor = new Node(this,id+"-anchor","",position);
            anchor.memory.set(MemFlags.STAR_SYSTEM_IN_ANCHOR_MEMORY,api);
            stable=add(id+"-stable",Entities.STABLE_LOCATION,new Vector2f(4500f,0f));
            stable.tags.add(Tags.STABLE_LOCATION);
        }

        Node add(String entityId,String type,Vector2f location) {
            var added=new Node(this,entityId,type,location);
            entities.put(added.id,added);
            return added;
        }

        private Object answer(String name,Object[] args) {
            return switch (name) {
                case "getId", "getNameWithNoType" -> id;
                case "getHyperspaceAnchor" -> anchor.api;
                case "getLocation" -> position;
                case "getMemoryWithoutUpdate" -> memory;
                case "getAllEntities", "getCustomEntities" -> entities.values().stream().map(node -> node.api).toList();
                case "getEntitiesWithTag" -> entities.values().stream().filter(node -> node.tags.contains(args[0])).map(node -> node.api).toList();
                case "getEntityById" -> entities.containsKey(args[0]) ? entities.get(args[0]).api : null;
                case "addCustomEntity" -> add(args[0] == null ? "stock-gate" : (String)args[0],(String)args[2],new Vector2f()).api;
                case "removeEntity" -> { entities.remove(((SectorEntityToken)args[0]).getId()); yield null; }
                case "addEntity" -> {
                    var api = (SectorEntityToken)args[0];
                    if (parking != null && parking.api == api) entities.put(parking.id,parking);
                    if ("native-hauler".equals(api.getId())) {
                        var object = (Node)api.getMemoryWithoutUpdate().get("fixture.node");
                        object.system=this;
                        entities.put(object.id,object);
                    }
                    yield null;
                }
                case "createToken" -> {
                    parking = new Node(this,id+"-parking","",(Vector2f)args[0]);
                    yield parking.api;
                }
                case "addTerrain" -> {
                    var terrain = proxy(CampaignTerrainPlugin.class,(key,ignored) -> "getTerrainName".equals(key) ? "original debris" : null);
                    var debris = new Vector2f();
                    yield proxy(CampaignTerrainAPI.class,(key,ignored) -> switch (key) {
                        case "getPlugin" -> terrain;
                        case "getDetectedRangeMod" -> new StatBonus();
                        case "getMemoryWithoutUpdate" -> memory;
                        case "getLocation" -> debris;
                        default -> null;
                    });
                }
                default -> null;
            };
        }
    }

    private static final class Node {
        final String id,type;
        final Vector2f position;
        final Vector2f velocity = new Vector2f();
        final HashSet<String> tags = new HashSet<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final CustomCampaignEntityAPI api = proxy(CustomCampaignEntityAPI.class,this::answer);
        final GateHaulerEntityPlugin plugin;
        Star system;
        OrbitAPI orbit;
        Node(Star system,String id,String type,Vector2f position) {
            this.system=system;
            this.id=id;
            this.type=type;
            this.position=new Vector2f(position);
            this.plugin=Entities.DERELICT_GATEHAULER.equals(type) ? new GateHaulerEntityPlugin() {
                final CampaignEntityMovementUtil movement = new CampaignEntityMovementUtil(api,.5f,3f,ACCELERATION,MAX_SPEED);
                @Override public CampaignEntityMovementUtil getMovement() { return movement; }
                @Override public boolean isInTransit() { return memory.getBoolean("$inTransit"); }
                @Override public boolean isActivating() { return memory.getBoolean("$activating"); }
            } : null;
            memory.set("fixture.node",this);
            memory.set("$gateHauler",plugin != null);
        }
        private Object answer(String name,Object[] args) {
            return switch (name) {
                case "getId" -> id;
                case "getCustomEntityType" -> type;
                case "getCustomPlugin" -> plugin;
                case "getStarSystem", "getContainingLocation" -> system.api;
                case "getLocation" -> position;
                case "getLocationInHyperspace" -> system.position;
                case "getVelocity" -> velocity;
                case "getMemoryWithoutUpdate" -> memory;
                case "isAlive", "isInCurrentLocation" -> true;
                case "getOrbit" -> orbit;
                case "setOrbit" -> { orbit=(OrbitAPI)args[0]; yield null; }
                case "setCircularOrbit" -> { orbit=proxy(OrbitAPI.class,(key,ignored) -> null); yield null; }
                case "hasTag" -> tags.contains(args[0]);
                case "addTag" -> { tags.add((String)args[0]); yield null; }
                case "removeTag" -> { tags.remove(args[0]); yield null; }
                case "setLocation" -> { position.set((Float)args[0],(Float)args[1]); yield null; }
                default -> null;
            };
        }
    }
}

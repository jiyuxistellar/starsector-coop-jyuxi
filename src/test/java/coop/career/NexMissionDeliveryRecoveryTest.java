package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Script;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.missions.BuildStation;
import exerelin.campaign.intel.missions.SupplyRebellion;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMissionDeliveryRecoveryTest {
    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void handoffRetainsTheOriginalBuilderAndPatrolAndOnlyTheSuccessorCanSpendOrCancel(boolean abandon) throws Exception {
        var oldSector=Global.getSector();
        var oldFactory=Global.getFactory();
        var oldSettings=Global.getSettings();
        try {
            useSettings();
            var world=new World();
            Global.setSector(world.sector);
            var successor=world.ship(false);
            CoopGuestMirrorHandle.publish("A",world.captain);
            CoopGuestMirrorHandle.publish("B",successor);
            var ledger=new CareerTransfers(world.save,"H");
            var board=world.board(ledger);
            assertEquals("执行权与报酬已交给该玩家",board.execute("H",world.card(board,"H"),"give."+CareerBoard.hash("A")));

            var flags=memory(new HashMap<>(Map.of("$nex_buildStation_ref",world.mission,"$nex_buildStation_interception",true)));
            var scripts=new ArrayList<EveryFrameScript>();
            var intercept=new AtomicReference<SectorEntityToken>();
            var order=proxy(FleetAssignmentDataAPI.class,(method,args)->switch (method) {
                case "getAssignment" -> FleetAssignment.INTERCEPT;
                case "getTarget" -> intercept.get();
                default -> null;
            });
            var patrol=proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
                case "getId" -> "original-patrol";
                case "getMemoryWithoutUpdate" -> flags;
                case "getAI" -> proxy(CampaignFleetAIAPI.class,(name,values)->null);
                case "getCurrentAssignment" -> intercept.get()!=null?order:null;
                case "isAlive" -> true;
                case "addAssignmentAtStart" -> {intercept.set((SectorEntityToken)args[1]);yield null;}
                case "removeFirstAssignment" -> {intercept.set(null);yield null;}
                case "addScript" -> {scripts.add((EveryFrameScript)args[0]);yield null;}
                default -> null;
            });
            assertTrue(CoopMissionPursuit.bind(patrol,"A",100));
            assertSame(world.captain,intercept.get());
            var initial=world.card(board,"A");
            String handoff=initial.choices().stream().map(CareerBoard.Choice::id).filter(x->x.startsWith("stationGive.")).findFirst().orElseThrow();
            assertFalse(board.execute("B",initial,handoff).contains("执行权与报酬已交"));
            assertTrue(board.execute("A",initial,handoff).contains("执行权与报酬已交"));
            scripts.get(0).advance(0f);
            assertSame(successor,intercept.get());
            assertEquals("B",flags.get(CoopMissionPursuit.OWNER));
            assertSame(world.builder,NexMissionSite.originalBuilder(world.mission));
            assertSame(world.mission,NexMissionSite.originalBuilder(world.mission).getMemoryWithoutUpdate().get("$nex_buildStation_ref"));

            board=world.board(ledger);
            var current=world.card(board,"B");
            String deliver=current.choices().stream().map(CareerBoard.Choice::id).filter(x->x.startsWith("deliver.")).findFirst().orElseThrow();
            assertFalse(board.execute("A",initial,deliver).contains("已确认"));
            if (abandon) {
                assertFalse(board.execute("A",current,NexMissionWork.STATION_ABANDON).contains("已放弃"));
                assertTrue(board.execute("B",current,NexMissionWork.STATION_ABANDON).contains("已放弃"));
                assertFalse(world.mission.getResult().success);
                assertEquals(0,world.additions);
                assertTrue(world.builderMemory.getBoolean(com.fs.starfarer.api.util.Misc.FLEET_RETURNING_TO_DESPAWN));
                scripts.get(0).advance(0f);
                assertNull(intercept.get());
                assertTrue(world.board(ledger).cards("B").stream().noneMatch(card->"nexMission.original-contract".equals(card.id())));
            } else {
                assertTrue(board.execute("B",current,deliver).contains("已确认"));
                assertFalse(board.execute("B",current,NexMissionWork.STATION_ABANDON).contains("已放弃"));
                board.advance();
                assertEquals(4,ledger.pending("B").size());
                for (var effect:ledger.pending("B")) ledger.acknowledge("B",effect.id(),"APPLIED");
                board.advance();
                assertNull(world.mission.getResult());
                board=world.board(ledger);
                assertTrue(board.execute("B",world.card(board,"B"),"recheck").contains("续办"));
                assertTrue(world.mission.getResult().success);
                assertEquals(4,world.additions);
                assertEquals(42000,ledger.pending("B").stream().filter(e->e.kind().equals("CREDITS")).mapToInt(CareerTransfers.Effect::quantity).sum());
            }
            assertTrue(ledger.pending("A").isEmpty());
            assertTrue(ledger.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    @Test
    void guestResumesOriginalStationDeliveryAndReceivesOnlyTheirReward() throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try {
            useSettings();
            var world = new World();
            Global.setSector(world.sector);
            CoopGuestMirrorHandle.publish("A", world.captain);
            CoopGuestMirrorHandle.publish("B", world.captain);
            var ledger = new CareerTransfers(world.save, "H");
            var board = world.board(ledger);
            var assign = world.card(board, "H");
            assertEquals("执行权与报酬已交给该玩家", board.execute("H", assign, "give." + CareerBoard.hash("A")));
            var personal = world.card(board, "A");
            var deliver = personal.choices().get(0).id();
            assertTrue(deliver.startsWith("deliver."));
            assertFalse(board.execute("B", personal, deliver).startsWith("已确认"));
            assertTrue(board.execute("A", personal, deliver).startsWith("已确认"));
            board.advance();
            var debits = ledger.pending("A");
            assertEquals(4, debits.size());
            for (var debit : debits) ledger.acknowledge("A", debit.id(), "APPLIED");
            board.advance();
            assertEquals(1, world.additions);
            assertNull(world.mission.getResult());
            var retry = world.card(board, "A");
            assertEquals(List.of("recheck"), retry.choices().stream().map(CareerBoard.Choice::id).toList());

            CoopGuestMirrorHandle.clearIfSame("A", world.captain);
            ledger = new CareerTransfers(world.save, "H");
            board = world.board(ledger);
            assertEquals("任务状态已变化", board.execute("B", retry, "recheck"));
            board.advance();
            assertNull(world.mission.getResult());
            assertEquals("已按原委托核对并续办", board.execute("A", world.card(board, "A"), "recheck"));
            assertTrue(world.mission.getResult().success);
            assertEquals(1, world.orders);
            for (var item : BuildStation.COMMODITIES_REQUIRED.entrySet())
                assertEquals(11f + item.getValue(), world.materials.get(item.getKey()));
            assertEquals(4, world.additions);
            board.advance();
            var reward = ledger.pending("A");
            assertEquals(List.of("CREDITS"), reward.stream().map(CareerTransfers.Effect::kind).toList());
            assertEquals(42_000, reward.get(0).quantity());
            ledger.acknowledge("B", reward.get(0).id(), "APPLIED");
            board.advance();
            assertEquals(reward, ledger.pending("A"));
            ledger.acknowledge("A", reward.get(0).id(), "APPLIED");
            board.advance();
            assertTrue(ledger.pending("A").isEmpty());
            assertTrue(ledger.pending("B").isEmpty());
            assertTrue(ledger.pending("H").isEmpty());
            assertEquals(1, world.orders);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    @Test
    void personalRebellionDeliveryResumesBothTheDebitAndTheUnpaidNativeResult() throws Exception {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try {
            useSettings();
            var world = new World();
            Global.setSector(world.sector);
            var mission = world.rebellionContract();
            var rebellion = new RebellionIntel(world.market, world.rebels, 0f) {
                @Override public void printTransactionPoints(float points, boolean rebels) {
                    throw new IllegalStateException("native display interrupted after updating the rebellion");
                }
            };
            world.intel.add(rebellion);
            CoopGuestMirrorHandle.publish("A", world.captain);
            var ledger = new CareerTransfers(world.save, "H");
            var board = world.board(ledger);
            assertEquals("执行权与报酬已交给该玩家",
                    board.execute("H", world.card(board, "H"), "give." + CareerBoard.hash("A")));
            var entry = world.card(board, "A");
            assertTrue(board.execute("A", entry, entry.choices().get(0).id()).startsWith("已确认"));
            board.advance();
            var debits = ledger.pending("A");
            assertEquals(3, debits.size());
            for (var debit : debits) ledger.acknowledge("A", debit.id(), "APPLIED");
            CoopGuestMirrorHandle.clearIfSame("A", world.captain);
            ledger = new CareerTransfers(world.save, "H");
            board = world.board(ledger);
            board.advance();
            assertTrue(ledger.pending("A").isEmpty());
            float originalStrength = rebellion.getRebelStrength();
            CoopGuestMirrorHandle.publish("A", world.captain);
            board.advance();
            assertNull(mission.getResult());
            float strength = rebellion.getRebelStrength();
            assertEquals(originalStrength + (20 * RebellionIntel.VALUE_MARINES + 30 * RebellionIntel.VALUE_WEAPONS
                    + 40 * RebellionIntel.VALUE_SUPPLIES) * 1.5f * 2f, strength);
            assertTrue(ledger.pending("A").isEmpty());
            var retry = world.card(board, "A");
            assertEquals(List.of("recheck"), retry.choices().stream().map(CareerBoard.Choice::id).toList());

            ledger = new CareerTransfers(world.save, "H");
            board = world.board(ledger);
            assertEquals("任务状态已变化", board.execute("B", retry, "recheck"));
            assertEquals("已按原委托核对并续办", board.execute("A", world.card(board, "A"), "recheck"));
            board.advance();
            assertTrue(mission.getResult().success);
            assertEquals(strength, rebellion.getRebelStrength());
            assertEquals(List.of(37_000), ledger.pending("A").stream().map(CareerTransfers.Effect::quantity).toList());
            assertTrue(ledger.pending("B").isEmpty());
            assertTrue(ledger.pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static void useSettings() throws org.json.JSONException {
        Global.setFactory(CareerEngineFixture.factory());
        var definitions = new JSONObject(Map.of("events", new JSONArray(), "builtInFactions", new JSONArray(),
                "industries", new JSONObject(), "conditions", new JSONObject(), "abilities", new JSONObject(),
                "unitTypes", new JSONObject(), "plugins", new JSONObject(), "natoAlphabet", new JSONArray()))
                .put("namesByAlignment", new JSONObject()).put("prefixes", new JSONObject().put("common", new JSONArray()))
                .put("staticNames", new JSONObject()).put("milestones", new JSONObject());
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getString" -> args[args.length - 1];
            case "getMergedJSONForMod", "loadJSON" -> definitions;
            case "getMergedSpreadsheetDataForMod", "getJSONArray" -> new JSONArray();
            case "getAllBarEventSpecs" -> List.of();
            case "getModManager" -> proxy(ModManagerAPI.class, (name, values) -> null);
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (name, values) -> args[0]);
            default -> null;
        }));
    }

    private static final class World {
        final Map<String,Object> save = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final LocationAPI location = proxy(LocationAPI.class, (method, args) -> method.equals("getFleets") ? List.of() : null);
        final SectorEntityToken site = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> location;
            default -> null;
        });
        final BuildStation mission = new BuildStation();
        final Map<String,IntelInfoPlugin> original = new HashMap<>();
        final Map<String,Float> materials = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI builderMemory =
                memory(new HashMap<>(Map.of("$nex_buildStation_ref", mission, "$nex_buildStation_builder", true)));
        int additions;
        int orders;
        Script completion;
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getCommodityQuantity" -> materials.getOrDefault((String) args[0], 11f);
            case "addCommodity" -> {
                String id = (String) args[0];
                materials.put(id, materials.getOrDefault(id, 11f) + (float) args[1]);
                if (++additions == 1) throw new IllegalStateException("interrupted after the first stock cargo write");
                yield null;
            }
            default -> null;
        });
        final FleetAssignmentDataAPI assignment = proxy(FleetAssignmentDataAPI.class, (method, args) -> switch (method) {
            case "getAssignment" -> FleetAssignment.HOLD;
            case "getTarget" -> site;
            case "getOnCompletion" -> completion;
            default -> null;
        });
        final CampaignFleetAPI builder = ship(true);
        final CampaignFleetAPI captain = ship(false);
        final FactionAPI rebels = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "pirates" : null);
        final FactionAPI government = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "government" : null);
        final com.fs.starfarer.api.campaign.rules.MemoryAPI contactMemory = memory(new HashMap<>());
        final PersonAPI contact = proxy(PersonAPI.class, this::contact);
        final MarketAPI market = proxy(MarketAPI.class, (method, args) -> switch (method) {
            case "getPrimaryEntity" -> site;
            case "isInEconomy" -> true;
            case "getPeopleCopy" -> List.of(contact);
            case "getId", "getName" -> "delivery-port";
            case "getFaction" -> government;
            case "getFactionId" -> "government";
            default -> null;
        });
        final SectorAPI fixture = CareerEngineFixture.sector(save, intel);
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> fixture.getMemoryWithoutUpdate();
            case "getIntelManager" -> fixture.getIntelManager();
            case "getCampaignUI" -> fixture.getCampaignUI();
            case "getListenerManager" -> fixture.getListenerManager();
            case "getClock" -> proxy(CampaignClockAPI.class,(name,values)->"convertToDays".equals(name)?0f:null);
            case "getScripts" -> List.of();
            case "getCharacterData" -> proxy(CharacterDataAPI.class,
                    (name, values) -> name.equals("getMemoryWithoutUpdate") ? fixture.getMemoryWithoutUpdate() : null);
            case "getEconomy" -> proxy(EconomyAPI.class, (name, values) -> switch (name) {
                case "getMarketsCopy" -> List.of();
                case "getMarket" -> "delivery-port".equals(values[0]) ? market : null;
                default -> null;
            });
            case "getHyperspace" -> location;
            default -> null;
        });

        World() throws Exception {
            mission.setMissionId("nex_buildStation");
            mission.setCreditReward(42_000);
            mission.setSuccessStage(BuildStation.Stage.COMPLETED);
            FourPlayerFieldReviewTest.field(mission, "currentStage", BuildStation.Stage.DELIVER);
            NexMissionSite.BUILDER.set(mission, builder);
            NexMissionSite.field(BuildStation.class, "target", SectorEntityToken.class).set(mission, site);
            intel.add(mission);
            save.put(NativeCareerMissions.REFERENCES, original);
            original.put("original-contract", mission);
        }

        SupplyRebellion rebellionContract() throws Exception {
            var supply = new SupplyRebellion();
            supply.setMissionId("nex_supReb");
            supply.setCreditReward(37_000);
            supply.setSuccessStage(SupplyRebellion.Stage.COMPLETED);
            FourPlayerFieldReviewTest.field(supply, "currentStage", SupplyRebellion.Stage.TALK_TO_PERSON);
            NexMissionSite.DELIVERY.set(supply, contact);
            NexMissionSite.REBEL_MARKET.set(supply, market);
            NexMissionSite.field(SupplyRebellion.class, "commoditiesRequired", Map.class).set(supply,
                    new HashMap<>(Map.of(Commodities.MARINES, 20, Commodities.HAND_WEAPONS, 30, Commodities.SUPPLIES, 40)));
            contactMemory.set("$nex_supReb_ref", supply);
            contactMemory.set("$nex_supReb_needsCommodity", true);
            intel.remove(mission);
            intel.add(supply);
            original.put("original-contract", supply);
            return supply;
        }

        private Object contact(String method, Object[] args) {
            return switch (method) {
                case "getMarket" -> market;
                case "getFaction" -> rebels;
                case "getMemoryWithoutUpdate" -> contactMemory;
                default -> null;
            };
        }

        private CampaignFleetAPI ship(boolean worker) {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getCargo" -> worker ? cargo : null;
                case "getMemoryWithoutUpdate" -> worker ? builderMemory : memory(new HashMap<>());
                case "getCurrentAssignment" -> completion == null ? null : assignment;
                case "addAssignment" -> {
                    if (args[0] == FleetAssignment.GO_TO_LOCATION_AND_DESPAWN) yield null;
                    assertEquals(FleetAssignment.HOLD, args[0]);
                    assertSame(site, args[1]);
                    assertEquals(3f, args[2]);
                    completion = (Script) args[4];
                    orders++;
                    yield null;
                }
                default -> null;
            });
        }

        NexPrivateMissions board(CareerTransfers ledger) {
            var seats = Map.of("H", "Host", "A", "Alpha", "B", "Bravo");
            return new NexPrivateMissions(sector, "H", ledger, (actor, place) -> "delivery-port".equals(place), () -> seats,
                    new NexGuestInvasions(sector, "H", ledger), seats::containsKey, () -> 100L, () -> 1000L);
        }

        CareerBoard.Card card(NexPrivateMissions board, String actor) {
            return board.cards(actor).stream().filter(card -> card.id().equals("nexMission.original-contract"))
                    .findFirst().orElseThrow();
        }
    }
}

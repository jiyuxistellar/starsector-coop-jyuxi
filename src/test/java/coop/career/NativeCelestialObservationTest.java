package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Terrain;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopSideStoryChoiceGuard;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.sequencedIds;
import static org.junit.jupiter.api.Assertions.*;

class NativeCelestialObservationTest {
    private static final String REF = "$gaCO_ref";
    private static final String SCAN = "FIELD_SCAN_OBJECT";

    @ParameterizedTest @EnumSource(GACelestialObject.Variation.class)
    void nativeSiteScanPaysAtTheSiteAndKeepsTheAcademyStandingWithItsExecutor(GACelestialObject.Variation variation) {
        try (var w = new World(variation, false)) {
            var mission = w.accept();
            var authority = w.authority();
            authority.scan();
            assertFalse(w.card(authority, "A").choices().stream().anyMatch(choice -> SCAN.equals(choice.id())));
            w.approach();
            var offered = w.card(authority, "A");
            assertTrue(offered.choices().stream().anyMatch(choice -> SCAN.equals(choice.id())));
            assertFalse(authority.execute("B", offered, SCAN).contains("已确认"));
            assertEquals(GACelestialObject.Stage.GO_TO_OBJECT, mission.getCurrentStage());
            assertTrue(authority.execute("A", offered, SCAN).contains("已确认"));
            assertEquals(GACelestialObject.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(mission.getCreditsReward(), mission.getResult().reward);
            assertEquals(mission.getCreditsReward(), w.board.hostCredits.get());
            assertEquals(0, w.hostStanding.size(), "native Academy standing belongs to the guest who operated the instrument");
            assertEquals(2, w.board.ledger.pending("A").stream().filter(e -> CoopGuestMilitaryBountyStanding.KIND.equals(e.kind())).count());
            assertTrue(w.board.ledger.pending("B").isEmpty());
            var outbox = w.board.ledger.pending("A");
            var after = w.authority();
            after.scan();
            assertFalse(after.execute("A", offered, SCAN).contains("已确认"));
            assertEquals(outbox, w.board.ledger.pending("A"));
            assertEquals(mission.getCreditsReward(), w.board.hostCredits.get());
        }
    }

    @Test void aHostCannotUseTheNativeScanOnAContractTheGuestHasAccepted() {
        try (var w = new World(GACelestialObject.Variation.BASIC, false)) {
            w.accept();
            var authority = w.authority();
            authority.scan();
            assertTrue(authority.blocksNativeStoryChoice(w.sector, REF));
        }
    }

    @Test void theHostCannotTakeOverTheExactGuestPatrolCallBeforeOrAfterTheScan() throws Exception {
        try (var w = new World(GACelestialObject.Variation.BASIC, true)) {
            var mission = w.accept();
            w.approach();
            var patrol = w.exposeNativePatrol(mission, mission.getTriggers().get(0));
            var authority = w.authority();
            var channel = new CareerChannel(new RecordingNetService(CoopConnectionRole.HOST),
                    coop.testing.TestSessions.activeHostSession(), () -> 100L, () -> true);
            var missions = CareerChannel.class.getDeclaredField("missions");
            missions.setAccessible(true);
            missions.set(channel, authority);
            CoopCareerIntel.attach(w.sector, channel);
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> name.equals("getInteractionTarget") ? patrol : null);
            var check = new CoopSideStoryChoiceGuard();
            assertTrue(check.execute("open", dialog, List.of(new Misc.Token("COOP_CELESTIAL_PATROL", Misc.TokenType.LITERAL)), Map.of()));
            authority.scan();
            assertTrue(check.execute("eject", dialog, List.of(new Misc.Token("gaCO_eject", Misc.TokenType.LITERAL)), Map.of()));
            assertTrue(authority.execute("A", w.card(authority, "A"), SCAN).contains("已确认"));
            authority = w.authority();
            authority.scan();
            missions.set(channel, authority);
            assertTrue(check.execute("after", dialog, List.of(new Misc.Token("gaCO_ejectAfter", Misc.TokenType.LITERAL)), Map.of()));
            assertFalse(check.execute("other", dialog, List.of(new Misc.Token("other_mission_option", Misc.TokenType.LITERAL)), Map.of()));
        }
    }

    @Test void theNativeScanPayoutReachesEachRoomParticipantOnce() throws Exception {
        try (var w = new World(GACelestialObject.Variation.BASIC, false)) {
            var original = w.accept();
            var room = new CoopSessionState(sequencedIds("lobby", "H", "room"));
            room.startHost("Host");
            room.hostAcceptGuest(new CoopPlayerInfo("A", "A"), 2);
            room.hostAcceptGuest(new CoopPlayerInfo("B", "B"), 2);
            for (String actor : List.of("A", "B")) {
                room.hostAcceptHandshakeForPeer(actor);
                room.recordHostSeedLockOfferForPeer(actor, 10L, "seed", "same-sector");
                assertTrue(room.confirmPeerSeedLock(actor));
            }
            var hostWire = new RecordingNetService(CoopConnectionRole.HOST, 2);
            hostWire.connectedPeerIds.addAll(List.of("A", "B"));
            var rewards = new CoopSharedRewardService(hostWire, room);
            rewards.observeAcceptedMission(original);
            runMissionRewards(rewards, 1_000L);
            var authority = w.authority();
            authority.scan();
            w.approach();
            assertTrue(authority.execute("A", w.card(authority, "A"), SCAN).contains("已确认"));
            runMissionRewards(rewards, 8_000L);
            for (String actor : List.of("A", "B")) {
                var grant = hostWire.strictRoutes.get(actor).stream().filter(message -> action(message, "TASK_GRANT"))
                        .findFirst().orElseThrow().withSenderId("H");
                var session = new CoopSessionState(sequencedIds(actor));
                session.startGuest(actor);
                session.guestAcceptLobby("lobby", new CoopPlayerInfo("H", "Host"));
                session.guestAcceptHandshake("room");
                session.recordSeedLock(10L, "seed", "same-sector");
                var guestWire = new RecordingNetService(CoopConnectionRole.GUEST);
                var guestSave = new HashMap<String, Object>();
                var balance = new MutableValue(400f);
                var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? balance : null);
                var fleet = proxy(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? cargo : null);
                Global.setSector(proxy(SectorAPI.class, (name, args) -> switch (name) {
                    case "getPersistentData" -> guestSave;
                    case "getPlayerFleet" -> fleet;
                    default -> null;
                }));
                new CoopSharedRewardService(guestWire, session).handle(grant);
                new CoopSharedRewardService(guestWire, session).handle(grant);
                assertEquals(400f + original.getCreditsReward(), balance.get());
                var receipt = guestWire.sent.stream().filter(message -> action(message, "TASK_ACK")).findFirst().orElseThrow();
                Global.setSector(w.sector);
                rewards.handle(receipt.withSenderId(actor));
            }
            runMissionRewards(rewards, 16_000L);
            assertEquals(original.getCreditsReward(), w.board.hostCredits.get());
        }
    }

    static boolean action(CoopMessages.Message message, String expected) {
        if (message.type() != CoopMessages.Type.REWARD_POOL) return false;
        try {
            return expected.equals(new JSONObject(CoopMessages.requiredPayloadString(message, "body")).optString("action"));
        } catch (JSONException invalid) {
            throw new AssertionError("invalid room reward", invalid);
        }
    }

    static void runMissionRewards(CoopSharedRewardService rewards, long time) throws Exception {
        var field = CoopSharedRewardService.class.getDeclaredField("missions");
        field.setAccessible(true);
        var missions = field.get(rewards);
        var tick = missions.getClass().getDeclaredMethod("tick", long.class);
        tick.setAccessible(true);
        tick.invoke(missions, time);
    }

    private enum Parley {
        EJECT(GACelestialObject.Variation.BASIC, false, "EJECT"),
        CONVINCE(GACelestialObject.Variation.PULSAR, false, "CONVINCE"),
        REFUSE_BEFORE(GACelestialObject.Variation.BLACK_HOLE, false, "RESIST"),
        TITHE(GACelestialObject.Variation.PULSAR, true, "TITHE"),
        REFUSE_AFTER(GACelestialObject.Variation.BLACK_HOLE, true, "RESIST");

        final GACelestialObject.Variation variation;
        final boolean afterScan;
        final String action;

        Parley(GACelestialObject.Variation variation, boolean afterScan, String action) {
            this.variation = variation;
            this.afterScan = afterScan;
            this.action = action;
        }
    }

    @ParameterizedTest @EnumSource(Parley.class)
    void theOriginalPatrolDecisionAndPaymentStayWithTheGuestAfterReload(Parley parley) {
        try (var w = new World(parley.variation, true)) {
            var mission = w.accept();
            var trigger = mission.getTriggers().get(0);
            assertFalse(trigger.getCondition().conditionsMet());
            w.approach();
            assertTrue(trigger.getCondition().conditionsMet());
            var patrol = w.exposeNativePatrol(mission, trigger);
            var authority = w.authority();
            authority.scan();
            if (parley.afterScan) {
                assertTrue(authority.execute("A", w.card(authority, "A"), SCAN).contains("已确认"));
                authority = w.authority();
                authority.scan();
            }
            var card = w.patrolCard(authority);
            assertTrue(authority.cards("B").stream().noneMatch(row -> row.id().equals(card.id())));
            assertFalse(authority.execute("B", card, parley.action).contains("已登记"));
            assertTrue(authority.execute("A", card, parley.action).contains("已登记"));
            authority = w.authority();
            authority.scan();
            var flags = patrol.getMemoryWithoutUpdate();
            switch (parley) {
                case EJECT -> {
                    assertEquals(GACelestialObject.Stage.FAILED, mission.getCurrentStage());
                    assertEquals(0f, w.board.hostCredits.get());
                    assertEquals(2, w.board.ledger.pending("A").stream()
                            .filter(effect -> CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())).count());
                }
                case CONVINCE -> {
                    assertFalse(flags.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                    var debit = w.debit(NativeStoryPointReceipt.KIND);
                    assertEquals(-1, debit.quantity());
                    assertEquals(2, w.points.get());
                    assertFalse(authority.execute("A", w.card(authority, "A"), SCAN).contains("已确认"));
                    w.pay(debit);
                    assertEquals(1, w.points.get());
                    authority.scan();
                }
                case TITHE -> {
                    assertFalse(flags.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                    var debit = w.debit("CREDITS");
                    int price = (int) NativeIndependentStory.field(GACelestialObject.class, "patherTithe", int.class).get(mission);
                    assertEquals(-price, debit.quantity());
                    w.pay(debit);
                    assertEquals(20_000f - price, w.guestCredits.get());
                    authority.scan();
                }
                default -> assertTrue(w.board.ledger.pending("A").stream().noneMatch(e -> e.quantity() < 0));
            }
            boolean walkedAway = !"RESIST".equals(parley.action);
            assertEquals(walkedAway, flags.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
            assertEquals(walkedAway, flags.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            assertTrue(flags.getBoolean(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS));
            assertTrue(w.hostStanding.isEmpty());
            assertTrue(w.board.ledger.pending("B").isEmpty());
            assertFalse(authority.execute("A", card, parley.action).contains("已登记"));
            if (parley == Parley.CONVINCE || parley == Parley.REFUSE_BEFORE) {
                assertTrue(authority.execute("A", w.card(authority, "A"), SCAN).contains("已确认"));
            }
            if (parley != Parley.EJECT) assertEquals(GACelestialObject.Stage.COMPLETED, mission.getCurrentStage());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void refusalKeepsTheSamePatherPatrolBoundThroughReconnectAndTheWinningReturn(boolean alreadyScanned) {
        try (var w = new World(GACelestialObject.Variation.BASIC, true)) {
            var mission = w.accept();
            w.approach();
            w.patrolOffset = alreadyScanned ? 4000 : 25;
            var patrol = w.exposeNativePatrol(mission, mission.getTriggers().get(0), true);
            var authority = w.authority();
            authority.scan();
            var owner = CoopGuestMirrorHandle.current("A");
            var other = CoopGuestMirrorHandle.current("B");
            if (alreadyScanned) {
                assertTrue(authority.execute("A", w.card(authority, "A"), SCAN).contains("已确认"));
                w.patrolOffset = 25;
                authority.scan();
            } else {
                assertFalse(w.card(authority, "A").choices().stream().anyMatch(choice -> SCAN.equals(choice.id())));
            }
            var encounter = w.patrolCard(authority);
            assertEquals(patrol.getId(), encounter.target());
            assertEquals(alreadyScanned ? List.of("TITHE", "RESIST") : List.of("EJECT", "CONVINCE", "RESIST"),
                    encounter.choices().stream().map(CareerBoard.Choice::id).toList());
            assertFalse(authority.execute("B", encounter, "RESIST").contains("已登记"));
            assertTrue(authority.execute("A", encounter, "RESIST").contains("已登记"));
            assertFalse(w.board.ledger.pending("A").stream().anyMatch(effect -> effect.quantity() < 0));
            float paidBeforeBattle = w.board.hostCredits.get();

            CoopGuestMirrorHandle.clearIfSame("A", owner);
            w.protectedFleets.clear();
            var reopened = w.authority();
            reopened.scan();
            assertTrue(reopened.blocksNativeCelestialPatrol(w.sector, patrol));
            assertTrue(w.protectedFleets.contains(other));
            CoopGuestMirrorHandle.publish("A", owner);
            reopened.scan();
            assertTrue(reopened.blocksNativeCelestialPatrol(w.sector, patrol));
            assertFalse(w.protectedFleets.contains(owner));
            assertTrue(reopened.cards("A").stream().noneMatch(card -> encounter.id().equals(card.id())));
            assertFalse(reopened.execute("A", encounter, "RESIST").contains("已登记"));

            String target = patrol.getId();
            String round = "actual-celestial-victory";
            CoopEncounterRounds.seal(w.board.save, round, "", "A", "A", Set.of("A"), Set.of(target));
            CoopEncounterRounds.confirmDefeat(w.board.save, round, "A", target, 500);
            assertNotNull(CoopEncounterRounds.settleDefeatReturn(w.board.save, round, "A", target));
            w.patrolAlive = false;
            w.fleets.remove(patrol);
            reopened = w.authority();
            reopened.scan();
            assertFalse(reopened.blocksNativeCelestialPatrol(w.sector, patrol));
            if (!alreadyScanned) {
                assertEquals(0, paidBeforeBattle);
                assertTrue(reopened.execute("A", w.card(reopened, "A"), SCAN).contains("已确认"));
            }
            assertEquals(GACelestialObject.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(mission.getResult().success);
            assertEquals(mission.getResult().reward, w.board.hostCredits.get());
            assertEquals(2, w.points.get());
            assertEquals(20_000f, w.guestCredits.get());
            assertTrue(w.board.ledger.pending("B").isEmpty());
        }
    }

    private static final class World implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final com.fs.starfarer.api.FactoryAPI previousFactory = Global.getFactory();
        final float previousPathers = GACelestialObject.PROB_PATHERS;
        final GACelestialObject.Variation variation;
        final NativeAcademyVipAcceptanceTest.World board;
        final List<Object> hostStanding = new ArrayList<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final List<CampaignFleetAPI> protectedFleets = new ArrayList<>();
        final MutableValue guestCredits = new MutableValue(20_000);
        final AtomicInteger points = new AtomicInteger(2);
        final HashMap<String, Object> guestSave = new HashMap<>();
        final MemoryAPI nodeMemory = memory(new HashMap<>());
        final Vector2f coordinate = new Vector2f(160_000f, 0f);
        final StarSystemAPI system;
        final SectorEntityToken node;
        final SectorAPI sector;
        final CampaignTerrainAPI terrain;
        float patrolOffset = 25;
        boolean patrolAlive = true;
        String id;

        World(GACelestialObject.Variation variation, boolean pathers) {
            this.variation = variation;
            GACelestialObject.PROB_PATHERS = pathers ? 1f : 0f;
            Global.setFactory(AcademyMainStoryTest.bairdFactory());
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getCurrentState" -> GameState.CAMPAIGN;
                case "getColor" -> java.awt.Color.WHITE;
                case "getFloat", "getUnitsPerLightYear" -> 2000f;
                case "getMergedSpreadsheetDataForMod", "getJSONArray" -> new JSONArray();
                default -> null;
            }));
            board = new NativeAcademyVipAcceptanceTest.World();
            system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "getNameWithNoType", "getNameWithLowercaseTypeShort" -> "original-observation-system";
                case "getTags" -> Set.of();
                case "hasPulsar" -> variation == GACelestialObject.Variation.PULSAR;
                case "hasBlackHole" -> variation == GACelestialObject.Variation.BLACK_HOLE;
                case "getLocation" -> coordinate;
                case "getTerrainCopy" -> List.of(terrain());
                case "getFleets" -> fleets;
                case "addCustomEntity" -> {
                    assertEquals(Entities.MISSION_LOCATION, args[2]);
                    yield node();
                }
                case "getEntityById" -> "original-scan-plume".equals(args[0]) ? node() : null;
                default -> null;
            });
            node = proxy(CustomCampaignEntityAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "original-scan-plume";
                case "getMemoryWithoutUpdate", "getMemory" -> nodeMemory;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation", "getLocationInHyperspace" -> coordinate;
                case "isAlive" -> true;
                default -> null;
            });
            var terrainPlugin = proxy(CampaignTerrainPlugin.class, (name, args) -> switch (name) {
                case "getTerrainName" -> "Named belt";
                case "getNameForTooltip" -> "asteroid belt";
                default -> null;
            });
            terrain = proxy(CampaignTerrainAPI.class, (name, args) -> switch (name) {
                case "getId" -> "original-observation-terrain";
                case "getTerrainId", "getType" -> Terrain.ASTEROID_BELT;
                case "getPlugin" -> terrainPlugin;
                case "getLocation", "getLocationInHyperspace" -> coordinate;
                case "getContainingLocation", "getStarSystem" -> system;
                case "isAlive" -> true;
                default -> null;
            });
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (self, method, args) -> {
                        switch (method.getName()) {
                            case "getStarSystems": return List.of(system);
                            case "getEntityById": if (node.getId().equals(args[0])) return node; break;
                            case "adjustPlayerReputation": hostStanding.add(args[1]); return null;
                        }
                        try { return method.invoke(board.sector, args); }
                        catch (InvocationTargetException e) { throw e.getCause(); }
                    });
            Global.setSector(sector);
            board.dock = board.academy.market().getId();
        }

        private CampaignTerrainAPI terrain() { return terrain; }
        private SectorEntityToken node() { return node; }

        GACelestialObject accept() {
            var mission = new GACelestialObject();
            mission.setMissionId("gaCO");
            mission.setGenRandom(new Random(17));
            mission.setPersonOverride(board.officer);
            mission.setCreator(proxy(HubMissionCreator.class, (name, args) -> switch (name) {
                case "getSpecId" -> "gaCO";
                case "getAcceptedTimeoutDuration" -> 40f;
                default -> null;
            }));
            mission.createAndAbortIfFailed(board.academy.market(), false);
            assertFalse(mission.isMissionCreationAborted());
            assertSame(mission, board.memory.get(REF));
            assertEquals(variation, NativeIndependentStory.field(GACelestialObject.class, "variation", GACelestialObject.Variation.class).get(mission));
            board.hub.getOfferedMissions().add(mission);
            var authority = authority();
            var offer = authority.cards("A").stream().filter(row -> row.choices().stream().anyMatch(
                    option -> AcademyResearchOffers.ACCEPT.equals(option.id()))).findFirst().orElseThrow();
            authority.execute("A", offer, AcademyResearchOffers.ACCEPT);
            assertTrue(board.hub.getOfferedMissions().isEmpty());
            assertEquals(GACelestialObject.Stage.GO_TO_OBJECT, mission.getCurrentStage());
            assertTrue(nodeMemory.getBoolean("$gaCO_object"));
            id = NativeCareerMissions.savedIdentity(sector, mission);
            assertEquals("A", CareerBoard.table(board.save, "owners").get(id));
            return mission;
        }

        void approach() {
            board.position = coordinate;
            board.here = system;
            board.dock = "";
        }

        CampaignFleetAPI exposeNativePatrol(GACelestialObject mission, MissionTrigger trigger) {
            return exposeNativePatrol(mission, trigger, false);
        }

        CampaignFleetAPI exposeNativePatrol(GACelestialObject mission, MissionTrigger trigger, boolean combat) {
            var values = memory(new HashMap<>());
            var flags = (MemoryAPI) Proxy.newProxyInstance(MemoryAPI.class.getClassLoader(), new Class<?>[]{MemoryAPI.class},
                    (self, method, args) -> method.getName().equals("getRequired") ? Set.of() : method.invoke(values, args));
            flags.set("$gaCO_patherPermanentFlag", true);
            flags.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, board.academy.market().getId());
            var faction = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.LUDDIC_PATH : null);
            board.factions.put(Factions.LUDDIC_PATH, faction);
            var enemy = proxy(FleetMemberAPI.class, (name, args) -> name.equals("getId") ? "original-patrol-flagship" : null);
            var members = proxy(FleetDataAPI.class, (name, args) -> name.equals("getMembersListCopy") ? List.of(enemy) : null);
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> switch (name) {
                case "doNotAttack" -> { protectedFleets.add((CampaignFleetAPI) args[0]); yield null; }
                case "pickEncounterOption" -> CampaignFleetAIAPI.EncounterOption.ENGAGE;
                default -> null;
            });
            var fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> "original-observation-patrol";
                case "getMemoryWithoutUpdate", "getMemory" -> flags;
                case "getLocation" -> new Vector2f(coordinate.x + patrolOffset, 0f);
                case "getContainingLocation" -> system;
                case "getFaction" -> faction;
                case "isAlive" -> patrolAlive;
                case "getAI" -> combat ? ai : null;
                case "getFleetData" -> members;
                case "isHostileTo" -> !flags.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE);
                default -> null;
            });
            var context = new MissionTrigger.TriggerActionContext(mission);
            context.fleet = fleet;
            trigger.getActions().stream().filter(HubMissionWithTriggers.FleetMakeImportantAction.class::isInstance)
                    .findFirst().orElseThrow().doAction(context);
            mission.getTriggers().remove(trigger);
            fleets.add(fleet);
            return fleet;
        }

        CareerBoard.Card patrolCard(NativeCareerMissions authority) {
            return authority.cards("A").stream().filter(row -> (AcademyCelestialPatrol.PREFIX + id).equals(row.id()))
                    .findFirst().orElseThrow();
        }

        CareerTransfers.Effect debit(String kind) {
            return board.ledger.pending("A").stream().filter(e -> kind.equals(e.kind()) && e.quantity() < 0)
                    .findFirst().orElseThrow();
        }

        void pay(CareerTransfers.Effect effect) {
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? guestCredits : null);
            var ownFleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getCargo" -> cargo;
                case "getLocation" -> coordinate;
                case "getContainingLocation" -> system;
                default -> null;
            });
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "isPlayerStats" -> true;
                case "getStoryPoints" -> points.get();
                case "spendStoryPoints" -> { points.addAndGet(-(Integer) args[0]); yield null; }
                default -> null;
            });
            var guest = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> ownFleet;
                case "getPlayerStats" -> stats;
                case "getPersistentData" -> guestSave;
                default -> null;
            });
            try {
                Global.setSector(guest);
                var wallet = new CareerTransfers(guestSave, "guest-A");
                assertEquals("REFUSED", wallet.apply("B", effect, ownFleet));
                assertEquals("APPLIED", wallet.apply("A", effect, ownFleet));
                assertEquals("APPLIED", new CareerTransfers(guestSave, "guest-A").apply("A", effect, ownFleet));
            } finally {
                Global.setSector(sector);
            }
            board.ledger.acknowledge("B", effect.id(), "APPLIED");
            assertEquals("PENDING", board.ledger.status(effect.id()));
            board.ledger.acknowledge("A", effect.id(), "APPLIED");
        }

        NativeCareerMissions authority() {
            var transfers = new CareerTransfers(board.save, "H");
            return new NativeCareerMissions(sector, "H", actor -> true, () -> 100, () -> 20,
                    transfers, new CareerEntitlements(board.save, transfers, null),
                    (actor, market) -> "A".equals(actor) && board.dock.equals(market));
        }

        CareerBoard.Card card(NativeCareerMissions authority, String actor) {
            return authority.cards(actor).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        }

        @Override public void close() {
            GACelestialObject.PROB_PATHERS = previousPathers;
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }
}

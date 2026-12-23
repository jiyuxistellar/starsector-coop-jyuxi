package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.sequencedIds;
import static org.junit.jupiter.api.Assertions.*;

class NativeAcademyOutpostLifecycleTest {
    private static final String REF = "$gaOp_ref";
    private static final String VISIT = "MISSION_FIELD.gaOp.GO_TO_OUTPOST.0";
    private static final String RETURN = "MISSION_FIELD.gaOp.RETURN_TO_ACADEMY.0";

    private enum RogueAction { EXCHANGE, CONVINCE, BOMBARD, BOARD }

    @ParameterizedTest @EnumSource(GAOutpost.Variation.class)
    void originalOutpostOfferLeadsToItsNativeConclusionAndRoomPayment(GAOutpost.Variation variation) throws Exception {
        try (var w = new World(variation)) {
            var contract = w.accept();
            int quote = contract.getCreditsReward();
            var session = new CoopSessionState(sequencedIds("lobby", "H", "outpost-room"));
            session.startHost("Host");
            session.hostAcceptGuest(new CoopPlayerInfo("A", "Guest"));
            session.hostAcceptHandshake();
            session.recordSeedLock(7L, "seed", "sector");
            var wire = new RecordingNetService(CoopConnectionRole.HOST);
            wire.connectedPeerIds.add("A");
            var rewards = new CoopSharedRewardService(wire, session);
            rewards.observeAcceptedMission(contract);
            advanceRewards(rewards, 1_000L);
            var authority = w.authority();
            authority.scan();
            assertFalse(authority.execute("A", w.card(authority, "A"), VISIT).contains("已确认"));
            w.visit();
            var field = w.card(authority, "A");
            assertTrue(field.choices().stream().anyMatch(c -> VISIT.equals(c.id())));
            assertFalse(authority.execute("B", field, VISIT).contains("已确认"));
            if (variation == GAOutpost.Variation.ROGUE_AI) {
                assertEquals(4, field.choices().stream().filter(c -> AcademyOutpostParley.isChoice(c.id())).count());
            }
            assertTrue(authority.execute("A", field, VISIT).contains("已确认"));
            if (variation == GAOutpost.Variation.BASIC) {
                assertEquals(GAOutpost.Stage.COMPLETED, contract.getCurrentStage());
            } else {
                assertEquals(GAOutpost.Stage.RETURN_TO_ACADEMY, contract.getCurrentStage());
                w.atAcademy();
                authority = w.authority();
                authority.scan();
                var returnCard = w.card(authority, "A");
                assertTrue(returnCard.choices().stream().anyMatch(c -> RETURN.equals(c.id())));
                assertFalse(authority.execute("B", returnCard, RETURN).contains("已确认"));
                assertTrue(authority.execute("A", returnCard, RETURN).contains("已确认"));
                assertFalse(authority.execute("A", returnCard, RETURN).contains("已确认"));
            }
            assertEquals(GAOutpost.Stage.COMPLETED, contract.getCurrentStage());
            int expected = variation == GAOutpost.Variation.ROGUE_AI ? quote * 2 : quote;
            assertTrue(contract.getResult().success);
            assertEquals(expected, contract.getResult().reward);
            assertEquals(expected, w.board.hostCredits.get());
            advanceRewards(new CoopSharedRewardService(wire, session), 8_000L);
            var grant = new JSONObject(CoopMessages.requiredPayloadString(wire.lastOfType(CoopMessages.Type.REWARD_POOL), "body"));
            assertEquals("TASK_GRANT", grant.optString("action"));
            assertEquals(expected, grant.getInt("credits"));
            assertEquals("A", grant.getString("player"));
            assertTrue(w.hostStanding.isEmpty(), "the contract's standing belongs to the guest performing it");
            assertEquals(2, w.board.ledger.pending("A").stream()
                    .filter(effect -> CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())).count());
            assertTrue(w.board.ledger.pending("B").isEmpty());
        }
    }

    @Test void firstExecutorCanReleaseTheSameOutpostForAnotherToFinishAfterReload() {
        try (var w = new World(GAOutpost.Variation.DESTROYED_OTHER)) {
            var contract = w.accept();
            var authority = w.authority();
            authority.scan();
            w.visit();
            var former = w.card(authority, "A");
            assertTrue(authority.execute("A", former, "RELEASE").contains("已处理"));
            authority.scan();
            assertTrue(authority.execute("B", w.card(authority, "B"), "TAKE").contains("已处理"));
            var restored = w.authority();
            restored.scan();
            assertFalse(restored.execute("A", former, VISIT).contains("已确认"));
            assertTrue(restored.execute("B", w.card(restored, "B"), VISIT).contains("已确认"));
            w.atAcademy();
            restored = w.authority();
            restored.scan();
            var report = w.card(restored, "B");
            assertTrue(restored.execute("B", report, RETURN).contains("已确认"));
            assertFalse(restored.execute("B", report, RETURN).contains("已确认"));
            assertEquals(GAOutpost.Stage.COMPLETED, contract.getCurrentStage());
            assertEquals(contract.getCreditsReward(), w.board.hostCredits.get());
            assertTrue(w.hostStanding.isEmpty());
            assertTrue(w.board.ledger.pending("A").isEmpty());
            assertEquals(2, w.board.ledger.pending("B").stream()
                    .filter(effect -> CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())).count());
        }
    }

    @ParameterizedTest @EnumSource(RogueAction.class)
    void eachRogueAiChoiceLeadsFromTheOriginalOfferToTheOriginalAcademyReport(RogueAction decision) throws Exception {
        try (var w = new World(GAOutpost.Variation.ROGUE_AI)) {
            var contract = w.accept();
            int reward = contract.getCreditsReward() * 2;
            w.visit();
            var guest = new AcademyOutpostParleyTest.World("A", w.planet);
            Global.setSector(w.sector);
            var authority = w.authority();
            authority.scan();
            var visit = w.card(authority, "A");
            var choices = visit.choices().stream().filter(c -> AcademyOutpostParley.isChoice(c.id())).toList();
            assertEquals(4, choices.size());
            String option = choices.get(decision.ordinal()).id();
            assertFalse(authority.execute("B", visit, option).contains("已登记"));
            assertTrue(authority.execute("A", visit, option).contains("已登记"));
            if (decision != RogueAction.BOMBARD) {
                assertEquals(GAOutpost.Stage.GO_TO_OUTPOST, contract.getCurrentStage());
                assertFalse(authority.execute("A", visit, "RELEASE").contains("已处理"));
                var fee = w.board.ledger.pending("A").get(0);
                applyGuestReceipt(w, guest, fee);
            }
            authority = w.authority();
            authority.scan();
            assertEquals(GAOutpost.Stage.RETURN_TO_ACADEMY, contract.getCurrentStage());
            assertFalse(authority.execute("A", visit, option).contains("已登记"));
            for (var consequence : w.board.ledger.pending("A")) applyGuestReceipt(w, guest, consequence);
            assertEquals(decision == RogueAction.EXCHANGE ? 10f : 20f, guest.goods(Commodities.SUPPLIES));
            assertEquals(decision == RogueAction.EXCHANGE ? 10f : 40f, guest.goods(Commodities.FUEL));
            assertEquals(decision == RogueAction.EXCHANGE ? 5f : 10f, guest.goods(Commodities.HEAVY_MACHINERY));
            assertEquals(decision == RogueAction.CONVINCE ? 1f : 0f, guest.goods(Commodities.BETA_CORE));
            assertEquals(decision == RogueAction.CONVINCE ? 1 : 2, guest.points);
            assertEquals(decision == RogueAction.BOMBARD ? 3 : 2, guest.player.getInt("$ethosAntiAI"));
            assertEquals(5, guest.marines);

            w.atAcademy();
            authority = w.authority();
            authority.scan();
            var report = w.card(authority, "A");
            assertTrue(authority.execute("A", report, RETURN).contains("已确认"));
            assertFalse(authority.execute("A", report, RETURN).contains("已确认"));
            assertEquals(reward, contract.getResult().reward);
            assertEquals(reward, w.board.hostCredits.get());
            assertEquals(2, w.board.ledger.pending("A").size());
            assertTrue(w.board.ledger.pending("B").isEmpty());
            assertTrue(w.hostStanding.isEmpty());
        }
    }

    private static void applyGuestReceipt(World w, AcademyOutpostParleyTest.World guest, CareerTransfers.Effect effect) {
        try {
            assertEquals("APPLIED", guest.apply(effect));
            assertEquals("APPLIED", guest.apply(effect));
        } finally {
            Global.setSector(w.sector);
        }
        w.board.ledger.acknowledge("B", effect.id(), "APPLIED");
        assertEquals("PENDING", w.board.ledger.status(effect.id()));
        w.board.ledger.acknowledge("A", effect.id(), "APPLIED");
    }

    static void advanceRewards(CoopSharedRewardService rewards, long now) throws Exception {
        var field = CoopSharedRewardService.class.getDeclaredField("missions");
        field.setAccessible(true);
        var missions = field.get(rewards);
        var tick = missions.getClass().getDeclaredMethod("tick", long.class);
        tick.setAccessible(true);
        try { tick.invoke(missions, now); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw failure;
        }
    }

    private static final class World implements AutoCloseable {
        final SectorAPI oldSector = Global.getSector();
        final SettingsAPI oldSettings = Global.getSettings();
        final FactoryAPI oldFactory = Global.getFactory();
        final float[] rolls = {GAOutpost.PROB_DESTROYED, GAOutpost.PROB_ROGUE_AI, GAOutpost.PROB_DESTROYED_PIRATES,
                GAOutpost.PROB_DESTROYED_PATHERS, GAOutpost.PROB_HOSTILE_FLEET};
        final NativeAcademyVipAcceptanceTest.World board;
        final SectorAPI sector;
        final StarSystemAPI system;
        final PlanetAPI planet;
        final GAOutpost.Variation variation;
        final Vector2f coordinates = new Vector2f(145_000f, 0f);
        final List<Object> hostStanding = new ArrayList<>();
        String id;

        World(GAOutpost.Variation variation) {
            this.variation = variation;
            GAOutpost.PROB_DESTROYED = variation.name().startsWith("DESTROYED") ? 1f : 0f;
            GAOutpost.PROB_ROGUE_AI = variation == GAOutpost.Variation.ROGUE_AI ? 1f : 0f;
            GAOutpost.PROB_DESTROYED_PIRATES = variation == GAOutpost.Variation.DESTROYED_PIRATES ? 1f : 0f;
            GAOutpost.PROB_DESTROYED_PATHERS = variation == GAOutpost.Variation.DESTROYED_PATHERS ? 1f : 0f;
            GAOutpost.PROB_HOSTILE_FLEET = 0f;
            var commodity = new CommoditySpecAPI[1];
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getCurrentState" -> GameState.CAMPAIGN;
                case "getColor" -> java.awt.Color.WHITE;
                case "getFloat", "getUnitsPerLightYear" -> 2000f;
                case "getCommoditySpec" -> commodity[0];
                case "getBonusXP" -> "gaOp_negConvince".equals(args[0]) ? 1f : 0f;
                case "getLevelupPlugin" -> proxy(LevelupPlugin.class, (method, values) -> method.equals("getMaxLevel") ? 15 : null);
                default -> null;
            }));
            commodity[0] = proxy(CommoditySpecAPI.class, (name, args) -> name.equals("getName") ? "Beta Core" : null);
            var officerStats = proxy(MutableCharacterStatsAPI.class, (name, args) -> null);
            var officerMemory = memory(new HashMap<>());
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> switch (name) {
                case "createMemory" -> memory(new HashMap<>());
                case "createPerson" -> proxy(PersonAPI.class, (method, values) -> switch (method) {
                    case "getStats" -> officerStats;
                    case "getMemoryWithoutUpdate" -> officerMemory;
                    default -> null;
                });
                default -> null;
            }));
            board = new NativeAcademyVipAcceptanceTest.World();
            CoopGuestMirrorHandle.publish("B", proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "other-observer";
                case "isAlive" -> true;
                case "getContainingLocation" -> board.here;
                case "getLocation", "getLocationInHyperspace" -> board.position;
                default -> null;
            }));
            system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "getNameWithNoType" -> "original-research-system";
                case "getLocation" -> coordinates;
                case "getTags" -> Set.of();
                case "getPlanets" -> List.of(site());
                case "getFleets" -> List.of();
                default -> null;
            });
            var marker = memory(new HashMap<>());
            var uninhabited = proxy(MarketAPI.class, (name, args) -> name.equals("isPlanetConditionMarketOnly") ? true : null);
            planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getName", "getId" -> "original-research-outpost";
                case "getTags" -> Set.of();
                case "getMarket" -> uninhabited;
                case "getMemoryWithoutUpdate", "getMemory" -> marker;
                case "isAlive", "isPlanet" -> true;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation", "getLocationInHyperspace" -> coordinates;
                default -> null;
            });
            var academy = board.academy.market();
            var fieldAcademy = (MarketAPI) Proxy.newProxyInstance(MarketAPI.class.getClassLoader(), new Class<?>[]{MarketAPI.class},
                    (self, method, args) -> method.getName().equals("getPeopleCopy") ? List.of(board.people.get(board.officer.getId())) : invoke(academy, method, args));
            // The stock hub still owns the issuer. Its market fixture answers the officer-list query used on return.
            var mutableOfficer = (PersonAPI) Proxy.newProxyInstance(PersonAPI.class.getClassLoader(), new Class<?>[]{PersonAPI.class},
                    (self, method, args) -> switch (method.getName()) {
                        case "getMarket" -> fieldAcademy;
                        case "equals" -> self == args[0];
                        case "hashCode" -> System.identityHashCode(self);
                        default -> invoke(board.officer, method, args);
                    });
            board.people.put(board.officer.getId(), mutableOfficer);
            board.factions.put(Factions.NEUTRAL, proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.NEUTRAL : null));
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (self, method, args) -> {
                        switch (method.getName()) {
                            case "getStarSystems": return List.of(system);
                            case "getEntityById": if (planet.getId().equals(args[0])) return planet; break;
                            case "adjustPlayerReputation": hostStanding.add(args[1]); return null;
                        }
                        return invoke(board.sector, method, args);
                    });
            Global.setSector(sector);
            atAcademy();
        }

        private static Object invoke(Object object, java.lang.reflect.Method method, Object[] args) throws Throwable {
            try { return method.invoke(object, args); }
            catch (InvocationTargetException exception) { throw exception.getCause(); }
        }

        private PlanetAPI site() { return planet; }

        GAOutpost accept() {
            var nativeContract = new GAOutpost();
            nativeContract.setMissionId("gaOp");
            nativeContract.setGenRandom(new Random(37));
            nativeContract.setPersonOverride(board.people.get(board.officer.getId()));
            nativeContract.setCreator(proxy(HubMissionCreator.class, (name, args) -> switch (name) {
                case "getSpecId" -> "gaOp";
                case "getAcceptedTimeoutDuration" -> 40f;
                default -> null;
            }));
            nativeContract.createAndAbortIfFailed(board.academy.market(), false);
            assertFalse(nativeContract.isMissionCreationAborted());
            assertEquals(variation, NativeIndependentStory.field(GAOutpost.class, "variation", GAOutpost.Variation.class).get(nativeContract));
            assertSame(nativeContract, board.memory.get(REF));
            board.hub.getOfferedMissions().add(nativeContract);
            var authority = authority();
            var offer = authority.cards("A").stream().filter(row -> row.choices().stream()
                    .anyMatch(c -> AcademyResearchOffers.ACCEPT.equals(c.id()))).findFirst().orElseThrow();
            assertTrue(authority.execute("A", offer, AcademyResearchOffers.ACCEPT).contains("已接取"));
            assertTrue(board.hub.getOfferedMissions().isEmpty());
            assertEquals(GAOutpost.Stage.GO_TO_OUTPOST, nativeContract.getCurrentStage());
            id = NativeCareerMissions.savedIdentity(sector, nativeContract);
            return nativeContract;
        }

        NativeCareerMissions authority() {
            var transfers = new CareerTransfers(board.save, "H");
            return new NativeCareerMissions(sector, "H", actor -> true, () -> 120L, () -> 20L,
                    transfers, new CareerEntitlements(board.save, transfers, null),
                    (actor, market) -> !"H".equals(actor) && board.dock.equals(market));
        }

        CareerBoard.Card card(NativeCareerMissions authority, String actor) {
            return authority.cards(actor).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        }

        void visit() { board.here = system; board.position = coordinates; board.dock = ""; }
        void atAcademy() { board.here = board.academy.system(); board.position = board.academy.position(); board.dock = board.academy.market().getId(); }

        @Override public void close() {
            GAOutpost.PROB_DESTROYED = rolls[0];
            GAOutpost.PROB_ROGUE_AI = rolls[1];
            GAOutpost.PROB_DESTROYED_PIRATES = rolls[2];
            GAOutpost.PROB_DESTROYED_PATHERS = rolls[3];
            GAOutpost.PROB_HOSTILE_FLEET = rolls[4];
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }
}

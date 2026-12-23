package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.SkillSpecAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Skills;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopNexMarketInvasion;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidDangerLevel;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.colony.CoopColonyProvenance;
import coop.career.fixtures.CareerEngineFixture;
import coop.compat.CoopNexCommandLedger;
import coop.compat.CoopNexerelinGroundBattleCapture;
import coop.compat.CoopNexerelinGroundBattleCodec;
import coop.compat.CoopNexerelinGroundBattleReplica;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.time.CoopHostMarketUiClock;
import coop.time.CoopMarketTradePolicy;
import coop.time.CoopSharedPauseCoordinator;
import exerelin.campaign.ColonyManager;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.SectorManager;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.intel.groundbattle.GBConstants;
import exerelin.campaign.intel.groundbattle.GBDataManager;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.groundbattle.GroundUnit;
import exerelin.campaign.intel.groundbattle.GroundUnitDef;
import exerelin.campaign.intel.groundbattle.IndustryForBattle;
import exerelin.campaign.intel.groundbattle.plugins.BaseGroundBattlePlugin;
import exerelin.campaign.intel.groundbattle.plugins.GeneralPlugin;
import exerelin.campaign.intel.groundbattle.plugins.FireSupportAbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.AbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.EWAbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.IgnisPluviaAbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.InspireAbilityPlugin;
import exerelin.campaign.intel.groundbattle.plugins.GroundUnitPlugin;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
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
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexDirectConquestRoundTest {
    @Test
    void nativeFirstTurnSneakBonusAndStandingFollowEachGuestsOwnSightingAndCommission() {
        try (var world = new World(true)) {
            world.landingVisibilityEnabled = true;
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            var secondEmployer = World.faction(Factions.TRITACHYON);
            world.extraFactions.put(secondEmployer.getId(), secondEmployer);
            CareerBoard.table(world.save, "commissions").put("B", CoopNexCommandLedger.json(
                    Map.of("player", "B", "faction", secondEmployer.getId())));
            var patrol = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getFaction" -> world.defender;
                case "getContainingLocation" -> world.site;
                case "isAlive" -> true;
                default -> null;
            });
            world.supportingFleets.add(patrol);
            b.visibleToLandDefender = true;
            var book = new CareerTransfers(world.save, "host");
            var authority = new NexDirectConquest(world.sector, book);
            authority.advanceMarketOrders();
            b.visibleToLandDefender = false;

            var aQuote = launchCard(authority, a.id);
            assertTrue(aQuote.detail().contains("可隐秘登陆"));
            assertTrue(launchCard(authority, b.id).detail().contains("按常规登陆"));
            world.confirmOriginalMarketButton(a, aQuote);
            world.pay(a, book, NexDirectConquest.PROOF);
            authority.advanceMarketOrders();
            var first = assertInstanceOf(NexDirectConquest.Battle.class, GroundBattleIntel.getOngoing(world.market));
            assertSame(world.attacker, first.getSide(true).getFaction());
            assertSame(world.defender, first.getSide(false).getFaction());
            assertEquals(GBConstants.SNEAK_ATTACK_MOVE_MULT,
                    first.getSide(true).getMovementPointsPerTurn().getMultStatMod("sneakAttack").value);
            assertFalse(first.getSide(false).getUnits().isEmpty());
            assertTrue(first.getSide(false).getUnits().stream().allMatch(GroundUnit::isReorganizing));
            var marketMemory = world.market.getMemoryWithoutUpdate();
            assertTrue(marketMemory.getBoolean(MemFlags.MEMORY_KEY_PLAYER_HOSTILE_ACTIVITY_NEAR_MARKET));
            assertTrue(Misc.flagHasReason(marketMemory, "$nex_recentlyInvaded", world.attacker.getId()));
            assertFalse(Misc.flagHasReason(marketMemory, "$nex_recentlyInvaded", secondEmployer.getId()));
            assertTrue(book.pending("B").isEmpty());
            verifyLandingStanding(world, book, a);

            var cancel = authority.marketCards(a.id).stream().filter(card -> card.choices().stream()
                    .anyMatch(choice -> NexDirectConquest.CANCEL_LANDING.equals(choice.id()))).findFirst().orElseThrow();
            assertEquals("已取消未登陆的入侵", authority.chooseMarket(a.id, cancel, NexDirectConquest.CANCEL_LANDING));
            authority.advanceMarketOrders();
            assertNull(GroundBattleIntel.getOngoing(world.market));
            world.reconnect(b);
            authority = new NexDirectConquest(world.sector, new CareerTransfers(world.save, "host"));
            var bQuote = launchCard(authority, b.id);
            assertTrue(bQuote.detail().contains("按常规登陆"));
            world.confirmOriginalMarketButton(b, bQuote);
            world.pay(b, book, NexDirectConquest.PROOF);
            authority.advanceMarketOrders();
            var second = assertInstanceOf(NexDirectConquest.Battle.class, GroundBattleIntel.getOngoing(world.market));
            assertNotSame(first, second);
            assertSame(secondEmployer, second.getSide(true).getFaction());
            assertSame(world.defender, second.getSide(false).getFaction());
            assertNull(second.getSide(true).getMovementPointsPerTurn().getMultStatMod("sneakAttack"));
            assertFalse(second.getSide(false).getUnits().stream().anyMatch(GroundUnit::isReorganizing));
            assertTrue(Misc.flagHasReason(marketMemory, "$nex_recentlyInvaded", secondEmployer.getId()));
            assertTrue(Misc.flagHasReason(marketMemory, "$nex_recentlyInvaded", world.attacker.getId()));
            verifyLandingStanding(world, book, b);
            assertEquals(0f, world.playerFaction.getRelationship(world.defender.getId()));
            assertTrue(book.pending("H").isEmpty());
            assertTrue(book.pending("A").isEmpty());
            assertTrue(book.pending("B").isEmpty());
            assertTrue(book.pending("C").isEmpty());
        }
    }

    private static CareerBoard.Card launchCard(NexDirectConquest authority, String actor) {
        return authority.marketCards(actor).stream().filter(card -> card.choices().stream()
                        .anyMatch(choice -> NexDirectConquest.START.equals(choice.id()))).findFirst().orElseThrow();
    }

    private static void verifyLandingStanding(World world, CareerTransfers authority, Seat seat) {
        var effect = authority.pending(seat.id).stream().filter(row -> AgentStandingReceipt.KIND.equals(row.kind()))
                .findFirst().orElseThrow();
        var relation = new AtomicReference<>(0f);
        var localFaction = proxy(FactionAPI.class, (method, args) -> "getRelationship".equals(method) ? relation.get() : null);
        new NexCollectivePeaceTest.CampaignDiplomacy(seat.save);
        var local = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> seat.save;
            case "getPlayerFaction" -> localFaction;
            case "getFaction" -> world.sector.getFaction((String) args[0]);
            case "getPlayerFleet" -> seat.fleet;
            case "adjustPlayerReputation" -> {
                assertEquals(world.defender.getId(), args[1]);
                float delta = ((CustomRepImpact) ((RepActionEnvelope) args[0]).param).delta;
                relation.updateAndGet(prior -> prior + delta);
                yield new ReputationActionResponsePlugin.ReputationAdjustmentResult(delta);
            }
            default -> null;
        });
        var previous = Global.getSector();
        Global.setSector(local);
        try {
            var ledger = new CareerTransfers(seat.save, seat.id);
            assertEquals("REFUSED", ledger.apply("H", effect, seat.fleet));
            assertEquals("APPLIED", ledger.apply(seat.id, effect, seat.fleet));
            float settled = relation.get();
            assertTrue(settled <= -.5f);
            authority.acknowledge(seat.id, effect.id(), "APPLIED");
            assertEquals("APPLIED", new CareerTransfers(seat.save, seat.id).apply(seat.id, effect, seat.fleet));
            assertEquals(settled, relation.get());
        } finally { Global.setSector(previous); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void configuredLegacyInvasionExecutesStockRoundsAndReturnsOnlyTheOriginalSurvivingForce(boolean occupy) {
        boolean previousLegacy = NexConfig.legacyInvasions;
        boolean previousEnabled = NexConfig.enableInvasions;
        var previousFactory = Global.getFactory();
        NexConfig.legacyInvasions = true;
        NexConfig.enableInvasions = true;
        try (var world = new World(true)) {
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            a.inventory.put(Commodities.MARINES, 500f);
            a.inventory.put(Commodities.HAND_WEAPONS, 40f);
            world.market.getStats().getDynamic().getMod(Stats.GROUND_DEFENSES_MOD).modifyFlat("legacy-test", 350f);
            world.installLegacyFleetFactory();
            var book = new CareerTransfers(world.save, "host");
            var legacy = new NexLegacyInvasion(world.sector, book);
            var cargo = new HashMap<String, Object>();
            NexLegacyInvasion.advertise(a.fleet, cargo);
            legacy.observe("A", cargo.get(NexMissionWork.LEGACY_LANDING_CARGO));
            legacy.observe("B", List.of(120, 10));
            assertTrue(new NexDirectConquest(world.sector, book).marketCards("A").isEmpty());
            var quote = legacyCard(legacy, NexDirectConquest.START);
            var originalPlayer = world.seats.get("H").fleet;
            world.confirmOriginalMarketButton(a, quote);
            assertTrue(legacy.cards("B").isEmpty());
            assertNull(GroundBattleIntel.getOngoing(world.market));
            assertEquals(2, book.pending("A").size());
            assertEquals(500, a.amount(Commodities.MARINES));
            assertTrue(book.pending("B").isEmpty());
            world.pay(a, book, "COMMODITY");
            legacy.advance();
            assertEquals(0, a.amount(Commodities.MARINES));
            assertEquals(0, a.amount(Commodities.HAND_WEAPONS));

            var first = legacyCard(legacy, "legacy.round");
            assertEquals("原旧版入侵指令或资格已变化", legacy.choose("B", first, "legacy.round"));
            assertEquals("已处理第 1 轮旧版入侵", legacy.choose("A", first, "legacy.round"));
            assertEquals("原旧版入侵指令或资格已变化", legacy.choose("A", first, "legacy.round"));
            assertSame(world.defender, world.market.getFaction());
            CoopGuestMirrorHandle.clearIfSame("A", a.fleet);
            legacy = new NexLegacyInvasion(world.sector, new CareerTransfers(world.save, "host"));
            assertTrue(legacy.cards("A").stream().noneMatch(card -> card.choices().stream()
                    .anyMatch(choice -> "legacy.round".equals(choice.id()))));
            world.reconnect(a);
            if (occupy) {
                for (int n = 0; n < 16; n++) {
                    var next = legacy.cards("A").stream().filter(card -> card.choices().stream()
                            .anyMatch(choice -> "legacy.round".equals(choice.id()))).findFirst().orElse(null);
                    if (next == null) break;
                    legacy.choose("A", next, "legacy.round");
                }
                assertSame(world.attacker, world.market.getFaction());
                assertEquals("A", CoopColonyProvenance.owner(world.market));
            } else {
                assertEquals("已登记本人撤离", legacy.choose("A", legacyCard(legacy, "legacy.withdraw"), "legacy.withdraw"));
                assertSame(world.defender, world.market.getFaction());
                assertNull(CoopColonyProvenance.owner(world.market));
            }
            var remaining = book.pending("A").stream()
                    .filter(effect -> Commodities.MARINES.equals(effect.item())).findFirst().orElseThrow();
            assertTrue(remaining.quantity() > 0 && remaining.quantity() < 500);
            assertEquals(1, book.pending("A").stream().filter(effect -> AgentStandingReceipt.KIND.equals(effect.kind())).count());
            world.pay(a, book, "COMMODITY");
            legacy.advance();
            assertEquals(remaining.quantity(), a.amount(Commodities.MARINES));
            assertEquals(occupy ? "已占领" : "已撤离", legacy.cards("A").get(0).state());
            assertSame(originalPlayer, world.sector.getPlayerFleet());
            assertEquals(120, world.seats.get("H").amount(Commodities.MARINES));
            assertEquals(120, b.amount(Commodities.MARINES));
            assertTrue(book.pending("H").isEmpty());
            assertTrue(book.pending("B").isEmpty());
        } finally {
            NexConfig.legacyInvasions = previousLegacy;
            NexConfig.enableInvasions = previousEnabled;
            Global.setFactory(previousFactory);
        }
    }

    private static CareerBoard.Card legacyCard(NexLegacyInvasion invasion, String action) {
        return invasion.cards("A").stream().filter(card -> card.choices().stream().anyMatch(choice -> action.equals(choice.id())))
                .findFirst().orElseThrow();
    }

    @Test
    void bothGuestFormationsFollowOnePausedAndResumedStockCampaignClockWhileTheOtherSeatWatches() {
        try (var world = new World(true)) {
            var ledger = new CareerTransfers(world.save, "host");
            var conquest = new NexDirectConquest(world.sector, ledger);
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            world.confirmOriginalMarketButton(a, conquest.marketCards("A").get(0));
            world.pay(a, ledger, NexDirectConquest.PROOF);
            conquest.advanceMarketOrders();
            var battle = assertInstanceOf(NexDirectConquest.Battle.class, GroundBattleIntel.getOngoing(world.market));
            var missions = new NativeCareerMissions(world.sector, "H", world.seats::containsKey,
                    () -> 100, () -> 60, ledger, new CareerEntitlements(world.save, ledger, null), (actor, market) -> false);
            missions.scan();
            var registered = missions.activeIntel();
            var deployments = new NexGroundDeployment(world.sector, "H", ledger, () -> true);
            for (var pilot : List.of(a, b)) {
                var card = deployments.cards(pilot.id, registered).stream().filter(entry -> entry.choices().stream()
                        .anyMatch(option -> "MUSTER.50".equals(option.id()))).findFirst().orElseThrow();
                assertEquals("等待本人陆战队和补给扣除回执", deployments.execute(pilot.id, card, "MUSTER.50", registered));
                deployments.advance();
                world.pay(pilot, ledger, "COMMODITY");
                deployments.advance();
            }
            var attack = battle.getSide(true).getUnits();
            assertEquals(2, attack.size());
            assertEquals(List.of(50, 50), attack.stream().map(GroundUnit::getMarines).toList());
            assertTrue(deployments.cards("C", registered).isEmpty());
            assertTrue(world.scripts.contains(battle));
            battle.getSide(true).getDamageDealtMod().modifyMult("pause-regression", .15f);

            var pause = new CoopSharedPauseCoordinator();
            var clock = new CoopHostMarketUiClock(() -> true, pause::effectivePaused);
            var options = proxy(OptionPanelAPI.class, (name, args) -> "hasOption".equals(name)
                    ? "marketOpenCoreUI".equals(args[0]) : null);
            var plugin = new RuleBasedInteractionDialogPluginImpl();
            var tradingPort = proxy(SectorEntityToken.class, (name, args) -> "getMarket".equals(name) ? world.market : null);
            world.dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getPlugin" -> plugin;
                case "getOptionPanel" -> options;
                case "getInteractionTarget" -> tradingPort;
                default -> null;
            });
            assertTrue(CoopMarketTradePolicy.isTrading(world.sector.getCampaignUI()));
            clock.processCampaignInputPreCore(List.of());
            world.sector.setPaused(true);
            clock.processCampaignInputPreFleetControl(List.of());
            assertFalse(world.sector.isPaused(), "the market input pause must not stop an otherwise running campaign");

            var capture = new CoopNexerelinGroundBattleCapture();
            var spectator = new CoopNexerelinGroundBattleReplica();
            int turn = battle.getTurnNum();
            world.advanceGround(battle, clock, pause, .45f);
            assertEquals(turn, observedTurn(capture, spectator, world, 1));

            assertTrue(pause.applyGuestScreenPauseIntent("C", true, 1));
            world.advanceGround(battle, clock, pause, 3f);
            assertTrue(world.sector.isPaused());
            assertEquals(turn, observedTurn(capture, spectator, world, 2));
            assertEquals(List.of(50, 50), attack.stream().map(GroundUnit::getMarines).toList());
            pause.setEitherInCombat(true);
            assertTrue(pause.applyGuestScreenPauseIntent("C", false, 2));
            world.advanceGround(battle, clock, pause, 3f);
            assertTrue(world.sector.isPaused());
            assertEquals(turn, observedTurn(capture, spectator, world, 3));

            pause.setEitherInCombat(false);
            world.advanceGround(battle, clock, pause, 1.1f);
            assertFalse(world.sector.isPaused());
            assertEquals(turn + 1, battle.getTurnNum());
            assertEquals(turn + 1, observedTurn(capture, spectator, world, 4));
            assertTrue(attack.stream().anyMatch(unit -> unit.getMarines() < 50));
            assertTrue(ledger.pending("C").isEmpty());
            assertEquals(120, world.seats.get("C").amount(Commodities.MARINES));
        }
    }

    private static int observedTurn(CoopNexerelinGroundBattleCapture capture, CoopNexerelinGroundBattleReplica spectator,
                                    World world, int tick) {
        var snapshot = capture.capture(world.sector, tick, tick * 1000L, GroundBattleIntel.class.getClassLoader());
        var message = CoopMessages.nexGroundBattleSnapshot("room", tick, tick * 1000L,
                CoopNexerelinGroundBattleCodec.encode(snapshot));
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.ACCEPTED,
                spectator.accept("room", "H", message.withSenderId("H"), tick * 1000L).outcome());
        assertEquals(CoopNexerelinGroundBattleReplica.Outcome.WRONG_SENDER,
                spectator.accept("room", "H", message.withSenderId("C"), tick * 1000L).outcome());
        return spectator.latest(tick * 1000L, 10_000L).battles().get(0).turnNumber();
    }

    @Test void paidMarineAndHeavyFormationsKeepExactSitesAndCargoIfTheLastNativeCallbackStops() {
        try (var world = new World(true,true)) {
            var book = new CareerTransfers(world.save,"host");
            var conquest = new NexDirectConquest(world.sector,book);
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            b.inventory.put(Commodities.HAND_WEAPONS,40f);
            world.confirmOriginalMarketButton(a,conquest.marketCards("A").get(0));
            world.pay(a,book,NexDirectConquest.PROOF);
            conquest.advanceMarketOrders();
            var battle = assertInstanceOf(NexDirectConquest.Battle.class,GroundBattleIntel.getOngoing(world.market));
            var missions = new NativeCareerMissions(world.sector,"H",world.seats::containsKey,() -> 100,() -> 60,
                    book,new CareerEntitlements(world.save,book,null),(actor,market) -> false);
            missions.scan();
            var active = missions.activeIntel();
            var deployment = new NexGroundDeployment(world.sector,"H",book,() -> true);
            int originalSupplies = b.amount(Commodities.SUPPLIES);
            int originalMarines = b.amount(Commodities.MARINES);
            int turn = battle.getTurnNum();
            String heavy = "HEAVY.10";
            String marine = "MUSTER.50";
            var earlyB = deploymentCardAt(deployment,"B",active,heavy,"civil_hub");
            assertEquals("等待本人陆战队和补给扣除回执",deployment.execute("B",earlyB,heavy,active));
            deployment.advance();
            world.pay(b,book,"COMMODITY");
            battle.getSide(true).getDropCostMod().modifyMult("changed-cost",1.5f);
            deployment.advance();
            deployment.advance();
            world.pay(b,book,"COMMODITY");
            deployment.advance();
            assertEquals(originalSupplies,b.amount(Commodities.SUPPLIES));
            assertEquals(originalMarines,b.amount(Commodities.MARINES));
            assertEquals(40,b.amount(Commodities.HAND_WEAPONS));
            assertTrue(ownUnits(battle,b).isEmpty());
            battle.getSide(true).getDropCostMod().unmodify("changed-cost");

            var first = deploymentCardAt(deployment,"A",active,marine,"civil_hub");
            assertEquals("此人无法操作",deployment.execute("B",first,marine,active));
            assertEquals("等待本人陆战队和补给扣除回执",deployment.execute("A",first,marine,active));
            deployment.advance();
            int ordinaryCost = -book.pending("A").stream().filter(effect -> Commodities.SUPPLIES.equals(effect.item()))
                    .findFirst().orElseThrow().quantity();
            int aSupplies = a.amount(Commodities.SUPPLIES);
            world.pay(a,book,"COMMODITY");
            deployment.advance();
            assertEquals(aSupplies-ordinaryCost,a.amount(Commodities.SUPPLIES));

            var callbackFailed = new AtomicBoolean();
            battle.addOtherPlugin(new BaseGroundBattlePlugin() {
                @Override public void reportUnitMoved(GroundUnit unit,IndustryForBattle origin) {
                    if (origin==null && unit.getFleet()==b.fleet && callbackFailed.compareAndSet(false,true))
                        throw new IllegalStateException("Interrupted final native deployment callback");
                }
            });
            var second = deploymentCardAt(deployment,"B",active,heavy,"service_docks");
            assertEquals("等待本人陆战队和补给扣除回执",deployment.execute("B",second,heavy,active));
            deployment.advance();
            int heavyCost = -book.pending("B").stream().filter(effect -> Commodities.SUPPLIES.equals(effect.item()))
                    .findFirst().orElseThrow().quantity();
            world.pay(b,book,"COMMODITY");
            deployment.advance();
            assertTrue(callbackFailed.get());
            assertEquals(50,ownUnits(battle,a).get(0).getMarines());
            assertEquals(10,ownUnits(battle,b).get(0).getMarines());
            assertEquals(10,ownUnits(battle,b).get(0).getEquipmentCount());
            assertEquals("service_docks",ownUnits(battle,b).get(0).getLocation().getIndustry().getId());
            assertEquals("civil_hub",ownUnits(battle,a).get(0).getLocation().getIndustry().getId());
            assertEquals(originalSupplies-heavyCost,b.amount(Commodities.SUPPLIES));
            assertEquals(30,b.amount(Commodities.HAND_WEAPONS));
            assertTrue(deployment.cards("B",active).stream().anyMatch(card -> "已部署".equals(card.state())));

            deployment.release();
            world.reconnect(b);
            var reloaded = new NexGroundDeployment(world.sector,"H",new CareerTransfers(world.save,"host"),() -> true);
            reloaded.cards("B",active);
            reloaded.advance();
            assertEquals(turn,battle.getTurnNum());
            assertEquals(1,ownUnits(battle,a).size());
            assertEquals(1,ownUnits(battle,b).size());
            assertEquals(30,b.amount(Commodities.HAND_WEAPONS));
            assertEquals(originalSupplies-heavyCost,b.amount(Commodities.SUPPLIES));
            assertTrue(book.pending("B").isEmpty());
        }
    }

    private static CareerBoard.Card deploymentCardAt(NexGroundDeployment deployment,String actor,
                                                     Map<String,IntelInfoPlugin> active,String option,String target) {
        return deployment.cards(actor,active).stream().filter(card -> target.equals(card.target())
                && card.choices().stream().anyMatch(choice -> option.equals(choice.id()))).findFirst().orElseThrow();
    }

    @Test void nativeInspireEwAndIgnisSpendTheOriginalActorsResourcesAndShareOnlyTheirSideCooldown() throws Exception {
        try (var world = new World(true)) {
            var book = new CareerTransfers(world.save,"host");
            var conquest = new NexDirectConquest(world.sector,book);
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            world.confirmOriginalMarketButton(a,conquest.marketCards("A").get(0));
            world.pay(a,book,NexDirectConquest.PROOF);
            conquest.advanceMarketOrders();
            var battle = assertInstanceOf(NexDirectConquest.Battle.class,GroundBattleIntel.getOngoing(world.market));
            var side = battle.getSide(true);
            var aUnit = NexOwnedGroundUnit.create(battle,GroundUnitDef.MARINE,world.attacker,true,25,a.fleet,"owned-a","A");
            var bUnit = NexOwnedGroundUnit.create(battle,GroundUnitDef.MARINE,world.attacker,true,25,b.fleet,"owned-b","B");
            world.supportingFleets.addAll(List.of(a.fleet,b.fleet));
            b.fleet.getMemoryWithoutUpdate().set(EWAbilityPlugin.MEMORY_KEY_ECM_CACHE,20f);
            var readiness = new AtomicReference<>(IgnisPluviaAbilityPlugin.CR_TO_FIRE);
            b.members.add(olympus("B-olympus",readiness,new AtomicInteger()));
            var stockDefs = GBDataManager.getAbilityDefsById();
            var old = new HashMap<String,GBDataManager.AbilityDef>();
            Map<String,AbilityPlugin> definitions = Map.of("inspire",new InspireAbilityPlugin(),"electronicwarfare",new EWAbilityPlugin(),
                    "ignisPluvia",new IgnisPluviaAbilityPlugin());
            for (var entry:definitions.entrySet()) {
                var def = new GBDataManager.AbilityDef(entry.getKey());
                def.name = entry.getKey();
                def.cooldown = def.cooldownGlobal = 1;
                old.put(entry.getKey(),stockDefs.put(entry.getKey(),def));
                entry.getValue().init(entry.getKey(),side);
                side.getAbilities().add(entry.getValue());
            }
            var industryDefs = GBDataManager.getIndustryDefsById();
            var oldIndustry = industryDefs.put("civil_hub",new GBDataManager.IndustryDef("civil_hub"));
            var oldFactory = Global.getFactory();
            var detachedShots = new AtomicInteger();
            Global.setFactory(proxy(FactoryAPI.class,(name,args) -> name.equals("createFleetMember")
                    ? olympus("detached",new AtomicReference<>(.3f),detachedShots) : null));
            int hits = IgnisPluviaAbilityPlugin.NUM_HITS;
            float damage = IgnisPluviaAbilityPlugin.BASE_DAMAGE;
            IgnisPluviaAbilityPlugin.NUM_HITS = 1;
            IgnisPluviaAbilityPlugin.BASE_DAMAGE = 2f;
            try {
                NexGroundFireSupport.Access access = (actor,order) -> switch (actor) {
                    case "A" -> order.equals("owned-a") ? new NexGroundFireSupport.Position(battle,aUnit,a.fleet,true,"battle") : null;
                    case "B" -> order.equals("owned-b") ? new NexGroundFireSupport.Position(battle,bUnit,b.fleet,true,"battle") : null;
                    default -> null;
                };
                var support = new NexGroundFireSupport(world.sector,book,access);
                var inspire = abilityChoice(support,"A","owned-a","激励演说");
                assertEquals("支援目标、舰队或费用已变化",support.request("B","owned-a",inspire));
                int supplies = b.amount(Commodities.SUPPLIES);
                int initialStory = a.story;
                support.request("A","owned-a",inspire);
                support.request("B","owned-b",abilityChoice(support,"B","owned-b","电子战"));
                support.advance();
                world.pay(a,book,"STORY");
                world.pay(b,book,"COMMODITY");
                support.advance();
                support.advance();
                world.pay(b,book,"COMMODITY");
                support.advance();
                assertEquals(initialStory-1,a.story);
                assertTrue(Boolean.TRUE.equals(side.getData().get("usedInspire")));
                assertEquals(supplies,b.amount(Commodities.SUPPLIES));
                assertTrue(support.cards("B").stream().anyMatch(card -> "行动已取消".equals(card.state())));

                side.modifyGlobalAbilityCooldown(-side.getGlobalAbilityCooldown());
                support.request("B","owned-b",abilityChoice(support,"B","owned-b","电子战"));
                support.advance();
                world.pay(b,book,"COMMODITY");
                support.advance();
                int ewCost = ((EWAbilityPlugin)definitions.get("electronicwarfare")).getSupplyCost();
                assertEquals(supplies-ewCost,b.amount(Commodities.SUPPLIES));

                side.modifyGlobalAbilityCooldown(-side.getGlobalAbilityCooldown());
                support.request("B","owned-b",abilityChoice(support,"B","owned-b","火雨天降"));
                support.advance();
                world.pay(b,book,NexShipReadiness.KIND);
                assertTrue(b.fleet.getFleetData().getCombatReadyMembersListCopy().isEmpty());
                assertEquals(0f,readiness.get(),.0001f);
                support = new NexGroundFireSupport(world.sector,new CareerTransfers(world.save,"host"),access);
                support.advance();
                support.advance();
                assertEquals(1,detachedShots.get());
                assertTrue(support.cards("B").stream().anyMatch(card -> card.title().equals("火雨天降")
                        && "原生行动已执行".equals(card.state())));
                assertEquals(0f,readiness.get(),.0001f);
                assertTrue(book.pending("H").isEmpty());
            } finally {
                for (String key:definitions.keySet()) {
                    if (old.get(key)==null) stockDefs.remove(key); else stockDefs.put(key,old.get(key));
                }
                if (oldIndustry==null) industryDefs.remove("civil_hub"); else industryDefs.put("civil_hub",oldIndustry);
                Global.setFactory(oldFactory);
                IgnisPluviaAbilityPlugin.NUM_HITS = hits;
                IgnisPluviaAbilityPlugin.BASE_DAMAGE = damage;
            }
        }
    }

    private static String abilityChoice(NexGroundFireSupport support,String actor,String order,String label) throws Exception {
        return support.choices(actor,order).stream().filter(choice -> choice.label().startsWith(label))
                .findFirst().orElseThrow(() -> new AssertionError(label+" absent for "+actor)).id();
    }

    private static FleetMemberAPI olympus(String id,AtomicReference<Float> readiness,AtomicInteger debits) {
        var hull = proxy(ShipHullSpecAPI.class,(name,args) -> name.endsWith("HullId") ? "ii_olympus" : null);
        var clone = new AtomicReference<ShipVariantAPI>();
        clone.set(proxy(ShipVariantAPI.class,(name,args) -> name.equals("clone") ? clone.get() : null));
        var repair = proxy(RepairTrackerAPI.class,(name,args) -> switch (name) {
            case "getBaseCR", "getCR" -> readiness.get();
            case "getMaxCR" -> .7f;
            case "applyCREvent" -> { readiness.updateAndGet(value -> value+((Number)args[0]).floatValue()); debits.incrementAndGet(); yield null; }
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(name,args) -> switch (name) {
            case "getId", "getShipName" -> id;
            case "getHullSpec" -> hull;
            case "getRepairTracker" -> repair;
            case "getVariant" -> clone.get();
            default -> null;
        });
    }

    @Test void sameSideHeavyFormationsSplitTransferAndMergeForTheirOwnSeatsAcrossReconnect() {
        try (var world = new World(true)) {
            var ledger = new CareerTransfers(world.save, "host");
            var conquest = new NexDirectConquest(world.sector, ledger);
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            for (var seat : List.of(a, b)) seat.inventory.put(Commodities.HAND_WEAPONS, 40f);
            world.confirmOriginalMarketButton(a, conquest.marketCards("A").get(0));
            world.pay(a, ledger, NexDirectConquest.PROOF);
            conquest.advanceMarketOrders();
            var battle = assertInstanceOf(NexDirectConquest.Battle.class, GroundBattleIntel.getOngoing(world.market));
            var missions = new NativeCareerMissions(world.sector, "H", world.seats::containsKey,
                    () -> 100, () -> 60, ledger, new CareerEntitlements(world.save, ledger, null), (actor, market) -> false);
            missions.scan();
            var registered = missions.activeIntel();
            var adapter = new NexGroundDeployment(world.sector, "H", ledger, () -> true);
            String deploy = "HEAVY.10";
            for (var seat : List.of(a, b)) {
                var offer = groundCard(adapter, seat.id, registered, deploy);
                assertEquals("等待本人陆战队和补给扣除回执", adapter.execute(seat.id, offer, deploy, registered));
                adapter.advance();
                world.pay(seat, ledger, "COMMODITY");
                adapter.advance();
                assertEquals(30, seat.amount(Commodities.HAND_WEAPONS));
            }
            var aOriginal = ownUnits(battle, a).get(0);
            var bOriginal = ownUnits(battle, b).get(0);
            var initialA = new NexGroundFormation.Stock(aOriginal.getMarines(), aOriginal.getEquipmentCount());
            var initialB = new NexGroundFormation.Stock(bOriginal.getMarines(), bOriginal.getEquipmentCount());
            assertEquals(new NexGroundFormation.Stock(10, 10), initialA);
            assertEquals(initialA, initialB);
            assertSame(aOriginal.getLocation(), bOriginal.getLocation());

            var stale = groundCard(adapter, "B", registered, "SPLIT");
            bOriginal.getEquipmentMap().put(Commodities.HAND_WEAPONS, 9);
            assertEquals("部队或人数已变化", adapter.execute("B", stale, "SPLIT", registered));
            assertEquals(1, ownUnits(battle, b).size());
            bOriginal.getPersonnelMap().put(Commodities.MARINES, 9);

            var aSplit = groundCard(adapter, "A", registered, "SPLIT");
            assertEquals("此人无法操作", adapter.execute("B", aSplit, "SPLIT", registered));
            assertTrue(adapter.execute("A", aSplit, "SPLIT", registered).contains("仍由本人"));
            assertTrue(adapter.execute("B", groundCard(adapter, "B", registered, "SPLIT"), "SPLIT", registered).contains("仍由本人"));
            assertEquals(2, ownUnits(battle, a).size());
            assertEquals(2, ownUnits(battle, b).size());
            assertEquals(10, ownUnits(battle, a).stream().mapToInt(GroundUnit::getEquipmentCount).sum());
            assertEquals(9, ownUnits(battle, b).stream().mapToInt(GroundUnit::getEquipmentCount).sum());

            var openDraft = groundCard(adapter, "A", registered, "TRANSFER_OPEN");
            assertEquals("请选择接收部队与人数", adapter.execute("A", openDraft, "TRANSFER_OPEN", registered));
            var draft = adapter.cards("A", registered).stream().filter(row -> row.title().equals("同地部队精确调拨")).findFirst().orElseThrow();
            var recipients = draft.choices().stream().filter(choice -> choice.id().startsWith("TO.")).toList();
            assertEquals(1, recipients.size());
            assertEquals("此人无法操作", adapter.execute("B", draft, recipients.get(0).id(), registered));
            assertEquals("已更新本人调拨选择", adapter.execute("A", draft, recipients.get(0).id(), registered));
            var quantity = groundCard(adapter, "A", registered, "MOVE");
            assertEquals("部队或人数已变化", adapter.execute("A", quantity, "SIZE.100", registered));
            assertTrue(adapter.execute("A", quantity, "MOVE", registered).contains("已调配"));
            assertEquals(List.of(4, 6), ownUnits(battle, a).stream().map(GroundUnit::getEquipmentCount).sorted().toList());
            assertEquals(List.of(4, 5), ownUnits(battle, b).stream().map(GroundUnit::getEquipmentCount).sorted().toList());

            adapter.release();
            world.reconnect(a);
            world.reconnect(b);
            var reloaded = new NexGroundDeployment(world.sector, "H", new CareerTransfers(world.save, "host"), () -> true);
            reloaded.cards("A", registered);
            reloaded.cards("B", registered);
            reloaded.observeTurn(battle, battle.getTurnNum(), true);
            assertEquals(2, ownUnits(battle, a).size());
            assertEquals(2, ownUnits(battle, b).size());
            for (var seat : List.of(a, b)) {
                var merge = reloaded.cards(seat.id, registered).stream().filter(row -> row.choices().stream()
                        .anyMatch(choice -> choice.id().startsWith("MERGE."))).findFirst().orElseThrow();
                var option = merge.choices().stream().filter(choice -> choice.id().startsWith("MERGE.")).findFirst().orElseThrow();
                assertEquals("已合并本人部队", reloaded.execute(seat.id, merge, option.id(), registered));
                assertEquals("部队或人数已变化", reloaded.execute(seat.id, merge, option.id(), registered));
                assertEquals(1, ownUnits(battle, seat).size());
                var merged = ownUnits(battle, seat).get(0);
                int surviving = seat == a ? 10 : 9;
                assertEquals(surviving, merged.getMarines());
                assertEquals(surviving, merged.getEquipmentCount());
                assertEquals(30, seat.amount(Commodities.HAND_WEAPONS));
            }
            assertEquals(2, battle.getSide(true).getUnits().size());
            assertTrue(reloaded.cards("C", registered).isEmpty());
            assertTrue(ledger.pending("C").isEmpty());
            assertTrue(ledger.pending("H").isEmpty());
        }
    }

    private static List<GroundUnit> ownUnits(GroundBattleIntel battle, Seat seat) {
        return battle.getSide(true).getUnits().stream().filter(unit -> unit.getFleet() == seat.fleet).toList();
    }

    @Test void twoOrbitingGuestsRespectTheNativeCooldownAndOnlyPayForCompletedSiegeStrikes() {
        try (var world = new World(true)) {
            var ability = new GBDataManager.AbilityDef("fireSupport");
            ability.cooldown = 1;
            ability.cooldownGlobal = 1;
            var abilities = GBDataManager.getAbilityDefsById();
            var industries = GBDataManager.getIndustryDefsById();
            var oldAbility = abilities.put("fireSupport", ability);
            var oldIndustry = industries.put("civil_hub", new GBDataManager.IndustryDef("civil_hub"));
            float stockDamage = FireSupportAbilityPlugin.BASE_DAMAGE;
            FireSupportAbilityPlugin.BASE_DAMAGE = 3f;
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            var host = world.seats.get("H");
            for (var seat : List.of(a, b, host)) seat.inventory.put(Commodities.FUEL, 1800f);
            CoopGuestSnapshotStore.bindSession("native-siege-two-seats");
            try {
                var ledger = new CareerTransfers(world.save, "host");
                var conquest = new NexDirectConquest(world.sector, ledger);
                world.confirmOriginalMarketButton(a, conquest.marketCards("A").get(0));
                world.pay(a, ledger, NexDirectConquest.PROOF);
                conquest.advanceMarketOrders();
                var battle = assertInstanceOf(NexDirectConquest.Battle.class, GroundBattleIntel.getOngoing(world.market));
                var side = battle.getSide(true);
                var fire = new FireSupportAbilityPlugin();
                fire.init("fireSupport", side);
                side.getAbilities().add(fire);
                int cost = fire.getFuelCost(a.fleet);
                assertTrue(cost > 0 && cost <= 600);
                var missions = new NativeCareerMissions(world.sector, "H", world.seats::containsKey,
                        () -> 100, () -> 60, ledger, new CareerEntitlements(world.save, ledger, null), (actor, market) -> false);
                missions.scan();
                var registered = missions.activeIntel();
                var adapter = new NexGroundDeployment(world.sector, "H", ledger, () -> true);
                for (var seat : List.of(a, b)) {
                    publishFuel(seat);
                    var offer = groundCard(adapter, seat.id, registered, "ORBITAL.SIEGE_ON");
                    assertEquals("已开启本人围攻轰炸模式", adapter.execute(seat.id, offer, "ORBITAL.SIEGE_ON", registered));
                }
                adapter.advance();
                for (var seat : List.of(a, b)) world.pay(seat, ledger, "COMMODITY");
                adapter.advance();
                adapter.advance();
                assertEquals(1, side.getGlobalAbilityCooldown());
                assertTrue(world.disruptedDays > 0);
                assertEquals(1800 - cost, a.amount(Commodities.FUEL));
                var bRefund = ledger.pending("B").stream().filter(effect -> effect.id().endsWith(".refund")).findFirst().orElseThrow();
                assertEquals(cost, bRefund.quantity());
                world.pay(b, ledger, "COMMODITY");
                adapter.advance();
                assertEquals(1800, b.amount(Commodities.FUEL));
                assertEquals(1800, host.amount(Commodities.FUEL));
                assertTrue(side.getUnits().isEmpty());
                assertTrue(adapter.cards("A", registered).stream().anyMatch(card -> "原生行动已执行".equals(card.state())));
                assertTrue(adapter.cards("B", registered).stream().anyMatch(card -> "行动已取消".equals(card.state())));

                var stopA = groundCard(adapter,"A",registered,"ORBITAL.SIEGE_OFF");
                assertEquals("已关闭本人围攻轰炸模式",adapter.execute("A",stopA,"ORBITAL.SIEGE_OFF",registered));
                assertTrue(world.market.getMemoryWithoutUpdate().getBoolean("$nex_gbNoAttackerDefeat_coop.siege.B"));
                assertFalse(world.market.getMemoryWithoutUpdate().getBoolean("$nex_gbNoAttackerDefeat_coop.siege.A"));
                CoopGuestMirrorHandle.clearIfSame("A", a.fleet);
                var resumedLedger = new CareerTransfers(world.save, "host");
                adapter.release();
                var resumed = new NexGroundDeployment(world.sector, "H", resumedLedger, () -> true);
                resumed.cards("B", registered);
                publishFuel(b);
                resumed.advance();
                int previousTurn = battle.getTurnNum();
                battle.advance(1.1f);
                assertTrue(battle.getTurnNum() > previousTurn, () -> "outcome=" + battle.getOutcome()
                        + ", siege=" + world.market.getMemoryWithoutUpdate().getBoolean("$nex_gbNoAttackerDefeat"));
                resumed.advance();
                assertTrue(resumedLedger.pending("A").stream().noneMatch(effect -> Commodities.FUEL.equals(effect.item())));
                world.pay(b, resumedLedger, "COMMODITY");
                resumed.advance();
                assertEquals(1800 - cost, b.amount(Commodities.FUEL));
                assertTrue(resumed.cards("B", registered).stream().anyMatch(card -> "原生行动已执行".equals(card.state())));

                b.inventory.put(Commodities.FUEL, (float) (cost - 1));
                publishFuel(b);
                resumed.advance();
                assertTrue(resumed.cards("B", registered).stream().flatMap(row -> row.choices().stream())
                        .noneMatch(choice -> choice.id().startsWith("ORBITAL.SIEGE_")));
                assertTrue(resumedLedger.pending("B").isEmpty());
                assertEquals(1800, host.amount(Commodities.FUEL));
            } finally {
                if (oldAbility == null) abilities.remove("fireSupport"); else abilities.put("fireSupport", oldAbility);
                if (oldIndustry == null) industries.remove("civil_hub"); else industries.put("civil_hub", oldIndustry);
                FireSupportAbilityPlugin.BASE_DAMAGE = stockDamage;
                CoopGuestSnapshotStore.clear();
            }
        }
    }

    private static void publishFuel(Seat seat) {
        var snapshot = new CoopGuestSnapshot();
        snapshot.setPlayerId(seat.id);
        snapshot.setSessionId("native-siege-two-seats");
        snapshot.setCargo(List.of(new CoopGuestSnapshot.CargoStack("RESOURCES", Commodities.FUEL, seat.amount(Commodities.FUEL))));
        CoopGuestSnapshotStore.publish(seat.id, snapshot);
    }

    private static CareerBoard.Card groundCard(NexGroundDeployment adapter, String actor,
                                                Map<String, IntelInfoPlugin> missions, String action) {
        return adapter.cards(actor, missions).stream().filter(card -> card.choices().stream()
                .anyMatch(option -> action.equals(option.id()))).findFirst().orElseThrow(() -> new AssertionError(actor + " " + action));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void twoPaidGuestFormationsFinishOneOriginalInvasionAcrossReconnect(boolean victory) {
        try (var world = new World(victory)) {
            var hostLedger = new CareerTransfers(world.save, "host");
            var controller = new NexDirectConquest(world.sector, hostLedger);
            var a = world.seats.get("A");
            var b = world.seats.get("B");
            var confirm = controller.marketCards("A").get(0);
            world.confirmOriginalMarketButton(a, confirm);
            assertTrue(controller.marketCards("B").isEmpty());
            assertTrue(controller.marketCards("C").isEmpty());
            world.pay(a, hostLedger, NexDirectConquest.PROOF);
            controller.advanceMarketOrders();

            var battle = assertInstanceOf(NexDirectConquest.Battle.class, GroundBattleIntel.getOngoing(world.market));
            assertEquals(List.of(battle), world.intel.stream().filter(GroundBattleIntel.class::isInstance).toList());
            assertTrue(world.scripts.contains(battle));
            assertTrue(battle.getPlayerData().getUnits().isEmpty());
            assertFalse(battle.hasAnyDeployedUnits(true));
            assertTrue(battle.hasAnyDeployedUnits(false));
            assertEquals("FIGHTING", controller.marketCards("A").get(0).state());

            var deployment = new NexGroundDeployment(world.sector, "H", hostLedger, () -> true);
            var missions = new NativeCareerMissions(world.sector, "H", world.seats::containsKey,
                    () -> 100, () -> 60, hostLedger, new CareerEntitlements(world.save, hostLedger, null), (actor, market) -> false);
            missions.scan();
            String key = NativeCareerMissions.savedIdentity(world.sector, battle);
            assertNotNull(key);
            var registered = missions.activeIntel();
            assertSame(battle, registered.get(key));
            assertTrue(deployment.cards("H", registered).isEmpty());
            assertTrue(deployment.cards("C", registered).isEmpty());
            for (Seat guest : List.of(a, b)) {
                var card = deployment.cards(guest.id, registered).stream().filter(row -> row.choices().stream()
                        .anyMatch(choice -> "MUSTER.50".equals(choice.id()))).findFirst().orElseThrow();
                assertEquals("此人无法操作", deployment.execute("C", card, "MUSTER.50", registered));
                assertEquals("等待本人陆战队和补给扣除回执", deployment.execute(guest.id, card, "MUSTER.50", registered));
                deployment.advance();
                world.pay(guest, hostLedger, "COMMODITY");
                deployment.advance();
                assertEquals(70, guest.amount(Commodities.MARINES));
                assertTrue(guest.amount(Commodities.SUPPLIES) < 100);
            }
            assertEquals(120, world.seats.get("H").amount(Commodities.MARINES));
            assertEquals(120, world.seats.get("C").amount(Commodities.MARINES));
            assertEquals(2, battle.getSide(true).getUnits().size());
            assertTrue(battle.getPlayerData().getUnits().isEmpty());
            var unitA = battle.getSide(true).getUnits().stream().filter(unit -> unit.getFleet() == a.fleet).findFirst().orElseThrow();
            var unitB = battle.getSide(true).getUnits().stream().filter(unit -> unit.getFleet() == b.fleet).findFirst().orElseThrow();
            assertEquals(50, unitA.getMarines());
            assertEquals(50, unitB.getMarines());

            deployment.release();
            var restoredFleet = world.reconnect(b);
            var restarted = new NexGroundDeployment(world.sector, "H", new CareerTransfers(world.save, "host"), () -> true);
            restarted.cards("B", registered);
            int turn = battle.getTurnNum();
            battle.advance(1.1f);
            assertSame(restoredFleet, unitB.getFleet());
            assertTrue(battle.getTurnNum() > turn || battle.getOutcome() != null);
            assertTrue(unitA.getMarines() < 50 || unitB.getMarines() < 50);
            assertSame(battle, world.intel.stream().filter(GroundBattleIntel.class::isInstance).findFirst().orElseThrow());
            assertTrue(battle.getPlayerData().getUnits().isEmpty());

            for (int count = 0; count < 12 && battle.getOutcome() == null; count++) {
                if (!victory) {
                    for (Seat guest : List.of(a, b)) {
                        var withdraw = restarted.cards(guest.id, registered).stream().filter(row -> row.choices().stream()
                                .anyMatch(choice -> "WITHDRAW".equals(choice.id()))).findFirst();
                        if (withdraw.isPresent()) assertEquals("已下令撤回，回合确认后返还幸存者",
                                restarted.execute(guest.id, withdraw.get(), "WITHDRAW", registered));
                    }
                }
                battle.advance(1.1f);
                restarted.advance();
            }
            restarted.advance();
            assertEquals(victory ? GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY : GroundBattleIntel.BattleOutcome.DEFENDER_VICTORY,
                    battle.getOutcome());
            assertSame(victory ? world.attacker : world.defender, world.market.getFaction());
            assertEquals(victory ? "A" : null, CoopColonyProvenance.owner(world.market));
            var coldLedger = new CareerTransfers(world.save, "host");
            var cold = new NexDirectConquest(world.sector, coldLedger);
            cold.advanceMarketOrders();
            cold.advanceMarketOrders();
            assertEquals(victory ? "攻方获胜" : "防守方获胜", cold.marketCards("A").stream()
                    .filter(row -> row.id().contains("receipt.")).findFirst().orElseThrow().state());
            assertTrue(cold.marketCards("B").stream().noneMatch(row -> row.id().contains("receipt.")));
            for (Seat guest : List.of(a, b)) {
                assertEquals(victory ? 1 : 0, coldLedger.pending(guest.id).stream()
                        .filter(effect -> NexActorMerits.KIND.equals(effect.kind()) && "nex_spaceland".equals(effect.item())).count());
                var surviving = coldLedger.pending(guest.id).stream()
                        .filter(effect -> Commodities.MARINES.equals(effect.item())).findFirst();
                if (surviving.isPresent()) {
                    assertEquals(guest.id, surviving.get().player());
                    assertTrue(surviving.get().quantity() > 0 && surviving.get().quantity() <= 50);
                    world.pay(guest, coldLedger, "COMMODITY");
                    assertEquals(70 + surviving.get().quantity(), guest.amount(Commodities.MARINES));
                } else assertEquals(70, guest.amount(Commodities.MARINES));
                if (victory) {
                    assertTrue(surviving.isPresent());
                    var credits = coldLedger.pending(guest.id).stream().filter(effect -> "CREDITS".equals(effect.kind())).findFirst().orElseThrow();
                    assertEquals(guest.id, credits.player());
                    assertTrue(credits.quantity() > 0);
                    world.pay(guest, coldLedger, "CREDITS");
                    assertEquals(1000 + credits.quantity(), guest.credits.get());
                    assertTrue(guest.amount(Commodities.FOOD) > 0);
                }
            }
            restarted.advance();
            cold.advanceMarketOrders();
            for (Seat guest : List.of(a, b)) assertTrue(new CareerTransfers(world.save, "host").pending(guest.id).stream()
                    .noneMatch(effect -> "COMMODITY".equals(effect.kind()) || "CREDITS".equals(effect.kind())));
            assertTrue(coldLedger.pending("H").isEmpty());
            assertTrue(coldLedger.pending("C").isEmpty());
        }
    }

    private static final class Seat {
        final String id;
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Float> inventory = new HashMap<>(Map.of(Commodities.MARINES, 120f, Commodities.SUPPLIES, 100f));
        final MutableValue credits = new MutableValue(1000);
        final List<FleetMemberAPI> members = new ArrayList<>();
        int story = 3;
        CampaignFleetAPI fleet;
        boolean visibleToLandDefender;

        Seat(String id) { this.id = id; }
        int amount(String commodity) { return Math.round(inventory.getOrDefault(commodity, 0f)); }
    }

    private static final class World implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Seat> seats = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> scripts = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final List<CampaignFleetAPI> supportingFleets = new ArrayList<>();
        final Map<String, FactionAPI> extraFactions = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI sightings = memory(new HashMap<>());
        boolean landingVisibilityEnabled;
        final LocationAPI site = location(supportingFleets, () -> landingVisibilityEnabled ? sightings : null);
        final LocationAPI distant = location();
        final FactionAPI playerFaction = faction(Factions.PLAYER);
        final FactionAPI attacker;
        final FactionAPI defender;
        final SectorAPI sector;
        final MarketAPI market;
        final List<String> alphabet;
        final List<String> groundPlugins;
        final Map<String, GroundUnitDef> installed;
        final List<GroundUnitDef> originalTypes;
        final boolean priorVictory;
        final NexFactionConfig priorFactionConfig;
        CampaignFleetAPI localFleet;
        InteractionDialogAPI dialog;
        boolean paused;
        float disruptedDays;

        World(boolean victory) { this(victory,false); }

        World(boolean victory,boolean secondIndustry) {
            attacker = victory ? faction(Factions.HEGEMONY) : playerFaction;
            defender = faction(victory ? "nex_derelict" : Factions.HEGEMONY);
            var config = new JSONObject(Map.ofEntries(
                    Map.entry("industries", new JSONObject()), Map.entry("conditions", new JSONObject()),
                    Map.entry("abilities", new JSONObject()), Map.entry("unitTypes", new JSONObject()),
                    Map.entry("plugins", new JSONObject()), Map.entry("natoAlphabet", new JSONArray()),
                    Map.entry("builtInFactions", new JSONArray()), Map.entry("events", new JSONArray()),
                    Map.entry("namesByAlignment", new JSONObject()), Map.entry("staticNames", new JSONObject()),
                    Map.entry("actions", new JSONObject()), Map.entry("industrySuccessMods", new JSONObject()),
                    Map.entry("industryDetectionMods", new JSONObject()),
                    Map.entry("prefixes", new JSONObject(Map.of("common", new JSONArray())))));
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getMergedJSONForMod" -> config;
                case "loadJSON" -> "data/config/coop_options.json".equals(args[0]) ? new JSONObject() : config;
                case "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getJSONArray" -> new JSONArray();
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getString" -> args[args.length - 1];
                case "getFloat" -> 1f;
                case "getColor" -> java.awt.Color.WHITE;
                case "getModManager" -> supportedMods();
                default -> null;
            }));
            alphabet = List.copyOf(GBDataManager.NATO_ALPHABET);
            if (alphabet.size() < 26) {
                GBDataManager.NATO_ALPHABET.clear();
                for (int index = 0; index < 26; index++) GBDataManager.NATO_ALPHABET.add("Company " + (index + 1));
            }
            groundPlugins = List.copyOf(GBDataManager.getPlugins());
            if (!groundPlugins.contains(GeneralPlugin.class.getName())) GBDataManager.getPlugins().add(GeneralPlugin.class.getName());
            installed = Map.copyOf(GroundUnitDef.getUNIT_DEFS_BY_ID());
            originalTypes = List.copyOf(GroundUnitDef.getUNIT_DEFS());
            addUnitType(GroundUnitDef.MARINE, GroundUnit.ForceType.MARINE, Commodities.MARINES, 1f, 1f);
            addUnitType(GroundUnitDef.MILITIA, GroundUnit.ForceType.MILITIA, Commodities.CREW, .6f, 1f);
            addUnitType(GroundUnitDef.HEAVY, GroundUnit.ForceType.HEAVY, Commodities.MARINES, 2f, 1f / 6f);
            priorVictory = NexConfig.enableVictory;
            NexConfig.enableVictory = false;
            priorFactionConfig = NexConfig.defaultConfig;
            if (priorFactionConfig == null) NexConfig.defaultConfig = new NexFactionConfig(Factions.NEUTRAL);
            var dynamic = dynamicStats();
            var stats = proxy(MutableMarketStatsAPI.class, (method, args) -> "getDynamic".equals(method) ? dynamic : null);
            var spec = proxy(IndustrySpecAPI.class, (method, args) -> switch (method) {
                case "getTags" -> Set.of();
                case "getDisruptDanger" -> RaidDangerLevel.LOW;
                default -> null;
            });
            var industry = proxy(Industry.class, (method, args) -> switch (method) {
                case "getId", "getCurrentName" -> "civil_hub";
                case "getSpec" -> spec;
                case "getDisruptedDays" -> disruptedDays;
                case "isDisrupted" -> disruptedDays > 0f;
                case "setDisrupted" -> { disruptedDays = (float) args[0]; yield null; }
                default -> null;
            });
            var docks = proxy(Industry.class,(method,args) -> switch (method) {
                case "getId", "getCurrentName" -> "service_docks";
                case "getSpec" -> spec;
                default -> null;
            });
            var point = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> "remote_colony_anchor";
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> site;
                default -> null;
            });
            var flags = memory(new HashMap<>());
            flags.set(ColonyManager.MEMORY_KEY_WANT_FREE_PORT, false);
            if (victory) flags.set(GBConstants.MEMKEY_GARRISON_DAMAGE, .81f);
            var sovereign = new AtomicReference<>(defender);
            var stability = new MutableStatWithTempMods(5);
            var income = new MutableStat(1);
            var tariff = new MutableStat(.3f);
            var commodity = proxy(CommodityOnMarketAPI.class, (method, args) -> null);
            var resourceSpec = proxy(CommoditySpecAPI.class, (method, args) -> switch (method) {
                case "getBasePrice" -> 100f;
                case "getEconUnit" -> 100f;
                default -> null;
            });
            var trade = proxy(CommodityOnMarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> Commodities.FOOD;
                case "getAvailable", "getMaxDemand" -> 5;
                case "getCommodity" -> resourceSpec;
                default -> null;
            });
            var unrest = new RecentUnrest();
            var unrestCondition = proxy(MarketConditionAPI.class, (method, args) -> "getPlugin".equals(method) ? unrest : null);
            var ports = proxy(CommDirectoryAPI.class, (method, args) -> "getEntriesCopy".equals(method) ? List.of() : null);
            var channels = new HashMap<String, SubmarketAPI>();
            market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> "remote_colony";
                case "getPrimaryEntity" -> point;
                case "getContainingLocation" -> site;
                case "getFaction" -> sovereign.get();
                case "getFactionId" -> sovereign.get().getId();
                case "setFactionId" -> { assertEquals(attacker.getId(), args[0]); sovereign.set(attacker); yield null; }
                case "getSize" -> 3;
                case "isInEconomy" -> true;
                case "getMemoryWithoutUpdate", "getMemory" -> flags;
                case "getIndustries" -> secondIndustry ? List.of(industry,docks) : List.of(industry);
                case "getIndustry" -> "civil_hub".equals(args[0]) ? industry
                        : secondIndustry && "service_docks".equals(args[0]) ? docks : null;
                case "getConditions" -> List.of();
                case "getAllCommodities" -> List.of(trade);
                case "getCondition" -> Conditions.RECENT_UNREST.equals(args[0]) ? unrestCondition : null;
                case "getConnectedEntities" -> new HashSet<>(Set.of(point));
                case "getStability" -> stability;
                case "getTariff" -> tariff;
                case "getIncomeMult" -> income;
                case "getStabilityValue" -> stability.getModifiedValue();
                case "getCommodityData" -> commodity;
                case "getStats" -> stats;
                case "getCommDirectory" -> ports;
                case "getSubmarketsCopy" -> List.copyOf(channels.values());
                case "getSubmarket" -> channels.get(args[0]);
                case "hasSubmarket" -> channels.containsKey(args[0]);
                case "addSubmarket" -> {
                    String id = (String) args[0];
                    channels.put(id, proxy(SubmarketAPI.class, (name, values) -> switch (name) {
                        case "getSpecId" -> id;
                        case "getPlugin" -> proxy(com.fs.starfarer.api.campaign.SubmarketPlugin.class, (key, params) -> null);
                        default -> null;
                    }));
                    yield null;
                }
                default -> null;
            });
            var holdings = victory ? List.of(market, otherPort("other_attacking_colony", attacker), otherPort("other_defending_colony", defender)) : List.of(market);
            var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
                case "getMarket" -> market.getId().equals(args[0]) ? market : null;
                case "getMarketsCopy" -> holdings;
                case "getMarketsWithSameGroup", "getMarketsInGroup" -> List.of(market);
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (method, args) -> switch (method) {
                case "getIntel" -> args == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "addIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                case "hasIntel" -> intel.contains(args[0]);
                default -> null;
            });
            var hooks = proxy(ListenerManagerAPI.class, (method, args) -> switch (method) {
                case "addListener" -> { listeners.add(args[0]); yield null; }
                case "removeListener" -> { listeners.remove(args[0]); yield null; }
                case "hasListener" -> listeners.contains(args[0]);
                case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (method, args) -> "convertToDays".equals(method) ? args[0] : null);
            var globals = memory(new HashMap<>());
            var character = proxy(CharacterDataAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate", "getMemory" -> globals;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (method, args) -> "getCurrentInteractionDialog".equals(method) ? dialog : null);
            var pilot = proxy(MutableCharacterStatsAPI.class, (name, args) -> {
                if ("getDynamic".equals(name)) return dynamic;
                var active = seats.values().stream().filter(seat -> seat.fleet==localFleet).findFirst().orElse(null);
                if (active==null) return null;
                return switch (name) {
                    case "getStoryPoints" -> active.story;
                    case "spendStoryPoints" -> { active.story -= (Integer)args[0]; yield null; }
                    case "addStoryPoints" -> { active.story += (Integer)args[0]; yield null; }
                    default -> null;
                };
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getCampaignUI" -> ui;
                case "isPaused" -> paused;
                case "setPaused" -> { paused = (boolean) args[0]; yield null; }
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getIntelManager" -> manager;
                case "getPlayerFleet" -> localFleet;
                case "getPlayerStats" -> pilot;
                case "getCharacterData" -> character;
                case "getPlayerFaction" -> playerFaction;
                case "getAllFactions" -> List.of(playerFaction, attacker, defender).stream().distinct().toList();
                case "getFaction" -> attacker.getId().equals(args[0]) ? attacker
                        : defender.getId().equals(args[0]) ? defender : Factions.PLAYER.equals(args[0]) ? playerFaction : extraFactions.get(args[0]);
                case "getMemoryWithoutUpdate", "getMemory", "getPlayerMemoryWithoutUpdate" -> globals;
                case "getListenerManager" -> hooks;
                case "getScripts" -> List.copyOf(scripts);
                case "addScript" -> { scripts.add(args[0]); yield null; }
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class, (name, values) -> null);
                case "getClock" -> clock;
                default -> null;
            });
            Global.setSector(sector);
            for (String id : List.of("H", "A", "B", "C")) {
                var seat = new Seat(id);
                seats.put(id, seat);
                seat.fleet = fleet(seat, id, id.equals("A") || id.equals("B") ? site : distant);
                if (!id.equals("H")) CoopGuestMirrorHandle.publish(id, seat.fleet);
            }
            localFleet = seats.get("H").fleet;
            SectorManager.create();
            AllianceManager.create();
            DiplomacyManager.create();
            CovertOpsManager.create();
            if (victory) {
                for (String id : List.of("A", "B")) {
                    CareerBoard.table(save, "commissions").put(id, CoopNexCommandLedger.json(Map.of("player", id, "faction", attacker.getId())));
                }
            }
        }

        void advanceGround(GroundBattleIntel battle, CoopHostMarketUiClock clock, CoopSharedPauseCoordinator pause, float amount) {
            clock.applyWorldPause(sector, pause.effectivePaused());
            if (!sector.isPaused() || battle.runWhilePaused()) battle.advance(amount);
        }

        private static ModManagerAPI supportedMods() {
            var versions = Map.of("nexerelin", "0.12.2d", "lw_lazylib", "3.0.0", "MagicLib", "1.5.6");
            return proxy(ModManagerAPI.class, (method, args) -> switch (method) {
                case "isModEnabled" -> versions.containsKey(args[0]);
                case "getModSpec" -> proxy(ModSpecAPI.class, (name, values) -> "getVersion".equals(name) ? versions.get(args[0]) : null);
                default -> null;
            });
        }

        void confirmOriginalMarketButton(Seat seat, CareerBoard.Card quote) {
            var hostSession = new CoopSessionState();
            hostSession.startHost("Host");
            hostSession.adoptLocalPlayerId("H");
            for (String id : List.of("A", "B", "C")) {
                hostSession.hostAcceptGuest(new CoopPlayerInfo(id, id), 3);
                hostSession.hostAcceptHandshakeForPeer(id);
                hostSession.recordHostSeedLockOfferForPeer(id, 1, "seed", "fingerprint");
                assertTrue(hostSession.confirmPeerSeedLock(id));
            }
            String lease = hostSession.peerRegistry().peerSessionId(seat.id);
            String room = hostSession.sessionId();

            var guestSession = new CoopSessionState();
            guestSession.startGuest(seat.id);
            guestSession.adoptLocalPlayerId(seat.id);
            guestSession.guestAcceptLobby("lobby", new CoopPlayerInfo("H", "Host"));
            guestSession.guestAcceptHandshake(room, lease);
            guestSession.recordSeedLock(1, "seed", "fingerprint");
            guestSession.releaseLobby();
            List<CoopMessages.Message> guestWrites = new ArrayList<>();
            var guestFixture = CareerEngineFixture.sector(seat.save, new ArrayList<>());
            var guestWorld = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> seat.save;
                case "getIntelManager" -> guestFixture.getIntelManager();
                case "getListenerManager" -> guestFixture.getListenerManager();
                case "getMemoryWithoutUpdate", "getMemory", "getPlayerMemoryWithoutUpdate" -> guestFixture.getMemoryWithoutUpdate();
                case "getPlayerFleet" -> seat.fleet;
                case "getPlayerStats" -> sector.getPlayerStats();
                case "getCampaignUI" -> guestFixture.getCampaignUI();
                case "getEconomy" -> sector.getEconomy();
                case "getCharacterData" -> sector.getCharacterData();
                case "getAllLocations", "getStarSystems", "getScripts" -> List.of();
                default -> null;
            });
            var guest = new CareerChannel(transport(CoopConnectionRole.GUEST, guestWrites), guestSession,
                    () -> 10_000L, () -> true, () -> guestWorld);
            var page = new CareerBoardPages.Publisher().reply(seat.id, Map.of("view", "", "cursor", 0L), () -> List.of(quote));
            var board = new HashMap<>(page);
            board.put("kind", "PAGE");
            board.put("lease", room + "|" + lease);
            Global.setSector(guestWorld);
            try {
                guest.handle(CoopMessages.career(room, 1, 10_000, CoopNexCommandLedger.json(board)).withSenderId("H"));
                assertTrue(guest.cards().contains(quote));
                CoopCareerIntel.attach(guestWorld, guest);
                var target = proxy(SectorEntityToken.class, (name, values) -> "getMarket".equals(name) ? market : null);
                var text = proxy(TextPanelAPI.class, (name, values) -> null);
                var dialog = proxy(InteractionDialogAPI.class, (name, values) -> switch (name) {
                    case "getInteractionTarget" -> target;
                    case "getTextPanel" -> text;
                    default -> null;
                });
                assertTrue(new CoopNexMarketInvasion().execute("coopNexMarketInvasionConfirm", dialog, List.of(), Map.of()));
            } finally {
                Global.setSector(sector);
            }
            var action = guestWrites.stream().filter(message -> "ACT".equals(CoopJson.parseObject(message.payloadJson()).get("kind")))
                    .findFirst().orElseThrow(() -> new AssertionError(guest.notice()));
            var hostWrites = new ArrayList<CoopMessages.Message>();
            var hostActive = new AtomicBoolean(true);
            var host = new CareerChannel(transport(CoopConnectionRole.HOST, hostWrites), hostSession,
                    () -> 10_000L, hostActive::get, () -> sector);
            host.handle(action.withSenderId("B".equals(seat.id) ? "A" : "B"));
            assertTrue(hostWrites.isEmpty());
            host.handle(action.withSenderId(seat.id));
            String accepted = quote.id().startsWith(NexLegacyInvasion.PREFIX) ? "已登记原市场的旧版入侵" : "已登记本人入侵";
            assertTrue(hostWrites.stream().map(message -> CoopJson.parseObject(message.payloadJson()))
                    .anyMatch(message -> "ACK".equals(message.get("kind")) && message.get("result").toString().contains(accepted)),
                    () -> hostWrites.toString() + host.notice());
            hostActive.set(false);
            host.tick();
        }

        private static CoopMessageTransport transport(CoopConnectionRole role, List<CoopMessages.Message> writes) {
            var sequence = new AtomicLong();
            return proxy(CoopMessageTransport.class, (name, args) -> switch (name) {
                case "role" -> role;
                case "isConnected", "isPeerConnected" -> true;
                case "nextSeq" -> sequence.incrementAndGet();
                case "sendToPeerIfConnected" -> { writes.add((CoopMessages.Message) args[1]); yield true; }
                default -> null;
            });
        }

        private MarketAPI otherPort(String id, FactionAPI faction) {
            var memory = memory(new HashMap<>());
            var point = proxy(SectorEntityToken.class, (method, args) -> "getContainingLocation".equals(method) ? distant : null);
            return proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> id;
                case "getFaction" -> faction;
                case "getFactionId" -> faction.getId();
                case "getPrimaryEntity" -> point;
                case "getMemoryWithoutUpdate" -> memory;
                case "isInEconomy" -> true;
                default -> null;
            });
        }

        private static void addUnitType(String id, GroundUnit.ForceType force, String commodity, float strength, float size) {
            var unit = new GroundUnitDef(id, id, force);
            unit.pluginClass = GroundUnitPlugin.class.getName();
            unit.personnel = new GroundUnitDef.GroundUnitCommodity(commodity, null, 1);
            unit.strength = strength;
            unit.unitSizeMult = size;
            unit.offensiveStrMult = unit.damageTakenMult = unit.moraleMult = unit.crampedStrMult = unit.dropCostMult = 1;
            if (GroundUnitDef.MILITIA.equals(id)) unit.tags.add(GroundUnitDef.TAG_MILITIA);
            if (GroundUnitDef.HEAVY.equals(id)) unit.equipment = new GroundUnitDef.GroundUnitCommodity(Commodities.HAND_WEAPONS, null, 1);
            GroundUnitDef.addUnitDef(unit);
        }

        private static LocationAPI location() {
            return location(List.of());
        }

        private static LocationAPI location(List<CampaignFleetAPI> fleets) {
            return location(fleets, () -> null);
        }

        private static LocationAPI location(List<CampaignFleetAPI> fleets, java.util.function.Supplier<com.fs.starfarer.api.campaign.rules.MemoryAPI> memory) {
            return proxy(LocationAPI.class, (method, args) -> switch (method) {
                case "getFleets" -> fleets;
                case "getMemoryWithoutUpdate" -> memory.get();
                case "getPlanets", "getAsteroids", "getCustomEntities", "getEntitiesWithTag" -> List.of();
                default -> null;
            });
        }

        private static FactionAPI faction(String id) {
            var flags = memory(new HashMap<>());
            return proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId", "getDisplayName", "getDisplayNameWithArticle" -> id;
                case "isPlayerFaction" -> id.equals(Factions.PLAYER);
                case "getMemoryWithoutUpdate", "getMemory" -> flags;
                default -> null;
            });
        }

        private CampaignFleetAPI fleet(Seat seat, String fleetId, LocationAPI location) {
            var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                case "getMaxCapacity" -> 2000f;
                case "getMarines" -> seat.amount(Commodities.MARINES);
                case "getSupplies" -> (float) seat.amount(Commodities.SUPPLIES);
                case "getFuel" -> (float) seat.amount(Commodities.FUEL);
                case "getMaxFuel" -> 2000f;
                case "getCredits" -> seat.credits;
                case "getCommodityQuantity" -> seat.inventory.getOrDefault(args[0], 0f);
                case "addCommodity", "removeCommodity" -> {
                    float amount = ((Number) args[1]).floatValue();
                    seat.inventory.merge((String) args[0], method.equals("addCommodity") ? amount : -amount, Float::sum);
                    yield null;
                }
                case "addMarines" -> { seat.inventory.merge(Commodities.MARINES, ((Number) args[0]).floatValue(), Float::sum); yield null; }
                default -> null;
            });
            var dynamic = dynamicStats();
            var stats = proxy(MutableFleetStatsAPI.class, (method, args) -> "getDynamic".equals(method) ? dynamic : null);
            var fleetMemory = memory(new HashMap<>());
            var fleet = new CampaignFleetAPI[1];
            var leadership = proxy(SkillSpecAPI.class,(name,args) -> "getGoverningAptitudeId".equals(name) ? Skills.APT_LEADERSHIP : null);
            var skill = proxy(MutableCharacterStatsAPI.SkillLevelAPI.class,(name,args) -> "getSkill".equals(name) ? leadership : null);
            var captainStats = proxy(MutableCharacterStatsAPI.class,(name,args) -> switch (name) {
                case "getLevel" -> 8;
                case "getSkillsCopy" -> List.of(skill,skill);
                default -> null;
            });
            var captain = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId", "getNameString" -> "commander-" + fleetId;
                case "getFleet" -> fleet[0];
                case "isPlayer" -> "H".equals(seat.id);
                case "getStats" -> captainStats;
                default -> null;
            });
            fleet[0] = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> fleetId;
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "isVisibleToSensorsOf" -> seat.visibleToLandDefender;
                case "getCargo" -> cargo;
                case "getCommander" -> captain;
                case "getCommanderStats" -> proxy(MutableCharacterStatsAPI.class, (name, params) -> "getDynamic".equals(name) ? dynamic : null);
                case "getMemory", "getMemoryWithoutUpdate" -> fleetMemory;
                case "getFaction" -> "H".equals(seat.id) ? playerFaction : attacker;
                case "getStats" -> stats;
                case "getEffectiveStrength" -> 120f;
                case "getFleetData" -> proxy(FleetDataAPI.class,(name,values) -> switch (name) {
                    case "getMembersListCopy" -> List.copyOf(seat.members);
                    case "getCombatReadyMembersListCopy" -> seat.members.stream().filter(member -> member.getRepairTracker().getCR()>.1f).toList();
                    default -> null;
                });
                default -> null;
            });
            return fleet[0];
        }

        private static DynamicStatsAPI dynamicStats() {
            var modifiers = new HashMap<String, StatBonus>();
            var values = new HashMap<String, MutableStat>();
            return proxy(DynamicStatsAPI.class, (name, args) -> switch (name) {
                case "getMod" -> modifiers.computeIfAbsent((String) args[0], key -> new StatBonus());
                case "getStat" -> values.computeIfAbsent((String) args[0], key -> new MutableStat(1));
                default -> null;
            });
        }

        void installLegacyFleetFactory() {
            Global.setFactory(proxy(FactoryAPI.class, (method, args) -> {
                if (!"createEmptyFleet".equals(method)) return null;
                assertEquals(attacker.getId(), args[0]);
                var projection = new Seat("landing");
                projection.inventory.clear();
                return fleet(projection, "landing", site);
            }));
        }

        void pay(Seat guest, CareerTransfers ledger, String kind) {
            var client = new CareerTransfers(guest.save, guest.id);
            var effects = ledger.pending(guest.id).stream().filter(effect -> kind.equals(effect.kind())).toList();
            assertFalse(effects.isEmpty());
            localFleet = guest.fleet;
            try {
                for (var effect : effects) {
                    assertEquals("APPLIED", client.apply(guest.id, effect, guest.fleet));
                    var reloaded = new CareerTransfers(guest.save, guest.id);
                    assertEquals("APPLIED", reloaded.apply(guest.id, effect, guest.fleet));
                    ledger.acknowledge(guest.id, effect.id(), "APPLIED");
                }
            } finally {
                localFleet = seats.get("H").fleet;
            }
        }

        CampaignFleetAPI reconnect(Seat seat) {
            seat.fleet = fleet(seat, seat.id + "-reconnected", site);
            CoopGuestMirrorHandle.publish(seat.id, seat.fleet);
            return seat.fleet;
        }

        @Override public void close() {
            GroundUnitDef.getUNIT_DEFS().clear();
            GroundUnitDef.getUNIT_DEFS().addAll(originalTypes);
            GroundUnitDef.getUNIT_DEFS_BY_ID().clear();
            GroundUnitDef.getUNIT_DEFS_BY_ID().putAll(installed);
            GBDataManager.NATO_ALPHABET.clear();
            GBDataManager.NATO_ALPHABET.addAll(alphabet);
            GBDataManager.getPlugins().clear();
            GBDataManager.getPlugins().addAll(groundPlugins);
            NexConfig.enableVictory = priorVictory;
            NexConfig.defaultConfig = priorFactionConfig;
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }
}

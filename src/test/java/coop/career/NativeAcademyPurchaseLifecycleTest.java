package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyPurchaseReserved;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.sequencedIds;
import static org.junit.jupiter.api.Assertions.*;

class NativeAcademyPurchaseLifecycleTest {
    private static final String OFFER = "MISSION_FIELD.gaBA.GO_TO_MARKET";
    private static final String DECLINE = OFFER + ".DECLINE.0";
    private static final String REPORT = "MISSION_FIELD.gaBA.RETURN_TO_ACADEMY.0";
    private static final String RECHECK = "RECHECK_MISSION.artifactPurchase";

    private enum Price {
        OPENING(".OPENING", "costHigh"), NORMAL("", "costNormal"), BLUFF(".BLUFF", "costVeryLow");
        final String suffix, field;
        Price(String suffix, String field) { this.suffix = suffix; this.field = field; }
        String choice(GABuyArtifact mission) { return OFFER + suffix + "." + price(mission, field); }
    }

    @ParameterizedTest @EnumSource(GABuyArtifact.Variation.class)
    void sellerOffersOriginalPricesAndStoryNegotiationToTheCommissionedGuest(GABuyArtifact.Variation variation) {
        try (var world = new World(variation)) {
            var mission = world.accept();
            world.visit(world.seller);
            var seller = mission.getData(GABuyArtifact.Stage.GO_TO_MARKET).important.get(0);
            assertSame(world.seller.market(), seller.person.getMarket());
            assertTrue(seller.memory.getBoolean("$gaBA_contact"));
            assertTrue(world.seller.market().getPeopleCopy().contains(seller.person));
            assertSame(mission, world.board.memory.get("$gaBA_ref"));
            assertTrue(NativeCareerMissions.near(CoopGuestMirrorHandle.current("A"), seller.person.getMarket().getPrimaryEntity()));
            var card = world.card(world.authority(), "A");
            assertTrue(has(card, OFFER + "." + price(mission, "costNormal")), () -> "original price: " + card.choices());
            assertTrue(has(card, OFFER + ".OPENING." + price(mission, "costHigh")), "opening price");
            assertTrue(has(card, OFFER + ".BLUFF." + price(mission, "costVeryLow")), "story-point option");
            assertTrue(has(card, DECLINE));
            assertFalse(has(world.card(world.authority(), "B"), OFFER + "." + price(mission, "costNormal")));
        }
    }

    static Stream<Arguments> sellerPrices() {
        return Arrays.stream(GABuyArtifact.Variation.values()).flatMap(seller ->
                Arrays.stream(Price.values()).map(price -> Arguments.of(seller, price)));
    }

    @ParameterizedTest @MethodSource("sellerPrices")
    void originalMissionPaysOnceAfterTheCurrentExecutorBuysAndReports(GABuyArtifact.Variation variation, Price tier) throws Exception {
        try (var world = new World(variation)) {
            var mission = world.accept();
            int advance = price(mission, "costNormal");
            int cost = price(mission, tier.field);
            var room = new CoopSessionState(sequencedIds("lobby", "H", "purchase-room"));
            room.startHost("Host");
            var wire = new RecordingNetService(CoopConnectionRole.HOST);
            for (String guest : List.of("A", "B")) {
                room.hostAcceptGuest(new CoopPlayerInfo(guest, guest), 2);
                room.hostAcceptHandshakeForPeer(guest);
                room.peerRegistry().recordSeedLock(guest, 8L, "8", "sector");
                wire.connectedPeerIds.add(guest);
            }
            var rewards = new CoopSharedRewardService(wire, room);
            rewards.observeAcceptedMission(mission);
            NativeAcademyOutpostLifecycleTest.advanceRewards(rewards, 1_000);
            world.complete("A", world.pending("A", "academy.advance."));
            assertEquals(100_000f + advance, world.a.wallet.get());
            assertTrue(world.board.ledger.pending("B").isEmpty());
            String buyer = tier == Price.OPENING ? "A" : "B";
            if (buyer.equals("B")) {
                var before = world.authority();
                assertTrue(before.execute("A", world.card(before, "A"), "RELEASE").contains("已处理"));
                assertTrue(before.execute("B", world.card(before, "B"), "TAKE").contains("已处理"));
            }
            var authority = world.authority();
            assertFalse(has(world.card(authority, buyer), tier.choice(mission)));
            world.visit(world.seller);
            world.dock = "";
            assertFalse(has(world.card(authority, buyer), tier.choice(mission)));
            world.visit(world.seller);
            var portCard = world.card(authority, buyer);
            assertTrue(has(portCard, tier.choice(mission)));
            assertTrue(authority.execute(buyer, portCard, DECLINE).contains("已拒绝"));
            assertFalse(world.board.memory.getBoolean("$gaBA_needToReturn"));
            assertTrue(world.board.ledger.pending(buyer).isEmpty());
            assertFalse(authority.execute(buyer.equals("A") ? "B" : "A", portCard, tier.choice(mission)).contains("已登记"));
            var close = world.patrol("near", Factions.LUDDIC_PATH, 500);
            var outside = world.patrol("far", Factions.LUDDIC_PATH, 12_000);
            var other = world.patrol("other", Factions.PIRATES, 500);
            assertTrue(authority.execute(buyer, portCard, tier.choice(mission)).contains("已登记"));
            authority = world.authority();
            authority.scan();
            var debit = world.pending(buyer, "field.fee.");
            assertEquals(-cost, debit.quantity());
            world.complete(buyer, debit);
            authority = world.authority();
            authority.scan();
            if (tier == Price.BLUFF) {
                assertEquals(GABuyArtifact.Stage.GO_TO_MARKET, mission.getCurrentStage());
                var story = world.pending(buyer, "", NativeStoryPointReceipt.KIND);
                String nativeOption = variation == GABuyArtifact.Variation.PIRATE ? "gaBA_bluffPirate" : "gaBA_bluffPather";
                assertEquals(nativeOption, story.item());
                world.complete(buyer, story);
                world.authority().scan();
            }
            assertEquals(GABuyArtifact.Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            assertEquals(buyer, new ResearchCustody(world.board.save).get(world.id).executor());
            assertEquals(buyer.equals("A") ? 100_000f + advance - cost : 100_000f + advance, world.a.wallet.get());
            assertEquals(buyer.equals("A") ? 100_000f : 100_000f - cost, world.b.wallet.get());
            assertEquals(2, world.a.points);
            assertEquals(tier == Price.BLUFF ? 1 : 2, world.b.points);
            assertEquals(tier == Price.BLUFF ? 66 : 6, world.b.bonus);
            assertEquals(tier == Price.BLUFF ? 155 : 5, world.b.deferred);
            assertEquals(variation == GABuyArtifact.Variation.PATHER && tier == Price.BLUFF, protectedPatrol(close));
            assertFalse(protectedPatrol(outside));
            assertFalse(protectedPatrol(other));
            assertFalse(has(world.card(world.authority(), buyer), REPORT));

            if (buyer.equals("A")) {
                world.online.remove("A");
                CoopGuestMirrorHandle.clearIfSame("A", world.a.fleet);
                authority = world.authority();
                authority.scan();
                assertFalse(has(world.card(authority, "B"), "ESCROW"));
                world.now += 21;
                authority = world.authority();
                var claim = world.card(authority, "B");
                assertTrue(has(claim, "ESCROW"));
                assertTrue(authority.execute("B", claim, "ESCROW").contains("已转入"));
                world.online.add("A");
                CoopGuestMirrorHandle.publish("A", world.a.fleet);
            }
            world.visit(world.board.academy);
            authority = world.authority();
            assertFalse(has(world.card(authority, "A"), REPORT));
            var returnCard = world.card(authority, "B");
            assertTrue(has(returnCard, REPORT));
            assertTrue(authority.execute("B", returnCard, REPORT).contains("已确认"));
            assertFalse(authority.execute("B", returnCard, REPORT).contains("已确认"));
            world.authority().scan();
            assertTrue(mission.getResult().success);
            assertEquals(mission.getCreditsReward(), mission.getResult().reward);
            assertEquals(mission.getCreditsReward(), world.board.hostCredits.get());
            assertEquals("DELIVERED", new ResearchCustody(world.board.save).get(world.id).state());
            assertTrue(world.board.ledger.pending("A").isEmpty());
            assertEquals(2, world.board.ledger.pending("B").stream()
                    .filter(effect -> CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())).count());
            NativeAcademyOutpostLifecycleTest.advanceRewards(new CoopSharedRewardService(wire, room), 8_000);
            var grantRecipients = new HashSet<String>();
            for (var message : wire.sent) {
                if (message.type() != CoopMessages.Type.REWARD_POOL) continue;
                var grant = new JSONObject(CoopMessages.requiredPayloadString(message, "body"));
                if (!"TASK_GRANT".equals(grant.optString("action"))) continue;
                assertEquals(mission.getCreditsReward(), grant.getInt("credits"));
                assertTrue(grantRecipients.add(grant.getString("player")));
            }
            assertEquals(Set.of("A", "B"), grantRecipients);
        }
    }

    @ParameterizedTest @EnumSource(GABuyArtifact.Variation.class)
    void movedBuyerGetsOnlyTheOriginalDebitBackAndCanNegotiateAgainAfterReload(GABuyArtifact.Variation variation) {
        try (var world = new World(variation)) {
            var mission = world.accept();
            world.complete("A", world.pending("A", "academy.advance."));
            float openingWallet = world.a.wallet.get();
            world.visit(world.seller);
            var authority = world.authority();
            var card = world.card(authority, "A");
            authority.execute("A", card, Price.BLUFF.choice(mission));
            authority.scan();
            var debit = world.pending("A", "field.fee.");
            world.complete("A", debit);
            authority = world.authority();
            authority.scan();
            var story = world.pending("A", "", NativeStoryPointReceipt.KIND);
            assertEquals("APPLIED", world.a.apply(story, "A"));
            world.board.ledger.acknowledge("A", story.id(), "REVIEW");
            assertEquals(1, world.a.points);
            world.visit(world.board.colony);
            authority = world.authority();
            authority.scan();
            assertEquals(GABuyArtifact.Stage.GO_TO_MARKET, mission.getCurrentStage());
            assertFalse(has(world.card(authority, "B"), RECHECK));
            var review = world.card(authority, "A");
            assertTrue(has(review, RECHECK));
            assertFalse(authority.execute("B", review, RECHECK).contains("已登记"));
            assertTrue(authority.execute("A", review, RECHECK).contains("复核"));
            world.complete("A", world.pending("A", "", NativeStoryPointReceipt.KIND));
            world.authority().scan();
            var cash = world.pending("A", "field.refund.");
            var point = world.pending("A", "", NativeStoryPointReceipt.KIND);
            assertEquals(story.id() + ".refund", point.id());
            world.complete("A", cash);
            world.complete("A", point);
            assertEquals(openingWallet, world.a.wallet.get());
            assertEquals(2, world.a.points);
            assertEquals(6, world.a.bonus);
            assertEquals(5, world.a.deferred);
            assertEquals(100_000f, world.b.wallet.get());
            world.visit(world.seller);
            assertTrue(has(world.card(world.authority(), "A"), Price.BLUFF.choice(mission)));
            assertFalse(has(world.card(world.authority(), "B"), Price.BLUFF.choice(mission)));
        }
    }

    @ParameterizedTest @EnumSource(GABuyArtifact.Variation.class)
    void refusedStoryPointDoesNotSpendCreditsOrPassCustody(GABuyArtifact.Variation variation) {
        try (var world = new World(variation)) {
            var mission = world.accept();
            world.complete("A", world.pending("A", "academy.advance."));
            world.a.points = 0;
            float before = world.a.wallet.get();
            world.visit(world.seller);
            var authority = world.authority();
            authority.execute("A", world.card(authority, "A"), Price.BLUFF.choice(mission));
            authority.scan();
            world.complete("A", world.pending("A", "field.fee."));
            world.authority().scan();
            var refused = world.pending("A", "", NativeStoryPointReceipt.KIND);
            assertEquals("REFUSED", world.a.apply(refused, "A"));
            world.board.ledger.acknowledge("A", refused.id(), "REFUSED");
            world.authority().scan();
            world.complete("A", world.pending("A", "field.refund."));
            assertEquals(before, world.a.wallet.get());
            assertEquals(0, world.a.points);
            assertSame(GABuyArtifact.Stage.GO_TO_MARKET, mission.getCurrentStage());
            assertTrue(has(world.card(world.authority(), "A"), Price.NORMAL.choice(mission)));
        }
    }

    @ParameterizedTest @EnumSource(GABuyArtifact.Variation.class)
    void failedNativeMissionReturnsTheAdvanceThroughTheFirstRecipient(GABuyArtifact.Variation variation) {
        try (var world = new World(variation)) {
            var mission = world.accept();
            world.complete("A", world.pending("A", "academy.advance."));
            var authority = world.authority();
            assertTrue(authority.execute("A", world.card(authority, "A"), "RELEASE").contains("已处理"));
            assertTrue(authority.execute("B", world.card(authority, "B"), "TAKE").contains("已处理"));
            world.visit(world.seller);
            assertTrue(authority.execute("B", world.card(authority, "B"), DECLINE).contains("已拒绝"));
            world.board.memory.set("$gaBA_failed", true);
            mission.setRepPersonChangesNone();
            mission.setRepFactionChangesNone();
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(GABuyArtifact.Stage.FAILED, mission.getCurrentStage());
            assertFalse(mission.getResult().success);
            assertEquals(Misc.getWithDGS(price(mission, "costNormal")), world.board.memory.getString("$gaBA_failedCredits"));
            authority = world.authority();
            authority.scan();
            assertTrue(authority.cards("A").stream().noneMatch(row -> row.id().startsWith("academy.advance.")));
            world.visit(world.board.academy);
            assertTrue(authority.cards("B").stream().noneMatch(row -> row.id().startsWith("academy.advance.")));
            var debt = authority.cards("A").stream().filter(row -> row.id().startsWith("academy.advance.")).findFirst().orElseThrow();
            assertFalse(authority.execute("B", debt, "REPAY").contains("已登记"));
            assertTrue(authority.execute("A", debt, "REPAY").contains("已登记"));
            world.authority().scan();
            world.complete("A", world.pending("A", "academy.advance.", "CREDITS"));
            authority = world.authority();
            authority.scan();
            assertEquals(100_000f, world.a.wallet.get());
            assertEquals(100_000f, world.b.wallet.get());
            assertTrue(authority.cards("A").stream().noneMatch(row -> row.id().startsWith("academy.advance.")));
        }
    }

    private static boolean protectedPatrol(CampaignFleetAPI patrol) {
        return patrol.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE);
    }

    @ParameterizedTest @EnumSource(GABuyArtifact.Variation.class)
    void stockSellerAndAcademyButtonsFollowTheNativeMissionOwner(GABuyArtifact.Variation variation) {
        try (var world = new World(variation)) {
            var mission = world.accept();
            world.board.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            var guard = new CoopAcademyPurchaseReserved();
            assertTrue(guard.execute("greeting", null, List.of(), Map.of()));
            for (String option : List.of("gaBA_acceptPather2", "gaBA_bluffPirate3c", "gaBA_preRaidPirate"))
                assertTrue(guard.execute("old button", null, List.of(new Misc.Token(option, Misc.TokenType.LITERAL)), Map.of()));
            assertFalse(guard.execute("unrelated", null, List.of(new Misc.Token("trade", Misc.TokenType.LITERAL)), Map.of()));
            var authority = world.authority();
            assertTrue(authority.execute("A", world.card(authority, "A"), "RELEASE").contains("已处理"));
            assertTrue(authority.execute("H", world.card(authority, "H"), "TAKE").contains("已处理"));
            assertFalse(guard.execute("greeting", null, List.of(), Map.of()));
            assertSame(GABuyArtifact.Stage.GO_TO_MARKET, mission.getCurrentStage());
        }
    }

    static boolean has(CareerBoard.Card card, String option) {
        return card.choices().stream().anyMatch(choice -> option.equals(choice.id()));
    }

    private static int price(GABuyArtifact mission, String field) {
        return (int) NativeIndependentStory.field(GABuyArtifact.class, field, int.class).get(mission);
    }

    static final class World implements AutoCloseable {
        final SectorAPI oldSector = Global.getSector();
        final SettingsAPI oldSettings = Global.getSettings();
        final FactoryAPI oldFactory = Global.getFactory();
        final float[] oldRolls = {GABuyArtifact.PROB_PIRATE_VARIATION, GABuyArtifact.PROB_PIRATE_FLEET,
                GABuyArtifact.PROB_PATHER_FLEET, GABuyArtifact.PROB_TRITACH_FLEET};
        final NativeAcademyVipAcceptanceTest.World board;
        final NativeAcademyVipAcceptanceTest.Port seller;
        final GABuyArtifact.Variation variation;
        final Guest a, b;
        final Set<String> online = new HashSet<>(Set.of("A", "B"));
        long now = 100;
        String dock;
        String id;

        World(GABuyArtifact.Variation variation) {
            this(variation, variation == GABuyArtifact.Variation.PIRATE ? Factions.PIRATES : Factions.LUDDIC_PATH);
        }

        World(String faction) { this(null, faction); }

        private World(GABuyArtifact.Variation variation, String faction) {
            this.variation = variation;
            GABuyArtifact.PROB_PIRATE_VARIATION = variation == GABuyArtifact.Variation.PIRATE ? 1f : 0f;
            GABuyArtifact.PROB_PIRATE_FLEET = 0f;
            GABuyArtifact.PROB_PATHER_FLEET = 0f;
            GABuyArtifact.PROB_TRITACH_FLEET = 0f;
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getCurrentState" -> com.fs.starfarer.api.GameState.CAMPAIGN;
                case "getColor" -> java.awt.Color.WHITE;
                case "getSpriteName" -> "graphics/icons/intel/missions/prisoner.png";
                case "getFloat", "getUnitsPerLightYear" -> 2000f;
                case "getBonusXP" -> 0.5f;
                case "getLevelupPlugin" -> proxy(LevelupPlugin.class, (method, values) -> method.equals("getMaxLevel") ? 15 : null);
                default -> null;
            }));
            var defaults = CareerEngineFixture.factory();
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createMemory")
                    ? ApiProxies.memory(new HashMap<>()) : name.equals("createCargo") ? defaults.createCargo((Boolean) args[0]) : null));
            board = new NativeAcademyVipAcceptanceTest.World();
            if (Factions.PIRATES.equals(faction)) {
                seller = board.kantaDen;
            } else {
                board.factions.put(faction, proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? faction : null));
                seller = board.port("contact-market", "research-system", faction, 410_000);
            }
            board.person(board.nativeClient.getId(), seller.market());
            a = new Guest("A", this);
            b = new Guest("B", this);
            CoopGuestMirrorHandle.publish("A", a.fleet);
            CoopGuestMirrorHandle.publish("B", b.fleet);
            Global.setSector(board.sector);
        }

        GABuyArtifact accept() {
            var mission = new GABuyArtifact();
            accept(mission, "gaBA");
            assertEquals(variation, NativeIndependentStory.field(GABuyArtifact.class, "variation",
                    GABuyArtifact.Variation.class).get(mission));
            assertEquals(GABuyArtifact.Stage.GO_TO_MARKET, mission.getCurrentStage());
            return mission;
        }

        void accept(BaseHubMission mission, String spec) {
            mission.setMissionId(spec);
            mission.setGenRandom(new Random(31));
            mission.setPersonOverride(board.officer);
            mission.setCreator(proxy(HubMissionCreator.class, (name, args) -> switch (name) {
                case "getSpecId" -> spec;
                case "getAcceptedTimeoutDuration" -> 40f;
                default -> null;
            }));
            mission.createAndAbortIfFailed(board.academy.market(), false);
            assertFalse(mission.isMissionCreationAborted());
            assertSame(mission, board.memory.get("$" + spec + "_ref"));
            board.hub.getOfferedMissions().add(mission);
            var authority = authority();
            var offer = authority.cards("A").stream().filter(card -> has(card, AcademyResearchOffers.ACCEPT)).findFirst().orElseThrow();
            assertTrue(authority.execute("A", offer, AcademyResearchOffers.ACCEPT).contains("已接取"));
            id = NativeCareerMissions.savedIdentity(board.sector, mission);
            assertNotNull(id);
        }

        NativeCareerMissions authority() {
            var transfers = new CareerTransfers(board.save, "H");
            return new NativeCareerMissions(board.sector, "H", online::contains, () -> now, () -> 20L,
                    transfers, new CareerEntitlements(board.save, transfers, null),
                    (actor, market) -> online.contains(actor) && market.equals(dock));
        }

        CareerBoard.Card card(NativeCareerMissions authority, String actor) {
            authority.scan();
            return authority.cards(actor).stream().filter(card -> id.equals(card.id())).findFirst().orElseThrow();
        }

        void visit(NativeAcademyVipAcceptanceTest.Port port) {
            board.position = port.position();
            board.here = port.system();
            dock = port.market().getId();
            port.market().getPrimaryEntity().getMemoryWithoutUpdate().set("$tradeMode", "OPEN");
        }

        CareerTransfers.Effect pending(String actor, String prefix) { return pending(actor, prefix, "CREDITS"); }

        CareerTransfers.Effect pending(String actor, String prefix, String kind) {
            return board.ledger.pending(actor).stream().filter(e -> e.id().startsWith(prefix) && e.kind().equals(kind))
                    .findFirst().orElseThrow(() -> new AssertionError("missing " + kind + " effect for " + actor + "/" + prefix));
        }

        void complete(String actor, CareerTransfers.Effect effect) {
            var guest = actor.equals("A") ? a : b;
            String other = actor.equals("A") ? "B" : "A";
            assertEquals("REFUSED", guest.apply(effect, other));
            assertEquals("APPLIED", guest.apply(effect, actor));
            assertEquals("APPLIED", guest.apply(effect, actor));
            board.ledger.acknowledge(other, effect.id(), "APPLIED");
            assertEquals("PENDING", board.ledger.status(effect.id()));
            board.ledger.acknowledge(actor, effect.id(), "APPLIED");
        }

        CampaignFleetAPI patrol(String id, String faction, float distance) {
            var flags = ApiProxies.memory(new HashMap<>());
            var patrol = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "isAlive" -> true;
                case "getContainingLocation" -> seller.system();
                case "getLocation" -> new Vector2f(seller.position().x + distance, seller.position().y);
                case "getFaction" -> board.factions.get(faction);
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            board.piratesByLocation.computeIfAbsent(seller.system(), ignored -> new ArrayList<>()).add(patrol);
            return patrol;
        }

        @Override public void close() {
            GABuyArtifact.PROB_PIRATE_VARIATION = oldRolls[0];
            GABuyArtifact.PROB_PIRATE_FLEET = oldRolls[1];
            GABuyArtifact.PROB_PATHER_FLEET = oldRolls[2];
            GABuyArtifact.PROB_TRITACH_FLEET = oldRolls[3];
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    static final class Guest {
        final Map<String, Object> save = new HashMap<>();
        final MutableValue wallet = new MutableValue(100_000);
        final CampaignFleetAPI fleet;
        final SectorAPI local, host;
        int points = 2;
        long bonus = 6, deferred = 5;

        Guest(String id, World world) {
            host = world.board.sector;
            var stockDialog = Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class}, (self, method, args) -> null);
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getPlugin" -> stockDialog;
                case "getInteractionTarget" -> world.board.ports.containsKey(world.dock)
                        ? world.board.ports.get(world.dock).market().getPrimaryEntity() : null;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? dialog : null);
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? wallet : null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "isAlive" -> true;
                case "getLocation", "getLocationInHyperspace" -> world.board.position;
                case "getContainingLocation" -> world.board.here;
                case "getCargo" -> cargo;
                default -> null;
            });
            var stats = proxy(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "isPlayerStats" -> true;
                case "getLevel" -> 5;
                case "getStoryPoints" -> points;
                case "getBonusXp" -> bonus;
                case "getDeferredBonusXp" -> deferred;
                case "getTotalBonusAndDeferredXPForStoryPoint" -> 420L;
                case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 120L;
                case "spendStoryPoints" -> {
                    points -= (Integer) args[0];
                    float fraction = (Float) args[4];
                    bonus += Math.round(120 * fraction);
                    deferred += Math.round(300 * fraction);
                    yield null;
                }
                case "setBonusXp" -> { bonus = (Long) args[0]; yield null; }
                case "setDeferredBonusXp" -> { deferred = (Long) args[0]; yield null; }
                case "setStoryPoints" -> { points = (Integer) args[0]; yield null; }
                default -> null;
            });
            local = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> fleet;
                case "getCampaignUI" -> ui;
                default -> null;
            });
        }

        String apply(CareerTransfers.Effect effect, String actor) {
            Global.setSector(local);
            try { return new CareerTransfers(save, actor).apply(actor, effect, fleet); }
            finally { Global.setSector(host); }
        }
    }
}

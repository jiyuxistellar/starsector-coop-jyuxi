package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.ExerelinReputationAdjustmentResult;
import exerelin.campaign.intel.diplomacy.DiplomacyIntel;
import exerelin.campaign.ExerelinSetupData;
import exerelin.campaign.SectorManager;
import exerelin.campaign.alliances.Alliance;
import exerelin.campaign.alliances.AllianceVoter.VoteResult;
import exerelin.campaign.diplomacy.DiplomacyBrain;
import exerelin.campaign.diplomacy.VassalManager;
import exerelin.campaign.intel.AllianceVoteIntel;
import exerelin.campaign.alliances.AllianceEventListener;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NexCollectivePeaceTest {
    @Test
    void publishedNativeWarAndPeaceAreReadOnlyAndSharedOnlyWithTheAffectedFaction() throws Exception {
        var f = new Fixture();
        var outcomes = new NexDiplomacyOutcomes(f.sector, "H");
        var war = new DiplomacyIntel("fixture-war", "member-a", "rival", null,
                new ExerelinReputationAdjustmentResult(-0.5f, false, true));
        outcomes.observe("first", war);
        assertTrue(outcomes.cards("H").isEmpty(), "A native queued Intel item isn't player-visible");
        war.setPlayerVisibleTimestamp(Fixture.NOW);
        outcomes.observe("first", war);
        outcomes.observe("first", war);
        assertEquals(1, outcomes.cards("H").size());
        assertEquals("已转为敌对", outcomes.cards("A").get(0).state());
        assertTrue(outcomes.cards("A").get(0).choices().isEmpty());
        assertTrue(outcomes.cards("B").isEmpty());
        String category = exerelin.utilities.StringHelper.getString("diplomacy", true);
        f.factions.put(category, f.factions.get("rival"));
        outcomes.observe("ambiguous", war);
        assertEquals(1, outcomes.cards("H").size(), "A colliding tag cannot prove either party");
        f.factions.remove(category);

        f.set("member-a", "rival", -0.1f);
        var peace = new DiplomacyIntel("fixture-peace", "member-a", "rival", null,
                new ExerelinReputationAdjustmentResult(0.7f, true, false));
        peace.setPlayerVisibleTimestamp(Fixture.NOW + 10);
        outcomes.observe("second", peace);
        var neutral = new DiplomacyIntel("fixture-neutral", "member-a", "rival", null,
                new ExerelinReputationAdjustmentResult(0.2f, false, false));
        neutral.setPlayerVisibleTimestamp(Fixture.NOW + 11);
        outcomes.observe("third", neutral);

        var afterLoad = new NexDiplomacyOutcomes(f.sector, "H");
        assertEquals(List.of("敌对已解除", "已转为敌对"), afterLoad.cards("A").stream().map(CareerBoard.Card::state).toList());
        assertTrue(afterLoad.cards("C").isEmpty());
        assertTrue(f.notifications.isEmpty() && f.eventVotes.isEmpty(), "Reading must not start another vote");
        assertFalse(f.factions.get("member-a").isHostileTo("rival"));
    }

    private SettingsAPI previousSettings;
    private SectorAPI previousSector;

    @BeforeEach
    void rememberGlobals() {
        previousSettings = Global.getSettings();
        previousSector = Global.getSector();
    }

    @AfterEach
    void restoreGlobals() {
        Global.setSettings(previousSettings);
        Global.setSector(previousSector);
    }

    @Test
    void realNexVotePublishesNativeEventAndChangesOnlyParliamentaryParties() throws Exception {
        var f = new Fixture();
        var ballot = f.ballots;
        var offer = ballot.cards("A").stream().filter(row -> "rival".equals(row.target())).findFirst().orElseThrow();
        assertEquals("和平提议已保存，发起势力投赞成", ballot.act("A", offer, "PROPOSE"));
        var memberB = ballot.cards("B").stream().filter(row -> row.choices().stream().anyMatch(c -> "ABSTAIN".equals(c.id()))).findFirst().orElseThrow();
        assertEquals("本人势力的表决已保存", ballot.act("B", memberB, "ABSTAIN"));
        assertEquals(0, f.notifications.size());
        assertTrue(f.factions.get("member-a").isHostileTo("rival"));
        assertTrue(f.factions.get("member-b").isHostileTo("rival"));
        var review = ballot.cards("H").stream().filter(row -> row.choices().stream().anyMatch(c -> "APPROVE".equals(c.id()))).findFirst().orElseThrow();
        assertEquals("和平提议通过", ballot.act("H", review, "APPROVE"));
        assertFalse(f.factions.get("member-a").isHostileTo("rival"));
        assertFalse(f.factions.get("member-b").isHostileTo("rival"));
        assertEquals(-0.95f, f.factions.get("player").getRelationship("rival"));
        assertEquals(1, f.notifications.size());
        assertEquals(f.notifications, f.eventVotes);
        var recorded = actualVote(f.notifications.get(0));
        assertTrue(recorded.success);
        assertEquals(Set.of("member-a"), recorded.yesVotes);
        assertEquals(Set.of("member-b"), recorded.abstentions);
        assertTrue(recorded.noVotes.isEmpty());
        assertTrue(recorded.defied.isEmpty());
    }

    @Test
    void nativeTiePublishesResultWithoutChangingFactionRelations() throws Exception {
        var f = new Fixture();
        var quote = f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM);
        assertNotNull(quote);
        assertTrue(f.nativeDiplomacy.submit(quote, Map.of("member-a", "YES", "member-b", "NO")));
        assertEquals(1, f.notifications.size());
        assertEquals(f.notifications, f.eventVotes);
        var vote = actualVote(f.notifications.get(0));
        assertFalse(vote.success);
        assertEquals(Set.of("member-a"), vote.yesVotes);
        assertEquals(Set.of("member-b"), vote.noVotes);
        assertEquals(-0.8f, f.factions.get("member-a").getRelationship("rival"));
        assertEquals(-0.9f, f.factions.get("member-b").getRelationship("rival"));
    }

    @Test
    void duplicateGuestCommissionOrUnrepresentedSecondNativeAllianceClosesTheProposal() throws Exception {
        var f = new Fixture();
        assertNotNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        f.commissions.put("C", "{\"faction\":\"member-b\"}");
        assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        f.commissions.remove("C");
        f.manager.add(f.save, new CaseAlliance("Enemy", "rival", "third-party"));
        assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        assertTrue(f.notifications.isEmpty());
    }

    @Test
    void authenticatedCareerChannelRoutesGuestProposalAndBallotToHost() throws Exception {
        authenticatedCareerBallot(false, false);
    }

    @Test
    void authenticatedCareerChannelRoutesGuestWarProposalAndBallotToHost() throws Exception {
        authenticatedCareerBallot(true, false);
    }

    @Test
    void authenticatedCareerChannelRoutesTwoAllianceWarIncludingTheHostsOwnVote() throws Exception {
        authenticatedCareerBallot(true, true);
    }

    private static void authenticatedCareerBallot(boolean war, boolean bilateral) throws Exception {
        var f = new Fixture();
        if (bilateral) f.atPeaceWithAlliance();
        else if (war) f.atPeace();
        var session = new CoopSessionState();
        session.startHost("host");
        session.adoptLocalPlayerId("H");
        for (String guest : List.of("A", "B", "C")) {
            session.hostAcceptGuest(new CoopPlayerInfo(guest, guest), 3);
            session.hostAcceptHandshakeForPeer(guest);
            session.recordHostSeedLockOfferForPeer(guest, 1, "seed", "fingerprint");
            assertTrue(session.confirmPeerSeedLock(guest));
        }
        var outbound = new ArrayList<CoopMessages.Message>();
        var seq = new AtomicLong();
        var network = proxy(CoopMessageTransport.class, (name, args) -> switch (name) {
            case "role" -> CoopConnectionRole.HOST;
            case "isPeerConnected" -> true;
            case "nextSeq" -> seq.incrementAndGet();
            case "sendToPeerIfConnected" -> { outbound.add((CoopMessages.Message) args[1]); yield true; }
            default -> null;
        });
        var clock = new AtomicLong(10_000);
        var channel = new CareerChannel(network, session, () -> clock.addAndGet(2_000), () -> true, () -> f.sector);
        String leaseA = lease(session, "A");
        var offer = readCard(channel, session.sessionId(), "A", leaseA, outbound, "PROPOSE");
        channel.handle(action(session.sessionId(), "A", "wrong-lease", "wrong", offer, "PROPOSE"));
        assertTrue(CareerBoard.table(f.save, "nexAllianceBallots").isEmpty());
        channel.handle(action(session.sessionId(), "A", leaseA, "valid-proposal", offer, "PROPOSE"));
        assertEquals(1, CareerBoard.table(f.save, "nexAllianceBallots").size());
        String leaseB = lease(session, "B");
        var ballot = readCard(channel, session.sessionId(), "B", leaseB, outbound, "ABSTAIN");
        channel.handle(action(session.sessionId(), "C", lease(session, "C"), "foreign-ballot", ballot, "ABSTAIN"));
        channel.tick();
        assertTrue(channel.cards().stream().noneMatch(card -> card.choices().stream().anyMatch(c -> "APPROVE".equals(c.id()))));
        channel.handle(action(session.sessionId(), "B", leaseB, "valid-ballot", ballot, "ABSTAIN"));
        channel.tick();
        if (bilateral) {
            String leaseC = lease(session, "C");
            var counterVote = readCard(channel, session.sessionId(), "C", leaseC, outbound, "YES");
            channel.handle(action(session.sessionId(), "C", leaseC, "counter-ballot", counterVote, "YES"));
            channel.tick();
            assertTrue(channel.cards().stream().noneMatch(card -> card.choices().stream().anyMatch(c -> "APPROVE".equals(c.id()))));
            var hostVote = channel.cards().stream().filter(card -> card.choices().stream().anyMatch(c -> "ABSTAIN".equals(c.id())))
                    .findFirst().orElseThrow();
            channel.request(hostVote, hostVote.choices().stream().filter(c -> "ABSTAIN".equals(c.id())).findFirst().orElseThrow());
            channel.tick();
        }
        var approval = channel.cards().stream().filter(card -> card.choices().stream().anyMatch(c -> "APPROVE".equals(c.id())))
                .findFirst().orElseThrow();
        channel.request(approval, approval.choices().stream().filter(c -> "APPROVE".equals(c.id())).findFirst().orElseThrow());
        assertEquals(bilateral ? 2 : 1, f.notifications.size());
        assertEquals(war, actualWar(f.notifications.get(0)));
        assertEquals(war, f.factions.get("member-a").isHostileTo("rival"));
        assertEquals(war, f.factions.get("member-b").isHostileTo("rival"));
        if (bilateral) {
            f.assertBilateralRelations(true, true, true, true);
            assertTrue(actualOtherPartyIsAlliance(f.notifications.get(0)));
            assertTrue(actualOtherPartyIsAlliance(f.notifications.get(1)));
        }
    }

    @Test
    void aWarVoteUsesTheNativeClockAndIntelAndCannotApplyTwiceAfterReload() throws Exception {
        var f = new Fixture();
        f.atPeace();
        var offer = f.card("A", "PROPOSE");
        assertEquals("宣战提议已保存，发起势力投赞成", f.ballots.act("A", offer, "PROPOSE"));
        assertTrue(f.ballots.cards("C").isEmpty());
        var ballot = f.card("B", "ABSTAIN");
        assertEquals("表决权限或版本已变化", f.ballots.act("C", ballot, "ABSTAIN"));
        assertEquals("本人势力的表决已保存", f.ballots.act("B", ballot, "ABSTAIN"));
        assertFalse(f.factions.get("member-a").isHostileTo("rival"));
        assertFalse(f.factions.get("member-b").isHostileTo("rival"));
        var approval = f.card("H", "APPROVE");
        assertEquals("宣战提议通过", f.ballots.act("H", approval, "APPROVE"));
        assertTrue(f.factions.get("member-a").isHostileTo("rival"));
        assertTrue(f.factions.get("member-b").isHostileTo("rival"));
        assertEquals(-0.95f, f.factions.get("player").getRelationship("rival"));
        assertEquals(0f, f.factions.get("third-party").getRelationship("rival"));
        assertEquals(Fixture.NOW, f.diplomacy.getLastWarTimestamp());
        assertEquals(1, f.notifications.size());
        assertEquals(f.notifications, f.eventVotes);
        assertTrue(actualWar(f.notifications.get(0)));
        var result = actualVote(f.notifications.get(0));
        assertTrue(result.success);
        assertEquals(Set.of("member-a"), result.yesVotes);
        assertEquals(Set.of("member-b"), result.abstentions);
        var reload = new NexAllianceBallots(f.save, "H", () -> Fixture.ROOM, f.nativeDiplomacy);
        assertEquals("表决已结束", reload.act("H", approval, "APPROVE"));
        assertEquals("联盟提议条件已变化", reload.act("A", offer, "PROPOSE"));
        assertEquals(1, f.notifications.size());
    }

    @Test
    void oppositeCommissionsShareOnlyTheDelegatedBattleAfterARealCounterVote() throws Exception {
        var f = new Fixture();
        f.atPeaceWithAlliance();
        assertEquals("宣战提议已保存，发起势力投赞成", f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE"));
        f.ballots.act("B", f.card("B", "ABSTAIN"), "ABSTAIN");
        f.ballots.act("C", f.card("C", "NO"), "NO");
        f.ballots.act("H", f.card("H", "YES"), "YES");
        var approval = f.card("H", "APPROVE");
        assertEquals("宣战提议部分通过", f.ballots.act("H", approval, "APPROVE"));
        var contested = proxy(MarketAPI.class, (method, args) ->
                "getFaction".equals(method) ? f.factions.get("rival") : null);
        var votedRelations = Map.copyOf(f.relations);
        var nativeVotes = List.copyOf(f.eventVotes);
        coop.combat.CoopDelegatedBattleCoordinatorTest.verifyCrossCommissionBattle(f.sector, "member-a", "rival", () -> {
            assertEquals(votedRelations, f.relations);
            assertTrue(contested.getFaction().isHostileTo(PersonalCommissions.forPlayer(f.sector, "A")));
            assertFalse(contested.getFaction().isHostileTo(PersonalCommissions.forPlayer(f.sector, "C")));
            assertTrue(f.diplomacy.getDiplomacyBrain("third-party").hasCeasefireWith("member-a"));
            assertFalse(f.diplomacy.getDiplomacyBrain("rival").hasCeasefireWith("member-a"));
            assertEquals(nativeVotes, f.eventVotes);
        });
        var reopened = new NexAllianceBallots(f.save, "H", () -> Fixture.ROOM, f.nativeDiplomacy);
        assertEquals("表决已结束", reopened.act("H", approval, "APPROVE"));
        assertEquals(nativeVotes, f.eventVotes);
    }

    @Test
    void tiedWarVoteStaysNonHostileAndOnlyTheNativeNoVoterGetsCeasefire() throws Exception {
        var f = new Fixture();
        f.atPeace();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "NO"), "NO");
        assertEquals("宣战提议未获多数", f.ballots.act("H", f.card("H", "APPROVE"), "APPROVE"));
        assertEquals(-0.15f, f.factions.get("member-a").getRelationship("rival"));
        assertEquals(0.2f, f.factions.get("member-b").getRelationship("rival"));
        assertTrue(f.diplomacy.getDiplomacyBrain("member-b").hasCeasefireWith("rival"));
        assertFalse(f.diplomacy.getDiplomacyBrain("member-a").hasCeasefireWith("rival"));
        assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        assertEquals(0, f.diplomacy.getLastWarTimestamp());
        assertEquals(1, f.eventVotes.size());
        assertTrue(actualWar(f.eventVotes.get(0)));
        assertFalse(actualVote(f.eventVotes.get(0)).success);
    }

    @Test
    void newReverseCeasefireBlocksApprovalAndLeavingCeasefireRestoresSameOpenVote() throws Exception {
        var f = new Fixture();
        f.atPeace();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "YES"), "YES");
        var stale = f.card("H", "APPROVE");
        var rival = f.diplomacy.getDiplomacyBrain("rival");
        rival.addCeasefire("member-b");
        assertEquals("表决权限或版本已变化", f.ballots.act("H", stale, "APPROVE"));
        assertTrue(f.eventVotes.isEmpty());
        rival.getCeasefires().remove("member-b");
        assertEquals("宣战提议通过", f.ballots.act("H", f.card("H", "APPROVE"), "APPROVE"));
        assertEquals(1, f.eventVotes.size());
    }

    @Test
    void nativeRelationshipFloorAndTargetOfficeCanMakeWarIneligible() throws Exception {
        var f = new Fixture();
        f.atPeace();
        assertNotNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        f.commissions.put("C", "{\"faction\":\"rival\"}");
        assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        f.commissions.remove("C");
        var config = NexConfig.getFactionConfig("member-b");
        var field = NexFactionConfig.class.getDeclaredField("minRelationships");
        field.setAccessible(true);
        @SuppressWarnings("unchecked") var floor = (Map<String, Float>) field.get(config);
        Float previous = floor.put("rival", -0.2f);
        boolean bounds = NexConfig.useRelationshipBounds;
        try {
            NexConfig.useRelationshipBounds = true;
            f.diplomacy.setStartRelationsMode(ExerelinSetupData.StartRelationsMode.DEFAULT);
            assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
            f.diplomacy.setStartRelationsMode(ExerelinSetupData.StartRelationsMode.RANDOM);
            assertNotNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        } finally {
            if (previous == null) floor.remove("rival");
            else floor.put("rival", previous);
            NexConfig.useRelationshipBounds = bounds;
        }
        assertTrue(f.eventVotes.isEmpty());
    }

    @Test
    void fourNativeSeatsKeepSeparateMajoritiesAndApplyBothSidesOnlyOnce() throws Exception {
        var f = new Fixture();
        f.opposeWithAlliance();
        assertNotNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        var offer = f.card("A", "PROPOSE");
        var reverseOffer = f.card("C", "member-a", "PROPOSE");
        assertEquals("和平提议已保存，发起势力投赞成", f.ballots.act("A", offer, "PROPOSE"));
        assertEquals("联盟提议条件已变化", f.ballots.act("C", reverseOffer, "PROPOSE"));
        assertTrue(f.ballots.cards("A").stream().noneMatch(card -> Set.of("rival", "third-party").contains(card.target())
                && card.choices().stream().anyMatch(option -> "PROPOSE".equals(option.id()))));
        var cardC = f.card("C", "YES");
        assertEquals("表决权限或版本已变化", f.ballots.act("B", cardC, "YES"));
        f.ballots.act("B", f.card("B", "ABSTAIN"), "ABSTAIN");
        f.ballots.act("C", f.card("C", "YES"), "YES");
        assertTrue(f.ballots.cards("H").stream().noneMatch(card -> card.choices().stream()
                .anyMatch(option -> "APPROVE".equals(option.id()))));
        f.ballots.act("H", f.card("H", "ABSTAIN"), "ABSTAIN");
        var approval = f.card("H", "APPROVE");
        assertEquals("和平提议通过", f.ballots.act("H", approval, "APPROVE"));
        f.assertBilateralRelations(false, false, false, false);
        assertEquals(2, f.notifications.size());
        assertEquals(f.notifications, f.eventVotes);
        var first = actualVote(f.notifications.get(0));
        var second = actualVote(f.notifications.get(1));
        assertTrue(first.success);
        assertTrue(second.success);
        assertEquals(Set.of("member-a"), first.yesVotes);
        assertEquals(Set.of("third-party"), second.yesVotes);
        assertEquals(Set.of("rival"), second.abstentions);
        assertTrue(actualOtherPartyIsAlliance(f.notifications.get(0)));
        assertTrue(actualOtherPartyIsAlliance(f.notifications.get(1)));
        var reload = new NexAllianceBallots(f.save, "H", () -> Fixture.ROOM, f.nativeDiplomacy);
        assertEquals("表决已结束", reload.act("H", approval, "APPROVE"));
        assertEquals(2, f.notifications.size());
    }

    @Test
    void aTiedOriginAndPassingCounterSidePreserveTheNativeLimitedPeaceBoundary() throws Exception {
        var f = new Fixture();
        f.opposeWithAlliance();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "NO"), "NO");
        f.ballots.act("C", f.card("C", "YES"), "YES");
        f.ballots.act("H", f.card("H", "ABSTAIN"), "ABSTAIN");
        assertEquals("和平提议部分通过", f.ballots.act("H", f.card("H", "APPROVE"), "APPROVE"));
        f.assertBilateralRelations(false, false, true, true);
        assertEquals(2, f.notifications.size());
        assertFalse(actualVote(f.notifications.get(0)).success);
        assertTrue(actualVote(f.notifications.get(1)).success);
    }

    @Test
    void aPassingOriginAndTiedCounterSideChangeOnlyRelationsWithTheTargetFaction() throws Exception {
        var f = new Fixture();
        f.opposeWithAlliance();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "ABSTAIN"), "ABSTAIN");
        f.ballots.act("C", f.card("C", "YES"), "YES");
        f.ballots.act("H", f.card("H", "NO"), "NO");
        assertEquals("和平提议部分通过", f.ballots.act("H", f.card("H", "APPROVE"), "APPROVE"));
        f.assertBilateralRelations(false, true, false, true);
        assertEquals(2, f.notifications.size());
        assertTrue(actualVote(f.notifications.get(0)).success);
        assertFalse(actualVote(f.notifications.get(1)).success);
    }

    @Test
    void blockedNativeCeasefirePreventsAnOfferAcrossTheAlliancePair() throws Exception {
        var f = new Fixture();
        f.opposeWithAlliance();
        assertNotNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        f.diplomacy.modifyMaxRelationshipMod("fixture-treaty-ban", -2f, "member-b", "third-party", "fixture");
        assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        assertNull(f.nativeDiplomacy.topic("C", "member-a", Fixture.ROOM));
        assertTrue(f.notifications.isEmpty());
    }

    @Test
    void aPassingWarOriginAndTiedCounterSideHonorNativeLimitedWarAndTheNoVotersCeasefires() throws Exception {
        var f = new Fixture();
        f.atPeaceWithAlliance();
        var request = f.card("A", "PROPOSE");
        var reverse = f.card("C", "member-a", "PROPOSE");
        assertEquals("宣战提议已保存，发起势力投赞成", f.ballots.act("A", request, "PROPOSE"));
        assertEquals("联盟提议条件已变化", f.ballots.act("C", reverse, "PROPOSE"));
        f.ballots.act("B", f.card("B", "ABSTAIN"), "ABSTAIN");
        f.ballots.act("C", f.card("C", "NO"), "NO");
        f.ballots.act("H", f.card("H", "YES"), "YES");
        var approval = f.card("H", "APPROVE");
        assertEquals("宣战提议部分通过", f.ballots.act("H", approval, "APPROVE"));
        f.assertBilateralRelations(true, false, true, false);
        assertEquals(2, f.eventVotes.size());
        assertTrue(actualWar(f.eventVotes.get(0)));
        assertTrue(actualWar(f.eventVotes.get(1)));
        assertTrue(actualVote(f.eventVotes.get(0)).success);
        assertFalse(actualVote(f.eventVotes.get(1)).success);
        var ceasefire = f.diplomacy.getDiplomacyBrain("third-party");
        assertTrue(ceasefire.hasCeasefireWith("member-a"));
        assertTrue(ceasefire.hasCeasefireWith("member-b"));
        assertFalse(f.diplomacy.getDiplomacyBrain("rival").hasCeasefireWith("member-a"));
        assertEquals(Fixture.NOW, f.diplomacy.getLastWarTimestamp());
        var afterLoad = new NexAllianceBallots(f.save, "H", () -> Fixture.ROOM, f.nativeDiplomacy);
        assertEquals("表决已结束", afterLoad.act("H", approval, "APPROVE"));
        assertEquals(2, f.eventVotes.size());
    }

    @Test
    void twoTiedWarVotesRecordTwoRealNativeResultsWithoutStartingWar() throws Exception {
        var f = new Fixture();
        f.atPeaceWithAlliance();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "NO"), "NO");
        f.ballots.act("C", f.card("C", "NO"), "NO");
        f.ballots.act("H", f.card("H", "YES"), "YES");
        assertEquals("宣战提议未获多数", f.ballots.act("H", f.card("H", "APPROVE"), "APPROVE"));
        f.assertBilateralRelations(false, false, false, false);
        assertEquals(0, f.diplomacy.getLastWarTimestamp());
        assertEquals(2, f.eventVotes.size());
        assertFalse(actualVote(f.eventVotes.get(0)).success);
        assertFalse(actualVote(f.eventVotes.get(1)).success);
        assertTrue(f.diplomacy.getDiplomacyBrain("member-b").hasCeasefireWith("rival"));
        assertTrue(f.diplomacy.getDiplomacyBrain("member-b").hasCeasefireWith("third-party"));
        assertTrue(f.diplomacy.getDiplomacyBrain("third-party").hasCeasefireWith("member-a"));
        assertTrue(f.diplomacy.getDiplomacyBrain("third-party").hasCeasefireWith("member-b"));
    }

    @Test
    void reverseCeasefireOnAnotherCrossAlliancePairRejectsAnOtherwiseCurrentWar() throws Exception {
        var f = new Fixture();
        f.atPeaceWithAlliance();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "YES"), "YES");
        f.ballots.act("C", f.card("C", "YES"), "YES");
        f.ballots.act("H", f.card("H", "YES"), "YES");
        var approval = f.card("H", "APPROVE");
        f.diplomacy.getDiplomacyBrain("third-party").addCeasefire("member-b");
        assertEquals("表决权限或版本已变化", f.ballots.act("H", approval, "APPROVE"));
        assertNull(f.nativeDiplomacy.topic("A", "rival", Fixture.ROOM));
        assertNull(f.nativeDiplomacy.topic("C", "member-a", Fixture.ROOM));
        f.assertBilateralRelations(false, false, false, false);
        assertTrue(f.eventVotes.isEmpty());
    }

    @Test
    void changedCrossAllianceRelationsRejectTheOldApprovalWithoutSubstitution() throws Exception {
        var f = new Fixture();
        f.opposeWithAlliance();
        f.ballots.act("A", f.card("A", "PROPOSE"), "PROPOSE");
        f.ballots.act("B", f.card("B", "YES"), "YES");
        f.ballots.act("C", f.card("C", "YES"), "YES");
        f.ballots.act("H", f.card("H", "YES"), "YES");
        var stale = f.card("H", "APPROVE");
        f.set("member-b", "third-party", -0.65f);
        assertEquals("表决权限或版本已变化", f.ballots.act("H", stale, "APPROVE"));
        assertTrue(f.notifications.isEmpty());
        f.assertBilateralRelations(true, true, true, true);
    }

    private static String lease(CoopSessionState session, String actor) {
        return session.sessionId() + "|" + session.peerRegistry().peerSessionId(actor);
    }

    private static CareerBoard.Card readCard(CareerChannel channel, String session, String actor, String lease,
                                             List<CoopMessages.Message> outbound, String choice) {
        outbound.clear();
        var query = Map.of("kind", "SYNC", "lease", lease, "view", "", "cursor", 0);
        channel.handle(CoopMessages.career(session, 1, 1, CoopNexCommandLedger.json(query)).withSenderId(actor));
        return outbound.stream().map(message -> CoopJson.parseObject(message.payloadJson()))
                .filter(page -> "PAGE".equals(page.get("kind")))
                .flatMap(page -> ((List<?>) page.get("rows")).stream())
                .map(row -> CareerBoard.Card.parse(CoopNexCommandLedger.map(row)))
                .filter(card -> card.choices().stream().anyMatch(option -> choice.equals(option.id())))
                .findFirst().orElseThrow();
    }

    private static CoopMessages.Message action(String session, String actor, String lease, String request,
                                                CareerBoard.Card card, String option) {
        String payload = CoopNexCommandLedger.json(Map.of("kind", "ACT", "lease", lease, "request", request,
                "id", card.id(), "revision", card.revision(), "choice", option));
        return CoopMessages.career(session, 1, 1, payload).withSenderId(actor);
    }

    private static VoteResult actualVote(AllianceVoteIntel intel) throws Exception {
        var field = AllianceVoteIntel.class.getDeclaredField("result");
        field.setAccessible(true);
        return (VoteResult) field.get(intel);
    }

    private static boolean actualWar(AllianceVoteIntel intel) throws Exception {
        var field = AllianceVoteIntel.class.getDeclaredField("isWar");
        field.setAccessible(true);
        return field.getBoolean(intel);
    }

    private static boolean actualOtherPartyIsAlliance(AllianceVoteIntel intel) throws Exception {
        var field = AllianceVoteIntel.class.getDeclaredField("otherPartyIsAlliance");
        field.setAccessible(true);
        return field.getBoolean(intel);
    }

    public static final class CaseAlliance extends Alliance {
        CaseAlliance(String label, String a, String b) { super(label, Alignment.TECHNOCRATIC, a, b); }
        @Override public List<String> getMembersSorted() { return getMembersCopy().stream().sorted().toList(); }
        @Override public String getAllianceNameAndMembers() { return getName(); }
    }

    public static final class CaseManager extends AllianceManager {
        void add(Map<String, Object> save, Alliance alliance) {
            save.put(MANAGER_MAP_KEY, this);
            alliances.add(alliance);
            alliancesById.put(alliance.uuId, alliance);
            for (String faction : alliance.getMembersCopy()) alliancesByFactionId.put(faction, alliance);
        }
    }

    public static final class CampaignFactions extends SectorManager {
        void install(Map<String, Object> save, Set<String> factions) {
            save.put(MANAGER_MAP_KEY, this);
            liveFactionIds.addAll(factions);
        }
    }

    public static final class CampaignDiplomacy extends DiplomacyManager {
        CampaignDiplomacy(Map<String, Object> save) {
            super();
            setStartRelationsMode(ExerelinSetupData.StartRelationsMode.RANDOM);
            save.put(MANAGER_MAP_KEY, this);
        }

        @Override public float getDiplomacyInterval() { return 20f; }

        @Override public DiplomacyBrain getDiplomacyBrain(String faction) {
            return getDiplomacyBrains().computeIfAbsent(faction, CampaignBrain::new);
        }
    }

    public static final class CampaignBrain extends DiplomacyBrain {
        CampaignBrain(String faction) { super(faction); }

        // The native faction relation, ceasefire and event code stay in use.
        @Override public float reportDiplomacyEvent(String other, float effect) { return effect; }
    }

    private static final class Fixture {
        static final Set<String> ROOM = Set.of("H", "A", "B", "C");
        static final long NOW = 173_000_000L;
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, String> commissions = CareerBoard.table(save, "commissions");
        final Map<String, FactionAPI> factions = new LinkedHashMap<>();
        final List<AllianceVoteIntel> notifications = new ArrayList<>();
        final List<AllianceVoteIntel> eventVotes = new ArrayList<>();
        final Map<String, Float> relations = new LinkedHashMap<>();
        final NexAllianceBallots ballots;
        final NexCollectiveDiplomacy nativeDiplomacy;
        final CaseManager manager;
        final CampaignDiplomacy diplomacy;
        final SectorAPI sector;
        String hostCommission;

        Fixture() throws Exception {
            var config = new JSONObject("""
                    {
                      "namesByAlignment": {}, "prefixes": {"common": []}, "staticNames": {},
                      "builtInFactions": ["neutral"], "factionRuler": true, "enableAlliances": true,
                      "enableVictory": false, "events": [], "milestones": {}, "actions": {},
                      "industrySuccessMods": {}, "industryDetectionMods": {}
                    }
                    """);
            var mods = proxy(ModManagerAPI.class, (name, args) -> switch (name) {
                case "isModEnabled" -> Set.of("nexerelin", "lw_lazylib", "MagicLib").contains(args[0]);
                case "getModSpec" -> proxy(ModSpecAPI.class, (key, unused) -> "getVersion".equals(key)
                        ? switch ((String) args[0]) { case "nexerelin" -> "0.12.2d"; case "MagicLib" -> "1.5.6"; default -> "3.0.0"; }
                        : null);
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getMergedJSONForMod", "loadJSON" -> config;
                case "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getModManager" -> mods;
                case "getColor" -> Color.WHITE;
                case "getString" -> "$factionOrAlliance1 and $factionOrAlliance2";
                default -> null;
            }));
            var memory = proxy(MemoryAPI.class, (name, args) -> "getString".equals(name) && MemFlags.FCM_FACTION.equals(args[0])
                    ? hostCommission : null);
            var character = proxy(CharacterDataAPI.class, (name, args) -> "getMemoryWithoutUpdate".equals(name) ? memory : null);
            var intel = proxy(IntelManagerAPI.class, (name, args) -> {
                if ("addIntel".equals(name) && args[0] instanceof AllianceVoteIntel vote) notifications.add(vote);
                return "getIntel".equals(name) ? List.of() : null;
            });
            var event = proxy(AllianceEventListener.class, (name, args) -> {
                if ("reportAllianceVote".equals(name)) eventVotes.add((AllianceVoteIntel) args[1]);
                return null;
            });
            var listeners = proxy(ListenerManagerAPI.class, (name, args) -> "getListeners".equals(name)
                    ? (args[0] == AllianceEventListener.class ? List.of(event) : List.of()) : null);
            for (String id : List.of("player", "member-a", "member-b", "rival", "third-party", "neutral")) {
                factions.put(id, faction(id));
            }
            var ui = proxy(CampaignUIAPI.class, (name, args) -> null);
            var economy = proxy(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,
                    (name, args) -> "getMarketsCopy".equals(name) ? List.of() : null);
            var stats = proxy(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class, (name, args) ->
                    "getDynamic".equals(name) ? proxy(com.fs.starfarer.api.util.DynamicStatsAPI.class,
                            (key, values) -> "getStat".equals(key) ? new com.fs.starfarer.api.combat.MutableStat(3f) : null) : null);
            var clock = proxy(CampaignClockAPI.class, (name, args) -> "getTimestamp".equals(name) ? NOW : null);
            var scripts = new ArrayList<com.fs.starfarer.api.EveryFrameScript>();
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getFaction" -> factions.get(args[0]);
                case "getAllFactions" -> new ArrayList<>(factions.values());
                case "getPlayerFaction" -> factions.get("player");
                case "getCharacterData" -> character;
                case "getPlayerStats" -> stats;
                case "getMemoryWithoutUpdate" -> memory;
                case "getIntelManager" -> intel;
                case "getListenerManager" -> listeners;
                case "getCampaignUI" -> ui;
                case "getEconomy" -> economy;
                case "getClock" -> clock;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((com.fs.starfarer.api.EveryFrameScript)args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            NexConfig.factionRuler = true;
            NexConfig.enableAlliances = true;
            NexConfig.enableVictory = false;
            NexConfig.syncPlayerRelationsWithCommisioner = false;
            var alliance = new CaseAlliance("Assembly", "member-a", "member-b");
            manager = new CaseManager();
            manager.add(save, alliance);
            new CampaignFactions().install(save, factions.keySet());
            diplomacy = new CampaignDiplomacy(save);
            VassalManager.create();
            CovertOpsManager.create();
            set("member-a", "rival", -0.8f);
            set("member-b", "rival", -0.9f);
            set("player", "rival", -0.95f);
            commissions.put("A", "{\"faction\":\"member-a\",\"period\":0}");
            commissions.put("B", "{\"faction\":\"member-b\",\"period\":0}");
            nativeDiplomacy = new NexCollectiveDiplomacy(sector, "H");
            ballots = new NexAllianceBallots(save, "H", () -> ROOM, nativeDiplomacy);
        }

        void atPeace() {
            set("member-a", "rival", -0.15f);
            set("member-b", "rival", 0.2f);
        }

        void opposeWithAlliance() {
            hostCommission = "rival";
            commissions.put("C", "{\"faction\":\"third-party\",\"period\":0}");
            manager.add(save, new CaseAlliance("Rival assembly", "rival", "third-party"));
            set("member-a", "third-party", -0.8f);
            set("member-b", "third-party", -0.9f);
        }

        void atPeaceWithAlliance() {
            opposeWithAlliance();
            atPeace();
            set("member-a", "third-party", 0.1f);
            set("member-b", "third-party", -0.25f);
        }

        void assertBilateralRelations(boolean ar, boolean at, boolean br, boolean bt) {
            assertEquals(ar, factions.get("member-a").isHostileTo("rival"));
            assertEquals(at, factions.get("member-a").isHostileTo("third-party"));
            assertEquals(br, factions.get("member-b").isHostileTo("rival"));
            assertEquals(bt, factions.get("member-b").isHostileTo("third-party"));
        }

        CareerBoard.Card card(String actor, String choice) {
            return card(actor, "rival", choice);
        }

        CareerBoard.Card card(String actor, String target, String choice) {
            return ballots.cards(actor).stream().filter(card -> target.equals(card.target()))
                    .filter(card -> card.choices().stream().anyMatch(option -> choice.equals(option.id())))
                    .findFirst().orElseThrow();
        }

        private String pair(String a, String b) { return a.compareTo(b) <= 0 ? a + "/" + b : b + "/" + a; }

        private float related(String a, String b) { return relations.getOrDefault(pair(a, b), 0f); }

        private void set(String a, String b, float value) { relations.put(pair(a, b), value); }

        private FactionAPI faction(String id) {
            var storedMemory = new LinkedHashMap<String, Object>();
            var memory = proxy(MemoryAPI.class, (method, args) -> switch (method) {
                case "get" -> storedMemory.get(args[0]);
                case "set" -> { storedMemory.put((String) args[0], args[1]); yield null; }
                case "contains" -> storedMemory.containsKey(args[0]);
                default -> null;
            });
            return proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId", "getDisplayName", "getEntityNamePrefix" -> id;
                case "getMemoryWithoutUpdate" -> memory;
                case "getRelationship" -> related(id, (String) args[0]);
                case "isHostileTo", "getRelationshipLevel" -> {
                    String other = args[0] instanceof FactionAPI target ? target.getId() : (String) args[0];
                    RepLevel level = RepLevel.getLevelFor(related(id, other));
                    yield "getRelationshipLevel".equals(method) ? level : level.isAtBest(RepLevel.HOSTILE);
                }
                case "adjustRelationship" -> {
                    set(id, (String) args[0], related(id, (String) args[0]) + (Float) args[1]); yield null;
                }
                case "ensureAtWorst" -> {
                    set(id, (String) args[0], Math.max(related(id, (String) args[0]), ((RepLevel) args[1]).getMin())); yield null;
                }
                case "ensureAtBest" -> {
                    set(id, (String) args[0], Math.min(related(id, (String) args[0]), -((RepLevel) args[1]).getMin() - 0.01f));
                    yield null;
                }
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handle) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (ref, method, args) -> {
            Object value = handle.apply(method.getName(), args);
            if (value != null) return value;
            Class<?> result = method.getReturnType();
            if (result == boolean.class) return false;
            if (result == float.class) return 0f;
            if (result == int.class) return 0;
            if (result == long.class) return 0L;
            return null;
        }));
    }
}

package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.EngagementResultForFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel;
import coop.career.CoopEncounterRounds;
import coop.combat.CoopBattleResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopBountyDefeatDeadlineTest {
    @Test
    void confirmedKillBeforeCutoffIsPaidToSealedPlayersAfterNativeExpiryAndReload() {
        try (var rig = new CoopD11BGBountyTest.Rig()) {
            rig.contract.setDuration(10f);
            host(rig, true);
            var manager = rig.manager(rig.p.host);
            seal(rig, "pursuit");
            manager.recordDelegatedDefeat("pursuit", rig.p.a.id(), "bounty-target");
            manager.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());

            rig.contract.completed = new PersonBountyIntel.BountyResult(
                    PersonBountyIntel.BountyResultType.END_TIME, 0, null);
            rig.contract.target = null;
            rig.manager(rig.p.host).tick();
            host(rig, false);
            var restored = rig.manager(rig.p.host);
            restored.settleDelegatedDefeat("wrong-round", rig.p.a.id(), "bounty-target");
            restored.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());

            restored.settleDelegatedDefeat("pursuit", rig.p.a.id(), "bounty-target");
            restored.tick();
            for (var guest : List.of(rig.p.a, rig.p.b, rig.p.c)) {
                rig.deliver(rig.p.host, guest, rig.manager(guest));
                rig.deliver(guest, rig.p.host, restored);
            }
            host(rig, false);
            restored.settleDelegatedDefeat("pursuit", rig.p.a.id(), "bounty-target");
            rig.manager(rig.p.host).tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
            assertEquals(8000, rig.credits(rig.p.a));
            assertEquals(8000, rig.credits(rig.p.b));
            assertEquals(0, rig.credits(rig.p.host));
            assertEquals(0, rig.credits(rig.p.c));
        }
    }

    @Test
    void expiryBeforeProofAndInferredFleetDisappearanceCannotPay() {
        try (var rig = new CoopD11BGBountyTest.Rig()) {
            host(rig, true);
            rig.contract.setDuration(10f);
            seal(rig, "round");
            var manager = rig.manager(rig.p.host);
            manager.tick();
            var permit = rig.p.host.rewards.authorizeSharedBattle("bounty-target", rig.p.a.id(),
                    Set.of(rig.p.a.id(), rig.p.b.id()), "round");
            rig.p.host.rewards.sealBattleParticipants(permit, Set.of(rig.p.a.id(), rig.p.b.id()));
            rig.p.host.rewards.commitBattleSettlement(permit);
            rig.p.host.net.queue.clear();
            rig.p.host.rewards.reconciledBounty(new CoopBattleResult("round", rig.p.a.id(), "WIN", 2,
                    List.of("bounty-target"), List.of()));
            rig.p.host.rewards.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());

            rig.contract.completed = new PersonBountyIntel.BountyResult(
                    PersonBountyIntel.BountyResultType.END_TIME, 0, null);
            manager.recordDelegatedDefeat("round", rig.p.a.id(), "bounty-target");
            manager.settleDelegatedDefeat("round", rig.p.a.id(), "bounty-target");
            manager.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
        }
    }

    @Test
    void hostNativeFlagshipDefeatKeepsTheCausalRoster() {
        try (var rig = new CoopD11BGBountyTest.Rig()) {
            host(rig, true);
            var manager = rig.manager(rig.p.host);
            rig.contract.person = api(PersonAPI.class, (method, args) ->
                    method.equals("getId") ? "wanted-person" : null);
            var flagship = api(FleetMemberAPI.class, (method, args) ->
                    method.equals("getCaptain") ? rig.contract.person : null);
            var target = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "bounty-target";
                case "getFlagship" -> flagship;
                default -> null;
            });
            rig.contract.target = target;
            var battle = api(BattleAPI.class, (method, args) -> switch (method) {
                case "getNonPlayerSideSnapshot" -> List.of(target);
                case "getSourceFleet" -> args[0] == flagship ? target : null;
                default -> null;
            });
            var actual = Set.of(rig.p.host.id(), rig.p.a.id());
            manager.observeNativeVictory(battle, result(List.of(flagship)), actual);
            manager.observeNativeVictory(battle, result(List.of()), Set.of(rig.p.host.id(), rig.p.b.id()));
            rig.won();
            rig.manager(rig.p.host).tick();
            for (var guest : List.of(rig.p.a, rig.p.b, rig.p.c)) rig.deliver(rig.p.host, guest, rig.manager(guest));
            assertEquals(8000, rig.credits(rig.p.host));
            assertEquals(8000, rig.credits(rig.p.a));
            assertEquals(0, rig.credits(rig.p.b));
            assertEquals(0, rig.credits(rig.p.c));
        }
    }

    @Test
    void delegatedFlagshipLossWithSurvivorsPaysOnlyTheCommittedRosterAfterReturn() {
        try (var rig = new CoopD11BGBountyTest.Rig()) {
            host(rig, true);
            rig.contract.setDuration(10f);
            installFlagship(rig, "flagship-original");
            var manager = rig.manager(rig.p.host);
            seal(rig, "engagement");
            manager.sealDelegatedTarget("engagement", rig.p.a.id(), "bounty-target");

            manager.recordDelegatedCasualties("engagement", rig.p.b.id(), "bounty-target", Set.of("flagship-original"));
            manager.recordDelegatedCasualties("engagement", rig.p.a.id(), "other", Set.of("flagship-original"));
            manager.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
            manager.recordDelegatedCasualties("engagement", rig.p.a.id(), "bounty-target", Set.of("flagship-original"));
            manager.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
            assertNull(CoopEncounterRounds.defeat(rig.p.host.world.saved, "engagement", "bounty-target"));

            rig.contract.completed = new PersonBountyIntel.BountyResult(
                    PersonBountyIntel.BountyResultType.END_TIME, 0, null);
            manager.tick();
            host(rig, false);
            var restored = rig.manager(rig.p.host);
            restored.settleDelegatedDefeat("engagement", rig.p.b.id(), "bounty-target");
            restored.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
            restored.settleDelegatedDefeat("engagement", rig.p.a.id(), "bounty-target");
            restored.tick();

            for (var guest : List.of(rig.p.a, rig.p.b, rig.p.c)) {
                rig.deliver(rig.p.host, guest, rig.manager(guest));
                rig.deliver(guest, rig.p.host, restored);
            }
            host(rig, false);
            restored.settleDelegatedDefeat("engagement", rig.p.a.id(), "bounty-target");
            restored.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
            assertEquals(8000, rig.credits(rig.p.a));
            assertEquals(8000, rig.credits(rig.p.b));
            assertEquals(0, rig.credits(rig.p.host));
            assertEquals(0, rig.credits(rig.p.c));
        }
    }

    @Test
    void flagChangeAfterCommitOrExpiryBeforeExactProofCannotPay() {
        try (var rig = new CoopD11BGBountyTest.Rig()) {
            host(rig, true);
            rig.contract.setDuration(10f);
            installFlagship(rig, "flagship-original");
            var manager = rig.manager(rig.p.host);
            seal(rig, "engagement");
            manager.sealDelegatedTarget("engagement", rig.p.a.id(), "bounty-target");

            installFlagship(rig, "flagship-reassigned");
            manager.recordDelegatedCasualties("engagement", rig.p.a.id(), "bounty-target", Set.of("flagship-reassigned"));
            installFlagship(rig, "flagship-original");
            rig.contract.completed = new PersonBountyIntel.BountyResult(
                    PersonBountyIntel.BountyResultType.END_TIME, 0, null);
            manager.recordDelegatedCasualties("engagement", rig.p.a.id(), "bounty-target", Set.of("flagship-original"));
            manager.settleDelegatedDefeat("engagement", rig.p.a.id(), "bounty-target");
            manager.tick();
            assertTrue(rig.p.host.net.queue.isEmpty());
        }
    }

    @Test
    void partialProofKeepsItsOwnMembersAndCanonicalTimeAcrossReload() {
        var saved = new java.util.LinkedHashMap<String, Object>();
        CoopEncounterRounds.seal(saved, "round", "", "A", "A", Set.of("A", "B"), Set.of("target"));
        assertNull(CoopEncounterRounds.confirmCasualties(saved, "round", "B", "target", 123, Set.of("flagship")));
        assertNull(CoopEncounterRounds.confirmCasualties(saved, "round", "A", "other", 123, Set.of("flagship")));
        var initial = CoopEncounterRounds.confirmCasualties(saved, "round", "A", "target", 123, Set.of("escort"));
        assertEquals(initial, CoopEncounterRounds.confirmCasualties(saved, "round", "A", "target", 456,
                Set.of("flagship")));
        assertNull(CoopEncounterRounds.settleCasualtyReturn(saved, "round", "B", "target"));
        CoopEncounterRounds.settleCasualtyReturn(saved, "round", "A", "target");
        var restored = CoopEncounterRounds.casualtiesForTarget(new java.util.LinkedHashMap<>(saved), "target");
        assertEquals(1, restored.size());
        assertEquals(Set.of("escort"), restored.get(0).memberIds());
        assertEquals(123, restored.get(0).campaignTimestamp());
        assertTrue(restored.get(0).returnSettled());
        assertNull(CoopEncounterRounds.defeat(saved, "round", "target"));
    }

    private static void installFlagship(CoopD11BGBountyTest.Rig rig, String id) {
        if (rig.contract.person == null) {
            rig.contract.person = api(PersonAPI.class, (method, args) ->
                    method.equals("getId") ? "wanted-person" : null);
        }
        var flagship = api(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getCaptain" -> rig.contract.person;
            default -> null;
        });
        rig.contract.target = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> "bounty-target";
            case "getFlagship" -> flagship;
            default -> null;
        });
    }

    private static EngagementResultAPI result(List<FleetMemberAPI> disabled) {
        var loser = api(EngagementResultForFleetAPI.class, (method, args) ->
                method.equals("getDisabled") ? disabled : null);
        return api(EngagementResultAPI.class, (method, args) -> switch (method) {
            case "didPlayerWin" -> true;
            case "getLoserResult" -> loser;
            default -> null;
        });
    }

    @Test
    void persistedRoundProofKeepsItsFirstDateAndSettlesOnlyItsExactTarget() {
        var saved = new java.util.LinkedHashMap<String, Object>();
        CoopEncounterRounds.seal(saved, "first", "", "A", "A", Set.of("A", "B"), Set.of("target"));
        assertNull(CoopEncounterRounds.confirmDefeat(saved, "first", "B", "target", 123));
        assertNull(CoopEncounterRounds.confirmDefeat(saved, "first", "A", "other", 123));
        var initial = CoopEncounterRounds.confirmDefeat(saved, "first", "A", "target", 123);
        assertEquals(initial, CoopEncounterRounds.confirmDefeat(saved, "first", "A", "target", 456));
        assertNull(CoopEncounterRounds.settleDefeatReturn(saved, "first", "B", "target"));
        assertFalse(CoopEncounterRounds.defeat(saved, "first", "target").returnSettled());
        CoopEncounterRounds.settleDefeatReturn(saved, "first", "A", "target");
        var restored = CoopEncounterRounds.defeat(new java.util.LinkedHashMap<>(saved), "first", "target");
        assertEquals(123, restored.campaignTimestamp());
        assertTrue(restored.returnSettled());
    }

    private static void seal(CoopD11BGBountyTest.Rig rig, String name) {
        CoopEncounterRounds.seal(rig.p.host.world.saved, name, "", rig.p.a.id(), rig.p.a.id(),
                Set.of(rig.p.a.id(), rig.p.b.id()), Set.of("bounty-target"));
    }

    private static void host(CoopD11BGBountyTest.Rig rig, boolean displayContract) {
        var clock = api(CampaignClockAPI.class, (method, args) -> method.equals("getTimestamp") ? 150L : null);
        var intel = api(IntelManagerAPI.class, (method, args) ->
                method.equals("getIntel") && displayContract ? List.of(rig.contract) : List.of());
        Global.setSector(api(SectorAPI.class, (method, args) -> switch (method) {
            case "getClock" -> clock;
            case "getIntelManager" -> intel;
            case "getPersistentData" -> rig.p.host.world.saved;
            case "getPlayerFleet" -> rig.p.host.world.fleet;
            default -> null;
        }));
    }
}

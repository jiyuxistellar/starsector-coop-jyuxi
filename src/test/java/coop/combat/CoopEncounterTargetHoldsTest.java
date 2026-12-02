package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import coop.career.CoopRecoveryOnly;
import coop.career.CoopEncounterRounds;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopEncounterTargetHoldsTest {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();

    @BeforeEach
    void installNativeSettings() { settings.setup(); }

    @AfterEach
    void restoreNativeSettings() { settings.reset(); }

    @Test
    void nativeFreezeIsOwnedByEncounterAcrossRoundsAndUnlocksOtherCampaignActivity() {
        var holds = new CoopEncounterTargetHolds();
        var sector = sector(new HashMap<>());
        var target = new Fleet("npc-raw");
        var unrelated = new Fleet("second");
        assertTrue(holds.hold(sector, "encounter-a", "admitted", target.api));
        assertTrue(holds.hold(sector, "encounter-a", "admitted", target.api));
        assertFalse(holds.hold(sector, "encounter-b", "admitted", target.api));
        assertFalse(holds.hold(sector, "encounter-b", "alias", target.api));
        assertTrue(holds.hold(sector, "encounter-b", "unrelated", unrelated.api));
        assertEquals(Boolean.TRUE, target.ai);
        assertEquals(Boolean.TRUE, target.noDespawn);
        assertTrue(holds.heldByAnother("encounter-b", "npc-raw"));
        assertFalse(holds.heldByAnother("encounter-a", "npc-raw"));
        holds.refresh(1000);
        assertEquals(2, target.shields);
        holds.release("encounter-a");
        assertFalse(holds.blocked("admitted"));
        assertTrue(holds.blocked("unrelated"));
        assertNull(target.ai);
        assertEquals(Boolean.FALSE, target.noDespawn);
        assertTrue(holds.hold(sector, "encounter-c", "admitted", target.api));
    }

    @Test
    void reloadingRestoresOnlyTheExistingFleetAndDoesNotReviveADeadOne() {
        var holds = new CoopEncounterTargetHolds();
        var saved = new LinkedHashMap<String, Object>();
        var source = sector(saved);
        var surviving = new Fleet("live");
        var dead = new Fleet("dead");
        assertTrue(holds.hold(source, "old", "live", surviving.api));
        assertTrue(holds.hold(source, "old", "dead", dead.api));
        dead.alive = false;
        int writes = dead.writes;

        CoopEncounterTargetHolds.clearSavedHolds(sector(saved));
        assertNull(surviving.ai);
        assertEquals(Boolean.FALSE, surviving.noDespawn);
        assertFalse(dead.alive);
        assertEquals(writes, dead.writes);
        assertTrue(saved.isEmpty());
    }

    @Test
    void confirmedRetreatRetainsTheSameStockFleetAfterReloadAndOnlyItsInitiatorCanReleaseIt() {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            String round=prepareSurvivor(rig,hooks);
            var restored=sector(rig.saved);
            long now=rig.now.get()+1;
            CoopEncounterTargetHolds.clearSavedHolds(restored,now);
            assertTrue(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
            assertFalse(new CoopEncounterTargetHolds().hold(restored,"new-encounter","another-id",hooks.target.api));
            assertTrue(CoopEncounterTargetHolds.releases(restored,rig.h.session.sessionId(),rig.h.id(),rig.a.id(),now).isEmpty());
            assertTrue(CoopEncounterTargetHolds.releases(restored,"new-room",rig.h.id(),rig.b.id(),now).isEmpty());
            var options=CoopEncounterTargetHolds.releases(restored,"new-room",rig.h.id(),rig.a.id(),now);
            assertEquals(1,options.size());
            assertFalse(CoopEncounterTargetHolds.releaseRestored(restored,"new-room",rig.h.id(),rig.b.id(),options.get(0).id(),now));
            assertEquals(Boolean.TRUE,hooks.target.ai);
            assertTrue(CoopEncounterTargetHolds.releaseRestored(restored,"new-room",rig.h.id(),rig.a.id(),options.get(0).id(),now));
            assertNull(hooks.target.ai);
            assertEquals(Boolean.FALSE,hooks.target.noDespawn);
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
            assertFalse(CoopEncounterTargetHolds.releaseRestored(restored,"new-room",rig.h.id(),rig.a.id(),options.get(0).id(),now));
            assertNull(CoopEncounterRounds.defeat(rig.saved,round,"npc"));
        }
    }

    @Test
    void savedRetreatSurvivesNativePursuitRequestAndConfigurationUntilActualChildCommit() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String parent = prepareSurvivor(rig, hooks);
            rig.a.co.localClosed();
            rig.b.co.localClosed();
            assertTrue(rig.a.co.requestPursuit());
            rig.deliver(rig.a, rig.h);
            assertTrue(recoveryAvailable(rig, hooks));

            rig.now.set(1002);
            rig.h.co.tick(null);
            rig.deliver(rig.h, rig.a);
            rig.deliver(rig.h, rig.b);
            String child = rig.a.binding.battleId();
            assertNotEquals(parent, child);
            assertTrue(recoveryAvailable(rig, hooks), "configuration alone cannot consume the saved fleet");
            rig.active(child);
            rig.a.co.localClosed();
            assertFalse(recoveryAvailable(rig, hooks), "the original hold cannot come back after child COMMIT");
        }
    }

    private static boolean recoveryAvailable(CoopDelegatedBattleCoordinatorTest.Rig rig, HoldHooks hooks) {
        var snapshot = new LinkedHashMap<>(rig.saved);
        var rows = (Map<?, ?>) snapshot.get("coop.encounterTargetHolds.v1");
        snapshot.put("coop.encounterTargetHolds.v1", new LinkedHashMap<>(rows));
        var restored = sector(snapshot);
        long now = rig.now.get() + 1;
        CoopEncounterTargetHolds.clearSavedHolds(restored, now);
        return CoopEncounterTargetHolds.restored(restored, "npc", hooks.target.api);
    }

    @Test
    void wholeSavePursuitCanAdoptOnlyOriginalFleetAndReinviteOnlyOriginalSeats() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var original = new HoldHooks(rig);
            String parent = prepareSurvivor(rig, original);
            var restartedSector = sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restartedSector, rig.now.get());
            var options = CoopEncounterTargetHolds.pursuits(restartedSector,"new-room",rig.h.id(),rig.a.id(),rig.now.get());
            assertEquals(1,options.size());
            var option=options.get(0);
            assertEquals(parent,option.round());
            assertEquals(Set.of(rig.a.id(),rig.b.id()),option.players());
            assertTrue(CoopEncounterTargetHolds.pursuits(restartedSector,"new-room",rig.h.id(),rig.c.id(),rig.now.get()).isEmpty());
            var recoveredHolds=new CoopEncounterTargetHolds();
            assertFalse(recoveredHolds.adopt(restartedSector,"new-room",rig.h.id(),rig.a.id(),option,new Fleet("npc").api,rig.now.get()));

            var hooks=new CoopDelegatedBattleCoordinatorTest.End(){
                @Override public boolean holdRestoredTarget(CoopEncounterTargetHolds.PursuitOption requested,String owner){
                    return recoveredHolds.adopt(restartedSector,"new-room",rig.h.id(),owner,requested,original.target.api,rig.now.get());
                }
                @Override public void commitRestoredTarget(CoopEncounterTargetHolds.PursuitOption committed){
                    recoveredHolds.commitAdopted(committed.target(),committed.id());
                }
                @Override public void roundCommitted(CoopDelegatedBattleCoordinator.Binding binding,String previous,Set<String> players){
                    CoopEncounterRounds.seal(rig.saved,binding.battleId(),previous,binding.authority(),binding.authority(),players,
                            Set.of(binding.target()));
                }
            };
            rig.h.net.wire.clear();
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net,rig.h.session,rig.now::get,hooks);
            for(var guest:List.of(rig.a,rig.b,rig.c)){
                guest.binding=null;
                guest.net.wire.clear();
                guest.co=new CoopDelegatedBattleCoordinator(guest.net,guest.session,rig.now::get,guest);
            }
            assertFalse(rig.h.co.offerRestored(option,rig.c.id(),70,"Corvus"));
            assertTrue(rig.h.co.offerRestored(option,rig.a.id(),71,"Corvus"));
            assertEquals(Set.of(rig.a.id(),rig.b.id()),rig.h.net.wire.stream().map(w->w.to()).collect(java.util.stream.Collectors.toSet()));
            rig.deliver(rig.h,rig.a);rig.deliver(rig.h,rig.b);
            rig.b.co.decide(rig.invited(rig.b),true);
            rig.deliver(rig.b,rig.h);rig.deliver(rig.h,rig.a);rig.deliver(rig.h,rig.b);
            String child=rig.a.binding.battleId();
            assertNotEquals(parent,child);
            assertFalse(rig.a.co.inheritedScene());
            assertEquals(parent,rig.a.co.restoredParent());
            assertNull(rig.c.binding);
            assertTrue(CoopEncounterTargetHolds.restored(restartedSector,"npc",original.target.api));
            rig.active(child);
            assertFalse(CoopEncounterTargetHolds.restored(restartedSector,"npc",original.target.api));
            assertEquals(parent,CoopEncounterRounds.get(rig.saved,child).parent());
            assertEquals(option.encounter(),CoopEncounterRounds.get(rig.saved,child).encounter());
            assertTrue(recoveredHolds.blocked("npc"));
        }
    }

    @Test
    void restoredGraceDoesNotRenewAndAReplacementNativeObjectCannotInheritTheLock() {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            prepareSurvivor(rig,hooks);
            var restored=sector(rig.saved);
            long cutoff=rig.now.get()+5_000;
            CoopEncounterTargetHolds.clearSavedHolds(restored,cutoff-1);
            assertTrue(CoopEncounterTargetHolds.refreshRestored(restored,cutoff-1));
            assertFalse(CoopEncounterTargetHolds.refreshRestored(restored,cutoff));
            assertEquals(Boolean.FALSE,hooks.target.noDespawn);
        }
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            prepareSurvivor(rig,hooks);
            var replacement=new Fleet("npc");
            hooks.target.registered=replacement.api;
            var restored=sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restored,rig.now.get()+1);
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",replacement.api));
            assertEquals(0,replacement.writes);
        }
    }

    private static String prepareSurvivor(CoopDelegatedBattleCoordinatorTest.Rig rig,HoldHooks hooks){
        rig.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"test-campaign");
        rig.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,rig.h.id());
        String battle=rig.invite();
        rig.active(battle);
        CoopEncounterRounds.seal(rig.saved,battle,"",rig.a.id(),rig.a.id(),Set.of(rig.a.id(),rig.b.id()),Set.of("npc"));
        rig.a.co.reportUnchangedSurvivor(battle,Set.of("survived-member"));
        rig.deliver(rig.a,rig.h);
        rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(battle);
        rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        assertTrue(hooks.holds.blocked("npc"));
        return battle;
    }

    @Test
    void unchangedSingletonRejectsScriptConfigBothAtReceiptAndWhenReadingAnOlderSave(){
        for(boolean beforeReceipt:List.of(true,false)){
            try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
                var hooks=new HoldHooks(rig);
                hooks.target.scripted=beforeReceipt;
                prepareSurvivor(rig,hooks);
                var index=(Map<?,?>)rig.saved.get("coop.encounterTargetHolds.v1");
                var oldRow=(List<?>)index.get("npc");
                assertEquals(beforeReceipt?3:4,oldRow.size());
                hooks.target.scripted=true;
                var restored=sector(rig.saved);
                long now=rig.now.get()+1;
                CoopEncounterTargetHolds.clearSavedHolds(restored,now);
                assertTrue(CoopEncounterTargetHolds.pursuits(restored,"new-room",rig.h.id(),rig.a.id(),now).isEmpty());
                assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
                assertFalse(hooks.target.noDespawn);
            }
        }
    }

    @Test
    void lateSurvivorWitnessAfterTheOriginalGraceCannotStartAnotherClock(){
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            rig.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"test-campaign");
            rig.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,rig.h.id());
            String battle=rig.invite();
            CoopEncounterRounds.seal(rig.saved,battle,"",rig.a.id(),rig.a.id(),Set.of(rig.a.id(),rig.b.id()),Set.of("npc"));
            finishTacticalReturn(rig,battle);
            rig.h.net.connected.remove(rig.a.id());
            rig.now.set(1_001);
            rig.h.co.tick(null);
            rig.h.net.connected.add(rig.a.id());
            rig.now.set(6_001);
            rig.a.co.reportUnchangedSurvivor(battle,Set.of("survived-member"));
            rig.deliver(rig.a,rig.h);
            var restored=sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restored,rig.now.get()+1);
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
            assertEquals(Boolean.FALSE,hooks.target.noDespawn);
        }
    }

    @Test
    void aLaterDefeatReceiptDisqualifiesTheSavedSurvivor(){
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            String battle=prepareSurvivor(rig,hooks);
            CoopEncounterRounds.confirmDefeat(rig.saved,battle,rig.a.id(),"npc",4);
            var restored=sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restored,rig.now.get()+1);
            assertTrue(CoopEncounterTargetHolds.releases(restored,"new-room",rig.h.id(),rig.a.id(),rig.now.get()+1).isEmpty());
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
        }
    }

    @Test
    void roomHoldsThroughReturnAndReleasesAfterCommittedCampaignResult() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String battle = rig.invite();
            finishTacticalReturn(rig, battle);
            assertTrue(hooks.holds.blocked("npc"));
            var result = result(rig, battle);
            assertTrue(rig.h.co.campaignResultAllowed(result));
            rig.h.co.campaignResultApplied(battle);
            assertFalse(hooks.holds.blocked("npc"));
            assertFalse(rig.h.co.campaignResultAllowed(result));
        }
    }

    @Test
    void authorityDropRetainsTargetForGraceThenClosesItsLateResult() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String battle = rig.invite();
            finishTacticalReturn(rig, battle);
            rig.h.net.connected.remove(rig.a.id());
            rig.now.set(1_001);
            rig.h.co.tick(null);
            assertTrue(hooks.holds.blocked("npc"));
            rig.now.set(2_002);
            rig.h.net.connected.add(rig.a.id());
            rig.h.co.tick(null);
            assertTrue(hooks.holds.blocked("npc"));
            rig.h.net.connected.remove(rig.a.id());
            rig.now.set(3_003);
            rig.h.co.tick(null);
            rig.now.set(9_004);
            rig.h.co.tick(null);
            assertFalse(hooks.holds.blocked("npc"));
            rig.h.net.connected.add(rig.a.id());
            assertFalse(rig.h.co.campaignResultAllowed(result(rig, battle)));
        }
    }

    @Test
    void exactNativePartialDamageRestoresSameFleetAndRequiresMatchingGuestSave() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var original = hooks.target.members.get(0);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            String round = preparePartialRound(rig);
            var damage = partialDamage();
            rig.a.co.reportPartialSurvivor(round, damage);
            var message = rig.a.net.wire.get(0).m();
            rig.h.co.handle(message.withSenderId(rig.b.id()));
            rig.deliver(rig.a, rig.h);
            assertEquals(2, hooks.target.members.size());
            rig.a.co.reportTargetDefeat(round, "npc", false, damage.lost());
            rig.deliver(rig.a, rig.h);
            assertEquals(2, hooks.target.members.size(), "before the full owner return barrier");
            rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(round);
            rig.action(round,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(List.of(original), hooks.target.members);
            assertEquals(0.401f, original.getRepairTracker().getCR());
            assertEquals(0.557f, original.getStatus().getHullFraction());
            assertNull(CoopEncounterRounds.defeat(rig.saved, round, "npc"));
            assertTrue(CoopEncounterRounds.casualties(rig.saved, round, "npc").returnSettled());
            rig.h.co.handle(message);
            assertEquals(List.of(original), hooks.target.members);

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).get(0);
            assertEquals(Set.of(rig.a.id(), rig.b.id()), option.players());
            assertEquals(round, option.round());
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.c.id(), now).isEmpty());
            assertFalse(new CoopEncounterTargetHolds().adopt(loaded, "new", rig.h.id(), rig.a.id(),
                    option, new Fleet("npc").api, now));

            var stage = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), round);
            var guest = new HashMap<String, Object>();
            assertNull(CoopRecoveryOnly.restoredPursuit(guest, "new", rig.h.id(), rig.a.id(), option.id(), "npc"));
            var fingerprint = CoopPursuitDamage.fingerprint(damage.survivors());
            CoopRecoveryOnly.offerNativePursuit(guest, stage, "npc", fingerprint);
            CoopRecoveryOnly.selectNativePursuit(guest, stage, "npc");
            assertEquals(stage, CoopRecoveryOnly.restoredPursuit(guest, "new", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(fingerprint, CoopRecoveryOnly.pursuitDamage(guest, stage, "npc"));
            assertNotEquals(CoopEncounterTargetHolds.pursuitId(round, "npc"), option.id());

            hooks.target.scripted = true;
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).isEmpty());
            hooks.target.scripted = false;
            original.getStatus().setHullFraction(0.6f);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    @Test
    void pursuitDamageFingerprintSurvivesNormalNpcSnapshotQuantization() {
        var source = new Fleet("original");
        source.members.get(0).getRepairTracker().setCR(0.4012f);
        source.members.get(0).getStatus().setHullFraction(0.5567f);
        var mirror = new Fleet("mirror");
        mirror.members.get(0).getRepairTracker().setCR(0.401f);
        mirror.members.get(0).getStatus().setHullFraction(0.557f);
        var original = CoopPursuitDamage.read(source.api, FleetMemberAPI::getId);
        var replicated = CoopPursuitDamage.read(mirror.api, FleetMemberAPI::getId);
        assertEquals(original, replicated);
        assertEquals(CoopPursuitDamage.fingerprint(original), CoopPursuitDamage.fingerprint(replicated));
    }

    @Test
    void mismatchedNativeLossOrUnprovenShipCannotMutateOriginalHeldRoster() {
        for (boolean wrongReceipt : List.of(true, false)) {
            try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
                var hooks = new HoldHooks(rig);
                hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
                if (!wrongReceipt) hooks.target.members.add(Fleet.member("unreported-ship", 0.7f, 1f));
                String round = preparePartialRound(rig);
                var original = List.copyOf(hooks.target.members);
                rig.a.co.reportTargetDefeat(round, "npc", false, Set.of(wrongReceipt ? "different" : "ship-destroyed"));
                rig.a.co.reportPartialSurvivor(round, partialDamage());
                rig.deliver(rig.a, rig.h);
                rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
                rig.loss(round);
                rig.action(round,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
                rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
                assertEquals(original, hooks.target.members);
                assertEquals(1f, original.get(0).getStatus().getHullFraction());
                var loaded = sector(rig.saved);
                CoopEncounterTargetHolds.clearSavedHolds(loaded, rig.now.get());
                assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), rig.now.get()).isEmpty());
            }
        }
    }

    private static CoopPursuitDamage partialDamage() {
        return new CoopPursuitDamage(Set.of("ship-destroyed"), Map.of("survived-member", new CoopPursuitDamage.Ship(401, 557)));
    }

    private static String preparePartialRound(CoopDelegatedBattleCoordinatorTest.Rig rig) {
        rig.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "test-campaign");
        rig.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, rig.h.id());
        String round = rig.invite();
        rig.active(round);
        CoopEncounterRounds.seal(rig.saved, round, "", rig.a.id(), rig.a.id(), Set.of(rig.a.id(),rig.b.id()), Set.of("npc"));
        return round;
    }

    @Test
    void restoredPairKeepsBothOriginalHoldsAndAppliesOnlyExactPrimaryLosses() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var survivor = hooks.target.members.get(0);
            var wingMember = hooks.wing.members.get(0);
            String original = prepareDamagedPair(rig, hooks);
            assertEquals(List.of(survivor), hooks.target.members);
            assertEquals(List.of(wingMember), hooks.wing.members);
            assertEquals(0.401f, survivor.getRepairTracker().getCR());
            assertEquals(0.7f, wingMember.getRepairTracker().getCR());
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            var options = CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now);
            assertEquals(1, options.size());
            var option = options.get(0);
            assertEquals(original, option.round());
            assertEquals("npc", option.target());
            assertEquals(Set.of(rig.a.id(), rig.b.id()), option.players());
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.c.id(), now).isEmpty());
            var restored = new CoopEncounterTargetHolds();
            assertSame(hooks.wing.api, restored.wingFor(loaded, option));
            assertTrue(restored.adopt(loaded, "new", rig.h.id(), rig.a.id(), option, hooks.target.api, now));
            assertTrue(restored.blocked("npc"));
            assertTrue(restored.blocked("wing"));
            restored.release(option.encounter(), now);
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            assertTrue(restored.adopt(loaded, "new", rig.h.id(), rig.a.id(), option, hooks.target.api, now));
            restored.commitAdopted(option.target(), option.id());
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            restored.release(option.encounter(), now);
            assertNull(hooks.target.ai);
            assertNull(hooks.wing.ai);

            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), original);
            var guest = new HashMap<String, Object>();
            var state = pairWitness(hooks).wing();
            CoopRecoveryOnly.offerNativePursuit(guest, receipt, "npc", state.fingerprint(), state);
            CoopRecoveryOnly.selectNativePursuit(guest, receipt, "npc");
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "new", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(state, CoopRecoveryOnly.pursuitWing(guest, receipt, "npc"));
        }
    }

    @Test
    void changedSupportingFleetDisqualifiesBothRestoredHolds() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            prepareDamagedPair(rig, hooks);
            hooks.wing.members.get(0).getStatus().setHullFraction(0.9f);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).isEmpty());
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            assertNull(hooks.target.ai);
            assertNull(hooks.wing.ai);
        }
    }

    @Test
    void supportingLossNeedsItsOwnSettledJournalBeforeEitherOriginalRosterChanges() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var original = hooks.target.members.get(0);
            var escort = hooks.wing.members.get(0);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            hooks.wing.members.add(Fleet.member("escort-destroyed", 0.6f, 1f));
            String battle = preparePartialRound(rig);
            rig.a.co.reportNativeWing(battle, "wing");
            rig.deliver(rig.a, rig.h);
            assertEquals(Set.of("npc", "wing"), CoopEncounterRounds.get(rig.saved, battle).targets());
            var primaryHit = partialDamage();
            var escortHit = new CoopPursuitDamage(Set.of("escort-destroyed"),
                    Map.of(escort.getId(), new CoopPursuitDamage.Ship(390, 569)));
            var wing = new CoopEncounterTargetHolds.PursuitWing("wing", CoopPursuitDamage.fingerprint(primaryHit.survivors()),
                    CoopPursuitDamage.fingerprint(escortHit.survivors()));
            var evidence = new CoopPursuitPair(wing, primaryHit.survivors().keySet(), primaryHit, escortHit);
            assertEquals(evidence, CoopPursuitPair.parse(evidence.wire()));
            rig.a.co.reportTargetDefeat(battle, "npc", false, primaryHit.lost());
            rig.a.co.reportPursuitPair(battle, evidence);
            rig.deliver(rig.a, rig.h);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(battle);
            rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(2, hooks.target.members.size());
            assertEquals(2, hooks.wing.members.size());
            assertNull(CoopEncounterRounds.casualties(rig.saved, battle, "wing"));

            rig.a.co.reportWingCasualties(battle, "wing", escortHit.lost());
            rig.deliver(rig.a, rig.h);
            assertEquals(List.of(original), hooks.target.members);
            assertEquals(List.of(escort), hooks.wing.members);
            assertEquals(0.390f, escort.getRepairTracker().getCR());
            assertEquals(0.569f, escort.getStatus().getHullFraction());
            var support = CoopEncounterRounds.casualties(rig.saved, battle, "wing");
            assertTrue(support.returnSettled());
            assertEquals(Set.of("escort-destroyed"), support.memberIds());
            assertEquals(Set.of("ship-destroyed"), CoopEncounterRounds.casualties(rig.saved, battle, "npc").memberIds());
            writeLegacyPairRow(rig.saved);

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            assertEquals(1, CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).size());
        }
    }

    @Test
    void savedDamagedPairStillLoadsItsLegacySingleWingFormat() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String round = prepareDamagedPair(rig, hooks);
            writeLegacyPairRow(rig.saved);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var proof = pairWitness(hooks).wing();
            assertEquals(CoopEncounterTargetHolds.pursuitId(round, "npc", proof.fingerprint()), option.id());
            assertSame(hooks.wing.api, new CoopEncounterTargetHolds().wingFor(loaded, option));
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeLegacyPairRow(Map<String, Object> data) {
        var index = (Map<String, List<Object>>)data.get("coop.encounterTargetHolds.v1");
        var row = index.get("npc");
        var raw = new LinkedHashMap<>(coop.net.CoopJson.parseObject((String)row.get(3)));
        var wings = (List<?>)raw.remove("wings");
        raw.put("wing", wings.get(0));
        var lost = (Map<String, List<?>>)raw.get("wingLosses");
        raw.put("wingLosses", lost.getOrDefault("wing", List.of()));
        row.set(3, coop.compat.CoopNexCommandLedger.json(raw));
    }

    @Test
    void sixOriginalOpponentsRestoreOnlyAfterIndependentSupportingLossesSettle() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String fourthId = "第四支舰队".repeat(100);
            String fifthId = "第五支舰队".repeat(100);
            var fourth = new Fleet(fourthId);
            var fifth = new Fleet(fifthId);
            var hooks = new HoldHooks(rig, Map.of(fourthId, fourth, fifthId, fifth));
            var main = hooks.target.members.get(0);
            var first = hooks.wing.members.get(0);
            var second = hooks.reinforcement.members.get(0);
            var third = hooks.reserve.members.get(0);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            hooks.wing.members.add(Fleet.member("wing-loss", 0.6f, 1f));
            hooks.reinforcement.members.add(Fleet.member("reinforcement-loss", 0.6f, 1f));
            String battle = preparePartialRound(rig);
            var opponentIds = Set.of("wing", "reinforcement", "reserve", fourthId, fifthId);
            rig.a.co.reportNativeWings(battle, opponentIds);
            rig.deliver(rig.a, rig.h);
            assertEquals(Set.of("npc", "wing", "reinforcement", "reserve", fourthId, fifthId),
                    CoopEncounterRounds.get(rig.saved, battle).targets());
            var hit = partialDamage();
            var firstHit = new CoopPursuitDamage(Set.of("wing-loss"), Map.of(first.getId(), new CoopPursuitDamage.Ship(301, 641)));
            var secondHit = new CoopPursuitDamage(Set.of("reinforcement-loss"), Map.of(second.getId(), new CoopPursuitDamage.Ship(310, 520)));
            String primaryState = CoopPursuitDamage.fingerprint(hit.survivors());
            var wings = List.of(
                    new CoopEncounterTargetHolds.PursuitWing("reserve", primaryState,
                            CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId))),
                    new CoopEncounterTargetHolds.PursuitWing(fourthId, primaryState,
                            CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(fourth.api, FleetMemberAPI::getId))),
                    new CoopEncounterTargetHolds.PursuitWing(fifthId, primaryState,
                            CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(fifth.api, FleetMemberAPI::getId))),
                    new CoopEncounterTargetHolds.PursuitWing("wing", primaryState, CoopPursuitDamage.fingerprint(firstHit.survivors())),
                    new CoopEncounterTargetHolds.PursuitWing("reinforcement", primaryState, CoopPursuitDamage.fingerprint(secondHit.survivors())));
            var group = new CoopPursuitPair(wings, hit.survivors().keySet(), hit, Map.of("wing", firstHit, "reinforcement", secondHit));
            assertEquals(group, CoopPursuitPair.parse(group.wire()));
            rig.a.co.reportTargetDefeat(battle, "npc", false, hit.lost());
            rig.a.co.reportWingCasualties(battle, "wing", firstHit.lost());
            rig.a.co.reportPursuitPair(battle, group);
            rig.deliver(rig.a, rig.h);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(battle);
            rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(2, hooks.target.members.size());
            assertEquals(2, hooks.wing.members.size());
            assertEquals(2, hooks.reinforcement.members.size());
            rig.a.co.reportWingCasualties(battle, "reinforcement", secondHit.lost());
            rig.deliver(rig.a, rig.h);
            assertEquals(List.of(main), hooks.target.members);
            assertEquals(List.of(first), hooks.wing.members);
            assertEquals(List.of(second), hooks.reinforcement.members);
            assertEquals(List.of(third), hooks.reserve.members);
            assertEquals(0.301f, first.getRepairTracker().getCR());
            assertEquals(0.520f, second.getStatus().getHullFraction());

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", CoopEncounterTargetHolds.groupFingerprint(wings)), option.id());
            for (String id : opponentIds) assertTrue(CoopEncounterTargetHolds.restored(loaded, id, null));
            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            var guest = new HashMap<String, Object>();
            CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", CoopEncounterTargetHolds.groupFingerprint(wings), wings);
            assertEquals(group.wings(), CoopRecoveryOnly.pursuitWings(guest, receipt, "npc"));
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
        }
    }

    @Test
    void liveNativeOppositionLocksHostileWingWithoutFreezingAnAlliedNpc() throws Exception {
        var previousSector = Global.getSector();
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var round = preparePartialRound(rig);
            var bridge = CoopDelegatedBattleCoordinatorTest.bridge(rig.a, rig.now);
            CoopDelegatedBattleCoordinatorTest.set(bridge, "localBattleId", round);
            var npcIds = (List<String>)CoopDelegatedBattleCoordinatorTest.get(bridge, "localBattleNpcFleetIds");
            var primary = mirroredNativeFleet("npc", hooks.target);
            var wing = mirroredNativeFleet("wing", hooks.wing);
            var ally = mirroredNativeFleet("reserve", hooks.reserve);
            var enemies = new ArrayList<>(List.of(primary, wing, ally));
            var nativeBattle = new BattleAPI[1];
            var player = api(CampaignFleetAPI.class, (method, args) -> method.equals("getBattle") ? nativeBattle[0] : null);
            nativeBattle[0] = api(BattleAPI.class, (method, args) -> switch (method) {
                case "getPlayerSide" -> List.of(player, ally);
                case "getNonPlayerSide" -> enemies;
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (method, args) -> method.equals("getPlayerFleet") ? player : null));
            var publish = CoopBattleBridge.class.getDeclaredMethod("publishOriginalNativeWing");
            publish.setAccessible(true);

            npcIds.addAll(List.of("npc", "wing", "reserve"));
            publish.invoke(bridge);
            rig.deliver(rig.a, rig.h);
            assertFalse(hooks.holds.blocked("wing"));
            assertFalse(hooks.holds.blocked("reserve"));

            enemies.remove(ally);
            npcIds.remove("reserve");
            publish.invoke(bridge);
            rig.deliver(rig.a, rig.h);
            assertTrue(hooks.holds.blocked("wing"));
            assertFalse(hooks.holds.blocked("reserve"));
            assertEquals(Set.of("npc", "wing"), CoopEncounterRounds.get(rig.saved, round).targets());
        } finally {
            Global.setSector(previousSector);
        }
    }

    private static CampaignFleetAPI mirroredNativeFleet(String id, Fleet fleet) {
        var memory = api(MemoryAPI.class, (method, args) -> switch (method) {
            case "contains" -> "$coopNpcFleetId".equals(args[0]);
            case "get" -> "$coopNpcFleetId".equals(args[0]) ? id : null;
            default -> null;
        });
        var data = api(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getNumMembers" -> fleet.members.size();
            case "getMembersListCopy" -> List.copyOf(fleet.members);
            default -> null;
        });
        return api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getMemoryWithoutUpdate" -> memory;
            case "getFleetData" -> data;
            default -> null;
        });
    }

    @Test
    void alliedNativeIdentityAndDamageMustStillMatchTheHostOriginalAfterReload() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            var battle = preparePartialRound(rig);
            rig.a.co.reportNativeWing(battle, "wing");
            rig.deliver(rig.a, rig.h);
            var damage = partialDamage();
            var witness = pairWitness(hooks);
            var allies = Map.of("reserve",
                    CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId)));
            var group = new CoopPursuitPair(witness.wings(), witness.primaryRoster(), damage, Map.of(), allies);
            assertEquals(group, CoopPursuitPair.parse(group.wire()));
            rig.a.co.reportTargetDefeat(battle, "npc", false, damage.lost());
            rig.a.co.reportPursuitPair(battle, group);
            rig.deliver(rig.a, rig.h);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(battle);
            rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var fingerprint = CoopEncounterTargetHolds.groupFingerprint(group.wings(), allies);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", fingerprint), option.id());
            assertFalse(hooks.holds.blocked("reserve"), "the original ally keeps advancing on the host");
            assertEquals(Set.of("npc", "wing"), CoopEncounterRounds.get(rig.saved, battle).targets());

            var stage = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            var guest = new HashMap<String, Object>();
            CoopRecoveryOnly.offerNativeGroup(guest, stage, "npc", fingerprint, group.wings(), allies);
            CoopRecoveryOnly.selectNativePursuit(guest, stage, "npc");
            assertEquals(stage, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(allies, CoopRecoveryOnly.pursuitAllies(guest, stage, "npc"));
            assertTrue(CoopRecoveryOnly.pursuitAllies(guest, stage, "wing").isEmpty());

            hooks.reserve.members.get(0).getStatus().setHullFraction(0.80f);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    @Test
    void aDamagedOriginalAllyCanResumeOnlyAfterItsSeparateOutcomeSettlesAndAllStateStillMatches() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            hooks.reserve.members.add(Fleet.member("lost-ally", 0.6f, 1f));
            var originalAlly = CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId);
            var survivingAlly = hooks.reserve.members.get(0);
            var after = new CoopNativeAllyLoss.Fleet(
                    Map.of(survivingAlly.getId(), new CoopNativeAllyLoss.Ship(0.43f, 0.75f, 5, 1)), 21, 2);
            var alliedOutcome = new CoopNativeAllyLoss.Outcome(after, Set.of("lost-ally"));
            String battle = preparePartialRound(rig);
            describeNativeOpponents(rig, battle, rig.a.id(), "npc");
            rig.a.co.reportNativeAlly(battle, "reserve", originalAlly.fingerprint());
            rig.deliver(rig.a, rig.h);
            var enemies = CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId);
            String primaryState = CoopPursuitDamage.fingerprint(enemies);
            var allies = Map.of("reserve", after.fingerprint());
            var proof = new CoopPursuitPair(List.of(), enemies.keySet(), null, Map.of(), allies, primaryState);
            rig.a.co.reportPursuitPair(battle, proof);
            rig.deliver(rig.a, rig.h);
            finishFixtureReturn(rig, battle);
            assertEquals(0, hooks.recoverablePairs, "a remote digest cannot authorize an allied state change");
            assertEquals(originalAlly, CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId));

            rig.a.co.reportNativeAllyOutcome(battle, "reserve", alliedOutcome);
            rig.deliver(rig.a, rig.h);
            assertEquals(after, CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId));
            assertEquals(List.of(survivingAlly), hooks.reserve.members);
            assertTrue(hooks.recoverablePairs > 0);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var fingerprint = CoopEncounterTargetHolds.groupFingerprint(List.of(), allies, primaryState);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", fingerprint), option.id());
            String nonce = "11111111-3333-4444-5555-666666666666";
            var query = new CoopNativeAllyPreparation.RestoredQuery(battle, option.id(), "npc", "reserve", nonce);
            assertEquals(after, CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(), query, now));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.b.id(), query, now));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, rig.h.session.sessionId(), rig.h.id(), rig.a.id(), query, now));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(),
                    new CoopNativeAllyPreparation.RestoredQuery(battle, nonce, "npc", "reserve", nonce), now));
            var guest = new HashMap<String, Object>();
            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", fingerprint, List.of(), allies, primaryState);
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(allies, CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc"));
            survivingAlly.getCrewComposition().setCrew(4);
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(), query, now));
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    @Test
    void aSingleOriginalOpponentCanRestoreWithItsUnchangedAllyAndExactEnemyLosses() {
        for (boolean partial : List.of(false, true)) {
            try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
                var hooks = new HoldHooks(rig);
                var survivor = hooks.target.members.get(0);
                var damage = partial ? partialDamage() : null;
                if (partial) hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
                String battle = preparePartialRound(rig);
                describeNativeOpponents(rig, battle, rig.c.id(), "npc,wing");
                describeNativeOpponents(rig, battle, rig.a.id(), "npc");
                var allies = Map.of("reserve", CoopPursuitDamage.fingerprint(
                        CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId)));
                var remaining = damage == null ? CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId) : damage.survivors();
                String state = CoopPursuitDamage.fingerprint(remaining);
                var witness = new CoopPursuitPair(List.of(), remaining.keySet(), damage, Map.of(), allies, state);
                assertEquals(witness, CoopPursuitPair.parse(witness.wire()));
                assertThrows(IllegalArgumentException.class,
                        () -> new CoopPursuitPair(List.of(), remaining.keySet(), damage, Map.of(), Map.of(), state));
                if (partial) rig.a.co.reportTargetDefeat(battle, "npc", false, damage.lost());
                rig.a.co.reportPursuitPair(battle, witness);
                rig.deliver(rig.a, rig.h);
                finishFixtureReturn(rig, battle);

                var loaded = sector(rig.saved);
                long now = rig.now.get() + 1;
                CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
                var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
                var combined = CoopEncounterTargetHolds.groupFingerprint(List.of(), allies, state);
                assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", combined), option.id());
                assertEquals(List.of(survivor), hooks.target.members);
                assertEquals(Set.of("npc"), CoopEncounterRounds.get(rig.saved, battle).targets());
                assertFalse(hooks.holds.blocked("reserve"));

                var guest = new HashMap<String, Object>();
                var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
                CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", combined, List.of(), allies, state);
                CoopRecoveryOnly.selectNativePursuit(guest, receipt, "npc");
                assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
                assertEquals(state, CoopRecoveryOnly.pursuitPrimaryState(guest, receipt, "npc"));
                assertEquals(allies, CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc"));
                hooks.reserve.members.get(0).getStatus().setHullFraction(0.75f);
                assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
            }
        }
    }

    @Test
    void aSettledOriginalAllyCanBeAbsentButCannotRespawnOrMoveElsewhereBeforePursuit() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var originalAlly = CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId);
            var after = new CoopNativeAllyLoss.Fleet(Map.of(), 2, 0);
            var total = new CoopNativeAllyLoss.Outcome(after, originalAlly.members().keySet());
            String battle = preparePartialRound(rig);
            describeNativeOpponents(rig, battle, rig.a.id(), "npc");
            rig.a.co.reportNativeAlly(battle, "reserve", originalAlly.fingerprint());
            rig.deliver(rig.a, rig.h);
            var enemies = CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId);
            String primaryState = CoopPursuitDamage.fingerprint(enemies);
            var allies = Map.of("reserve", CoopNativeAllyLoss.terminalFingerprint(after));
            var proof = new CoopPursuitPair(List.of(), enemies.keySet(), null, Map.of(), allies, primaryState);
            assertEquals(proof, CoopPursuitPair.parse(proof.wire()));
            rig.a.co.reportPursuitPair(battle, proof);
            rig.deliver(rig.a, rig.h);
            finishFixtureReturn(rig, battle);
            assertEquals(0, hooks.recoverablePairs, "an alleged absence cannot replace a native total loss");
            rig.a.co.reportNativeAllyOutcome(battle, "reserve", total);
            rig.deliver(rig.a, rig.h);
            assertTrue(hooks.reserve.despawning);
            assertTrue(hooks.reserve.members.isEmpty());

            long now = rig.now.get() + 1;
            var loaded = sector(rig.saved, List.of(hooks.target.location));
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var fingerprint = CoopEncounterTargetHolds.groupFingerprint(List.of(), allies, primaryState);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", fingerprint), option.id());
            var guest = new HashMap<String, Object>();
            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", fingerprint, List.of(), allies, primaryState);
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertTrue(CoopNativeAllyLoss.survivingAllyStates(CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc")).isEmpty());
            assertEquals(Set.of("reserve"), CoopNativeAllyLoss.terminalAllyIds(CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc")));
            var terminalQuery = new CoopNativeAllyPreparation.RestoredQuery(battle, option.id(), "npc", "reserve", "1".repeat(36));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(), terminalQuery, now));

            var replacement = new Fleet("reserve");
            var foreignLocation = api(LocationAPI.class, (method, args) -> method.equals("getFleets") ? List.of(replacement.api) : null);
            replacement.location = foreignLocation;
            var remarshalled = sector(rig.saved, List.of(hooks.target.location, foreignLocation));
            assertTrue(CoopEncounterTargetHolds.pursuits(remarshalled, "next", rig.h.id(), rig.a.id(), now).isEmpty());
            assertTrue(CoopEncounterTargetHolds.pursuits(sector(rig.saved), "next", rig.h.id(), rig.a.id(), now).isEmpty(),
                    "unreadable world never proves an original ally is gone");
        }
    }

    @Test
    void aReportedSecondOpponentCannotBeRemovedByASingletonPursuitReceipt() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String battle = preparePartialRound(rig);
            describeNativeOpponents(rig, battle, rig.a.id(), "npc,wing");
            var allies = Map.of("reserve", CoopPursuitDamage.fingerprint(
                    CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId)));
            var remaining = CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId);
            var witness = new CoopPursuitPair(List.of(), remaining.keySet(), null, Map.of(), allies,
                    CoopPursuitDamage.fingerprint(remaining));
            rig.a.co.reportPursuitPair(battle, witness);
            rig.deliver(rig.a, rig.h);
            finishFixtureReturn(rig, battle);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    private static void describeNativeOpponents(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle,
                                                String reporter, String opponents) {
        var begin = CoopMessages.battleBegin(rig.h.session.sessionId(), rig.a.net.nextSeq(), rig.now.get(),
                battle, reporter, "location", "enemy", opponents, CoopMessages.BattleKind.PLAYER).withSenderId(reporter);
        rig.h.co.presence(begin);
    }

    private static void finishFixtureReturn(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle) {
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(battle);
        rig.action(battle, rig.b, CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    }

    private static String prepareDamagedPair(CoopDelegatedBattleCoordinatorTest.Rig rig, HoldHooks hooks) {
        hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
        String round = preparePartialRound(rig);
        rig.a.co.reportNativeWing(round, "wing");
        var original = rig.a.net.wire.get(0).m();
        rig.h.co.handle(new CoopMessages.Message(original.type(), original.sessionId(), original.seq(),
                original.sentAtMillis(), original.payloadJson(), rig.c.id()));
        assertFalse(hooks.holds.blocked("wing"));
        rig.deliver(rig.a, rig.h);
        assertTrue(hooks.holds.blocked("wing"));
        rig.a.co.reportTargetDefeat(round, "npc", false, Set.of("ship-destroyed"));
        var pair = pairWitness(hooks);
        assertEquals(pair, CoopPursuitPair.parse(pair.wire()));
        rig.a.co.reportPursuitPair(round, pair);
        rig.deliver(rig.a, rig.h);
        assertEquals(2, hooks.target.members.size());
        rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(round);
        rig.action(round,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        return round;
    }

    private static CoopPursuitPair pairWitness(HoldHooks hooks) {
        var damage = partialDamage();
        var wing = new CoopEncounterTargetHolds.PursuitWing("wing", CoopPursuitDamage.fingerprint(damage.survivors()),
                CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(hooks.wing.api, FleetMemberAPI::getId)));
        return new CoopPursuitPair(wing, damage.survivors().keySet(), damage);
    }

    private static CoopMessages.Message result(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle) {
        return CoopMessages.battleResult(rig.h.session.sessionId(), 1, 1, battle, rig.a.id(), "WIN", 4, "")
                .withSenderId(rig.a.id());
    }

    private static void finishTacticalReturn(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle) {
        rig.active(battle);
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(battle);
        rig.action(battle, rig.b, CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    }

    private static SectorAPI sector(Map<String, Object> save) {
        return sector(save, null);
    }

    private static SectorAPI sector(Map<String, Object> save, List<LocationAPI> locations) {
        return api(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getAllLocations" -> locations;
            default -> null;
        });
    }

    private static final class HoldHooks extends CoopDelegatedBattleCoordinatorTest.End {
        final CoopDelegatedBattleCoordinatorTest.Rig rig;
        final CoopEncounterTargetHolds holds = new CoopEncounterTargetHolds();
        final SectorAPI sector;
        final Fleet target = new Fleet("npc");
        final Fleet wing = new Fleet("wing");
        final Fleet reinforcement = new Fleet("reinforcement");
        final Fleet reserve = new Fleet("reserve");
        final Map<String, Fleet> fleets = new LinkedHashMap<>();
        CoopNativeAllyLoss.Fleet registeredAlly;
        final CoopNativeAllyLoss.TerminalDespawn terminalAlly = new CoopNativeAllyLoss.TerminalDespawn();
        int recoverablePairs;

        HoldHooks(CoopDelegatedBattleCoordinatorTest.Rig rig) {
            this(rig, Map.of());
        }

        HoldHooks(CoopDelegatedBattleCoordinatorTest.Rig rig, Map<String, Fleet> extra) {
            this.rig = rig;
            fleets.putAll(Map.of("npc", target, "wing", wing, "reinforcement", reinforcement, "reserve", reserve));
            fleets.putAll(extra);
            var sharedLocation = api(LocationAPI.class, (method, args) -> {
                if (method.equals("getFleets")) return fleets.values().stream().map(fleet -> fleet.registered).toList();
                var fleet = method.equals("getEntityById") ? fleets.get(args[0]) : null;
                return fleet == null ? null : fleet.registered;
            });
            sector = sector(rig.saved, List.of(sharedLocation));
            for (var fleet : fleets.values()) fleet.location = sharedLocation;
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net, rig.h.session, rig.now::get, this);
        }

        @Override public boolean holdTarget(String encounter, String id) {
            return holds.hold(sector, encounter, id, target.api);
        }

        @Override public boolean holdPursuitWings(CoopDelegatedBattleCoordinator.Binding binding,
                                                 String encounter, Set<String> secondary) {
            var group = new LinkedHashMap<String, CampaignFleetAPI>();
            for (String id : secondary) {
                var fleet = fleets.get(id);
                if (fleet == null) return false;
                group.put(id, fleet.api);
            }
            return holds.holdSupportingFleets(sector, encounter, group);
        }

        @Override public boolean attachActivePursuitWings(CoopDelegatedBattleCoordinator.Binding binding, Set<String> secondary) {
            return CoopEncounterRounds.includePursuitWings(rig.saved, binding.battleId(), binding.authority(),
                    binding.target(), secondary);
        }

        @Override public boolean holdPursuitWing(CoopDelegatedBattleCoordinator.Binding binding,
                                                String encounter, String secondary) {
            return secondary.equals("wing") && holds.hold(sector, encounter, secondary, wing.api);
        }

        @Override public boolean attachActivePursuitWing(CoopDelegatedBattleCoordinator.Binding binding, String secondary) {
            return CoopEncounterRounds.includePursuitWing(rig.saved, binding.battleId(), binding.authority(),
                    binding.target(), secondary);
        }

        @Override public void roundPursuitWingCasualties(CoopDelegatedBattleCoordinator.Binding binding, String secondary,
                                                        Set<String> members) {
            CoopEncounterRounds.confirmCasualties(rig.saved, binding.battleId(), binding.authority(),
                    secondary, rig.now.get(), members);
        }

        @Override public void roundPursuitWingSettlement(CoopDelegatedBattleCoordinator.Binding binding, String secondary) {
            CoopEncounterRounds.settleCasualtyReturn(rig.saved, binding.battleId(), binding.authority(), secondary);
        }

        @Override public boolean recoverablePair(CoopDelegatedBattleCoordinator.Binding binding,
                                                 String encounter, CoopPursuitPair pair, long expires) {
            recoverablePairs++;
            return holds.rememberPair(encounter, binding.target(), binding.battleId(),
                    rig.h.session.sessionId(), rig.h.id(), binding.authority(), pair, rig.now.get(), expires);
        }

        @Override public boolean holdNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id, String baseline) {
            if (!"reserve".equals(id)) return false;
            var original = CoopNativeAllyLoss.read(reserve.api, FleetMemberAPI::getId);
            if (!original.fingerprint().equals(baseline)) return false;
            registeredAlly = original;
            return true;
        }

        @Override public boolean applyNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id,
                                                 CoopNativeAllyLoss.Outcome outcome) {
            if (!"reserve".equals(id) || registeredAlly == null) return false;
            return outcome.destroyed() ? terminalAlly.apply(reserve.api, registeredAlly, outcome)
                    : CoopNativeAllyLoss.reconcile(reserve.api, registeredAlly, outcome);
        }

        @Override public void releaseTargets(String encounter) { holds.release(encounter); }
        @Override public void abandonSavedSurvivor(String encounter) { holds.forgetSurvivor(encounter); }
        @Override public void recoverableSurvivor(CoopDelegatedBattleCoordinator.Binding binding,String encounter,Set<String> roster,long expires){
            holds.rememberSurvivor(encounter,binding.target(),binding.battleId(),rig.h.session.sessionId(),rig.h.id(),
                    binding.authority(),roster,rig.now.get(),expires);
        }
        @Override public void roundTargetCasualties(CoopDelegatedBattleCoordinator.Binding binding, Set<String> members) {
            CoopEncounterRounds.confirmCasualties(rig.saved, binding.battleId(), binding.authority(),
                    binding.target(), rig.now.get(), members);
        }
        @Override public void roundSettlementReady(CoopDelegatedBattleCoordinator.Binding binding) {
            CoopEncounterRounds.settleCasualtyReturn(rig.saved, binding.battleId(), binding.authority(), binding.target());
        }
        @Override public boolean recoverablePartialSurvivor(CoopDelegatedBattleCoordinator.Binding binding,
                                                          String encounter, CoopPursuitDamage damage, long expires) {
            return holds.rememberPartialSurvivor(encounter, binding.target(), binding.battleId(),
                    rig.h.session.sessionId(), rig.h.id(), binding.authority(), damage, rig.now.get(), expires);
        }
        @Override public long reconnectGraceMillis() { return 5_000; }
    }

    private static final class Fleet {
        Boolean ai;
        Boolean noDespawn = false;
        boolean alive = true;
        boolean despawning;
        boolean scripted;
        int shields;
        int writes;
        int crew = 30;
        int marines = 5;
        final CampaignFleetAPI api;
        CampaignFleetAPI registered;
        LocationAPI location;
        final List<FleetMemberAPI> members = new ArrayList<>(List.of(member("survived-member", 0.7f, 1f)));

        Fleet(String id) {
            location=api(LocationAPI.class,(method,args)->method.equals("getEntityById")&&id.equals(args[0])?registered:null);
            var roster=api(FleetDataAPI.class,(method,args)->switch (method) {
                case "getMembersListCopy" -> List.copyOf(members);
                case "removeFleetMember" -> { members.remove(args[0]); yield null; }
                default -> null;
            });
            var memory = api(MemoryAPI.class, (method, args) -> method.equals("contains") && scripted
                    && args[0].equals(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN));
            var cargo = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> crew;
                case "getMarines" -> marines;
                case "removeItems" -> { crew -= ((Float)args[2]).intValue(); yield true; }
                case "removeMarines" -> { marines -= (Integer)args[0]; yield null; }
                default -> null;
            });
            api = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> memory;
                case "getId" -> id;
                case "getName" -> id;
                case "getContainingLocation" -> location;
                case "getFleetData" -> roster;
                case "getCargo" -> cargo;
                case "removeFleetMemberWithDestructionFlash" -> { members.remove(args[0]); yield null; }
                case "isAlive" -> alive;
                case "isDespawning" -> despawning;
                case "despawn" -> { despawning = true; yield null; }
                case "isDoNotAdvanceAI" -> ai;
                case "isNoAutoDespawn" -> noDespawn;
                case "setDoNotAdvanceAI" -> { ai = (Boolean) args[0]; writes++; yield null; }
                case "setNoAutoDespawn" -> { noDespawn = (Boolean) args[0]; writes++; yield null; }
                case "setNoEngaging" -> { shields++; yield null; }
                default -> null;
            });
            registered=api;
        }

        private static FleetMemberAPI member(String id, float initialCR, float initialHull) {
            var cr = new java.util.concurrent.atomic.AtomicReference<>(initialCR);
            var hull = new java.util.concurrent.atomic.AtomicReference<>(initialHull);
            var personnel = new float[]{10f, 2f};
            var tracker = api(RepairTrackerAPI.class, (method, args) -> switch (method) {
                case "getCR" -> cr.get();
                case "setCR" -> { cr.set((Float) args[0]); yield null; }
                default -> null;
            });
            var status = api(FleetMemberStatusAPI.class, (method, args) -> switch (method) {
                case "getHullFraction" -> hull.get();
                case "setHullFraction" -> { hull.set((Float) args[0]); yield null; }
                default -> null;
            });
            var crew = api(CrewCompositionAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> personnel[0];
                case "setCrew" -> { personnel[0] = (Float)args[0]; yield null; }
                case "getMarines" -> personnel[1];
                case "setMarines" -> { personnel[1] = (Float)args[0]; yield null; }
                default -> null;
            });
            return api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getRepairTracker" -> tracker;
                case "getStatus" -> status;
                case "getCrewComposition" -> crew;
                default -> null;
            });
        }
    }
}

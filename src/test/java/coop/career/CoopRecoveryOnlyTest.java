package coop.career;

import coop.seed.CoopSeedSync;
import coop.combat.CoopBattleIdentity;
import coop.combat.CoopEncounterTargetHolds;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopRecoveryOnlyTest {
    @Test
    void witnessedButUnselectedNativeTargetRemainsActionableForOnlyItsOriginalCaptain() {
        String old=CoopBattleIdentity.createId("old-room","A",1);
        var stage=new CoopRecoveryOnly.Stage("old-room","host","A",old);
        Map<String,Object> save=new LinkedHashMap<>(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign"));
        CoopRecoveryOnly.remember(save,stage,old,List.of());
        CoopRecoveryOnly.offerNativePursuit(save,stage,"fleeing");
        CoopRecoveryOnly.offerNativePursuit(save,stage,"another");
        var restored=new LinkedHashMap<>(save);
        String proof=CoopEncounterTargetHolds.pursuitId(old,"fleeing");
        assertEquals(stage,CoopRecoveryOnly.restoredPursuit(restored,"new-room","host","A",proof,"fleeing"));
        assertNull(CoopRecoveryOnly.restoredPursuit(restored,"new-room","host","B",proof,"fleeing"));
        assertNull(CoopRecoveryOnly.restoredPursuit(restored,"new-room","host","A",proof,"another"));
        assertTrue(CoopRecoveryOnly.previousFollowups(restored,"new-room","host","A").get(0).selected().isEmpty());
    }

    @Test
    void anOriginalAuthoritySelectionOnlyClosesForItsVerifiedSuccessorAndTarget() {
        String old = CoopBattleIdentity.createId("old-room", "A", 1);
        String child = CoopBattleIdentity.createId("old-room", "A", 2);
        var stage = new CoopRecoveryOnly.Stage("old-room", "host", "A", old);
        Map<String,Object> save = new LinkedHashMap<>(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"c"));
        CoopRecoveryOnly.remember(save,stage,old,List.of());
        CoopRecoveryOnly.selectNativePursuit(save,stage,"original-survivor");
        CoopRecoveryOnly.selectNativePursuit(save,stage,"substitute");
        var reloaded = new LinkedHashMap<>(save);

        CoopRecoveryOnly.committedNativePursuit(reloaded,stage,"substitute",child);
        CoopRecoveryOnly.committedNativePursuit(reloaded,stage,"original-survivor",old);
        CoopRecoveryOnly.committedNativePursuit(reloaded,stage,"original-survivor",CoopBattleIdentity.createId("another-room","A",3));
        var record = CoopRecoveryOnly.previousFollowups(reloaded,"next-room","host","A").get(0);
        assertEquals("original-survivor",record.pursuitTarget());
        assertEquals("PURSUE",record.selected());
        assertEquals(old,record.round());
        assertTrue(CoopRecoveryOnly.previousFollowups(reloaded,"next-room","host","B").isEmpty());

        CoopRecoveryOnly.committedNativePursuit(reloaded,stage,"original-survivor",child);
        assertTrue(CoopRecoveryOnly.previousFollowups(reloaded,"next-room","host","A").isEmpty());
    }

    @Test
    void saveCopyOffersOnlyTheSameCampaignHostAndInitiatorAReadOnlyFallback() {
        var stage = new CoopRecoveryOnly.Stage("original-room", "host", "A", "native-stage");
        Map<String, Object> original = new LinkedHashMap<>();
        original.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign");
        CoopRecoveryOnly.remember(original, stage);
        Map<String, Object> reloaded = new LinkedHashMap<>(original);

        assertNull(CoopRecoveryOnly.previous(reloaded, "original-room", "host", "A"));
        assertNull(CoopRecoveryOnly.previous(reloaded, "new-room", "new-host", "A"));
        assertNull(CoopRecoveryOnly.previous(reloaded, "new-room", "host", "B"));
        assertNull(CoopRecoveryOnly.previous(reloaded, "new-room", "host", "C"));
        reloaded.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "new-campaign");
        assertNull(CoopRecoveryOnly.previous(reloaded, "new-room", "host", "A"));
        reloaded.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign");
        assertEquals(stage, CoopRecoveryOnly.previous(reloaded, "new-room", "host", "A"));
        assertEquals(original, reloaded);

        CoopRecoveryOnly.finish(reloaded, stage);
        assertNull(CoopRecoveryOnly.previous(reloaded, "new-room", "host", "A"));
        assertEquals(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign"), reloaded);
    }

    @Test
    void olderSelectedAndUndecidedOffersSurviveSeparatelyAndRetainTheOriginalRound() {
        var first = new CoopRecoveryOnly.Stage("first-room", "host", "A", "first-menu");
        var another = new CoopRecoveryOnly.Stage("second-room", "host", "A", "second-menu");
        Map<String, Object> save = new LinkedHashMap<>(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign"));
        CoopRecoveryOnly.remember(save, first, "round-one", List.of("PURSUE", "LET_THEM_GO"));
        CoopRecoveryOnly.select(save, first, "RECOVERY_SELECT");
        CoopRecoveryOnly.select(save, first, "LET_THEM_GO");
        CoopRecoveryOnly.select(save, first, "PURSUE");
        CoopRecoveryOnly.remember(save, another, "round-two", List.of("CONTINUE_LEAVE"));
        Map<String, Object> reloaded = new LinkedHashMap<>(save);

        var records = CoopRecoveryOnly.previousFollowups(reloaded, "next-room", "host", "A");
        assertEquals(2, records.size());
        assertEquals("LET_THEM_GO", records.get(0).selected());
        assertEquals("round-one", records.get(0).round());
        assertEquals("", records.get(1).selected());
        assertEquals(List.of("CONTINUE_LEAVE"), records.get(1).offered());
        assertEquals(save, reloaded, "viewing the recovery list cannot close a choice");
        CoopRecoveryOnly.finish(reloaded, first);
        assertEquals(List.of(records.get(1)), CoopRecoveryOnly.previousFollowups(reloaded, "next-room", "host", "A"));
        assertTrue(CoopRecoveryOnly.previousFollowups(reloaded, "next-room", "host", "B").isEmpty());
    }

    @Test
    void exactCloseOnlyRemovesItsOwnStageAndBadSaveDataGrantsNothing() {
        var old = new CoopRecoveryOnly.Stage("room", "host", "A", "first");
        var fresh = new CoopRecoveryOnly.Stage("room", "host", "A", "pursuit");
        Map<String, Object> save = new LinkedHashMap<>();
        CoopRecoveryOnly.remember(save, old);
        CoopRecoveryOnly.remember(save, fresh);
        CoopRecoveryOnly.finish(save, old);
        assertEquals(fresh, CoopRecoveryOnly.previous(save, "new-room", "host", "A"));
        CoopRecoveryOnly.remember(save, new CoopRecoveryOnly.Stage("room", "A", "A", "invalid"));
        assertEquals(fresh, CoopRecoveryOnly.previous(save, "new-room", "host", "A"));

        save.replaceAll((key, value) -> "{malformed");
        assertNull(CoopRecoveryOnly.previous(save, "new-room", "host", "A"));
    }
}

package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.NativePresentationSlotProbe.*;

/** Real presentation calls: callback-scoped reuse is opt-in; legacy mutable topology stays live. */
class CoopCombatNativePresentationSlotLookupTest {
    @Test void denseProjectileAndWeaponLookupShareOneDeclaredFrameSample() {
        var oldHull=new Hull("dense",32);var newHull=new Hull("dense",32);
        try(var legacy=new Rig(Mode.STABLE_LEGACY,oldHull);var current=new Rig(Mode.FRAME,newHull)) {
            assertTrue(current.frameContractAvailable);
            legacy.offer(1,96,true);current.offer(1,96,true);
            legacy.advance(1033);current.advance(1033);
            assertEquals(legacy.outputs,current.outputs,"every spawn, source slot, pose and muzzle must match");
            assertEquals(96,current.spawnCount);assertEquals(96,current.muzzleCount);
            assertEquals(1,oldHull.nativeReads);assertEquals(1,newHull.nativeReads,"do not weaken the existing native roster memo");
            assertEquals(97,legacy.samplerCalls);assertEquals(1,current.samplerCalls);
            assertEquals(3136,oldHull.topologyGets);assertEquals(64,newHull.topologyGets);
        }
    }
    @Test void noRelevantActivityNeverSamplesOrCopiesTheNativeRoster() {
        var h=new Hull("idle",32);try(var rig=new Rig(Mode.FRAME,h)) {
            rig.offer(1,0,false);rig.advance(1033);rig.advance(1049);
            assertEquals(0,rig.samplerCalls);assertEquals(0,h.nativeReads);assertEquals(0,h.topologyGets);
        }
    }
    @Test void defaultAndLegacySamplersObserveSpawnCallbackRemovalImmediately() {
        for(var mode:List.of(Mode.DEFAULT,Mode.LEGACY)) {
            var h=new Hull("live",2);try(var rig=new Rig(mode,h)) {
                rig.onSpawn=n->{if(n==1)h.guns.remove(1);};
                rig.offer(1,2,false);rig.advance(1033);
                assertEquals(1,rig.spawnCount,mode+" must not use the first projectile's stale topology");assertEquals(2,h.nativeReads);
            }
        }
    }
    @Test void defaultAndLegacySamplersObserveMuzzleCallbackReplacementImmediately() {
        for(var mode:List.of(Mode.DEFAULT,Mode.LEGACY)) {
            var h=new Hull("live",2);var replacement=new Gun("slot1","weapon-slot1");
            try(var rig=new Rig(mode,h)) {
                rig.onMuzzle=()->h.guns.set(1,replacement);
                rig.offer(1,2,false);rig.advance(1033);
                assertEquals(2,rig.spawnCount);assertSame(replacement.api,rig.spawnedWith.get(1),mode.toString());
            }
        }
    }
    @Test void optedInSnapshotRefreshesReplacementRemovalAndAdditionOnNextAdvanceWithoutANewTick() {
        var h=new Hull("frame",2);for(var g:h.guns)g.beam=true;
        var original=h.guns.get(0);var removed=h.guns.get(1);
        try(var rig=new Rig(Mode.FRAME,h)) {
            rig.offer(1,0,true);rig.advance(1033);int originalWrites=original.writes,removedWrites=removed.writes;
            assertTrue(originalWrites>0);assertTrue(removedWrites>0);
            var replacement=new Gun("slot0","weapon-slot0");replacement.beam=true;
            h.guns.clear();h.guns.add(replacement);rig.advance(1049);
            assertTrue(replacement.writes>0);assertEquals(originalWrites,original.writes);assertEquals(removedWrites,removed.writes);
            var added=new Gun("slot1","weapon-slot1");added.beam=true;h.guns.add(added);rig.advance(1065);
            assertTrue(added.writes>0,"the retained authority state sees a new native slot next callback");
            int replacementWrites=replacement.writes,addedWrites=added.writes;
            h.guns.clear();rig.advance(1081);
            assertEquals(replacementWrites,replacement.writes);assertEquals(addedWrites,added.writes);
        }
    }
    @Test void sameRemoteIdentityWithANewSourceObjectDoesNotReuseTheOldSourcesMap() {
        var first=new Hull("same-id",2);var replacement=new Hull("same-id",2);
        try(var rig=new Rig(Mode.FRAME,first)) {
            rig.names.put(replacement.ship,replacement.id);
            rig.onSpawn=n->{if(n==1)rig.hulls.put(first.id,replacement);};
            rig.offer(1,2,true);rig.advance(1033);
            assertEquals(2,rig.spawnCount);assertSame(first.guns.get(0).api,rig.spawnedWith.get(0));
            assertSame(replacement.guns.get(1).api,rig.spawnedWith.get(1));
            assertEquals(1,first.nativeReads);assertEquals(1,replacement.nativeReads);
        }
    }
    @Test void throwingSamplerDoesNotCacheFailureAndSwitchingToLegacyClearsOptIn() {
        var h=new Hull("retry",2);h.failReads=1;
        try(var rig=new Rig(Mode.FRAME,h)) {
            rig.offer(1,2,true);rig.advance(1033);
            assertEquals(1,rig.spawnCount);assertEquals(2,h.nativeReads,"the second projectile retries the failed sample");
            rig.presentation.setWeaponRosterSampler(ship->ship.getAllWeapons());
            rig.onSpawn=n->{if(n==2)h.guns.remove(1);};
            rig.offer(2,2,false);rig.advance(1066);
            assertEquals(2,rig.spawnCount,"legacy sampler must again observe within-callback removal");
        }
    }
    @Test void optedInFrameDoesNotRetainItsLookupAfterExceptionalAdvance() {
        var h=new Hull("exception",2);try(var rig=new Rig(Mode.FRAME,h)) {
            // With no projectile try/catch the weapon lookup exposes this native failure.
            h.failReads=1;rig.offer(1,0,true);
            assertThrows(IllegalStateException.class,()->rig.advance(1033));
            var replacement=new Gun("slot0","weapon-slot0");replacement.beam=true;h.guns.set(0,replacement);
            rig.advance(1049);assertTrue(replacement.writes>0);assertEquals(2,h.nativeReads);
        }
    }
    @Test void nullEntriesAndTemporarilyMissingRostersKeepTheExistingSlotSemantics() {
        var h=new Hull("nullable",2);h.guns.add(null);
        try(var rig=new Rig(Mode.FRAME,h)) {
            h.nullRoster=true;rig.offer(1,2,true);rig.advance(1033);assertEquals(0,rig.spawnCount);
            h.nullRoster=false;rig.advance(1049);assertEquals(2,rig.spawnCount);
            assertEquals(2,h.nativeReads,"new callback resamples an empty prior topology");
        }
    }
}

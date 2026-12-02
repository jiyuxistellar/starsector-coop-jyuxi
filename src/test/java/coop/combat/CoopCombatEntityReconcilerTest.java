package coop.combat;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatEntityReconcilerTest {
    static CoopCombatAuthorityFrame.EntityState ship(String id) {
        return new CoopCombatAuthorityFrame.EntityState(id,"",CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.HOSTILE,"wolf","Wolf",1,2,3,4,90,0,1,0,0,true);
    }
    static CoopCombatAuthorityFrame frame(long tick,List<CoopCombatAuthorityFrame.EntityState> ships,
                                         List<CoopCombatAuthorityFrame.Removal> removals) {
        return new CoopCombatAuthorityFrame("s","b","host",tick,tick*100,ships,List.of(),List.of(),List.of(),removals);
    }
    static class Port implements CoopCombatEntityReconciler.Port<String> {
        Set<String> present=new HashSet<>(); int spawns,applied,removed,failSpawns,failApplies,failRemoves;
        boolean delayedRemoval;
        public String find(CoopCombatAuthorityFrame.EntityState state) { return present.contains(state.entityId())?state.entityId():null; }
        public String findRemoved(String id) { return present.contains(id)?id:null; }
        public String spawn(CoopCombatAuthorityFrame.EntityState state,CoopCombatAuthorityFrame frame) {
            spawns++; if(failSpawns-->0) throw new IllegalStateException("injected spawn failure");
            present.add(state.entityId()); return state.entityId();
        }
        public boolean present(String id) { return present.contains(id); }
        public void apply(String id,CoopCombatAuthorityFrame.EntityState state,CoopCombatAuthorityFrame frame) {
            if(failApplies-->0) throw new IllegalStateException("injected API failure"); applied++;
        }
        public void remove(String id,boolean destroyed) {
            removed++; if(failRemoves-->0) throw new IllegalStateException("injected removal failure");
            if(!delayedRemoval)present.remove(id);
        }
    }
    @Test void failedCreationRetriesWithBackoffAndDoesNotDuplicateSuccessfulSpawn() {
        Port port=new Port(); port.failSpawns=2;
        var replica=new CoopCombatEntityReconciler<>(port,r->fail("no deletion expected"));
        replica.offer(frame(1,List.of(ship("a")),List.of()));
        replica.advance(0); replica.advance(249); assertEquals(1,port.spawns);
        replica.advance(250); replica.advance(749); assertEquals(2,port.spawns);
        replica.advance(750); replica.advance(1000); assertEquals(3,port.spawns);
        assertEquals(1,replica.mappedCount()); assertEquals(0,replica.pendingRetryCount());
    }
    @Test void applyingFailureRetainsObjectAndRetryDoesNotRespawn() {
        Port port=new Port(); port.failApplies=1; var replica=new CoopCombatEntityReconciler<>(port,r->{});
        replica.offer(frame(1,List.of(ship("a")),List.of())); replica.advance(0); replica.advance(10);
        assertEquals(1,port.spawns); assertEquals(0,port.applied);
        replica.advance(250); assertEquals(1,port.spawns); assertEquals(1,port.applied);
    }
    @Test void absenceFromPartialSnapshotDoesNotDestroyShips() {
        Port port=new Port(); var replica=new CoopCombatEntityReconciler<>(port,r->fail());
        replica.offer(frame(1,List.of(ship("a")),List.of()));replica.advance(0);
        replica.offer(frame(2,List.of(),List.of()));replica.advance(100);
        assertTrue(port.present.contains("a"));assertEquals(0,port.removed);
    }
    @Test void destructionIsAcknowledgedOnlyAfterRemovalIsObservedAndCannotResurrect() {
        Port port=new Port(); port.delayedRemoval=true;
        List<CoopCombatAuthorityFrame.Removal> acks=new ArrayList<>();
        var replica=new CoopCombatEntityReconciler<>(port,acks::add);
        replica.offer(frame(1,List.of(ship("a")),List.of()));replica.advance(0);
        var removal=new CoopCombatAuthorityFrame.Removal("a",2,true);
        replica.offer(frame(2,List.of(),List.of(removal)));replica.advance(100);
        assertTrue(acks.isEmpty());
        port.present.clear(); replica.advance(200); assertEquals(List.of(removal),acks);
        replica.advance(300); assertEquals(1,acks.size());
        replica.offer(frame(3,List.of(ship("a")),List.of())); replica.advance(1500);
        assertEquals(1,port.spawns); assertEquals(1,acks.size(),"stop ACK traffic when host stops repeating the tombstone");
        assertFalse(replica.offer(frame(1,List.of(ship("a")),List.of())));
    }
    @Test void removalFailureDoesNotProduceAnAck() {
        Port port=new Port(); port.present.add("native");port.failRemoves=1;
        List<CoopCombatAuthorityFrame.Removal> acks=new ArrayList<>();
        var replica=new CoopCombatEntityReconciler<>(port,acks::add);
        replica.offer(frame(2,List.of(),List.of(new CoopCombatAuthorityFrame.Removal("native",2,true))));
        replica.advance(0);assertTrue(acks.isEmpty());assertTrue(port.present.contains("native"));
        replica.advance(100);assertEquals(1,acks.size());assertFalse(port.present.contains("native"));
    }
    @Test void engineLostObjectIsRebuiltWhileAnExplicitlyRemovedObjectIsNot() {
        Port port=new Port();var replica=new CoopCombatEntityReconciler<>(port,r->{});
        replica.offer(frame(1,List.of(ship("a")),List.of()));replica.advance(0);port.present.clear();
        replica.advance(100);assertEquals(2,port.spawns);
        replica.offer(frame(2,List.of(),List.of(new CoopCombatAuthorityFrame.Removal("a",2,false))));
        replica.advance(200);assertEquals(0,replica.mappedCount());
    }
    @Test void spawnWorkIsBoundedPerFrame() {
        Port port=new Port();var replica=new CoopCombatEntityReconciler<>(port,r->{});
        List<CoopCombatAuthorityFrame.EntityState> ships=new ArrayList<>();for(int i=0;i<20;i++)ships.add(ship("s"+i));
        replica.offer(frame(1,ships,List.of()));replica.advance(0);assertEquals(4,port.spawns);
        replica.advance(16);assertEquals(8,port.spawns);
    }
    @Test void identityChangeOrOlderTickDoesNotReplaceCurrentBattle() {
        Port port=new Port();var replica=new CoopCombatEntityReconciler<>(port,r->{});
        assertTrue(replica.offer(frame(7,List.of(ship("a")),List.of())));
        assertFalse(replica.offer(new CoopCombatAuthorityFrame("other","b","host",8,800,List.of(),List.of(),List.of())));
        assertFalse(replica.offer(frame(7,List.of(),List.of())));
        assertFalse(replica.offer(frame(6,List.of(),List.of())));
    }
}

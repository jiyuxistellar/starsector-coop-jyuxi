package coop.career;
import coop.save.CoopGuestSnapshotStore;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** OBS05. Synthetic stock; logged decimals are differential inputs, not a theory of consumption. */
class CoopSupplyBranch52Test {
    @ParameterizedTest @ValueSource(floats={.07200012f,.296000223f,.082812334f})
    void fractionalSupplyAcrossTwoImageGenerations(float delta)throws Exception{
        var f=new DebrisHostJournalTest();
        CoopGuestSnapshotStore.clear();
        try{
            f.setUp();
            float initial=12.75f,after=initial-delta;
            f.a.hold.goods.put("supplies",initial);
            var start=f.a.capture(120);assertTrue(CoopGuestSnapshotStore.rememberComplete(f.host,start));
            f.coldRead();
            var owner=f.new Guest("A",false);owner.restore(f.archived("A"));
            assertEquals(initial,owner.hold.goods.get("supplies"));
            var fork=f.new Guest("A",false);fork.restore(f.archived("A"));
            owner.hold.goods.put("supplies",after);
            var current=owner.capture(140);assertTrue(CoopGuestSnapshotStore.rememberComplete(f.host,current));
            fork.hold.goods.put("supplies",Math.nextDown(after));var other=fork.capture(150);
            assertEquals("cargoRevision",CoopGuestSnapshotStore.saveConflict(f.host,other));
            assertEquals("cargoRevision",CoopGuestSnapshotStore.saveConflict(f.host,start));
            f.coldRead();
            var again=f.new Guest("A",false);again.restore(f.archived("A"));
            assertEquals(Float.floatToIntBits(after),Float.floatToIntBits(again.hold.goods.get("supplies")));
            assertFalse(f.b.hold.goods.containsKey("supplies"));
            assertTrue(CoopGuestSnapshotStore.admitsSave(f.host,again.capture(200)));
            System.out.println("OBS05 input="+delta+" raw="+after+" restored="+again.hold.goods.get("supplies")+" oneUlpFork=rejected");
        }finally{f.cleanUp();CoopGuestSnapshotStore.clear();}
    }
}

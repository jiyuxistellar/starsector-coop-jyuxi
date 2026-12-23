package coop.net;

import coop.save.CoopGuestSnapshot;
import coop.session.CoopPeerReconnectGraceRegistry;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaveFailureTest {
    private static final String KEY=CoopRoomSaveCut.KEY;
    @TempDir Path root;
    static class Source implements CoopRoomSaveCut.Source {
        final CoopPeerReconnectGraceRegistry grace=new CoopPeerReconnectGraceRegistry(60000);
        int expired,reads;
        Runnable onRead=()->{};
        String verdict="WAIT";
        Source() {grace.begin("A","room","lease",0,7);}
        public void expire(long now){if (!grace.expire(now).isEmpty()){expired++;verdict="EXPIRED";}}
        public String state(long now){if (++reads==1)onRead.run();return verdict;}
        public boolean localSceneRequired(){return false;}
    }
    @Test void rejectMixedGenerationsAndRetryFromLastPublishedFile() throws Exception {
        String rep="coop.personalReputation.v1.A",market="coop.marketGovernment.v1",campaign="coop.campaignId";
        var data=new LinkedHashMap<String,Object>();
        data.put(rep,new LinkedHashMap<>(Map.of("contact","A-1")));
        data.put(market,new LinkedHashMap<>(Map.of("port","transfer-1")));
        data.put(campaign,"original");
        var cut=new CoopRoomSaveCut();
        cut.capture(data,new Source(),()->1L);cut.finish(true);
        var first=new LinkedHashMap<>(data);
        Path published=root.resolve("published.xml"),temp=root.resolve("partial.xml");
        var xs=new XStream(new DomDriver());
        Files.writeString(published,xs.toXML(data));
        data.put(rep,new LinkedHashMap<>(Map.of("contact","A-2")));
        data.put(market,new LinkedHashMap<>(Map.of("port","transfer-2")));
        cut.capture(data,new Source(),()->2L);
        String interrupted=xs.toXML(data);
        Files.writeString(temp,interrupted.substring(0,interrupted.length()/2));
        cut.finish(false);
        assertEquals(first.get(KEY),data.get(KEY));
        assertEquals(first.get(CoopRoomSaveCut.PAIR),data.get(CoopRoomSaveCut.PAIR));
        assertNotEquals(first.get(rep),data.get(rep));
        assertFalse(CoopRoomSaveCut.intact(data));
        assertThrows(RuntimeException.class,()->xs.fromXML(Files.readString(temp)));
        assertEquals(first,xs.fromXML(Files.readString(published)));
        cut.capture(data,new Source(),()->3L);
        Files.writeString(temp,xs.toXML(data));
        Files.move(temp,published,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        cut.finish(true);
        for(int i=0;i<2;i++){
            @SuppressWarnings("unchecked") var cold=(Map<String,Object>)new XStream(new DomDriver()).fromXML(Files.readString(published));
            assertTrue(CoopRoomSaveCut.intact(cold));
            assertEquals(data,cold);
            for(String key:List.of(KEY,CoopRoomSaveCut.PAIR,rep,market,campaign)){
                var mixed=new LinkedHashMap<>(cold);
                mixed.put(key,key.equals(campaign)?"other":first.get(key));
                assertFalse(CoopRoomSaveCut.intact(mixed),key);
                mixed.remove(key);
                assertFalse(CoopRoomSaveCut.intact(mixed),key);
            }
        }
    }

    @Test void markerWriteFaultsRestoreBothKeysEvenAfterMutation(){
        for(String key:List.of(KEY,CoopRoomSaveCut.PAIR))for(boolean late:new boolean[]{false,true}){
            var data=new LinkedHashMap<String,Object>(){
                boolean fail;
                public Object put(String k,Object value){
                    if(!fail||!k.equals(key))return super.put(k,value);
                    fail=false;
                    if(late)super.put(k,value);
                    throw new IllegalArgumentException("injected");
                }
            };
            var cut=new CoopRoomSaveCut();
            cut.capture(data,new Source(),()->1L);cut.finish(true);
            var old=new LinkedHashMap<>(data);
            data.fail=true;
            assertThrows(IllegalArgumentException.class,()->cut.capture(data,new Source(),()->2L));
            assertEquals(old,data);
            assertTrue(CoopRoomSaveCut.intact(data));
            cut.capture(data,new Source(),()->3L);cut.finish(true);
            assertTrue(CoopRoomSaveCut.intact(data));
        }
    }

    @TestFactory List<DynamicTest> deadlineAndPublishFault() {
        var rows=new ArrayList<DynamicTest>();
        for (int dt:new int[]{-1,0,1}) for (boolean fail:new boolean[]{false,true})
            rows.add(DynamicTest.dynamicTest("offset "+dt+" failure "+fail,()->disk(dt,fail)));
        return rows;
    }
    // Files are an injected publisher. The game's serializer and filesystem callbacks are not run.
    private void disk(int dt,boolean fail)throws Exception {
        var xs=new XStream(new DomDriver());
        var source=new Source();var cut=new CoopRoomSaveCut();
        var data=new LinkedHashMap<String,Object>();
        var ledger=new LinkedHashMap<String,String>();
        ledger.put("A","COMMITTED receipt=one");ledger.put("B","RECONCILING op=2 hold=125");
        data.put("coop.career.pursuitOrders.v1",ledger);
        Path slot=root.resolve("slot"+dt+fail), temp=root.resolve("pending"+dt+fail);
        cut.capture(data,source,()->3000L);cut.finish(true);
        String old=xs.toXML(data);Files.writeString(slot,old);
        var marker=data.get(KEY);long at=60000L+dt;
        boolean admitted=source.grace.completeResumeWithRotatedLease("A","room","lease","next",at).isPresent();
        assertEquals(dt<0,admitted);if(admitted)source.verdict="RESTORED";
        cut.capture(data,source,()->at);
        var second=data.get(KEY);
        Files.writeString(temp,xs.toXML(data));
        ledger.put("late","COMMITTED live");
        if (fail) {
            // Force a real move failure without changing the published slot.
            assertThrows(java.io.IOException.class,()->Files.move(temp,root.resolve("no-folder/slot")));
            cut.finish(false);
            assertEquals(old,Files.readString(slot));assertEquals(marker,data.get(KEY));
            assertTrue(source.grace.snapshot().isEmpty());assertEquals("COMMITTED live",ledger.get("late"));
            cut.capture(data,source,()->at+1);
            assertNotEquals(second,data.get(KEY));
            assertEquals(2L,CoopJson.parseObject(data.get(KEY).toString().substring(64)).get("sequence"));
            cut.finish(false);
        } else {
            Files.move(temp,slot,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);cut.finish(true);
            assertEquals(second,data.get(KEY));assertTrue(second.toString().contains(source.verdict));
        }
        for (int i=0;i<2;i++) {
            Map<?,?> cold=(Map<?,?>)new XStream(new DomDriver()).fromXML(Files.readString(slot));
            assertEquals(fail?marker:second,cold.get(KEY));
            assertEquals(Map.of("A","COMMITTED receipt=one","B","RECONCILING op=2 hold=125"),
                cold.get("coop.career.pursuitOrders.v1"));
            assertFalse(cold.toString().contains("lease"));
        }
        assertEquals(dt<0?0:1,source.expired);
        System.out.println("PUBLISH_DISK offset="+dt+" abort="+fail+" current="+source.verdict+
                " persisted="+(fail?"prior":"new")+" liveLate=1 coldLate=0 pending=1 coldReads=2");
    }
    @Test void finalReadCrossesExpiryAndOldSeatStaysClosed() {
        var source=new Source();var cut=new CoopRoomSaveCut();
        var data=new LinkedHashMap<String,Object>();var count=new AtomicInteger();
        cut.capture(data,source,()->count.getAndIncrement()<3?59999:60000);
        assertTrue(data.get(KEY).toString().contains("EXPIRED"));assertEquals(1,source.expired);
        cut.finish(false);assertTrue(source.grace.snapshot().isEmpty());
    }
    @Test void markerConflictNeverReplacesForeignAndBlocksUntilReload() {
        for(boolean ok:new boolean[]{false,true}) {
            var source=new Source();var cut=new CoopRoomSaveCut();var data=new LinkedHashMap<String,Object>();
            cut.capture(data,source,()->1L);data.put(KEY,"another");
            assertThrows(IllegalStateException.class,()->cut.finish(ok));
            assertEquals("another",data.get(KEY));data.remove(KEY);
            assertThrows(IllegalStateException.class,()->cut.capture(data,source,()->1L));
        }
    }
    @Test void silentRollbackFailureQuarantinesTheNextSave() {
        var source=new Source();var cut=new CoopRoomSaveCut();
        var data=new LinkedHashMap<String,Object>(){public Object remove(Object key){return null;}};
        cut.capture(data,source,()->1L);
        assertThrows(IllegalStateException.class,()->cut.finish(false));
        assertThrows(IllegalStateException.class,()->cut.capture(data,source,()->2L));
    }
    @Test void mutableArchiveAndNestedWalletMustResampleEvenWhenSameIdentityAndHash() {
        for (boolean archive:new boolean[]{false,true}) {
            var source=new Source();var cut=new CoopRoomSaveCut();
            var data=new LinkedHashMap<String,Object>();var snap=new CoopGuestSnapshot();
            snap.setPlayerId("guest");snap.setCredits(1000);
            var rows=new LinkedHashMap<String,String>();rows.put("id","Aa");
            data.put("coop.guestFleetSnapshots.v2",Map.of("guest",snap));
            data.put("coop.career.assetCheckpoint.v2.owner",Map.of("receipts",rows));
            source.onRead=()->{if (archive)snap.setCredits(875);else rows.put("id","BB");};
            cut.capture(data,source,()->1L);
            assertEquals(2L,CoopJson.parseObject(data.get(KEY).toString().substring(64)).get("attempt"));
            cut.finish(true);
        }
    }
    @Test void preflightTracksOrderWalletAndProgressUnderOneRequest() {
        var data=new LinkedHashMap<String,Object>();var source=new Source();var cut=new CoopRoomSaveCut();
        var orders=new LinkedHashMap<String,String>();orders.put("A","started");data.put("coop.career.orders.v1",orders);
        data.put("coop.recovery.walletRevision.A",Map.of("inventory","old","path",List.of("gen1")));
        data.put("coop.recovery.progressRevision.A",Map.of("inventory","xp","path",List.of("gen1")));
        cut.capture(data,source,()->100L);cut.finish(true);String old=data.get(KEY).toString();
        cut.inspect(data,source,50000L);assertTrue(cut.active());
        assertThrows(IllegalStateException.class,()->cut.inspect(data,source,50000L));
        orders.put("A","committed");
        data.put("coop.recovery.walletRevision.A",Map.of("inventory","new","path",List.of("gen1","gen2")));
        cut.capture(data,source,()->60000L);
        var marker=CoopJson.parseObject(data.get(KEY).toString().substring(64));
        assertEquals("yes",marker.get("revised"));
        assertEquals("EXPIRED",marker.get("seats"));
        assertEquals(coop.handshake.CoopChecksum.sha256Text(old),marker.get("parent"));
        var domains=(Map<?,?>)marker.get("domains");
        assertTrue(domains.keySet().containsAll(List.of("coop.career.orders.v1","coop.recovery.walletRevision.A","coop.recovery.progressRevision.A")));
        cut.finish(false);assertFalse(cut.active());assertEquals(old,data.get(KEY));assertEquals("committed",orders.get("A"));
        System.out.println("R01 preflightChanged=true domains="+domains.size()+" deadline=expired marker=prior order=committed");
    }
    @Test void failedBeforeCaptureReleasesAndChangedParentNeverRebases() {
        var data=new LinkedHashMap<String,Object>();var source=new Source();var cut=new CoopRoomSaveCut();
        cut.inspect(data,source,5L);cut.finish(false);assertFalse(cut.active());
        cut.inspect(data,source,6L);assertThrows(IllegalStateException.class,()->cut.finish(true));
        cut.inspect(data,source,7L);data.put(KEY,"foreign");
        assertThrows(IllegalStateException.class,()->cut.capture(data,source,()->8L));
        cut.finish(false);assertFalse(cut.active());assertEquals("foreign",data.get(KEY));
        data.remove(KEY);assertThrows(IllegalStateException.class,()->cut.inspect(data,source,8L));
    }
    @Test void actualPumpDefersReentrantBusinessUntilFailureCleanup() {
        var data=new LinkedHashMap<String,Object>();
        var sector=(com.fs.starfarer.api.campaign.SectorAPI)java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),new Class[]{com.fs.starfarer.api.campaign.SectorAPI.class},
                (p,m,a)->m.getName().equals("getPersistentData")?data:coop.testing.ProxyDefaults.defaultValue(m.getReturnType()));
        var session=coop.testing.TestSessions.activeHostSession();
        var net=new coop.testing.RecordingNetService(CoopConnectionRole.HOST);
        var ticks=new AtomicInteger();
        var pump=new CoopNetPump(net,session,()->1000L+ticks.incrementAndGet());
        try {
            pump.preflightRoomSave(sector);int before=ticks.get();
            pump.advance(.5f);assertEquals(before,ticks.get());
            pump.captureRoomSave(sector);assertTrue(data.containsKey(KEY));
            pump.finishRoomSave(false);assertFalse(data.containsKey(KEY));
            pump.preflightRoomSave(sector);pump.captureRoomSave(sector);pump.finishRoomSave(true);
            assertTrue(data.containsKey(KEY));
        } finally {pump.close();}
    }
    @Test void unreadableTargetDoesNotStartSerializationOrCreateAnEmptyLock() {
        var data=new LinkedHashMap<String,Object>();var cut=new CoopRoomSaveCut();var source=new Source();
        data.put("coop.encounterTargetHolds.v1",Map.of("npc",List.of("invalid",false,false)));
        assertThrows(IllegalStateException.class,()->cut.inspect(data,source,7L));
        assertFalse(cut.active());assertFalse(data.containsKey(KEY));
        assertEquals(1,data.size());
    }
}

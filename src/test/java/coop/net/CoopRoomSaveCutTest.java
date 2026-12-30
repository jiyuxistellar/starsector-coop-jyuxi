package coop.net;

import coop.session.CoopPeerReconnectGraceRegistry;
import coop.testing.*;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopRoomSaveCutTest {
    static class Source implements CoopRoomSaveCut.Source {
        final CoopPeerReconnectGraceRegistry grace=new CoopPeerReconnectGraceRegistry(60000);
        int changes,reads,events;
        boolean required;
        String verdict="waiting";
        Source(){grace.begin("A","sid","first",0,2);}
        public void expire(long now){
            if (!grace.expire(now).isEmpty()){verdict="expired";events++;}
        }
        public String state(long now){reads++;return verdict+"#"+Math.min(changes,reads);}
        public boolean localSceneRequired(){return required;}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"coop.delegatedWorldOutbox.v1","coop.ownerLossOutbox.v1",
        "coop.ownerLossInbox.v1","coop.ownerLossAcks.v1","coop.ownerLossAccepted.v1",
        "coop.applyingSharedLoss:A","coop.appliedSharedLoss:A","coop.confirmedHullLoss:A",
        "coop.sharedBattleXp.v1","coop.sharedBattleXpReports.v1","coop.sharedBattleXpReceipts.v1"})
    void aLostOrLateOriginalBookCannotPassTheSameSaveCut(String field){
        Map<String,Object> save=new LinkedHashMap<>();
        var cut=new CoopRoomSaveCut();var source=new Source();
        cut.capture(save,source,()->1000L);cut.finish(true);
        var old=new LinkedHashMap<>(save);
        Object proof=field.contains(":")?Boolean.TRUE:Map.of("first","receipt/1");
        save.put(field,proof);boolean late=CoopRoomSaveCut.intact(save);
        cut.capture(save,source,()->1400L);cut.finish(true);
        assertTrue(CoopRoomSaveCut.intact(save));
        save.remove(field);boolean lost=CoopRoomSaveCut.intact(save);
        save.put(field,field.contains(":")?Boolean.FALSE:Map.of("first","receipt/2"));
        assertAll(()->assertFalse(late,"late addition"),()->assertFalse(lost,"lost original"),
                ()->assertFalse(CoopRoomSaveCut.intact(save),"replacement"));
        save.put(field,proof);assertTrue(CoopRoomSaveCut.intact(save));
        assertTrue(CoopRoomSaveCut.intact(old));
    }
    @TestFactory List<DynamicTest> aroundDeadline() {
        var tests=new ArrayList<DynamicTest>();
        for(int offset:new int[]{-1,0,1})for(String phase:List.of("publish","fail","reload"))
            tests.add(DynamicTest.dynamicTest("D"+offset+"/"+phase,()->run(offset,phase)));
        return tests;
    }
    void run(int offset,String phase) {
        var s=new Source();
        var cut=new CoopRoomSaveCut();
        Map<String,Object> save=new LinkedHashMap<>();
        long at=60000L+offset;
        boolean verified=s.grace.completeResumeWithRotatedLease("A","sid","first","second",at).isPresent();
        if(verified)s.verdict="resumed";
        assertEquals(offset<0,verified);
        cut.capture(save,s,()->at);
        String stamp=(String)save.get(CoopRoomSaveCut.KEY);
        assertTrue(stamp.contains(offset<0?"resumed":"expired"));
        assertFalse(stamp.contains("first"));
        assertEquals(offset<0?0:1,s.events);
        save.put("delivery","settled-later");
        cut.finish(!phase.equals("fail"));
        assertTrue(s.grace.snapshot().isEmpty());
        assertEquals("settled-later",save.get("delivery"));
        if(phase.equals("fail"))assertFalse(save.containsKey(CoopRoomSaveCut.KEY));
        else assertEquals(stamp,save.get(CoopRoomSaveCut.KEY));
        if(phase.equals("reload")){
            var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
            String xml=xs.toXML(save);
            for(int i=0;i<2;i++){
                var restored=(Map<?,?>)xs.fromXML(xml);
                assertEquals(stamp,restored.get(CoopRoomSaveCut.KEY));
                var fresh=new CoopPeerReconnectGraceRegistry(60000);
                assertTrue(fresh.resume("A","sid","first",0).isEmpty());
            }
        }
        System.out.println("SAVE_CUT at="+at+" D=60000 phase="+phase+" verdict="+s.verdict+" expired="+s.events);
    }
    @Test void crossFrom55To60ResamplesOnceAndFailureDoesNotResurrectLease() {
        var s=new Source(); var cut=new CoopRoomSaveCut(); Map<String,Object> data=new LinkedHashMap<>();
        cut.capture(data,s,()->2000);cut.finish(true);
        var prior=data.get(CoopRoomSaveCut.KEY);
        var time=new AtomicInteger();
        cut.capture(data,s,()->time.getAndIncrement()<2?55000:60000);
        var row=CoopJson.parseObject(data.get(CoopRoomSaveCut.KEY).toString().substring(64));
        assertEquals(2L,row.get("attempt"));
        assertEquals(2L,row.get("sequence"));
        assertTrue(row.get("seats").toString().contains("expired"));
        cut.finish(false);
        assertEquals(prior,data.get(CoopRoomSaveCut.KEY));
        assertEquals(1,s.events);assertTrue(s.grace.snapshot().isEmpty());
    }
    @Test void forbidImplicitAbortOfLiveSceneAndRejectRepeatOrTimeBudget() {
        var s=new Source(); var cut=new CoopRoomSaveCut(); Map<String,Object> data=new LinkedHashMap<>();
        s.required=true;
        assertThrows(IllegalStateException.class,()->CoopRoomSaveCut.preflight(s));
        assertEquals(0,s.reads);
        assertTrue(s.grace.active("A",59000));
        s.required=false;s.changes=100;
        assertThrows(IllegalStateException.class,()->cut.capture(data,s,()->1));
        assertEquals(4,s.reads);
        assertTrue(data.isEmpty());
        var time=new AtomicLong();
        assertThrows(IllegalStateException.class,()->cut.capture(data,s,()->time.getAndAdd(7500)));
        assertTrue(data.isEmpty());
        s.changes=0;
        cut.capture(data,s,()->20000);
        assertThrows(IllegalStateException.class,()->cut.capture(data,s,()->20000));
        cut.finish(false);assertTrue(data.isEmpty());
    }
    @Test void normalPumpStoresCutAndRestoresOnlyItsOwnMarker() {
        var session=TestSessions.activeHostSession();
        var net=new RecordingNetService(CoopConnectionRole.HOST);
        var pump=new CoopNetPump(net,session,()->10000L);
        var data=new LinkedHashMap<String,Object>();
        var sector=(SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},
                (p,m,a)->m.getName().equals("getPersistentData")?data:ProxyDefaults.defaultValue(m.getReturnType()));
        try {
            pump.preflightRoomSave();
            pump.captureRoomSave(sector);
            var row=data.get(CoopRoomSaveCut.KEY).toString();
            assertTrue(row.contains("guest-player"));
            assertFalse(row.contains(session.peerRegistry().find("guest-player").orElseThrow().peerSessionId()));
            pump.finishRoomSave(true);
            pump.captureRoomSave(sector);
            pump.finishRoomSave(false);
            assertEquals(row,data.get(CoopRoomSaveCut.KEY));
            assertTrue(session.handshakeValidated());
        } finally {pump.close();}
    }
}

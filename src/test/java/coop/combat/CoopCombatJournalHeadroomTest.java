package coop.combat;

import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Legal protocol bursts against the real journal and the existing 1H3G sender/client rig. */
class CoopCombatJournalHeadroomTest {
    static String id(String name){return new CoopBattleEntityId("host",name).wireKey();}
    static CoopCombatAuthorityFrame burst(int tick,int shipCount,int hitCount,int deathCount) {
        var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();
        for(int n=0;n<shipCount;n++)entities.add(new CoopCombatAuthorityFrame.EntityState(id("burst-ship-"+n),"",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"test_ship","Ship",0,0,0,0,0,0,1,0,false,false,CoopShieldType.NONE,0,0,0,true));
        var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();for(int n=0;n<hitCount;n++)hits.add(new CoopCombatAuthorityFrame.HitEvent("burst-hit-"+tick+"-"+n,tick,"",id("burst-ship-0"),"",1,0,false,false));
        var deaths=new ArrayList<CoopCombatAuthorityFrame.Removal>();String oldShip=CoopD11DYSyncTest.frame(1).entities().get(0).entityId();
        for(int n=0;n<deathCount;n++)deaths.add(new CoopCombatAuthorityFrame.Removal(n==0?oldShip:id("burst-dead-"+n),tick,true));
        return new CoopCombatAuthorityFrame("s","b","host",tick,tick*33L,entities,List.of(),hits,List.of(),deaths,List.of(),100000+tick*33L);
    }
    static CoopCombatReliableEvents journal(CoopCombatSyncServer server) throws Exception {var field=CoopCombatSyncServer.class.getDeclaredField("events");field.setAccessible(true);return (CoopCombatReliableEvents)field.get(server);}
    static void publish(CoopCombatRecoveryRegressionTest.Rig rig,CoopCombatAuthorityFrame frame) {rig.now=frame.authorityMillis();rig.current=frame;rig.server.capture(frame,rig.now);rig.server.normal(new CoopCombatEncodeWorker.Output(frame,rig.source.encode(frame,Map.of(),rig.now),0,"",null),rig.now);rig.server.tick(rig.now);rig.drain();}

    @Test void legalMaximumIs768DistinctEventsAndAnExactRepeatAddsNone() {
        var journal=new CoopCombatReliableEvents();var maximum=burst(31,256,256,256);maximum=CoopCombatAuthorityFrameBinary.decode(CoopCombatAuthorityFrameBinary.encode(maximum));journal.capture(maximum,101023);var events=journal.after(0,1024);
        assertEquals(256,events.stream().filter(e->e.hit()!=null).count());assertEquals(256,events.stream().filter(e->e.removal()!=null).count());assertEquals(256,events.stream().filter(e->e.signal()!=null).count());assertEquals(768,journal.pending());assertEquals(768,journal.sequence());
        journal.capture(maximum,101024);assertEquals(768,journal.pending());assertEquals(768,journal.sequence());
    }
    @Test void journalReallyRetains8192AndRejectsTheNextEventWithoutPartialMutation() {
        var journal=new CoopCombatReliableEvents();for(int tick=1;tick<=30;tick++)journal.capture(burst(tick,0,256,0),100000+tick*33L);assertEquals(7680,journal.pending());assertEquals(7680,journal.sequence());journal.capture(burst(31,0,256,256),101023);
        assertEquals(8192,journal.pending());assertEquals(8192,journal.sequence());assertEquals(256,journal.tombstones().size());assertThrows(IllegalStateException.class,()->journal.capture(burst(32,0,1,0),101056));assertEquals(8192,journal.pending());assertEquals(8192,journal.sequence());assertEquals(256,journal.tombstones().size());
    }
    @Test void legal513And768BurstsAt7680RecoverOnlyTheStalledGuestWithoutDroppingDeaths() throws Exception {
        for(int ships:new int[]{1,256})try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {
            rig.step(1,255);for(int tick=2;tick<=30;tick++)rig.step(tick,256);var journal=journal(rig.server);assertEquals(7680,journal.pending());assertEquals(7680,journal.sequence());assertEquals(0,rig.server.state("p2").eventAck);
            var maximum=burst(31,ships,256,256);var fresh=new CoopCombatReliableEvents();fresh.capture(maximum,101023);assertEquals(512+ships,fresh.pending(),"only distinct new events count");publish(rig,maximum);
            assertEquals(7680+512+ships,journal.sequence());assertTrue(journal.pending()<=8192);assertTrue(rig.actions.get("p2").contains("HELD"));
            for(int tick=32;tick<=46;tick++){publish(rig,burst(tick,ships,64,0));if(rig.server.state("p2").baselineRecoveries>0)rig.stallEvents=false;assertTrue(journal.pending()<=8192);}
            assertEquals(1,rig.server.state("p2").baselineRecoveries);assertTrue(rig.server.state("p2").eventAck>7680+512+ships);assertFalse(rig.clients.get("p2").holding(),rig.clients.get("p2").failure());assertEquals(256,rig.publications.get("p2").removals().size());assertFalse(rig.publications.get("p2").frame().entities().stream().anyMatch(e->e.entityId().equals(CoopD11DYSyncTest.frame(1).entities().get(0).entityId())));rig.healthyGuestsRemainNormal(31);
        }
    }
    @Test void timeoutAfterPrefixPruningRequiresANewCutAndCannotCommitTheOldToken() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {
            for(int tick=1;tick<=29;tick++)rig.step(tick,128);var journal=journal(rig.server);long cut=journal.sequence();assertTrue(journal.pending()>0);rig.delayBaseline=true;rig.server.request("p2",rig.now);var state=rig.server.state("p2");String oldToken=state.recoveryToken;long oldBase=state.baselineVersion;
            for(int tick=30;tick<=33;tick++)rig.step(tick,0);assertEquals(0,journal.pending());assertEquals(0,state.eventAck);
            for(var iterator=rig.delayedBaseline.iterator();iterator.hasNext();) {var message=iterator.next();var data=new CoopCombatSyncJson(message.payloadJson());if(!data.getString("action").equals("COMMIT")){rig.clients.get("p2").control(message,rig.now);iterator.remove();}}
            rig.drain();assertTrue(rig.clients.get("p2").holding());rig.delayBaseline=false;int tick=34;
            for(;tick<450&&state.baselineVersion==oldBase;tick++)rig.step(tick,0);assertTrue(state.baselineVersion>oldBase);for(int end=tick+8;tick<=end;tick++)rig.step(tick,0);assertEquals(1,state.baselineRecoveries);assertTrue(state.eventAck>=cut);
            rig.server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",9999,rig.now,new CoopCombatSyncJson().put("action","ACK").put("battleId","b").put("epoch",rig.server.epoch).put("lease","lease2").put("target","host").put("token",oldToken).put("base",oldBase).toString(),"p2"),rig.now);assertEquals(1,state.baselineRecoveries);
            for(var message:rig.delayedBaseline)rig.clients.get("p2").control(message,rig.now);rig.delayedBaseline.clear();rig.drain();rig.stallEvents=false;
            for(int end=tick+10;tick<=end;tick++)rig.step(tick,64);assertTrue(state.eventAck>cut);assertFalse(rig.clients.get("p2").holding(),rig.clients.get("p2").failure());rig.healthyGuestsRemainNormal(tick-35);
        }
    }
}

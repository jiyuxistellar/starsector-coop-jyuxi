package coop.combat;

import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Actual capture, baseline transport, client install and per-peer ACK flow. */
class CoopCombatRecovery283Test {
    static final class Rig implements AutoCloseable {
        final CoopCombatPartIdentity283Test.Scene scene=new CoopCombatPartIdentity283Test.Scene();
        final CoopCombatEntityStream.Sender source=new CoopCombatEntityStream.Sender("s","b","host");
        final Map<String,CoopCombatSyncClient> clients=new LinkedHashMap<>();
        final Map<String,List<String>> actions=new LinkedHashMap<>();final Map<String,CoopCombatSyncClient.Publication> published=new HashMap<>();
        final CoopCombatSyncServer server;final List<CoopMessages.Message> heldBaselines=new ArrayList<>();
        long now=100000,sequence;int preparations;boolean failPreparation,blockFirst,delayBaseline;
        CoopCombatAuthorityFrame latest;
        Rig(int count){
            var body=new CoopCombatPartIdentity283Test.Body();body.kind="drone";scene.ships.add(body.ship);
            server=new CoopCombatSyncServer("s","b","host",source,new CoopCombatSyncServer.Port(){
                public void control(String target,CoopCombatSyncJson data){
                    String action=data.getString("action");actions.get(target).add(action);var message=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++sequence,now,data.toString(),"host");
                    if(delayBaseline&&target.equals("p0")&&List.of("BEGIN","PART","COMMIT").contains(action))heldBaselines.add(message);else clients.get(target).control(message,now);
                }
                public boolean datagram(String target,String packet){if(blockFirst&&target.equals("p0"))return true;var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())clients.get(target).accept(row.body(),row.chunk(),row.epoch(),now);return true;}
                public CoopNetService.PeerPressure pressure(String target){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}
                public List<CoopCombatEncodeWorker.Input> recovery(long at){preparations++;scene.unreadable=failPreparation;try{scene.now=at;return scene.recovery();}finally{scene.unreadable=false;}}
            });
            var leases=new LinkedHashMap<String,String>();for(int n=0;n<count;n++){String id="p"+n;leases.put(id,"lease"+n);actions.put(id,new ArrayList<>());clients.put(id,new CoopCombatSyncClient("s","b","host",id,"lease"+n,data->server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++sequence,now,data.toString(),id),now),false,()->0L));}
            server.recipients(leases,now);
        }
        void capture(){scene.now=now;latest=scene.frame();server.capture(latest,now);server.normal(new CoopCombatEncodeWorker.Output(latest,source.encode(latest,scene.capture.nativeStates(),now),0,"",null),now);}
        void drain(){for(var e:clients.entrySet()){for(int n=0;n<12;n++){var p=e.getValue().poll();if(p!=null){published.put(e.getKey(),p);e.getValue().applied(p,10,now);}}e.getValue().tick(now);}}
        void step(long elapsed,boolean capture){now+=elapsed;if(capture)capture();server.tick(now);drain();}
        void warm(){for(int n=0;n<170;n++)step(33,true);assertTrue(server.state("p0").good>=4);assertTrue(server.state("p0").appliedTick>0);}
        long exhaust(){failPreparation=true;blockFirst=true;for(int n=0;n<400&&server.state("p0").mode!=CoopCombatPeerSyncState.Mode.HELD;n++)step(33,true);assertEquals(CoopCombatPeerSyncState.Mode.HELD,server.state("p0").mode);assertEquals(4,server.state("p0").baselineAttempts);assertEquals(3,preparations);assertTrue(clients.get("p0").holding());return now;}
        CoopCombatSyncJson envelope(String action){return new CoopCombatSyncJson().put("action",action).put("battleId","b").put("epoch",server.epoch).put("lease","lease0").put("target","host");}
        void message(CoopCombatSyncJson data){server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++sequence,now,data.toString(),"p0"),now);}
        void request(){message(envelope("REQUEST").put("reason","fixture request"));}
        void healthyReport(){var p=server.state("p0");message(envelope("REPORT").put("received",p.receivedTick).put("applied",p.appliedTick).put("simulation",latest.simulationMillis()).put("oldestMs",0).put("depth",0).put("bytes",0).put("eventAck",p.eventAck).put("applyUs",10).put("p50",10).put("p95",10).put("p99",10).put("receivedLocal",now).put("appliedLocal",now));}
        public void close(){clients.values().forEach(CoopCombatSyncClient::close);server.close();scene.close();}
    }

    @Test void preparationFailureUsesSameTwoSecondGateForNormalizationRequestsAndSameTickCalls(){
        try(var r=new Rig(1)){r.warm();r.failPreparation=true;r.request();assertEquals(1,r.preparations);assertEquals(0,r.server.state("p0").good);long first=r.now;
            r.now=first+100;for(int n=0;n<4;n++)r.healthyReport();assertTrue(r.server.state("p0").wantsNormal());
            for(int n=0;n<100;n++){r.server.tick(r.now);r.request();}assertEquals(1,r.preparations);
            r.now=first+1999;r.server.tick(r.now);r.request();assertEquals(1,r.preparations);
            r.now=first+2000;r.server.tick(r.now);assertEquals(2,r.preparations);assertEquals(2,r.server.state("p0").baselineAttempts);
            r.now=first-1;r.request();r.server.tick(r.now);assertEquals(2,r.preparations);
        }
    }
    @Test void firstEnrollmentAtZeroIsImmediateAndSuccessfulAckDoesNotBypassSpacing(){
        try(var r=new Rig(1)){r.now=0;r.capture();r.request();assertEquals(1,r.preparations);r.now=1;for(int n=0;n<12;n++){r.server.tick(r.now);r.drain();}assertEquals(1,r.server.state("p0").baselineRecoveries);assertEquals(0,r.server.state("p0").baselineAttempts);
            r.request();assertEquals(1,r.preparations);r.now=1999;r.request();assertEquals(1,r.preparations);r.now=2000;r.request();assertEquals(2,r.preparations);
        }
    }
    @Test void actualSourceRecoveryOpensOnlyOneCooledEpisodeAndKeepsOtherGuestNormal(){
        try(var r=new Rig(2)){r.warm();long held=r.exhaust();long lastApplied=r.server.state("p0").appliedTick;r.failPreparation=false;r.delayBaseline=true;
            while(r.now-held<29999)r.step(Math.min(33,29999-(r.now-held)),true);
            assertEquals(3,r.preparations);assertEquals(CoopCombatPeerSyncState.Mode.HELD,r.server.state("p0").mode);assertEquals(lastApplied,r.server.state("p0").appliedTick);
            for(int n=0;n<4&&r.preparations==3;n++)r.step(1,true);assertEquals(4,r.preparations);assertEquals(1,r.server.state("p0").baselineAttempts);assertTrue(r.server.state("p0").recoveryTrigger.startsWith("source recovered after retry limit"));
            for(int n=0;n<10;n++)r.step(33,true);assertEquals(4,r.preparations);assertTrue(r.clients.get("p0").holding());assertEquals(lastApplied,r.server.state("p0").appliedTick);assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,r.server.state("p1").mode);assertFalse(r.actions.get("p1").contains("BEGIN"));assertFalse(r.actions.get("p1").contains("HELD"));
            r.delayBaseline=false;for(var message:r.heldBaselines)r.clients.get("p0").control(message,r.now);r.heldBaselines.clear();r.drain();assertEquals(1,r.server.state("p0").baselineRecoveries);assertFalse(r.clients.get("p0").holding());assertTrue(r.published.get("p0").sourceTick()>lastApplied);assertTrue(r.published.get("p0").baseline());assertEquals(1,r.published.get("p0").frame().entities().size());
        }
    }
    @Test void clockReportAndRepeatedSourceTickCannotFakeHealthForRetryHeld(){
        try(var r=new Rig(1)){r.warm();long held=r.exhaust();r.failPreparation=false;long tick=r.latest.authorityTick();
            r.now=held+30000;r.server.capture(r.latest,r.now);r.request();r.server.tick(r.now);r.drain();assertEquals(3,r.preparations,"same successful tick did not renew freshness or establish progress");
            r.message(r.envelope("REPORT").put("received",Long.MAX_VALUE-1).put("applied",Long.MAX_VALUE-1).put("simulation",Long.MAX_VALUE-1).put("oldestMs",0).put("depth",0).put("bytes",0).put("eventAck",0).put("applyUs",0).put("p50",0).put("p95",0).put("p99",0).put("receivedLocal",r.now).put("appliedLocal",r.now));r.request();r.server.tick(r.now);assertEquals(3,r.preparations);
            r.now+=10;r.capture();assertTrue(r.latest.authorityTick()>tick);long fresh=r.now;r.now=fresh-1;r.request();r.server.tick(r.now);assertEquals(3,r.preparations,"future source timestamp cannot appear recent");
            r.now=fresh+2000;r.server.capture(r.latest,r.now);r.request();r.server.tick(r.now);assertEquals(3,r.preparations,"same tick replay does not refresh 2000-ms stale source");
            r.capture();r.server.tick(r.now);assertEquals(4,r.preparations);
        }
    }
    @Test void exactlyRecentSourceAndCooldownBoundariesAndFailedJournalDoNotRenewMarker()throws Exception{
        try(var r=new Rig(1)){r.warm();long held=r.exhaust();r.failPreparation=false;r.now=held+30000;r.capture();long fresh=r.now;
            var field=CoopCombatSyncServer.class.getDeclaredField("events");field.setAccessible(true);Object journal=field.get(r.server);var systemsField=CoopCombatReliableEvents.class.getDeclaredField("systems");systemsField.setAccessible(true);
            @SuppressWarnings("unchecked") Map<String,String> systems=(Map<String,String>)systemsField.get(journal);for(int n=systems.size();n<16384;n++)systems.put("retained-system-"+n,"old");
            var foreign=new CoopCombatAuthorityFrame.EntityState(new CoopBattleEntityId("host","extra").wireKey(),"",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"wolf","extra",0,0,0,0,0,0,1,0,0,true);
            var failing=new CoopCombatAuthorityFrame("s","b","host",r.latest.authorityTick()+1,1000,List.of(foreign),List.of(),List.of()).withAuthorityMillis(fresh+2000);
            r.now=fresh+2000;assertThrows(IllegalStateException.class,()->r.server.capture(failing,r.now));r.server.tick(r.now);assertEquals(3,r.preparations,"failed journal cannot renew successful capture timestamp");
            systems.clear();r.capture();r.now+=1999;r.server.tick(r.now);assertEquals(4,r.preparations,"age 1999 remains recent");
        }
    }
    @Test void failedCooledEpisodeCannotPublishDeltasOrDiscardTheOriginalHeldPicture(){
        try(var r=new Rig(1)){r.warm();long held=r.exhaust();long before=r.published.get("p0").sourceTick();r.now=held+30000;r.capture();r.server.tick(r.now);r.drain();assertEquals(4,r.preparations);assertEquals(CoopCombatPeerSyncState.Mode.REDUCED,r.server.state("p0").mode);
            r.blockFirst=false;for(int n=0;n<40;n++)r.step(33,true);assertEquals(before,r.published.get("p0").sourceTick());assertTrue(r.clients.get("p0").holding());assertEquals(0,r.server.state("p0").baselineRecoveries);
            for(int n=0;n<250&&r.server.state("p0").mode!=CoopCombatPeerSyncState.Mode.HELD;n++)r.step(33,true);assertEquals(CoopCombatPeerSyncState.Mode.HELD,r.server.state("p0").mode);assertEquals(6,r.preparations);assertEquals(4,r.server.state("p0").baselineAttempts);assertEquals(before,r.published.get("p0").sourceTick());
            for(int n=0;n<100;n++)r.step(33,true);assertEquals(6,r.preparations,"second episode also remains bounded");
        }
    }
    @Test void cooledEpisodeRejectsOldTokenLeaseEpochAndKeepsReliableDeathCut(){
        try(var r=new Rig(1)){r.warm();r.failPreparation=true;r.request();String oldToken=r.server.state("p0").recoveryToken;long oldBase=r.server.state("p0").baselineVersion;
            long held=r.exhaust();r.failPreparation=false;r.delayBaseline=true;r.now=held+30000;
            var gone=new CoopCombatAuthorityFrame.Removal(new CoopBattleEntityId("host","dead-before-recovery").wireKey(),r.scene.tick,true);
            r.capture();var deathFrame=new CoopCombatAuthorityFrame("s","b","host",++r.scene.tick,r.latest.simulationMillis(),List.of(),List.of(),List.of(),List.of(),List.of(gone),List.of(),r.now);r.server.capture(deathFrame,r.now);r.server.tick(r.now);
            for(var data:List.of(r.envelope("ACK").put("token",oldToken).put("base",oldBase),r.envelope("ACK").put("lease","old").put("token",r.server.state("p0").recoveryToken).put("base",r.server.state("p0").baselineVersion),r.envelope("REQUEST").put("epoch","foreign").put("reason","x")))r.message(data);
            assertEquals(0,r.server.state("p0").baselineRecoveries);for(int n=0;n<12;n++){r.server.tick(r.now);r.drain();}r.delayBaseline=false;for(var msg:r.heldBaselines)r.clients.get("p0").control(msg,r.now);r.drain();assertEquals(1,r.server.state("p0").baselineRecoveries);assertTrue(r.published.get("p0").removals().contains(gone));
        }
    }
}

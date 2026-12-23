package coop.combat;

import com.fs.starfarer.api.combat.*;
import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11CEDeploymentTest.member;
import static org.junit.jupiter.api.Assertions.*;

class CoopDeploymentReport25Test {
    @Test void currentSelectionSurvivesLossOfAllInputDatagramsButDoesNotByItselfEarnAnything(){
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
            var battle=r.invite();r.active(battle);r.deliver(r.h,r.a);r.deliver(r.h,r.b);
            String sid=r.h.session.sessionId(),a=r.a.id(),b=r.b.id(),lease=r.b.session.peerSessionId();
            String entity=new CoopBattleEntityId(b,"7505").wireKey();
            var ship=api(ShipAPI.class,(m,args)->switch(m){
                case "getLocation"->new Vector2f(30,40);
                case "getHitpoints"->70f;case "getMaxHitpoints"->100f;case "getCurrentCR"->.5f;
                case "isAlly"->true;default->null;});
            var own=member("7505");
            var manager=api(CombatFleetManagerAPI.class,(m,args)->m.equals("getShipFor")&&args[0]==own?ship:null);
            var engine=api(CombatEngineAPI.class,(m,args)->switch(m){
                case "getFleetManager"->manager;case "isEntityInPlay"->args[0]==ship;default->null;});
            var deployer=new CoopCombatParticipantDeployer(key->key.equals(entity)?own:null);
            var journal=new CoopCombatParticipantJournal();
            var pages=new ArrayList<List<String>>();
            var frames=new ArrayList<CoopCombatSyncJson>();
            var source=new CoopCombatEntityStream.Sender(sid,battle,a);
            var frame=new CoopCombatAuthorityFrame(sid,battle,a,7,7,List.of(),List.of(),List.of(),List.of(),List.of(),List.of());
            var sent=new ArrayList<CoopCombatSyncJson>();
            try(var server=new CoopCombatSyncServer(sid,battle,a,source,new CoopCombatSyncServer.Port(){
                public void control(String id,CoopCombatSyncJson data){frames.add(data);}
                public boolean datagram(String who,String packet){return false;}
                public CoopNetService.PeerPressure pressure(String who){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}
                public List<CoopCombatEncodeWorker.Input> recovery(long t){return List.of();}
                public void deployment(String who,String auth,List<String> ids){
                    assertEquals(b,who);assertEquals(lease,auth);pages.add(ids);deployer.requestManifest(who,ids);
                }
            });var replica=new CoopCombatSyncClient(sid,battle,a,b,lease,sent::add,false)){
                server.recipients(Map.of(b,lease),1000);server.capture(frame,1000);server.tick(1000);
                var hello=frames.stream().filter(m->m.getString("action").equals("HELLO")).findFirst().orElseThrow();
                replica.control(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,31,1001,hello.toString(),a),1001);
                replica.poll();
                replica.applied(new CoopCombatSyncClient.Publication(frame,1001,7,Map.of(),Map.of(),List.of(),false,"",0,0,""),10,1001);
                replica.sampleDeployment(List.of("7505","74cd"),1001);
                replica.tick(1002);
                var report=sent.stream().filter(m->m.getString("action").equals("REPORT")).findFirst().orElseThrow();
                var msg=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,sid,37,1002,report.toString(),b);
                assertTrue(r.h.co.relayControl(msg));r.deliver(r.h,r.a);
                var delivery=r.a.controls.stream().filter(x->x.type()==CoopMessages.Type.COMBAT_SYNC).findFirst().orElseThrow();
                assertEquals(b,delivery.senderId());
                var bad=new CoopCombatSyncJson(report.toString()).put("lease","old");
                server.handle(new CoopMessages.Message(msg.type(),sid,36,1002,bad.toString(),b),1002);
                assertTrue(pages.isEmpty());
                server.handle(delivery,1003);server.handle(delivery,1004);
                assertEquals(1,pages.size());assertTrue(deployer.pendingFor(entity,b));
                assertFalse(deployer.pendingFor(new CoopBattleEntityId(b,"74cd").wireKey(),b));
                assertTrue(journal.finish().isEmpty());
                var empty=new CoopAllyBattleOutcome(b,List.of(),List.of());
                assertEquals(Map.of(a,"74cd"),earned(sid,battle,a,b,empty));
                var events=new ArrayList<String>();
                for(int n=0;n<3;n++)deployer.deployRequested(engine,1010+2000*n,Set.of(b),2,event->{
                    events.add(event.entityId());deployer.recordDeployed(event.entityId());
                    journal.observe(List.of(event.ship()),s->event.entityId());
                });
                assertEquals(List.of(entity),events);
                var result=journal.finish().get(0);
                assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("7505",.7f,.5f)),result.survivors());
                assertEquals(Map.of(a,"74cd",b,"7505"),earned(sid,battle,a,b,result));
                server.requireBaselines(1100);server.handle(delivery,1101);
                server.recipients(Map.of(b,"new"),1200);server.handle(delivery,1201);
                assertEquals(1,pages.size());
                System.out.println("D06a B->H->A REPORT with zero input datagrams, old lease and duplicate suppressed, wrong member denied, request alone A only, observed 7505 once -> A+B");
            }
        }
    }
    private Map<String,String> earned(String sid,String round,String a,String b,CoopAllyBattleOutcome row){
        var msg=CoopMessages.allyBattleResult(sid,9,10,"shared:"+round+":"+b,a,row);
        return CoopDelegatedBattleCoordinator.witnessedShips(round,a,"74cd",Map.of(b,msg.payloadJson()));
    }

    @Test void expiresAndDoesNotCrossEpochOrBaseline(){
        var d=new CoopDeploymentReport();
        d.sample(List.of("7505"),"e",3,100);
        for(var c:List.of(new Object[]{"e",3L,1101L},new Object[]{"f",3L,101L},new Object[]{"e",4L,101L},new Object[]{"e",3L,99L})){
            var msg=new CoopCombatSyncJson();d.attach(msg,(String)c[0],(long)c[1],(long)c[2]);
            assertFalse(msg.has("deploymentPage"));
        }
        d.clear();var msg=new CoopCombatSyncJson();d.attach(msg,"e",3,101);assertFalse(msg.has("deploymentPage"));
        d.sample(List.of(),"e",3,103);d.attach(msg,"e",3,104);assertFalse(msg.has("deploymentPage"));
    }
    @Test void boundedPaginationAndMalformedSelection(){
        var d=new CoopDeploymentReport();
        var ids=java.util.stream.IntStream.range(0,27).mapToObj(i->"hull-"+i).toList();var seen=new HashSet<String>();
        for(int i=0;i<3;i++){
            d.sample(ids,"e",4,i);var msg=new CoopCombatSyncJson();d.attach(msg,"e",4,i);
            var page=CoopDeploymentReport.page(msg,4);assertTrue(page.size()<=12);
            assertTrue(CoopDeploymentReport.page(msg,3).isEmpty());seen.addAll(page);
        }
        assertEquals(new HashSet<>(ids),seen);
        for(String raw:List.of("?",",","YQ,YQ","YQ==","a".repeat(513),CoopCombatStringListCodec.pack(ids))){
            var msg=new CoopCombatSyncJson().put("deploymentBase",4L).put("deploymentPage",raw);
            assertTrue(CoopDeploymentReport.page(msg,4).isEmpty());
        }
    }
}

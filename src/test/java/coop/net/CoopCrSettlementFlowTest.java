package coop.net;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import coop.combat.*;
import coop.fleet.CoopMirrorTags;
import coop.rewards.*;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.net.Coop274LossPumpTest.api;
import static coop.rewards.CoopAssetPairTrace.field;
import static org.junit.jupiter.api.Assertions.*;

/** Versioned correction is separate from the original tactical receipt. */
class CoopCrSettlementFlowTest {
    static final class Native extends FleetEncounterContext {
        void charge(EngagementResultForFleetAPI side){applyCREffect(side);}
    }
    static final String ROUND="retreat-pair", MEMBER="pilot-hull";
    static final class Hull {
        float cr=.7f,hull=1;
        int writes;
        boolean interruptAfter,interruptBefore;
        Runnable postWrite=()->{};
        final FleetMemberAPI member;
        final CampaignFleetAPI fleet;
        Hull(boolean mirror) {
            var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){
                case "getCR","getBaseCR"->cr;
                case "getMaxCR"->1f;
                case "applyCREvent"->{cr+=(float)a[0];yield null;}
                case "setCR"->{
                    if(interruptBefore){interruptBefore=false;throw new IllegalStateException("cut before CR write");}
                    writes++;cr=(float)a[0];postWrite.run();if(interruptAfter){interruptAfter=false;throw new IllegalStateException("cut after CR write");}yield null;}
                default->null;
            });
            var status=api(FleetMemberStatusAPI.class,(m,a)->switch(m){
                case "getHullFraction"->hull;case "setHullFraction"->{hull=(float)a[0];yield null;}default->null;
            });
            var spec=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"h-sample":null);
            var variant=api(ShipVariantAPI.class,(m,a)->m.equals("getHullVariantId")?"v-sample":null);
            member=api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getId"->mirror?"engine-variant":MEMBER;
                case "getRepairTracker"->tracker;case "getStatus"->status;
                case "getHullSpec"->spec;case "getVariant"->variant;case "getDeployCost"->.1f;default->null;
            });
            var memory=api(MemoryAPI.class,(m,a)->m.equals("getBoolean")&&mirror&&CoopMirrorTags.PLAYER_MIRROR_TAG.equals(a[0]));
            var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):null);
            var cargo=api(CargoAPI.class,(m,a)->m.equals("getCrew")?258:null);
            fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getFleetData"->data;case "getCargo"->cargo;case "getMemoryWithoutUpdate"->memory;
                case "isPlayerFleet"->!mirror;default->null;
            });
        }
    }
    private String lease;
    private coop.session.CoopSessionState hostSeat;
    private CoopSharedRewardService service;
    private Map<String,Object> book;
    private SectorAPI world;
    private List<CoopMessages.Message> packets;
    private CoopMessages.Message sealAndSend(String cut){
        boolean deployed=cut.equals("deployed"),included=cut.equals("included");
        var h=TestSessions.activeHostSession();hostSeat=h;h.releaseLobby();
        var net=new RecordingNetService(CoopConnectionRole.HOST);net.connectedPeerIds.add(h.remotePlayerId());
        var host=new CoopSharedRewardService(net,h);
        var saved=new LinkedHashMap<String,Object>();
        saved.put("coop.campaignId","c1");saved.put("coop.seedString","seed-a");
        service=host;book=saved;lease=h.peerRegistry().peerSessionId(h.remotePlayerId());
        var home=new Hull(false);var mirror=new Hull(true);
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->home.fleet;case "getPersistentData"->saved;default->null;
        }));
        Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){
            case "getFloat"->.25f;case "getCurrentState"->GameState.CAMPAIGN;case "getColor"->java.awt.Color.WHITE;default->null;
        }));
        Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?home.fleet.getCargo():null));
        CoopBattleAssetAudit.roster(h,ROUND);
        assertEquals(Map.of("coop.campaignId","c1","coop.seedString","seed-a"),saved);
        var battle=api(BattleAPI.class,(m,a)->m.equals("getSourceFleet")?mirror.fleet:null);
        var side=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
            case "getGoal"->FleetGoal.ATTACK;case "getFleet"->mirror.fleet;case "getRetreated"->deployed?List.of():List.of(mirror.member);
            case "getDeployed"->deployed?List.of(mirror.member):List.of();
            case "getDisabled","getDestroyed","getReserves"->List.of();default->null;
        });
        var result=api(EngagementResultAPI.class,(m,a)->switch(m){
            case "getBattle"->battle;case "getLoserResult"->side;default->null;
        });
        var ship=api(ShipAPI.class,(m,a)->switch(m){
            case "getFleetMember"->mirror.member;case "getCurrentCR"->included?.575f:.7f;
            case "getMaxHitpoints"->100f;case "getHitpoints"->81f;default->null;
        });
        world=Global.getSector();
        coop.fleet.CoopGuestMirrorHandle.publish(h.remotePlayerId(),mirror.fleet,Map.of(mirror.member.getId(),MEMBER));
        try {
        host.bindRecoveryEncounter(battle,ROUND,Set.of(h.localPlayerId(),h.remotePlayerId()),"");
        host.observeRecoveryParticipant(battle,ROUND,new CoopBattleEntityId(h.remotePlayerId(),MEMBER).wireKey(),ship);
        var sealed=host.finishRecoveryRound(battle);
        host.auditNativeReadiness(result,false);
        var context=new Native();context.setBattle(battle);context.charge(side);
        host.auditNativeReadiness(result,true);
        assertSame(sealed,host.finishRecoveryRound(battle));
        assertEquals(deployed?.600f:.575f,mirror.cr,.0001f);assertEquals(included?.575f:.7f,sealed.get(0).survivors().get(0).cr());
        }finally{coop.fleet.CoopGuestMirrorHandle.clearIfSame(h.remotePlayerId(),mirror.fleet);}
        host.tick();
        packets=net.strictRoutes.get(h.remotePlayerId()).stream()
                .filter(m->m.type()==CoopMessages.Type.REWARD_POOL&&m.payloadJson().contains("CR_STATE"))
                .map(m->new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),m.payloadJson(),h.localPlayerId())).toList();
        var sent=net.strictRoutes.get(h.remotePlayerId()).stream()
                .filter(m->m.type()==CoopMessages.Type.REWARD_POOL&&m.payloadJson().contains("LOSS_STATE")).toList();
        assertEquals(1,sent.size());var msg=sent.get(0);
        return new CoopMessages.Message(msg.type(),msg.sessionId(),msg.seq(),msg.sentAtMillis(),msg.payloadJson(),h.localPlayerId());
    }
    private static void install(Coop274LossPumpTest.Rig owner,Hull hull){
        var initial=Global.getSector();
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->hull.fleet;case "getPersistentData"->owner.disk;case "getCampaignUI"->initial.getCampaignUI();default->null;
        }));
        owner.pump.installAllyFleetOpsForTest(()->CoopAllyLossApplier.ops(hull.fleet));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void nativeWithdrawalMustReachTheOriginalAfterTheUnchangedTacticalReceipt(boolean trace)throws Exception{
        runFlow(trace,"normal");
    }
    @org.junit.jupiter.api.Test void standardRoomWithoutAnyVmOverridesSettlesOriginal()throws Exception{
        runFlow(false,"defaults");
    }
    @ParameterizedTest @ValueSource(strings={"early","staleLease","deployed","included","nextRound","replaced","recovered","before","after","delayedAck","cold","direct","renewed","sameBalance","lostFact"})
    void feesAndCuts(String cut)throws Exception {runFlow(false,cut);}
    @ParameterizedTest @ValueSource(strings={"drop","throw","included","changed","replaced","wrongProof","cleanup"})
    void observedWriteLostAfterLossAckRecoversOnlyWithOriginalWitness(String path)throws Exception{
        var old=Global.getSector();var settings=Global.getSettings();var factory=Global.getFactory();
        var disk=new Coop274LossPumpTest.Disk(){
            boolean dropped;
            @Override public Object put(String key,Object value){
                if(!path.equals("cleanup")&&!dropped&&key.equals(CoopCrGuard.KEY)&&value.toString().contains("\"state\":\"OBSERVED\"")){
                    dropped=true;
                    if(path.equals("throw"))throw new IllegalStateException("transient observation write");
                    return null;
                }
                return super.put(key,value);
            }
        };
        disk.put("coop.campaignId","c1");disk.put("coop.seedString","seed-a");
        if(path.equals("cleanup"))disk.put("coop.ownerLossInbox.v1",new LinkedHashMap<String,String>(){
            @Override public String remove(Object key){
                if(!disk.dropped){disk.dropped=true;throw new IllegalStateException("interrupted inbox removal");}
                return super.remove(key);
            }
        });
        try{
            var loss=sealAndSend(path);
            try(var owner=new Coop274LossPumpTest.Rig(disk)){
                owner.session.guestAcceptHandshake(loss.sessionId(),lease);
                var hull=new Hull(false);install(owner,hull);
                CoopBattleAssetAudit.roster(owner.session,ROUND);
                try{owner.bridge.handle(loss);}
                catch(IllegalStateException ex){assertTrue(disk.dropped,ex.toString());}
                assertTrue(disk.dropped);
                assertEquals(1,owner.acks());
                assertEquals(true,disk.get(owner.receipt(ROUND)));
                assertTrue(disk.get(CoopCrGuard.KEY).toString().contains("\"state\":\"WAIT\""));
                assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(disk));
                int writes=hull.writes;
                assertEquals(path.equals("included")?.575f:.7f,hull.cr,.00001f);
                var sector=Global.getSector();
                String actor=owner.session.localPlayerId();
                Global.setSector(world);
                var lossAck=owner.net.sent.stream().filter(m->m.payloadJson().contains("LOSS_ACK")).findFirst().orElseThrow();
                service.handle(lossAck.withSenderId(actor));
                assertTrue(hostSeat.peerRegistry().markReconnecting(actor));
                hostSeat.peerRegistry().markHandshakeValidated(actor,hostSeat.sessionId());
                String next=hostSeat.peerRegistry().peerSessionId(actor);assertNotEquals(lease,next);
                var bus=new RecordingNetService(CoopConnectionRole.HOST);
                bus.connectedPeerIds.add(actor);service=new CoopSharedRewardService(bus,hostSeat);service.tick();
                var sent=bus.strictRoutes.get(actor);
                assertTrue(sent.stream().noneMatch(m->m.payloadJson().contains("LOSS_STATE")));
                var fees=sent.stream().filter(m->m.payloadJson().contains("CR_STATE")).toList();
                assertEquals(1,fees.size());
                var fee=fees.get(0).withSenderId(hostSeat.localPlayerId());
                Global.setSector(sector);owner.session.guestAcceptHandshake(hostSeat.sessionId(),next);
                if(path.equals("changed"))hull.cr=.31f;
                if(path.equals("replaced")){
                    var substitute=new Hull(false);substitute.hull=hull.hull;install(owner,substitute);
                }
                if(path.equals("wrongProof"))
                    disk.put("coop.confirmedHullLoss:shared:"+ROUND+":"+actor,"different");
                try(var rebuilt=new CoopNetPump(owner.net,owner.session,()->5100L)){
                    var receiver=(CoopBattleBridge)Coop274LossPumpTest.field(rebuilt,"battleBridge");
                    receiver.handle(packets.get(0)); // expired lease
                    assertEquals(writes,hull.writes);
                    receiver.handle(fee);
                    assertEquals(1,owner.acks());
                    if(Set.of("changed","replaced","wrongProof").contains(path)){
                        assertEquals(writes,hull.writes);
                        assertTrue(owner.net.sent.stream().noneMatch(m->m.payloadJson().contains("CR_ACK")));
                        assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(disk));
                        return;
                    }
                    assertEquals(.575f,hull.cr,.00001f,"only the fee is still due");
                    assertEquals(writes+(path.equals("included")?0:1),hull.writes);
                    CoopCrGuard.verifyArchive(disk);
                    int paid=hull.writes;hull.cr=.31f;
                    receiver.handle(fee);
                    assertEquals(.31f,hull.cr);assertEquals(paid,hull.writes);
                    var acks=owner.net.sent.stream().filter(m->m.payloadJson().contains("CR_ACK")).toList();
                    assertEquals(2,acks.size());
                    Global.setSector(world);
                    service.handle(acks.get(1).withSenderId(actor));
                    CoopCrGuard.verifyArchive(book);
                }
            }
        }finally{Global.setSector(old);Global.setSettings(settings);Global.setFactory(factory);}
    }

    private void runFlow(boolean trace,String cut)throws Exception{
        String key="coop.crSettlementV1",previous=System.getProperty(key);
        var old=Global.getSector();var settings=Global.getSettings();var factory=Global.getFactory();
        try(var log=new CoopAssetPairTrace(trace)){
            if(cut.equals("defaults"))System.clearProperty(key);else System.setProperty(key,"true");
            var loss=sealAndSend(cut);
            var disk=new Coop274LossPumpTest.Disk();
            disk.put("coop.campaignId","c1");disk.put("coop.seedString","seed-a");
            try(var owner=new Coop274LossPumpTest.Rig(disk)){
                owner.session.guestAcceptHandshake(loss.sessionId(),lease);
                var hull=new Hull(false);install(owner,hull);
                CoopBattleAssetAudit.roster(owner.session,ROUND);
                assertEquals(1,packets.size());
                var fee=packets.get(0);
                assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(book));
                if(cut.equals("early")){owner.bridge.handle(fee);assertEquals(0,hull.writes);}
                if(cut.equals("direct")){
                    var body=new org.json.JSONObject(CoopMessages.payload(loss).requiredString("body"));
                    var msg=new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,loss.sessionId(),9,0,
                            body.getJSONObject("loss").getString("payload"),loss.senderId());
                    var method=CoopNetPump.class.getDeclaredMethod("handleAllyBattleResult",CoopMessages.Message.class);
                    method.setAccessible(true);method.invoke(owner.pump,msg);assertEquals(.81f,hull.hull,.00001f);
                }
                owner.bridge.handle(loss);
                assertEquals(cut.equals("included")?.575f:.7f,hull.cr,.00001f);assertEquals(.81f,hull.hull,.0001f);
                assertEquals(1,owner.acks());
                assertTrue(Boolean.TRUE.equals(disk.get(owner.receipt(ROUND))));
                int tacticalWrites=hull.writes;
                assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(disk));
                System.setProperty(key,"false");
                assertFalse(CoopCrGuard.canResume(disk));
                if(cut.equals("defaults"))System.clearProperty(key);else System.setProperty(key,"true");
                switch(cut){
                    case "replaced","nextRound","recovered" -> {
                        var checkHull=hull;
                        if(cut.equals("replaced")){
                            checkHull=new Hull(false);checkHull.hull=.81f;install(owner,checkHull);
                        }
                        if(cut.equals("nextRound"))CoopBattleAssetAudit.roster(owner.session,ROUND+"-2");
                        if(cut.equals("recovered"))hull.cr=.78f;
                        int w=checkHull.writes;
                        owner.bridge.handle(fee);owner.bridge.handle(fee);
                        assertEquals(w,checkHull.writes);
                        assertTrue(owner.net.sent.stream().noneMatch(m->m.payloadJson().contains("CR_ACK")));
                        assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(disk));return;
                    }
                    case "staleLease"->{
                        owner.session.guestAcceptHandshake(loss.sessionId(),"new-lease");
                        owner.bridge.handle(fee);assertEquals(tacticalWrites,hull.writes);
                        owner.session.guestAcceptHandshake(loss.sessionId(),lease);
                    }
                    case "sameBalance","lostFact"->{
                        boolean before=cut.equals("sameBalance");
                        hull.interruptBefore=before;
                        if(!before)hull.postWrite=()->{disk.fail=true;disk.failKey=CoopCrGuard.KEY;};
                        try{owner.bridge.handle(fee);}catch(IllegalStateException expected){
                            assertTrue(expected.getMessage().contains(before?"cut before":"temporarily unavailable"));
                        }
                        disk.fail=false;
                        assertEquals(tacticalWrites+(before?0:1),hull.writes);
                        assertEquals(before?.7f:.575f,hull.cr,.00001f);
                        if(before)hull.cr=.575f; // Same balance, different source.
                        owner.bridge.handle(fee);owner.bridge.handle(fee);
                        assertEquals(tacticalWrites+(before?0:1),hull.writes);
                        assertEquals(1,owner.acks());
                        assertTrue(owner.net.sent.stream().noneMatch(m->m.payloadJson().contains("CR_ACK")),
                                "Numerical equality alone is not a write witness");
                        assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(disk));
                        return;
                    }
                    case "before","after"->{
                        if(cut.equals("before")){disk.fail=true;disk.failKey=CoopCrGuard.KEY;}
                        else hull.interruptAfter=true;
                        try{owner.bridge.handle(fee);}catch(IllegalStateException expected){
                            assertTrue(expected.getMessage().contains("temporarily unavailable")||expected.getMessage().contains("cut after"));
                        }
                        disk.fail=false;
                        assertEquals(tacticalWrites+(cut.equals("before")?0:1),hull.writes);
                        assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(disk));
                    }
                }
                owner.bridge.handle(fee);
                assertEquals(cut.equals("deployed")?.600f:.575f,hull.cr,.00001f,"native adjustment missing from original");
                assertEquals(tacticalWrites+(cut.equals("included")?0:1),hull.writes);
                if(cut.equals("cold"))restart(disk,fee,lease);
                if(cut.equals("renewed")){
                    var guestSector=Global.getSector();
                    var oldAck=owner.net.sent.stream().filter(m->m.payloadJson().contains("CR_ACK")).findFirst().orElseThrow();
                    String player=owner.session.localPlayerId();
                    Global.setSector(world);
                    assertTrue(hostSeat.peerRegistry().markReconnecting(player));
                    hostSeat.peerRegistry().markHandshakeValidated(player,hostSeat.sessionId());
                    String next=hostSeat.peerRegistry().peerSessionId(player);assertNotEquals(lease,next);
                    var bus=new RecordingNetService(CoopConnectionRole.HOST);
                    bus.connectedPeerIds.add(player);
                    service=new CoopSharedRewardService(bus,hostSeat);
                    service.handle(new CoopMessages.Message(oldAck.type(),oldAck.sessionId(),oldAck.seq(),oldAck.sentAtMillis(),oldAck.payloadJson(),player));
                    assertThrows(IllegalStateException.class,()->CoopCrGuard.verifyArchive(book));
                    service.tick();
                    var resends=bus.strictRoutes.get(player).stream().filter(m->m.payloadJson().contains("CR_STATE")).toList();
                    assertEquals(1,resends.size());
                    var replay=resends.get(0);
                    packets=List.of(new CoopMessages.Message(replay.type(),replay.sessionId(),replay.seq(),replay.sentAtMillis(),replay.payloadJson(),hostSeat.localPlayerId()));
                    Global.setSector(guestSector);
                    owner.session.guestAcceptHandshake(hostSeat.sessionId(),next);
                }
                assertEquals(.81f,hull.hull,.00001f);
                assertEquals(1,packets.size());
                int writes=hull.writes;
                hull.cr=.31f;
                owner.bridge.handle(loss);owner.bridge.handle(packets.get(0));
                assertEquals(.31f,hull.cr);assertEquals(writes,hull.writes);
                var ack=owner.net.sent.stream().filter(m->m.payloadJson().contains("CR_ACK")).toList();
                assertEquals(2,ack.size());
                Global.setSector(world);
                if(cut.equals("delayedAck"))ack=ack.subList(1,2);
                for(var packet:ack)service.handle(new CoopMessages.Message(packet.type(),packet.sessionId(),packet.seq(),
                        packet.sentAtMillis(),packet.payloadJson(),owner.session.localPlayerId()));
                CoopCrGuard.canPublish(book);CoopCrGuard.canPublish(disk);
                CoopCrGuard.verifyArchive(book);CoopCrGuard.verifyArchive(disk);
                disk.put("coop.seedString","other-branch");
                assertThrows(IllegalStateException.class,()->CoopCrGuard.verifyArchive(disk));
            }
        }finally{
            Global.setSector(old);Global.setSettings(settings);Global.setFactory(factory);
            if(previous==null)System.clearProperty(key);else System.setProperty(key,previous);
        }
    }

    private static void restart(Map<String,Object> disk,CoopMessages.Message fee,String lease)throws Exception{
        var path=java.nio.file.Files.createTempFile("g01-v1",".properties");
        try{
            var fields=new java.util.Properties();
            fields.putAll((Map<?,?>)disk.get(CoopCrGuard.KEY));
            fields.setProperty("lease",lease);fields.setProperty("packet",fee.payloadJson());
            try(var out=java.nio.file.Files.newOutputStream(path)){fields.store(out,"test");}
            for(int i=0;i<2;i++){
                var child=new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-Xmx196m","-cp",
                        System.getProperty("java.class.path"),Reload.class.getName(),path.toString())
                        .redirectErrorStream(true).start();
                try{
                    assertTrue(child.waitFor(30,java.util.concurrent.TimeUnit.SECONDS));
                    String report=new String(child.getInputStream().readAllBytes());
                    assertEquals(0,child.exitValue(),report);
                    assertTrue(report.contains("fee=ACK writes=0 base=0.31"),report);
                    System.out.println("G01 cold reader "+i+" pid="+child.pid()+" fee=ACK writes=0 base=0.31");
                }finally{child.destroyForcibly();}
            }
        }finally{java.nio.file.Files.deleteIfExists(path);}
    }
    public static final class Reload{
        public static void main(String[] args)throws Exception{
            System.setProperty("coop.crSettlementV1","true");
            var props=new java.util.Properties();
            try(var in=java.nio.file.Files.newInputStream(java.nio.file.Path.of(args[0]))){props.load(in);}
            String lease=(String)props.remove("lease"),payload=(String)props.remove("packet");
            var disk=new Coop274LossPumpTest.Disk();
            disk.put("coop.campaignId","c1");disk.put("coop.seedString","seed-a");
            disk.put(CoopCrGuard.KEY,new LinkedHashMap<>(props));
            CoopCrGuard.canPublish(disk);
            try(var owner=new Coop274LossPumpTest.Rig(disk)){
                owner.session.guestAcceptHandshake("session-a",lease);
                var hull=new Hull(false);hull.cr=.31f;install(owner,hull);
                owner.bridge.handle(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,"session-a",90,0,payload,"host-player"));
                assertEquals(0,hull.writes);assertEquals(.31f,hull.cr);
                assertEquals(1,owner.net.sent.stream().filter(m->m.payloadJson().contains("CR_ACK")).count());
                System.setProperty("coop.crSettlementV1","false");
                assertTrue(CoopCrGuard.canResume(disk));
                System.out.println("fee=ACK writes=0 base="+hull.cr);
            }
        }
    }
}

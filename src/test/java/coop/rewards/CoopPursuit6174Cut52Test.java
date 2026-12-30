package coop.rewards;

import com.fs.starfarer.api.*;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.net.*;
import coop.save.*;
import coop.session.CoopPlayerInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopCrossRoundRecovery285Test.*;
import static coop.rewards.CoopRoundCustody033Test.enemy;
import static coop.rewards.CoopRoundPayout52Test.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPursuit6174Cut52Test {
    @Test void f41SixOpeningAndOnePursuitShipThroughTwoReadsOfOneCommonGeneration(@TempDir Path dir)throws Exception{
        var factory=Global.getFactory();var settings=Global.getSettings();
        try(var p=new CoopD11BKExperienceTest.Game(2)){
            installShipFactory();
            var first=Set.of(p.host.id(),p.a.id());var next=Set.of(p.host.id());
            var s=p.host.rewards;
            var b=Coop274RecoverySettlementTest.battle();
            s.bindRecoveryEncounter(b,"opening",first,"");
            observe(s,b,"opening",p.a,"A1");
            var losses=new ArrayList<>(List.of(enemy("6168"),enemy("616a"),enemy("616c"),enemy("616e"),enemy("6170"),enemy("6172")));
            s.nativeLosses(b,losses);s.finishRecoveryRound(b);
            assertEquals(first,s.freezeHostedParticipation(b,"opening",true));
            s.bindRecoveryEncounter(b,"pursuit",next,"",true);
            var single=enemy("6174");
            losses.add(single);s.nativeLosses(b,losses);s.finishRecoveryRound(b);
            assertEquals(next,s.freezeHostedParticipation(b,"pursuit",true));
            s.inNativeEncounter(b,"",()->s.captureShips(losses,p.host.world.ships::addAll,next));
            assertEquals(List.of("6174"),ids(p.host));
            s.inNativeEncounter(b,"",()->s.captureShips(List.of(single),x->fail("duplicate native transfer"),next));
            assertEquals(2,pools(p.host).size());
            var opening=pools(p.host).stream().filter(x->players(x).equals(first)).findFirst().orElseThrow();
            var solo=pools(p.host).stream().filter(x->players(x).equals(next)).findFirst().orElseThrow();
            var items=CoopRewardPoolSettlement.itemIds(opening.getJSONArray("items"));
            assertEquals(6,items.size());
            String firstId=opening.getString("id"),childId=solo.getString("id");
            s.submitChoice(firstId,Set.of());p.deliver(p.host,p.a);
            p.a.rewards.submitChoice(firstId,items);p.deliver(p.a,p.host);
            var replay=p.host.net.queue.stream().filter(w->w.to().equals(p.a.id())).toList();
            p.deliver(p.host,p.a);
            for(var w:replay)p.a.rewards.handle(w.message());
            denyChild(p.a,childId);
            assertEquals(6,ids(p.a).size());
            assertFalse(ids(p.a).contains("6174"));
            p.a.world.credits.set(231);
            var a=CoopGuestSnapshotFactory.capture(p.a.world.sector,p.host.session.sessionId(),p.a.id(),"A","campaign","seed",81L);
            assertEquals(ids(p.a),a.getShips().stream().map(CoopGuestSnapshot.Ship::getFleetMemberId).sorted().toList());
            p.host.use();
            var saved=p.host.world.saved;
            String generation=CoopPayoutCut52Test.publish(saved,a,p.host.session.peerRegistry().find(p.a.id()).orElseThrow().peerSessionId());
            // Engine-owned hulls use the existing campaign descriptors in this fixture.
            var file=dir.resolve("room.xml");
            var disk=new LinkedHashMap<String,Object>();
            disk.put("room",saved);disk.put("host",p.host.id());disk.put("guest",p.a.id());
            disk.put("fleet",new ArrayList<>(p.host.world.ships.stream().map(CoopSharedRewardService::encodeCareerShip).toList()));
            Files.writeString(file,new XStream(new DomDriver()).toXML(disk));
            for(int i=0;i<2;i++){
                var cmd=new ArrayList<>(List.of(System.getProperty("java.home")+"/bin/java","-Xmx210m","-noverify","-Djava.awt.headless=true"));
                for(String pkg:List.of("java.util","java.lang","java.lang.reflect","java.text"))
                    cmd.add("--add-opens=java.base/"+pkg+"=ALL-UNNAMED");
                cmd.addAll(List.of("--add-opens=java.desktop/java.awt=ALL-UNNAMED","--add-opens=java.desktop/java.awt.font=ALL-UNNAMED"));
                cmd.addAll(List.of("-cp",System.getProperty("java.class.path"),Cold.class.getName(),
                        file.toString(),generation,childId));
                var log=dir.resolve("cold-"+i+".log");
                var child=new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
                try{
                    assertTrue(child.waitFor(30,TimeUnit.SECONDS));
                    String read=Files.readString(log);
                    assertEquals(0,child.exitValue(),read);
                    assertTrue(read.contains("6174 H=1 A=0"),read);
                    System.out.println("F41 generation="+generation+" pid="+child.pid()+" 6174 H=1 A=0");
                }finally{child.destroyForcibly();}
            }
        }finally{Global.setSettings(settings);Global.setFactory(factory);}
    }
    private static void denyChild(End a,String id){
        a.use();
        for(int i=0;i<2;i++){
            assertFalse(a.rewards.requestPendingPool(id));
            assertThrows(IllegalArgumentException.class,()->a.rewards.submitChoice(id,Set.of("ship-6174")));
        }
    }
    public static class Cold {
        @SuppressWarnings("unchecked") public static void main(String[] args)throws Exception{
            var disk=(Map<String,Object>)new XStream(new DomDriver()).fromXML(Files.readString(Path.of(args[0])));
            var book=(Map<String,Object>)disk.get("room");
            assertEquals(args[1],book.get("coop.room.saveGeneration.v3"));
            assertTrue(CoopNetPump.verifySavedRoom(book));
            installShipFactory();
            var h=new End();var a=new End();
            h.session.startHost("H");a.session.startGuest("A");
            h.session.adoptLocalPlayerId((String)disk.get("host"));a.session.adoptLocalPlayerId((String)disk.get("guest"));
            h.session.hostAcceptGuest(new CoopPlayerInfo(a.id(),"A"));
            a.session.guestAcceptLobby(h.session.provisionalLobbyId(),new CoopPlayerInfo(h.id(),"H"));
            a.session.guestAcceptHandshake(h.session.hostAcceptHandshake(),"new");
            h.init(CoopConnectionRole.HOST);a.init(CoopConnectionRole.GUEST);
            h.world.saved.putAll(book);
            var image=CoopGuestSnapshotStore.savedPlayers(book,false).get(a.id());
            assertEquals(6,image.getShips().size());
            for(var row:image.getShips())a.world.ships.add(enemy(row.getFleetMemberId()));
            h.use();
            var hulls=(List<String>)disk.get("fleet");
            assertEquals(1,hulls.size());
            for(var raw:hulls)CoopSharedRewardService.deliverCareerShip(h.world.fleet,"6174",raw);
            for(int i=0;i<2;i++){
                h.use();h.rewards.tick();
                a.use();for(var w:h.net.queue)if(w.to().equals(a.id()))a.rewards.handle(w.message());
                denyChild(a,args[2]);
                assertEquals(List.of("6174"),ids(h));
                assertEquals(6,ids(a).size());
                assertFalse(ids(a).contains("6174"));
            }
            System.out.println("6174 H=1 A=0");
        }
    }
}

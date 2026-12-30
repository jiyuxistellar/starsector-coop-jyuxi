package coop.net;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.util.MutableValue;
import coop.combat.CoopCancelledReplicaCut;
import coop.save.*;
import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.io.TempDir;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static coop.net.Coop274LossPumpTest.api;
import static coop.handshake.CoopChecksum.sha256Text;
import static org.junit.jupiter.api.Assertions.*;

/** F12. Replay the cancelled original exit through the real request/reply and marker checks.
 * The guest is a controlled wallet-only profile. Uses isolated temporary XML files, not complete game saves. */
class CoopCancelledReplicaSaveTest {
    private static CoopGuestSnapshot image(CoopCancelledReplicaCut fixture,long time){
        var data=new LinkedHashMap<String,Object>();
        var credits=new MutableValue(25_000f);
        var cargo=api(CargoAPI.class,(m,a)->switch(m){
            case "getCredits"->credits;case "getStacksCopy"->List.of();default->null;
        });
        var fleetData=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);
        var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getCargo"->cargo;case "getFleetData"->fleetData;default->null;
        });
        var sector=api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->fleet;case "getPersistentData"->data;default->null;
        });
        var s=CoopGuestSnapshotFactory.capture(sector,fixture.session,fixture.player,"B","campaign","seed",time);
        assertNotNull(s);assertTrue(CoopGuestFleetImage.recoverable(s));
        return s;
    }
    static class Scene implements CoopRoomSaveCut.Source {
        final CoopCancelledReplicaCut fixture;
        Scene(CoopCancelledReplicaCut fixture){this.fixture=fixture;}
        public void expire(long now){}
        public String state(long now){
            return coop.compat.CoopNexCommandLedger.json(Map.of("room",fixture.session,"hostSent",70L,
                    "peer/"+fixture.player,List.of("CONNECTED","seed",sha256Text(fixture.lease))));
        }
        public boolean localSceneRequired(){return fixture.host.needsOriginalSceneForSave();}
    }
    private static XStream stream(){
        var xs=new XStream(new DomDriver());new coop.CoopModPlugin().configureXStream(xs);return xs;
    }
    @SuppressWarnings("unchecked")
    static String publish(CoopCancelledReplicaCut f,long time,String old,Path dir) throws Exception{
        var seat=f.player;var source=new Scene(f);
        var data=f.saved;
        var cut=new CoopRoomSaveCut();cut.inspect(data,source,time);
        var request=cut.request();
        var bind=CoopSaveExchange.binding(request,seat,f.lease);
        var proof=f.host.appliedReturnProof(seat,bind);
        assertEquals(128,proof.length());
        assertEquals("DELEGATED",f.owner.saveHold(bind,old));
        assertEquals("DELEGATED",f.owner.saveHold(CoopSaveExchange.binding(request,seat,f.lease+"old"),proof));
        var seats=Map.of(seat,new CoopSaveExchange.Seat(f.lease,2,1));
        var clock=new AtomicLong();var exchange=new CoopSaveExchange(f.session,request,"campaign","seed",seats,clock::get);
        var guest=new CoopGuestCut();
        var image=image(f,time);
        exchange.collect(id->{
            var probe=CoopJson.parseObject(exchange.probe(id,34L,proof));
            var current=(String)probe.get("bind");
            assertEquals(bind,current);
            assertEquals("",f.owner.saveHold(current,(String)probe.get("appliedReturn")));
            assertTrue(guest.start(f.session,request,current,34L,time,image));
            exchange.accept(new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,f.session,51L,time,
                    CoopSaveExchange.response(request,seat,f.lease,image,34L),seat),2,time);
        },()->{},()->clock.addAndGet(CoopSaveExchange.LIMIT));
        exchange.validate(seats);
        CoopGuestSnapshotStore.bindSession(f.session);
        exchange.stage(data,(actor,reply)->CoopGuestSnapshotStore.publish(actor,reply.image()));
        assertTrue(CoopGuestSnapshotStore.writeInto(data));
        cut.peers(exchange.proofs(data));cut.capture(data,source,()->time);
        var hFile=dir.resolve(time+"-host.xml");var bFile=dir.resolve(time+"-B.xml");
        Files.writeString(hFile,stream().toXML(data));cut.finish(true);
        var receipts=exchange.publication();receipts.sent(70L);
        assertFalse(receipts.complete());
        assertTrue(CoopRoomSaveCut.intact(data));
        assertTrue(guest.commit(f.session,request));guest.verify(image);
        Files.writeString(bFile,stream().toXML(image));
        for(int attempt=0;attempt<2;attempt++){
            var fresh=(Map<String,Object>)stream().fromXML(Files.readString(hFile));
            var wallet=(CoopGuestSnapshot)stream().fromXML(Files.readString(bFile));
            assertTrue(CoopRoomSaveCut.intact(fresh));assertEquals(request,fresh.get(CoopRoomSaveCut.PAIR));
            assertEquals(image.encodeBody(),wallet.encodeBody());
            assertEquals(wallet.encodeBody(),CoopGuestSnapshotStore.savedPlayers(fresh,false).get(seat).encodeBody());
        }
        assertFalse(receipts.record(f.session,request,70L,seat,old,CoopMessages.CHECKPOINT_RESULT_SAVED));
        assertTrue(receipts.record(f.session,request,70L,seat,bind,CoopMessages.CHECKPOINT_RESULT_SAVED));
        assertTrue(receipts.complete());
        assertFalse(guest.commit(f.session,request));
        var saved=CoopGuestSnapshotStore.savedPlayers(data,false).get(seat);
        assertEquals(25000,saved.getCredits(),.01);assertEquals(time,saved.getCapturedAtMillis());
        assertEquals(request,data.get(CoopRoomSaveCut.PAIR));
        return proof;
    }
    @Test void uncommittedBNeedsOwnMapExitAndFreshProofOnEachGeneration(@TempDir Path dir) throws Exception{
        try(var f=new CoopCancelledReplicaCut()){
            String old=CoopSaveExchange.binding("expired",f.player,f.lease);
            assertEquals("",f.host.appliedReturnProof(f.player,old));
            assertEquals("DELEGATED",f.owner.saveHold(old,""));
            f.acknowledge();
            var first=publish(f,65001,"",dir);String generation=(String)f.saved.get(CoopRoomSaveCut.PAIR);
            var second=publish(f,66001,first,dir);
            assertNotEquals(first,second);assertNotEquals(generation,f.saved.get(CoopRoomSaveCut.PAIR));
            var bind=CoopSaveExchange.binding("third",f.player,f.lease);
            var proof=f.host.appliedReturnProof(f.player,bind);
            assertEquals("",f.owner.saveHold(bind,proof));
            f.pendingSurvivors();
            assertEquals("DELEGATED",f.owner.saveHold(bind,proof));
            assertTrue(CoopRoomSaveCut.intact(f.saved));
            System.out.println("F12 H/A/B owner exit ACK, two cut bindings, H/B XStream files read twice, pending survivor held");
        }finally{CoopGuestSnapshotStore.clear();}
    }
}

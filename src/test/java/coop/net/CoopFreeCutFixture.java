package coop.net;

import coop.combat.*;
import coop.save.*;
import coop.session.CoopSessionState;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static coop.handshake.CoopChecksum.sha256Text;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

/** Use the actual paired-cut code with controlled receipts; two independent XML owners per generation. */
public final class CoopFreeCutFixture {
    private CoopFreeCutFixture() {}
    @SuppressWarnings("unchecked")
    public static void publish(CoopSessionState h,CoopBattleBridge bridge,Map<String,Object> data,
                               Map<String,CoopGuestSnapshot> images,long time,boolean held,
                               java.util.function.Consumer<Map<String,CoopGuestSnapshot>> readback) {
        var seats=new TreeMap<String,CoopSaveExchange.Seat>();
        var facts=new TreeMap<String,Object>();
        String room=h.sessionId();
        facts.put("room",room);facts.put("hostSent",70L);
        for(String id:images.keySet()){
            var lease=h.peerRegistry().peerSessionId(id);
            seats.put(id,new CoopSaveExchange.Seat(lease,2,1));
            facts.put("peer/"+id,List.of("CONNECTED","seed",sha256Text(lease)));
        }
        var source=new CoopRoomSaveCut.Source(){
            public void expire(long now){}
            public String state(long now){return json(facts);}
            public boolean localSceneRequired(){return bridge.needsOriginalSceneForSave();}
        };
        var cut=new CoopRoomSaveCut();
        var prior=data.get(CoopRoomSaveCut.PAIR);
        cut.inspect(data,source,time);
        String request=cut.request();
        assertNotEquals(prior,request);
        var clock=new AtomicLong();
        var exchange=new CoopSaveExchange(room,request,"campaign","seed",seats,clock::get);
        var guests=new HashMap<String,CoopGuestCut>();
        try{
            CoopGuestSnapshotStore.clear();
            exchange.collect(id->{
                var lease=seats.get(id).lease();
                var msg=CoopJson.parseObject(exchange.probe(id,34L));
                var guest=new CoopGuestCut();
                assertTrue(guest.start(room,request,(String)msg.get("bind"),34L,time,images.get(id)));
                guests.put(id,guest);
                var body=CoopSaveExchange.response(request,id,lease,images.get(id),34L);
                exchange.accept(new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,room,51L,time,body,id),2,time);
            },()->{},()->clock.addAndGet(CoopSaveExchange.LIMIT));
            exchange.validate(seats);
            CoopGuestSnapshotStore.bindSession(room);
            exchange.stage(data,(owner,reply)->CoopGuestSnapshotStore.publish(owner,reply.image()));
            assertTrue(CoopGuestSnapshotStore.writeInto(data));
            cut.peers(exchange.proofs(data));cut.capture(data,source,()->time);
            var xml=stream().toXML(data);cut.finish(true);
            var ack=exchange.publication();ack.sent(70);
            guests.forEach((id,g)->{
                assertTrue(g.commit(room,request));g.verify(images.get(id));
                assertTrue(ack.record(room,request,70L,id,CoopSaveExchange.binding(request,id,seats.get(id).lease()),
                        CoopMessages.CHECKPOINT_RESULT_SAVED));
            });
            assertTrue(ack.complete());
            for(int pass=1;pass<=2;pass++) {
                var restored=(Map<String,Object>)stream().fromXML(xml);
                assertTrue(CoopNetPump.verifySavedRoom(restored));
                assertEquals(request,restored.get(CoopRoomSaveCut.PAIR));
                assertEquals(held,CoopFreeSoloLedger.verifyArchive(restored));
                assertEquals(data.get(CoopFreeSoloLedger.KEY),restored.get(CoopFreeSoloLedger.KEY));
                var snapshots=CoopGuestSnapshotStore.savedPlayers(restored,false);
                images.forEach((id,image)->assertEquals(image.encodeBody(),snapshots.get(id).encodeBody()));
                readback.accept(snapshots);
                if(held){
                    String priorFlag=System.setProperty("coop.soloFreeV1","false");
                    try {assertFalse(CoopNetPump.verifySavedRoom(restored));}
                    finally {if(priorFlag==null)System.clearProperty("coop.soloFreeV1");else System.setProperty("coop.soloFreeV1",priorFlag);}
                    assertThrows(IllegalStateException.class,()->CoopNetPump.localSaveMarker(restored));
                    var missing=new LinkedHashMap<>(restored);missing.remove("coop.rewardBattlePermits.v1");
                    assertFalse(CoopNetPump.verifySavedRoom(missing));
                    restored.put("coop.campaignId","wrong");assertFalse(CoopNetPump.verifySavedRoom(restored));
                    restored.put("coop.campaignId","campaign");restored.put("coop.seedString","other");
                    assertFalse(CoopNetPump.verifySavedRoom(restored));
                    restored.put("coop.seedString","seed");
                }
                restored.remove(CoopFreeSoloLedger.KEY);
                assertFalse(CoopNetPump.verifySavedRoom(restored),"old reader must not ignore the new cut domain");
            }
        }finally{CoopGuestSnapshotStore.clear();}
    }
    private static XStream stream(){
        var xs=new XStream(new DomDriver());new coop.CoopModPlugin().configureXStream(xs);return xs;
    }
}

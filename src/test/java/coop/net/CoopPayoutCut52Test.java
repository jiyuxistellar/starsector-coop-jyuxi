package coop.net;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

public class CoopPayoutCut52Test {
    @ParameterizedTest @ValueSource(strings={"coop.applyingSharedLoss:","coop.appliedSharedLoss:"})
    void f17LostWriteCannotForgetAnOriginalOrDeleteAReturnedHull(String dropped)throws Exception {
        var disk=new Coop274LossPumpTest.Disk(){
            boolean lost;
            @Override public Object put(String key,Object value){
                if(!lost && key.startsWith(dropped)){ lost=true;return null; }
                return super.put(key,value);
            }
        };
        try(var r=new Coop274LossPumpTest.Rig(disk)){
            String round=coop.combat.CoopBattleIdentity.createId(r.session.sessionId(),r.session.remotePlayerId(),719);
            String intent="coop.applyingSharedLoss:shared:"+round+":"+r.session.localPlayerId();
            var packet=r.message(round,true);
            r.bridge.handle(packet);
            assertTrue(disk.lost);
            assertEquals(0,r.acks());
            if(dropped.startsWith("coop.applying")){
                assertEquals(0,r.fleet.removed,"no write-ahead intent");
                assertTrue(r.fleet.present);
            } else {
                assertEquals(1,r.fleet.removed);
                assertTrue(disk.containsKey(intent),"lost receipt must retain the exact proof");
                r.fleet.present=true;
            }
            r.bridge.handle(packet);
            assertEquals(1,r.acks());
            assertEquals(1,r.fleet.removed);
            assertEquals(true,disk.get(r.receipt(round)));
            r.fleet.present=true;
            r.bridge.handle(packet);
            assertTrue(r.fleet.present);
            assertEquals(1,r.fleet.removed);
        }
    }

    public static void applyAndReplayLoss(CoopNetService net,coop.session.CoopSessionState session,
            CoopMessages.Message packet,Runnable rescue)throws Exception {
        session.recordSeedLock(123L,"seed","fp");session.releaseLobby();
        try(var pump=new CoopNetPump(net,session,()->1000L)){
            var bridge=(coop.combat.CoopBattleBridge)Coop274LossPumpTest.field(pump,"battleBridge");
            bridge.handle(packet);
            rescue.run();
            bridge.handle(packet);
        } finally {coop.ui.CoopSessionIntelFeed.uninstall();}
    }

    // Contribute the actual guest campaign image to the same host cut,
    // including the response digest and the authenticated lease.
    public static String publish(Map<String,Object> data,coop.save.CoopGuestSnapshot guest,String lease){
        var cut=new CoopRoomSaveCut();
        String sid=guest.getSessionId(),owner=guest.getPlayerId();
        var source=new CoopRoomSaveCutTest.Source(){
            @Override public String state(long now){
                return coop.compat.CoopNexCommandLedger.json(Map.of("room",sid,"hostSent",72L,
                        "peer/"+owner,List.of("CONNECTED","seed",coop.handshake.CoopChecksum.sha256Text(lease))));
            }
        };
        cut.inspect(data,source,100L);
        var seats=Map.of(owner,new CoopSaveExchange.Seat(lease,2,20));
        var ex=new CoopSaveExchange(sid,cut.request(),guest.getCampaignId(),guest.getSeedString(),seats,()->101L);
        ex.collect(id->ex.probe(owner,72L),()->ex.accept(new CoopMessages.Message(
                CoopMessages.Type.SAVE_CUT_REPLY,sid,21,101,
                CoopSaveExchange.response(cut.request(),owner,lease,guest,72L),owner),2,101),()->fail("missing guest"));
        ex.validate(seats);
        coop.save.CoopGuestSnapshotStore.clear();
        try{
            coop.save.CoopGuestSnapshotStore.bindSession(sid);
            ex.stage(data,(who,reply)->coop.save.CoopGuestSnapshotStore.publish(who,reply.image()));
            assertTrue(coop.save.CoopGuestSnapshotStore.writeInto(data));
            cut.peers(ex.proofs(data));
            cut.capture(data,source,()->102L);
            cut.finish(true);
            assertTrue(CoopNetPump.verifySavedRoom(data));
            return (String)data.get(CoopRoomSaveCut.PAIR);
        }finally{coop.save.CoopGuestSnapshotStore.clear();}
    }

    @ParameterizedTest @ValueSource(strings={"coop.sharedBattleXp.v1","coop.sharedBattleXpReceipts.v1","coop.sharedBattleXpReports.v1"})
    void f02SharedExperienceEntryMustBelongToTheSameSaveGeneration(String key) {
        var cut=new CoopRoomSaveCut();
        var source=new CoopRoomSaveCutTest.Source();
        var saved=new LinkedHashMap<String,Object>();
        var journal=new LinkedHashMap<String,String>();
        saved.put(key,journal);
        journal.put("battle","old");
        cut.capture(saved,source,()->100L);
        cut.finish(true);
        assertTrue(CoopRoomSaveCut.intact(saved));
        journal.put("battle","other");
        assertFalse(CoopRoomSaveCut.intact(saved),"a different XP state must not match the same published cut");
        journal.put("battle","old");
        assertTrue(CoopRoomSaveCut.intact(saved));
        saved.remove(key);
        assertFalse(CoopRoomSaveCut.intact(saved));
    }
}

package coop.rewards;
import coop.net.*;
import coop.session.CoopPlayerInfo;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopD11BKExperienceTest.*;
import static coop.rewards.CoopRewardCampaignLedger.*;

class CoopSessionReceipt25Test {
    private static final String OUT="coop.sharedRewardAssetOutbox.v1";
    private static CoopMessages.Message last(CoopD11AHRewardAuthorityTest.End end,String action){
        return end.net.sent.stream().filter(m->action.equals(body(m).getString("action"))).reduce((a,b)->b).orElseThrow();
    }
    private static CoopMessages.Message earn(Game p){
        var roster=Set.of(p.a.id());
        var id=p.permit(roster);
        p.cargo(id,roster);p.deliver(p.a,p.host);p.deliver(p.host,p.a);
        p.a.use();p.a.rewards.tick();
        assertEquals(20f,p.a.world.cargoItems.get("supplies"));
        var original=last(p.a,"ASSETS");
        assertEquals(1,body(original).getJSONArray("receipts").length());
        return original;
    }
    private static Map<?,?> ledger(CoopD11AHRewardAuthorityTest.End e,String key){
        return (Map<?,?>)e.world.saved.getOrDefault(key,Map.of());
    }
    @Test void oldSessionCannotClearPendingReceiptOrCreateDeliveryWhenOwnerReturns(){
        try(var p=new Game(3)){
            var assets=earn(p);
            var state=last(p.host,"STATE");
            p.host.use();p.host.rewards.handle(assets);
            var ack=last(p.host,"ASSET_ACK");
            var pending=Map.copyOf(ledger(p.a,OUT));assertEquals(1,pending.size());
            String signed=body(assets).getJSONArray("receipts").getString(0);
            assertEquals("APPLIED",ledger(p.host,DELIVERIES).get(p.a.id()+":"+signed));
            String h=p.host.id(),a=p.a.id(),b=p.b.id();
            p.host.session.startHost("H2");p.host.session.adoptLocalPlayerId(h);
            for(var e:p.guests){
                String owner=e.id();e.session.startGuest("returned");e.session.adoptLocalPlayerId(owner);
                p.host.session.hostAcceptGuest(new CoopPlayerInfo(owner,"renamed"),2);
                String session=p.host.session.hostAcceptHandshakeForPeer(owner);
                e.session.guestAcceptLobby(p.host.session.provisionalLobbyId(),new CoopPlayerInfo(h,"H2"));
                e.session.guestAcceptHandshake(session,p.host.session.peerRegistry().peerSessionId(owner));
                e.init(CoopConnectionRole.GUEST);
            }
            p.host.init(CoopConnectionRole.HOST);
            assertEquals(a,p.a.id());assertEquals(b,p.b.id());assertNotEquals(assets.sessionId(),p.a.session.sessionId());
            var oldSnapshot=Map.copyOf(ledger(p.host,ASSETS));
            for(int i=0;i<4;i++){
                p.host.use();p.host.rewards.handle(assets);assertTrue(p.host.net.sent.isEmpty());
                p.a.use();p.a.rewards.handle(state);p.a.rewards.handle(ack);
                assertEquals(pending,ledger(p.a,OUT));
                p.b.use();p.b.rewards.handle(state);assertTrue(p.b.world.cargoItems.isEmpty());
            }
            assertEquals(oldSnapshot,ledger(p.host,ASSETS));
            p.a.use();p.a.rewards.tick();
            var retry=last(p.a,"ASSETS");
            assertEquals(p.host.session.sessionId(),retry.sessionId());
            assertEquals(body(assets).toString(),body(retry).toString());
            p.host.use();p.host.rewards.handle(retry);p.host.rewards.handle(retry);
            var current=last(p.host,"ASSET_ACK");
            p.a.use();p.a.rewards.handle(current);p.a.rewards.handle(current);
            assertTrue(ledger(p.a,OUT).isEmpty());assertEquals(1,ledger(p.host,DELIVERIES).size());
            assertEquals(20f,p.a.world.cargoItems.get("supplies"));assertTrue(p.b.world.cargoItems.isEmpty());
            assertTrue(p.host.world.cargoItems.isEmpty());
            System.out.println("WX4 stable IDs, real old envelope x4 ignored, current retry x2 acknowledged, A20 B0 H0, delivery=1");
        }
    }
    @Test void changedInventoryCannotBorrowAnAlreadyAcknowledgedRevision(){
        try(var p=new Game(3)){
            var assets=earn(p);p.host.use();p.host.rewards.handle(assets);
            var oldSnapshot=Map.copyOf(ledger(p.host,ASSETS));
            var delivered=Map.copyOf(ledger(p.host,DELIVERIES));
            var changed=body(assets);
            changed.getJSONObject("inventory").put("credits",711111);
            int sent=p.host.net.sent.size();
            assertThrows(IllegalArgumentException.class,()->p.host.rewards.handle(message(p.a,changed)));
            assertEquals(sent,p.host.net.sent.size());
            assertEquals(oldSnapshot,ledger(p.host,ASSETS));assertEquals(delivered,ledger(p.host,DELIVERIES));
            p.host.rewards.handle(assets);assertEquals(sent+1,p.host.net.sent.size());
            assertEquals(20f,p.a.world.cargoItems.get("supplies"));
        }
    }
    @Test void laterConflictCannotPartiallyWriteAnEarlierItemOrAdvanceTheInventory(){
        try(var p=new Game(3)){
            var assets=earn(p);
            String first=body(assets).getJSONArray("receipts").getString(0);
            var receipts=new LinkedHashMap<String,String>();
            receipts.put(p.a.id()+":second","REVIEW");
            p.host.world.saved.put(DELIVERIES,receipts);
            p.host.use();int sent=p.host.net.sent.size();
            var report=body(assets);
            report.getJSONArray("receipts").put("second");
            var ledger=new CoopRewardCampaignLedger(p.host.net,p.host.session,(who,ack)->fail("premature ACK"));
            assertThrows(IllegalStateException.class,()->ledger.receiveAssets(p.a.id(),report));
            assertFalse(receipts.containsKey(p.a.id()+":"+first));
            assertEquals("REVIEW",receipts.get(p.a.id()+":second"));
            assertTrue(ledger(p.host,ASSETS).isEmpty());assertEquals(sent,p.host.net.sent.size());
            var duplicate=body(assets);
            duplicate.getJSONArray("receipts").put(first);
            assertThrows(IllegalArgumentException.class,()->ledger.receiveAssets(p.a.id(),duplicate));
            assertTrue(ledger(p.host,ASSETS).isEmpty());
        }
    }
}

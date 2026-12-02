package coop.rewards;

import com.fs.starfarer.api.*;
import coop.net.*;
import coop.rewards.CoopRewardJson.ObjectValue;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Status follows real pending offers/outboxes, never local capture debounce or unpaid grants. */
class CoopRewardAuthorityWaitStatusTest {
    private static final String POOLS="coop.sharedRewardPools.v1",OUTBOX="coop.sharedRewardAssetOutbox.v1";
    private static final class Connection implements CoopMessageTransport {
        final CoopMessageTransport delegate;boolean connected=true;
        Connection(CoopMessageTransport delegate){this.delegate=delegate;}
        public CoopConnectionRole role(){return delegate.role();}
        public boolean isConnected(){return connected&&delegate.isConnected();}
        public boolean isPeerConnected(String player){return connected&&delegate.isPeerConnected(player);}
        public int peerCapacity(){return delegate.peerCapacity();}
        public long nextSeq(){return delegate.nextSeq();}
        public void send(CoopMessages.Message message){delegate.send(message);}
        public void sendTo(String player,CoopMessages.Message message){delegate.sendTo(player,message);}
        public boolean sendToPeerIfConnected(String player,CoopMessages.Message message){return delegate.sendToPeerIfConnected(player,message);}
        public boolean sendDatagramToPeerIfConnected(String player,String message){return delegate.sendDatagramToPeerIfConnected(player,message);}
        public void setOutboundDiscardListener(CoopOutboundDiscardListener listener){delegate.setOutboundDiscardListener(listener);}
    }
    private static final class Rig implements AutoCloseable {
        final SettingsAPI settings=Global.getSettings();final Party party=new Party();final Connection connection=new Connection(party.a.net);
        Rig(){Global.setSettings(api(SettingsAPI.class,(name,args)->name.equals("getCurrentState")?GameState.CAMPAIGN:null));party.a.rewards=new CoopSharedRewardService(connection,party.a.session);}
        public void close(){party.close();Global.setSettings(settings);}
        String pendingOffer(){String ticket=party.permit(Set.of(party.a.id(),party.b.id()));party.cargo(ticket,Set.of(party.a.id(),party.b.id()));party.a.use();return ticket;}
        String ownerKey(){return party.host.id()+":"+party.a.id();}
        @SuppressWarnings("unchecked") Map<String,String> pools(){return (Map<String,String>)party.a.world.saved.get(POOLS);}
        @SuppressWarnings("unchecked") Map<String,String> outbox(){return (Map<String,String>)party.a.world.saved.get(OUTBOX);}
        void assetsSent(){
            String ticket=party.permit(Set.of(party.a.id()));party.cargo(ticket,Set.of(party.a.id()));party.deliver(party.a,party.host);party.deliver(party.host,party.a);
            party.a.use();assertFalse(party.a.rewards.awaitingAuthorityValidation(),"accepted grant and dirty inventory are local work until OUTBOX exists");
            party.a.rewards.tick();assertTrue(party.a.net.queue.stream().anyMatch(w->body(w.message()).getString("action").equals("ASSETS")));
        }
    }

    @Test void statusInspectionDoesNotCreateMissingJournalsAndHostNeverWaitsOnItself(){
        try(var rig=new Rig()){
            var p=rig.party;p.a.use();assertTrue(p.a.world.saved.isEmpty());
            assertFalse(p.a.rewards.awaitingAuthorityValidation());assertFalse(p.a.rewards.awaitingAuthorityValidation());assertTrue(p.a.world.saved.isEmpty());
            p.host.use();p.host.world.saved.put(POOLS,Map.of("fake",new ObjectValue().put("authority",p.a.id()).put("producer",p.host.id()).put("escrow","READY").put("accepted",false).toString()));
            p.host.world.saved.put(OUTBOX,Map.of(p.a.id()+":"+p.host.id(),new ObjectValue().put("action","ASSETS").put("player",p.host.id()).put("revision","1").toString()));
            Map<String,Object> before=new LinkedHashMap<>(p.host.world.saved);assertFalse(p.host.rewards.awaitingAuthorityValidation());assertEquals(before,p.host.world.saved);
            Global.setSector(null);assertFalse(p.a.rewards.awaitingAuthorityValidation());
        }
    }
    @Test void realProducerOfferWaitsUntilAcceptedStateButOrdinaryUnresolvedChoicesDoNot(){
        try(var rig=new Rig()){
            rig.pendingOffer();var p=rig.party;assertTrue(p.a.rewards.awaitingAuthorityValidation());
            var before=new LinkedHashMap<>(rig.pools());assertTrue(p.a.rewards.awaitingAuthorityValidation());assertEquals(before,rig.pools());
            p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();assertFalse(p.a.rewards.awaitingAuthorityValidation());
            var pool=p.pool();p.a.use();p.a.rewards.submitChoice(pool.getString("id"),Set.of("cargo-0"));
            assertFalse(p.a.rewards.awaitingAuthorityValidation(),"a local pending claim/another player's choice is not authority validation");
        }
    }
    @Test void dirtyCaptureAndUnacknowledgedLocalGrantWaitOnlyAfterActualAssetOutboxThenClearOnAck(){
        try(var rig=new Rig()){
            var p=rig.party;String ticket=p.permit(Set.of(p.a.id()));p.a.use();p.a.rewards.inBattle(ticket,()->{});
            assertFalse(p.a.rewards.awaitingAuthorityValidation(),"DIRTY capture debounce alone does not wait on host");
            rig.assetsSent();p.a.use();assertTrue(p.a.rewards.awaitingAuthorityValidation());
            assertTrue(new CoopSharedRewardService(rig.connection,p.a.session).awaitingAuthorityValidation(),"status survives service recreation from actual outbox");
            var before=new LinkedHashMap<>(rig.outbox());assertTrue(p.a.rewards.awaitingAuthorityValidation());assertEquals(before,rig.outbox());
            p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();assertFalse(p.a.rewards.awaitingAuthorityValidation());assertTrue(rig.outbox().isEmpty());
            assertEquals(20f,p.a.world.cargoItems.get("supplies"));assertTrue(p.host.world.cargoItems.isEmpty());
        }
    }
    @Test void disconnectedStatusClearsWithoutDeletingPendingIntentAndReconnectRestoresIt(){
        try(var rig=new Rig()){
            rig.pendingOffer();var p=rig.party;assertTrue(p.a.rewards.awaitingAuthorityValidation());
            var saved=new LinkedHashMap<>(rig.pools());rig.connection.connected=false;
            assertFalse(p.a.rewards.awaitingAuthorityValidation());assertEquals(saved,rig.pools());
            rig.connection.connected=true;assertTrue(p.a.rewards.awaitingAuthorityValidation());
            p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();assertFalse(p.a.rewards.awaitingAuthorityValidation());
            rig.assetsSent();p.a.use();assertTrue(p.a.rewards.awaitingAuthorityValidation());
            rig.connection.connected=false;assertFalse(p.a.rewards.awaitingAuthorityValidation());
            rig.connection.connected=true;assertTrue(p.a.rewards.awaitingAuthorityValidation());
        }
    }
    @Test void foreignProducerAuthorityIncompleteAndMalformedPoolsNeverBecomeCurrentAuthorityWait(){
        try(var rig=new Rig()){
            rig.pendingOffer();var p=rig.party;var entries=rig.pools();var entry=entries.entrySet().iterator().next();var original=entry.getValue();
            var row=new ObjectValue(original);row.put("producer",p.b.id());entries.put(entry.getKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            row=new ObjectValue(original);row.put("authority","another-host");entries.put(entry.getKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            row=new ObjectValue(original);row.put("escrow","CAPTURING");entries.put(entry.getKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            row=new ObjectValue(original);row.put("accepted",true);entries.put(entry.getKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            entries.put(entry.getKey(),"malformed");assertFalse(p.a.rewards.awaitingAuthorityValidation());
            entries.put(entry.getKey(),original);entries.put("invalid-historical-row","malformed");assertTrue(p.a.rewards.awaitingAuthorityValidation());
        }
    }
    @Test void onlyCurrentOwnerActualAssetOutboxCountsAndMalformedOrOtherHostReportsAreIgnored(){
        try(var rig=new Rig()){
            rig.assetsSent();var p=rig.party;p.a.use();var box=rig.outbox();String original=box.remove(rig.ownerKey());
            box.put("another-host:"+p.a.id(),original);assertFalse(p.a.rewards.awaitingAuthorityValidation());
            var row=new ObjectValue(original);row.put("player",p.b.id());box.put(rig.ownerKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            row=new ObjectValue(original);row.put("action","DIRTY");box.put(rig.ownerKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            row=new ObjectValue(original);row.put("revision","0");box.put(rig.ownerKey(),row.toString());assertFalse(p.a.rewards.awaitingAuthorityValidation());
            box.put(rig.ownerKey(),"malformed");assertFalse(p.a.rewards.awaitingAuthorityValidation());
            box.put(rig.ownerKey(),original);assertTrue(p.a.rewards.awaitingAuthorityValidation());
        }
    }
}

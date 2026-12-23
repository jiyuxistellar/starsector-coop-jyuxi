package coop.net;

import com.fs.starfarer.api.Global;
import coop.campaign.CoopCampaignReplicator;
import coop.campaign.CoopMissionBoardSync;
import coop.handshake.CoopHandshakeManifest;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.TestSessions;
import java.net.ServerSocket;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Actual loopback TCP endpoints. Session handshake/seed-lock transitions use production APIs,
 * not handshake wire negotiation. No engine renderer, native mission accept or remote PC is run.
 */
public final class MissionTcpRoom312 implements AutoCloseable {
    public static final String MISSION="shared-bar-offer";
    private static final CoopHandshakeManifest MANIFEST=new CoopHandshakeManifest(
            "0.98a-RC8","fixture-312","fixture-312","fixture-forks",List.of());
    public final AtomicLong now=new AtomicLong(10_000);
    public final List<End> ends=new ArrayList<>();
    public final End host;
    private final int port;

    /** Observation only; all attach, framing, authentication, queuing and IO are production code. */
    public static final class Net extends CoopNetService {
        public final List<CoopMessages.Message> received=new ArrayList<>();
        Net(AtomicLong now,int capacity){super(now::get,capacity);}
        @Override public Inbound pollInboundEntry(){
            var value=super.pollInboundEntry();
            if(value!=null)received.add(value.message());
            return value;
        }
    }
    public static final class End {
        public final CoopSessionState session;
        public final Net net;
        public final CoopNetPump pump;
        End(CoopSessionState session,Net net,AtomicLong now){
            this.session=session;this.net=net;
            pump=new CoopNetPump(net,session,now::get,()->MANIFEST,()->false);
        }
        public String id(){return session.localPlayerId();}
        public CoopCampaignReplicator replicator(){return pump.campaignReplicatorForBridge();}
        public CoopMissionBoardSync board(){return replicator().missionBoard();}
        public List<CoopMessages.Message> claims(){return net.received.stream().filter(m->
                m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT||m.type()==CoopMessages.Type.MISSION_CLAIM_REJECT).toList();}
    }

    public MissionTcpRoom312(int players)throws Exception{this(players,-1);}
    public MissionTcpRoom312(int players,int seedUnlockedSeat)throws Exception{
        this(players,seedUnlockedSeat,null,"seed-312");
    }
    public MissionTcpRoom312(List<String> guestIds,String seed)throws Exception{
        this(guestIds.size()+1,-1,guestIds,seed);
    }
    private MissionTcpRoom312(int players,int seedUnlockedSeat,List<String> guestIds,String seed)throws Exception{
        if(players<2||players>4)throw new IllegalArgumentException("two to four independent endpoints");
        Global.setSector(null);
        var hs=new CoopSessionState(TestSessions.sequencedIds("lobby-312","host-312","session-312"));
        hs.startHost("Host");
        var sessions=new ArrayList<CoopSessionState>();
        for(int seat=1;seat<players;seat++){
            var gs=new CoopSessionState(TestSessions.sequencedIds(guestIds==null?"guest-312-"+seat:guestIds.get(seat-1)));gs.startGuest("Guest "+seat);
            hs.hostAcceptGuest(new CoopPlayerInfo(gs.localPlayerId(),gs.localName()),3);
            String sid=hs.hostAcceptHandshakeForPeer(gs.localPlayerId());
            hs.recordHostSeedLockOfferForPeer(gs.localPlayerId(),312,seed,"fingerprint-312");
            if(seat!=seedUnlockedSeat)assertTrue(hs.confirmPeerSeedLock(gs.localPlayerId()));
            gs.guestAcceptLobby(hs.provisionalLobbyId(),new CoopPlayerInfo(hs.localPlayerId(),hs.localName()));
            gs.guestAcceptHandshake(sid,hs.peerRegistry().peerSessionId(gs.localPlayerId()));
            if(seat!=seedUnlockedSeat)gs.recordSeedLock(312,seed,"fingerprint-312");
            gs.releaseLobby();sessions.add(gs);
        }
        hs.releaseLobby();
        try(var reserve=new ServerSocket(0)){port=reserve.getLocalPort();}
        var hn=new Net(now,players-1);hn.setLocalSenderId(hs.localPlayerId());hn.startHost(port);
        hn.setExpectedSessionToken(CoopMessages.wireToken(hs.sessionId()));
        host=new End(hs,hn,now);ends.add(host);
        for(var gs:sessions){
            var gn=new Net(now,1);gn.setLocalSenderId(gs.localPlayerId());gn.connect("127.0.0.1",port);
            // Production connect() attachment precedes the first identity-bearing frame.
            for(int i=0;i<100&&!gn.isConnected();i++){hn.flushOutbound();gn.flushOutbound();Thread.sleep(2);}
            assertTrue(gn.isConnected(),"bounded real TCP attachment");
            gn.setExpectedSessionToken(CoopMessages.wireToken(gs.sessionId()));
            var guest=new End(gs,gn,now);ends.add(guest);
            gn.send(CoopMessages.ping(gs.sessionId(),gn.nextSeq(),now.get()));
            await(()->hn.peerConnectionGeneration(guest.id())>0,"host learned this TCP-bound guest");
            assertTrue(hn.markPeerProven(guest.id()));
        }
        for(var e:ends)e.board().applySnapshot(List.of(entry(MISSION),entry("unrelated-offer")));
        step();clearReceived();
        assertEquals(players-1,hs.peerRegistry().size());
        assertEquals(players-1,ends.subList(1,players).stream().map(e->hn.peerConnectionGeneration(e.id())).distinct().count());
        assertEquals(players-1,hs.peerRegistry().snapshot().stream().map(p->p.peerSessionId()).distinct().count());
    }
    public static CoopMissionBoardSync.Entry entry(String id){
        return CoopMissionBoardSync.Entry.barOffer(id,"HubMissionBarEventWrapper",312L,"",30L);
    }
    public void clearReceived(){for(var e:ends)e.net.received.clear();}
    public void io(){for(var e:ends){e.net.beginFrame();e.net.flushOutbound();}}
    public void step()throws Exception{
        Global.setSector(null);io();
        for(var e:ends){
            var m=CoopNetPump.class.getDeclaredMethod("drainInbound");m.setAccessible(true);m.invoke(e.pump);
        }
        io();
    }
    /** Rewards have their own injectable Engine boundary; this mode deliberately does not claim
     * full NetPump/reward-native integration. The packets still cross the same actual TCP links. */
    public void deliverRewards(BiConsumer<End,CoopMessages.Message> receiver){
        io();
        for(var e:ends){CoopMessages.Message m;while((m=e.net.pollInbound())!=null)receiver.accept(e,m);}
        io();
    }
    public void await(BooleanSupplier condition,String description)throws Exception{
        for(int i=0;i<150;i++){step();if(condition.getAsBoolean())return;Thread.sleep(2);}
        assertTrue(condition.getAsBoolean(),description);
    }
    public void publishPool()throws Exception{
        host.net.send(CoopMessages.missionPoolSnapshot(host.session.sessionId(),host.net.nextSeq(),now.get(),
                "",CoopMissionBoardSync.encodePool(host.board().pool()),0));
        await(()->ends.subList(1,ends.size()).stream().allMatch(e->e.net.received.stream().anyMatch(
                m->m.type()==CoopMessages.Type.MISSION_POOL_SNAPSHOT)),"all guests receive the same real host snapshot");
    }
    public void request(End actor,String mission){actor.replicator().guestRequestMissionClaim(mission);}
    public long claimsBy(String player){return host.pump.sessionStatsForTest().player(player).missionsClaimed();}
    @Override public void close(){
        Global.setSector(null);
        for(var e:ends){try{e.pump.close();}finally{e.net.shutdown();}}
        coop.ui.CoopSessionIntelFeed.uninstall();coop.presence.CoopPresenceRegistry.clear();
    }
}

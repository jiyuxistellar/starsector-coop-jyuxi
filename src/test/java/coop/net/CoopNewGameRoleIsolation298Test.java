package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.CoopModPlugin;
import coop.campaign.CoopCreditTransfer;
import coop.combat.CoopBattleBridge;
import coop.config.CoopOptionsPolicy;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.ui.CoopSessionIntelFeed;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static coop.net.CoopNewGameIsolation298Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** UNEXECUTED S58 role/lifetime addition. Nine finite endpoint cases: H/A in a two-player room,
 * H/A/B in a three-player room, H/A/B/C in a four-player room. Each uses genuinely accepted
 * CoopSessionState peers/seed lock, an actual plugin and pump, and two distinct engine API sectors.
 * It reuses the existing World fixture, not three copies of the prior lifecycle/refund tests.
 * This is API lifetime verification, not native procgen/save deserialization or nine game clients.
 */
class CoopNewGameRoleIsolation298Test {
    SettingsAPI previousSettings;SectorAPI previousSector;
    final List<CoopNetPump> pumps=new ArrayList<>();final List<ShutdownNet> nets=new ArrayList<>();
    @BeforeEach void before(){previousSettings=Global.getSettings();previousSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){for(var pump:pumps)pump.close();for(var net:nets)net.shutdown();
        Global.setSector(previousSector);Global.setSettings(previousSettings);
        coop.save.CoopSaveCheckpoint.setActive(null);CoopStallNotice.setActive(null);
        CoopSessionIntelFeed.uninstall();CoopCreditTransfer.uninstall();CoopOptionsPolicy.uninstall();
        coop.stats.CoopSessionStatsStore.clear();}
    static Stream<Arguments> endpoints(){
        var rows=new ArrayList<Arguments>();
        for(int players=2;players<=4;players++)for(int seat=0;seat<players;seat++)
            rows.add(Arguments.of(players,seat,String.valueOf("HABC".charAt(seat))));
        return rows.stream();
    }
    static final class ShutdownNet extends RecordingNetService {
        int shutdowns;
        ShutdownNet(CoopConnectionRole role,int capacity){super(role,capacity);}
        @Override public void shutdown(){shutdowns++;super.shutdown();}
    }
    static List<CoopSessionState> acceptedRoom(int players){
        var out=new ArrayList<CoopSessionState>();var h=new CoopSessionState();h.startHost("H");out.add(h);
        for(int seat=1;seat<players;seat++){
            var g=new CoopSessionState();g.startGuest(String.valueOf("HABC".charAt(seat)));
            h.hostAcceptGuest(new CoopPlayerInfo(g.localPlayerId(),g.localName()),3);
            String session=h.hostAcceptHandshakeForPeer(g.localPlayerId());var peer=h.peerRegistry().find(g.localPlayerId()).orElseThrow();
            h.recordHostSeedLockOfferForPeer(g.localPlayerId(),123L,"seed-a","fingerprint-a");
            assertTrue(h.confirmPeerSeedLock(g.localPlayerId()));
            g.guestAcceptLobby(h.provisionalLobbyId(),new CoopPlayerInfo(h.localPlayerId(),h.localName()));
            g.guestAcceptHandshake(session,peer.peerSessionId());g.recordSeedLock(123L,"seed-a","fingerprint-a");g.releaseLobby();out.add(g);
        }
        h.releaseLobby();return out;
    }
    ShutdownNet netFor(List<CoopSessionState> room,int seat){
        var net=new ShutdownNet(seat==0?CoopConnectionRole.HOST:CoopConnectionRole.GUEST,seat==0?room.size()-1:1);
        if(seat==0){for(var peer:room.subList(1,room.size()))net.connectedPeerIds.add(peer.localPlayerId());
            net.remoteSenderId=room.get(1).localPlayerId();}
        else{net.connectedPeerIds.add(room.get(0).localPlayerId());net.remoteSenderId=room.get(0).localPlayerId();}
        nets.add(net);return net;
    }
    CoopNetPump pump(ShutdownNet net,CoopSessionState state){
        var pump=new CoopNetPump(net,state,()->1_000L,
                ()->new CoopHandshakeManifest("0.98a-RC8","0.2.98","fixture",List.of()),()->false,
                ()->new CoopSeedSync.SeedData(123L,"seed-a","fingerprint-a"),()->"fingerprint-a",()->"seed-a");
        pumps.add(pump);return pump;
    }
    /** Counts native asset lookups around the late callback; ordinary entry/close may inspect UI,
     * so the baseline is taken only after the actual onNewGame teardown has completed. */
    static SectorAPI watchAssets(World world,AtomicInteger lookups){
        return (SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},(proxy,method,args)->{
            if(method.getName().equals("equals"))return proxy==args[0];
            if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
            if(Set.of("getPlayerFleet","getEntityById","getHyperspace","getEconomy").contains(method.getName()))lookups.incrementAndGet();
            try{return method.invoke(world.sector,args);}catch(InvocationTargetException ex){throw ex.getCause();}
        });
    }

    @ParameterizedTest(name="{0}p {2}: old callback cannot cross the new-game boundary") @MethodSource("endpoints")
    void everyEndpointClosesBeforeLateCampaignWorkAndCannotClearItsReplacement(int players,int seat,String label)throws Exception{
        var room=acceptedRoom(players);var local=room.get(seat);String tag=players+"-"+label;
        var old=new World("old-"+tag,100_000);old.persistent.put("test-owner","old-"+tag);Global.setSector(old.sector);
        var oldNet=netFor(room,seat);var oldPump=pump(oldNet,local);CoopModPlugin plugin=plugin(oldNet,oldPump);
        // H receives a ready secondary when present; guests receive their authenticated room host.
        var sender=seat==0?room.get(players-1):room.get(0);
        var late=CoopMessages.worldDelta(local.sessionId(),901L,1_000L,"shared-consumable-id",
                "CONSUME",true,"",sender.localPlayerId()).withSenderId(sender.localPlayerId());
        oldNet.inbound.add(late);
        var next=new World("new-"+tag,7_000);next.persistent.put("test-owner","new-"+tag);
        var lookups=new AtomicInteger();SectorAPI entering=watchAssets(next,lookups);Global.setSector(entering);

        plugin.onNewGame();
        int assetLookups=lookups.get(),oldOutput=oldNet.sent.size();var nextData=new LinkedHashMap<>(next.persistent);
        oldPump.advance(0f);oldPump.advance(.1f);
        assertAll(()->assertTrue(oldPump.isDone()),()->assertEquals(1,oldNet.shutdowns),
                ()->assertEquals(1,oldNet.inbound.size(),"closed pump does not consume a legal old-session frame"),
                ()->assertEquals(oldOutput,oldNet.sent.size()),()->assertEquals(assetLookups,lookups.get()),
                ()->assertEquals(0,oldPump.appliedReliableSeqCount(sender.localPlayerId())),
                ()->assertEquals(0,oldPump.campaignReplicatorForBridge().worldLedger().size()),
                ()->assertEquals(7_000f,next.credits.get()),()->assertEquals(List.of("new-"+tag+"-ship"),next.memberIds()),
                ()->assertEquals(nextData,next.persistent),()->assertEquals(100_000f,old.credits.get()),
                ()->assertEquals(List.of("old-"+tag+"-ship"),old.memberIds()));
        plugin.onNewGame(); // A subsequent onGameLoad shares this same empty teardown helper.
        assertEquals(1,oldNet.shutdowns);assertEquals(oldOutput,oldNet.sent.size());

        // Publish a real replacement under the same plugin fields, as the load path does. A retained
        // outgoing object may now close repeatedly, but must not uninstall the entering owner.
        var enteringRoom=acceptedRoom(players);var nextNet=netFor(enteringRoom,seat);
        var nextPump=pump(nextNet,enteringRoom.get(seat));
        set(plugin,"netService",nextNet);set(plugin,"netPump",nextPump);
        var feed=CoopSessionIntelFeed.active();var bridge=CoopBattleBridge.active();
        var transfer=CoopCreditTransfer.active();var options=CoopOptionsPolicy.active();
        assertNotNull(feed);assertNotNull(bridge);assertSame(nextPump.campaignReplicatorForBridge().creditTransfer(),transfer);
        assertSame(nextPump.optionsPolicy(),options);int enteringOutput=nextNet.sent.size();
        oldPump.close();oldPump.close();oldPump.advance(0f);
        assertAll(()->assertSame(feed,CoopSessionIntelFeed.active()),()->assertSame(bridge,CoopBattleBridge.active()),
                ()->assertSame(transfer,CoopCreditTransfer.active()),()->assertSame(options,CoopOptionsPolicy.active()),
                ()->assertFalse(nextPump.isDone()),()->assertEquals(0,nextNet.shutdowns),
                ()->assertEquals(enteringOutput,nextNet.sent.size()),()->assertEquals(oldOutput,oldNet.sent.size()),
                ()->assertEquals(7_000f,next.credits.get()),()->assertEquals(List.of("new-"+tag+"-ship"),next.memberIds()));
        coop.save.CoopSaveCheckpoint.notifyLocalGameSaved(coop.save.CoopSaveCheckpoint.REASON_HOST_SAVE);
        var checkpoints=nextNet.sent.stream().filter(m->m.type()==CoopMessages.Type.SAVE_CHECKPOINT).toList();
        assertEquals(seat==0?1:0,checkpoints.size(),"the entering checkpoint owner retains its real role policy");
        if(seat==0)assertEquals(enteringRoom.get(0).sessionId(),checkpoints.get(0).sessionId());
        assertEquals(oldOutput,oldNet.sent.size(),"late save callbacks cannot return to the outgoing pump");
    }
}

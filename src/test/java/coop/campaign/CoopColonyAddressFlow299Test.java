package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.seed.CoopWorldIdentity;
import coop.testing.ApiProxies;
import coop.testing.GraphWorld299;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static coop.campaign.ColonyRecoveryFixtures298.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * EXTERNAL DRAFT ONLY; not compiled or run by its author. Exactly three finite 2/3/4-player
 * service-composition leaves. Audited full S2 graph indexes translate actual native Dagon IDs;
 * existing native API fixtures supply checked founding apply and explicit native teardown seams.
 * This is not a game/native-loader/socket/defeat replay or a new founding-cost simulation.
 */
class CoopColonyAddressFlow299Test {
    private SettingsAPI previousSettings;
    private SectorAPI previousSector;

    @BeforeEach void setup() {
        previousSettings=Global.getSettings();previousSector=Global.getSector();
        Global.setSettings(ApiProxies.whiteSettings());
    }
    @AfterEach void restore() {
        Global.setSector(previousSector);Global.setSettings(previousSettings);
    }

    @TestFactory Collection<DynamicTest> nativeAddressFoundingAndAbandonmentConvergeForTwoToFourPlayers() {
        var leaves=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4)) {
            int players=count;
            leaves.add(DynamicTest.dynamicTest(players+"p actual S2 native IDs: LIVE, echo, duplicate, tombstone",()-> {
                try(var r=new Rig(players)) {
                    r.pump();
                    var actor=r.room.ends.get(players-1);
                    var nativeMarket=r.market(actor);
                    nativeMarket.nativeFounded("wire299 native colony "+players);
                    nativeMarket.addIndustry("spaceport");
                    var credits=r.credits();var cargo=r.cargo();
                    r.local(actor,CoopColonyRecovery298Test.snapshot(actor,nativeMarket,"wire299-found"));
                    assertEquals(1,r.outbox(actor).size(),"native action creates the real durable local outbox");
                    var live=r.latest(actor,"LIVE",CoopMessages.Type.COLONY_FOUNDED);
                    r.assertWire(live);
                    assertNotEquals(r.localPlanet(actor),CoopColonySync.decode(
                            CoopMessages.payload(live).requiredString("colony")).planetId(),
                            "outbound codec must execute, including a seat whose native IDs match H");
                    r.pump();

                    long revision=r.revision(r.room.host);
                    assertEquals(1,revision);
                    assertEquals(1,r.adapter(r.room.host).applyCalls,
                            "H must execute the real checked tryApplyToEngine composition once");
                    assertEquals(1,r.adapter(r.room.host).liveStatistics);
                    for(var end:r.room.ends) {
                        var m=r.market(end);
                        assertTrue(m.owned);assertFalse(m.conditionOnly);assertTrue(m.inEconomy);
                        assertEquals(3,m.size);assertEquals(nativeMarket.name,m.name);
                        assertTrue(m.industries.containsKey("spaceport"));
                        assertEquals(revision,r.revision(end));
                        assertEquals(end==actor?0:1,r.adapter(end).applyCalls,
                                "the origin's STATE echo acknowledges its native action without replaying it");
                        r.assertNativeJournal(end,CoopColonySync.Kind.FOUNDED);
                    }
                    assertTrue(r.outbox(actor).isEmpty(),"origin native outbox clears on canonical translated STATE");
                    assertNull(r.adapter(r.room.host).world.current,"LIVE is not a legacy-approval prompt");
                    assertEquals(players-1,r.receivedStates.keySet().size(),
                            "every guest, including native-ID variants and the origin, receives real STATE");
                    var applies=new IdentityHashMap<End,Integer>();
                    for(var end:r.room.ends)applies.put(end,r.adapter(end).applyCalls);
                    r.deliver(r.room.host,live);r.pump();
                    for(var end:r.room.ends) {
                        assertEquals(applies.get(end).intValue(),r.adapter(end).applyCalls);
                        assertEquals(revision,r.revision(end));
                    }
                    assertEquals(1,r.adapter(r.room.host).liveStatistics,"duplicate LIVE must not count again");
                    long sentAfterAck=r.sent(actor,"LIVE");
                    r.use(actor);r.service(actor).rearmBaselines();r.pump();
                    assertEquals(sentAfterAck,r.sent(actor,"LIVE"),"no ack/outbox resend loop after rearm");

                    // Explicit already-completed native teardown boundary, matching the existing
                    // service fixtures. Recovery must transmit metadata and mirror teardown only.
                    nativeMarket.owned=false;nativeMarket.conditionOnly=true;nativeMarket.inEconomy=false;
                    nativeMarket.size=1;nativeMarket.industries.clear();nativeMarket.industryData.clear();
                    r.local(actor,CoopColonyRecovery298Test.abandoned(actor,nativeMarket,"wire299-abandon"));
                    var abandonment=r.latest(actor,"LIVE",CoopMessages.Type.COLONY_ABANDONED);
                    r.assertWire(abandonment);r.pump();
                    for(var end:r.room.ends) {
                        var m=r.market(end);
                        assertFalse(m.owned);assertTrue(m.conditionOnly);assertFalse(m.inEconomy);
                        assertTrue(m.industries.isEmpty());
                        assertEquals(revision+1,r.revision(end));
                        r.use(end);assertTrue(r.service(end).isAbandoned(r.localPlanet(end)));
                        r.assertNativeJournal(end,CoopColonySync.Kind.ABANDONED);
                        assertEquals(applies.get(end)+(end==actor?0:1),r.adapter(end).applyCalls);
                    }
                    assertTrue(r.outbox(actor).isEmpty());
                    assertEquals(1,r.adapter(r.room.host).liveStatistics,"abandonment is not another founding");
                    var afterTombstone=new IdentityHashMap<End,Integer>();
                    for(var end:r.room.ends)afterTombstone.put(end,r.adapter(end).applyCalls);
                    r.deliver(r.room.host,abandonment);r.pump();
                    for(var end:r.room.ends) {
                        assertEquals(afterTombstone.get(end).intValue(),r.adapter(end).applyCalls);
                        assertEquals(revision+1,r.revision(end));
                    }
                    r.assertNoCosts(credits,cargo);
                }
            }));
        }
        return leaves;
    }

    private static final class Rig implements AutoCloseable {
        final Room room;
        final Map<End,GraphWorld299.World> graphs=new IdentityHashMap<>();
        final Map<End,CoopWorldIdentity.Index> indexes=new IdentityHashMap<>();
        final Map<End,CoopWorldWire299.Index> codecs=new IdentityHashMap<>();
        final Map<End,CoopColonyRecovery298Test.Adapter> adapters=new IdentityHashMap<>();
        final Map<End,CoopColonyRecovery> services=new IdentityHashMap<>();
        final Map<End,String> nativeIds=new IdentityHashMap<>();
        final Map<End,List<CoopMessages.Message>> receivedStates=new IdentityHashMap<>();
        final String identity;

        Rig(int count) throws Exception {
            room=new Room(count);
            var aliases=List.of("S2-H-current","S2-G-current","S2-H-bak","S2-G-bak");
            String agreed=null,sharedFingerprint=null;
            long sharedSeed=0;String sharedSeedString=null,sharedCampaign=null;
            for(int seat=0;seat<count;seat++) {
                var end=room.ends.get(seat);
                var graph=new GraphWorld299.World(GraphWorld299.fixture(aliases.get(seat)));
                var index=CoopWorldIdentity.capture(graph.sector);
                assertTrue(index.available());assertEquals(937,index.bodyCount());
                String campaign=graph.definition.getString("coopCampaignId");
                String seed=graph.definition.getString("seedString");
                long seedLong=graph.definition.getLong("seedLong");
                String scope=campaign+'\n'+seed+'\n'+index.fingerprint();
                if(agreed==null) {
                    agreed=scope;sharedFingerprint=index.fingerprint();sharedSeed=seedLong;
                    sharedSeedString=seed;sharedCampaign=campaign;
                }else {
                    assertEquals(agreed,scope,"real H/G current/bak share physical identity");
                    assertEquals(sharedSeed,seedLong);
                }
                String nativeId=graph.bodies.stream().filter(p->p.getStarSystem().getId().equals("dagon")
                        &&p.getTypeId().equals("water")).findFirst().orElseThrow().getId();
                nativeIds.put(end,nativeId);end.world.add(nativeId);
                var adapter=new CoopColonyRecovery298Test.Adapter(end);adapter.identity=scope;
                graphs.put(end,graph);indexes.put(end,index);codecs.put(end,adapt(index));adapters.put(end,adapter);
                end.use();CoopSeedSync.storeCampaignId(campaign);
                services.put(end,new CoopColonyRecovery(CoopWorldWire299.outboundTransport(
                        end.net,()->codecs.get(end)),end.session,room.now::get,adapter));
            }
            identity=Objects.requireNonNull(agreed);
            assertEquals(2,nativeIds.values().stream().distinct().count(),"real fixtures contain both native-ID variants");
            for(var end:room.ends)end.session.recordSeedLock(sharedSeed,sharedSeedString,sharedFingerprint);
            for(var end:room.ends)if(end!=room.host)room.host.session.peerRegistry().recordSeedLock(
                    end.id(),sharedSeed,sharedSeedString,sharedFingerprint);
            for(var end:room.ends)assertEquals(sharedCampaign,end.world.saved.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID));
        }

        CoopColonyRecovery298Test.Adapter adapter(End end){return adapters.get(end);}
        CoopColonyRecovery service(End end){return services.get(end);}
        String localPlanet(End end){return nativeIds.get(end);}
        Market market(End end){return end.world.planets.get(localPlanet(end));}
        void use(End end){adapter(end).use();}
        void local(End end,CoopColonyRecovery.Snapshot state){use(end);service(end).onLocal(state);}
        long revision(End end){use(end);return service(end).committedRevision(localPlanet(end));}

        void assertWire(CoopMessages.Message message) {
            var payload=CoopMessages.payload(message);
            assertEquals(identity,payload.requiredString("worldKey"));
            var event=CoopColonySync.decode(payload.requiredString("colony"));
            assertTrue(event.planetId().startsWith(CoopWorldIdentity.BODY_PREFIX));
            assertTrue(event.marketId().startsWith(CoopWorldIdentity.MARKET_PREFIX));
            String management=payload.optionalString("mgmt","");
            if(!management.isBlank())assertEquals(event.marketId(),
                    coop.colony.CoopColonyManagement.decode(management).marketId());
        }

        void deliver(End to,CoopMessages.Message wire) {
            assertWire(wire);
            var local=CoopWorldWire299.inbound(wire,codecs.get(to));
            var p=CoopMessages.payload(local);
            var event=CoopColonySync.decode(p.requiredString("colony"));
            assertEquals(localPlanet(to),event.planetId());assertEquals(market(to).id,event.marketId());
            assertEquals(wire.senderId(),local.senderId());assertEquals(wire.seq(),local.seq());
            assertEquals(wire.sessionId(),local.sessionId());assertEquals(wire.sentAtMillis(),local.sentAtMillis());
            for(String key:List.of("worldKey","colonyRecovery","nonce","revision","baseRevision","reason"))
                assertEquals(CoopMessages.payload(wire).raw().get(key),p.raw().get(key));
            use(to);assertTrue(service(to).handle(local));
            if(p.optionalString("colonyRecovery","").equals("STATE"))
                receivedStates.computeIfAbsent(to,e->new ArrayList<>()).add(local);
        }

        int route() {
            int count=0;
            for(var from:room.ends)for(var wire:from.net.take()) {
                var targets=wire.to().isBlank()?(from==room.host?room.ends.subList(1,room.ends.size()):List.of(room.host))
                        :room.ends.stream().filter(e->e.id().equals(wire.to())).toList();
                for(var to:targets)if(to.net.connected){deliver(to,wire.message());count++;}
            }
            return count;
        }
        void drain(){for(int exchange=0;exchange<12;exchange++)if(route()==0)return;fail("finite address/service exchange did not quiesce");}
        void pump(){for(int step=0;step<4;step++){for(var end:room.ends){use(end);service(end).tick();}drain();}}
        CoopMessages.Message latest(End end,String action,CoopMessages.Type type) {
            return end.net.wire.stream().map(Wire::message).filter(m->m.type()==type&&action.equals(
                    CoopMessages.payload(m).optionalString("colonyRecovery",""))).reduce((a,b)->b).orElseThrow();
        }
        long sent(End end,String action){return end.net.wire.stream().filter(w->action.equals(
                CoopMessages.payload(w.message()).optionalString("colonyRecovery",""))).count();}

        @SuppressWarnings("unchecked") Map<String,Object> journal(End end) {
            var root=(Map<String,Object>)end.world.saved.get(CoopColonyRecovery.ROOT);
            assertNotNull(root);var scope=(Map<String,Object>)root.get(identity);assertNotNull(scope);return scope;
        }
        @SuppressWarnings("unchecked") Map<String,Object> outbox(End end) {
            var value=journal(end).get("outbox");return value==null?Map.of():(Map<String,Object>)value;
        }
        void assertNativeJournal(End end,CoopColonySync.Kind kind) {
            var planets=(Map<?,?>)journal(end).get("planets");assertNotNull(planets);
            assertEquals(List.of(localPlanet(end)),new ArrayList<>(planets.keySet()));
            var row=(Map<?,?>)planets.get(localPlanet(end));
            var event=CoopColonySync.decode(Objects.toString(row.get("colony")));
            assertEquals(localPlanet(end),event.planetId());assertEquals(market(end).id,event.marketId());
            assertEquals(kind,event.kind());assertFalse(event.planetId().startsWith("~c"));
            String management=Objects.toString(row.get("mgmt"),"");
            if(!management.isBlank())assertEquals(market(end).id,
                    coop.colony.CoopColonyManagement.decode(management).marketId());
        }
        Map<End,Float> credits(){var out=new IdentityHashMap<End,Float>();for(var end:room.ends)out.put(end,end.world.credits.get());return out;}
        Map<End,Map<String,Float>> cargo(){var out=new IdentityHashMap<End,Map<String,Float>>();for(var end:room.ends)out.put(end,new LinkedHashMap<>(end.world.stock));return out;}
        void assertNoCosts(Map<End,Float> credits,Map<End,Map<String,Float>> cargo) {
            for(var end:room.ends) {
                assertEquals(credits.get(end).floatValue(),end.world.credits.get(),.0001f);
                assertEquals(cargo.get(end),end.world.stock);
                assertTrue(end.world.debitCalls.isEmpty(),"wire recovery must not repeat native founding/abandonment costs");
            }
        }
        @Override public void close(){for(var end:room.ends){use(end);service(end).close();}room.close();}
    }

    private static CoopWorldWire299.Index adapt(CoopWorldIdentity.Index index) {
        return new CoopWorldWire299.Index() {
            public String toWireEntity(String id){return index.toWireEntity(id);}
            public String toLocalEntity(String id){return index.toLocalEntity(id);}
            public String toWireMarket(String id){return index.toWireMarket(id);}
            public String toLocalMarket(String id){return index.toLocalMarket(id);}
            public String toWireLocation(String id){return index.toWireLocation(id);}
            public String toLocalLocation(String id){return index.toLocalLocation(id);}
        };
    }
}

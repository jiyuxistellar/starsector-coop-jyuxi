package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.testing.ApiProxies;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.campaign.ColonyRecoveryFixtures298.*;
import static coop.campaign.CoopColonyRecovery298Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** ANALYSIS-ONLY follow-up fragment for validatedAuthority, not a modification of frozen main.
 * Calls the real service; reuses frozen explicit native API/identity boundaries. Uncompiled/unrun.
 * In particular, VACANT native mutations below are observations without onLocal capture, not a
 * fake invocation of vanilla DecivTracker or proof of any crash in the supplied native saves. */
class CoopColonyAuthorityValidation298Test {
    SettingsAPI oldSettings;SectorAPI oldSector;
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);}

    static void nativeVacant(Market market){
        market.owned=false;market.inEconomy=false;market.conditionOnly=true;market.size=1;
        market.industries.clear();market.industryData.clear();market.queue.getItems().clear();
    }
    static List<Wire> emittedSince(Rig r,int cursor){return new ArrayList<>(r.h().net.wire.subList(cursor,r.h().net.wire.size()));}
    static void rearmHost(Rig r){r.use(r.h());r.service(r.h()).rearmBaselines();}
    static void assertNoStaleFounded(List<Wire> emitted){
        assertTrue(emitted.stream().noneMatch(w->w.message().type()==CoopMessages.Type.COLONY_FOUNDED),"an unavailable or superseded native H colony cannot rebroadcast its old FOUNDED journal snapshot");
    }

    @Test void nativeVacancyWithoutALocalCaptureBecomesOneAuthorityTombstoneBeforeRejoinBroadcast(){
        try(var r=new Rig(4)){
            r.market(r.h()).nativeFounded("既有权威殖民");r.pump();long founded=r.revision(r.h());var hm=r.market(r.h());
            assertTrue(founded>0);assertEquals(0,r.world(r.h()).applyCalls);nativeVacant(hm);int cursor=r.h().net.wire.size();
            rearmHost(r);r.pump();
            assertEquals(founded+1,r.revision(r.h()));r.use(r.h());assertTrue(r.service(r.h()).isAbandoned(PLANET));
            var emitted=emittedSince(r,cursor);assertFalse(emitted.isEmpty());assertNoStaleFounded(emitted);
            for(var w:emitted)if(CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals("STATE"))
                assertEquals(CoopColonySync.Kind.ABANDONED,CoopColonySync.decode(CoopMessages.payload(w.message()).requiredString("colony")).kind());
            for(var end:r.room.ends){assertFalse(r.market(end).owned);assertFalse(r.market(end).inEconomy);assertTrue(r.market(end).conditionOnly);assertEquals(founded+1,r.revision(end));}
            assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);
            rearmHost(r);r.pump();assertEquals(founded+1,r.revision(r.h()),"a second rejoin is not another inferred abandonment");
        }
    }

    @TestFactory Collection<DynamicTest> anUnresolvedOrOccupiedAuthorityTargetWithholdsTheOldSnapshotAndReportsTheConflict(){
        var tests=new ArrayList<DynamicTest>();for(String state:List.of("MISSING","OCCUPIED")){
            tests.add(DynamicTest.dynamicTest("4p recorded H colony becomes "+state+" without local capture",()->{
                try(var r=new Rig(4)){
                    r.market(r.h()).nativeFounded("暂不能重播的权威殖民");r.pump();long revision=r.revision(r.h());var hm=r.market(r.h());
                    if(state.equals("MISSING"))r.world(r.h()).world.planets.remove(PLANET);
                    else{hm.owned=false;hm.conditionOnly=false;hm.inEconomy=true;hm.faction="independent";hm.size=5;hm.name="外部已占用的真实市场";}
                    int cursor=r.h().net.wire.size(),noticeCursor=r.world(r.h()).world.text.size();rearmHost(r);r.pump();
                    assertNoStaleFounded(emittedSince(r,cursor));assertEquals(revision,r.revision(r.h()),"MISSING/OCCUPIED alone is not proof of native abandonment");
                    assertTrue(r.world(r.h()).world.text.subList(noticeCursor,r.world(r.h()).world.text.size()).stream().anyMatch(s->!s.isBlank()),"H must receive an explicit unavailable/conflict notice instead of silent fake synchronization");
                    assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);
                    if(state.equals("OCCUPIED")){assertEquals("independent",hm.faction);assertEquals(5,hm.size);assertEquals("外部已占用的真实市场",hm.name);}
                }
            }));
        }return tests;
    }

    @Test void pendingAndDurablyQuarantinedPartialFoundingCannotBecomeABootstrapAuthorityRecord(){
        try(var r=new Rig(4)){
            r.pump();var guest=r.room.ends.get(3);r.market(guest).nativeFounded("尚未完成不能自认权威");r.market(r.h()).failSizeWrites=1;
            r.local(guest,snapshot(guest,r.market(guest),"authority-partial"));r.route();assertEquals(0,r.revision(r.h()));assertEquals(1,r.market(r.h()).size);
            rearmHost(r);r.tick(r.h());assertEquals(0,r.revision(r.h()));assertTrue(r.states().isEmpty(),"in-memory pending excludes bootstrap");
            r.use(r.h());r.service(r.h()).close();r.recovery.put(r.h(),new CoopColonyRecovery(r.h().net,r.h().session,r.room.now::get,r.world(r.h())));
            r.tick(r.h());assertEquals(0,r.revision(r.h()));assertTrue(r.states().isEmpty(),"durable incomplete intent still excludes bootstrap after service recreation");
            assertEquals(0,r.world(r.h()).liveStatistics);
            r.use(guest);r.service(guest).rearmBaselines();r.room.now.addAndGet(2_001);r.pump();
            assertEquals(1,r.revision(r.h()));assertEquals(3,r.market(r.h()).size);assertEquals(1,r.world(r.h()).liveStatistics);
        }
    }

    @Test void anInferredAuthorityTombstoneRejectsStaleBaseButAllowsTheNextRealNativeFounding(){
        try(var r=new Rig(4)){
            r.market(r.h()).nativeFounded("外部弃置前的殖民");r.pump();long oldBase=r.revision(r.h());nativeVacant(r.market(r.h()));rearmHost(r);r.pump();long tombstone=r.revision(r.h());
            assertEquals(oldBase+1,tombstone);var stale=r.room.ends.get(1);r.market(stale).nativeFounded("来自旧副本的过时殖民");
            var staleState=snapshot(stale,r.market(stale),"stale-after-inferred-tombstone");
            var late=CoopColonyRecovery.message(CoopMessages.Type.COLONY_FOUNDED,r.h().session.sessionId(),stale.net.nextSeq(),r.room.now.get(),"LIVE",WORLD,0,oldBase,"old-base-operation",staleState,"").withSenderId(stale.id());
            r.deliver(r.h(),late);r.drain();assertEquals(tombstone,r.revision(r.h()));assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);
            var actor=r.room.ends.get(3);r.market(actor).nativeFounded("墓碑之后真实重新殖民");var credits=r.credits();var cargo=r.cargo();r.local(actor,snapshot(actor,r.market(actor),"new-live-after-inferred-tombstone"));
            var outgoing=actor.net.wire.stream().map(Wire::message).filter(m->CoopMessages.payload(m).optionalString("colonyRecovery","").equals("LIVE")).reduce((a,b)->b).orElseThrow();
            assertEquals(tombstone,CoopMessages.payload(outgoing).optionalLong("baseRevision",-1));r.pump();
            for(var end:r.room.ends){assertTrue(r.market(end).owned);assertEquals("墓碑之后真实重新殖民",r.market(end).name);assertEquals(tombstone+1,r.revision(end));}
            assertEquals(1,r.world(r.h()).liveStatistics);r.assertNoCosts(credits,cargo);
        }
    }

    @Test void aRealNativeHostColonyRebuiltWithoutCaptureCanSupersedeTheHostsOwnTombstone(){
        try(var r=new Rig(4)){
            r.market(r.h()).nativeFounded("原有H殖民");r.pump();nativeVacant(r.market(r.h()));rearmHost(r);r.pump();
            long tombstone=r.revision(r.h());r.use(r.h());assertTrue(r.service(r.h()).isAbandoned(PLANET));
            // H's observed native player colony is authoritative even though no local capture ran.
            // This is not a guest proposal and does not authorize resurrection from a G snapshot.
            r.market(r.h()).nativeFounded("H离线原生重建后的殖民");var credits=r.credits();var cargo=r.cargo();int cursor=r.h().net.wire.size();
            rearmHost(r);r.pump();
            assertEquals(tombstone+1,r.revision(r.h()));r.use(r.h());assertFalse(r.service(r.h()).isAbandoned(PLANET));
            for(var end:r.room.ends){assertTrue(r.market(end).owned);assertTrue(r.market(end).inEconomy);assertFalse(r.market(end).conditionOnly);assertEquals("H离线原生重建后的殖民",r.market(end).name);assertEquals(tombstone+1,r.revision(end));}
            var states=emittedSince(r,cursor).stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals("STATE")).toList();
            assertFalse(states.isEmpty());for(var wire:states)assertEquals(CoopMessages.Type.COLONY_FOUNDED,wire.message().type());
            assertNull(r.world(r.h()).world.current);assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);r.assertNoCosts(credits,cargo);
        }
    }
}

package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.campaign.ColonyRecoveryFixtures298.*;
import static org.junit.jupiter.api.Assertions.*;

/** Direct production service and real confirmation-plugin callbacks at explicit native API seams.
 * Room metadata really handshakes/seed-locks. Trusted accepted H lineage/structure is supplied at
 * World.identity; separate Pump integration tests must prove that producer boundary. No renderer,
 * native colony simulation, asset cost algorithm or real reconnect transport is claimed here. */
class CoopColonyRecovery298Test {
    static final String PLANET="Dagon:planet_3_0",OTHER="Dagon:planet_4_0";
    static final String WORLD="campaign298\nMN-298-colony-world\nterrain298";
    SettingsAPI previousSettings;SectorAPI previousSector;
    @BeforeEach void setup(){previousSettings=Global.getSettings();previousSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setSector(previousSector);Global.setSettings(previousSettings);}
    static CoopColonyRecovery.Snapshot snapshot(End end,Market market,String eventId){
        end.use();var event=CoopColonySync.captureFounded(eventId,end.id(),market.planetId,market.api);
        return new CoopColonyRecovery.Snapshot(event,CoopColonyManagement.capture("management:"+eventId,end.id(),market.api));
    }
    static CoopColonyRecovery.Snapshot abandoned(End end,Market market,String eventId){
        return new CoopColonyRecovery.Snapshot(CoopColonySync.Event.abandoned(eventId,end.id(),market.planetId,market.id),null);
    }
    static CoopColonyRecovery.Snapshot renamed(CoopColonyRecovery.Snapshot s,String name){
        var e=s.event();return new CoopColonyRecovery.Snapshot(new CoopColonySync.Event(e.eventId(),e.kind(),e.planetId(),e.marketId(),e.actingPlayerId(),name,e.factionId(),e.size(),e.freePort(),e.surveyLevel(),e.storageUnlocked(),e.conditions(),e.industries(),e.submarkets(),e.queue()),s.management());
    }
    static boolean positiveLabel(String s){return !s.contains("不")&&!s.contains("取消")&&!s.contains("拒绝")&&!s.contains("稍后")&&(s.contains("补回")||s.contains("确认")||s.contains("恢复")||s.contains("同意"));}
    static final class Adapter implements CoopColonyRecovery.World {
        static final String RESERVATION="$coop.colonyRecovery298.reservation";
        final End end;World world;String identity=WORLD;int applyCalls,liveStatistics;boolean declaredStorageEmpty=true;
        Adapter(End end){this.end=end;world=end.world;}
        void use(){world.use();}
        @Override public Object scope(){return Global.getSector();}
        @Override public String identity(){return identity;}
        @Override public Map<String,Object> persistentData(){return world.saved;}
        @Override public List<CoopColonyRecovery.Snapshot> colonies(String actor){
            var out=new ArrayList<CoopColonyRecovery.Snapshot>();
            for(var market:world.planets.values())if(market.inEconomy&&market.owned&&!market.conditionOnly){
                var event=CoopColonySync.captureFounded("scan:"+actor+":"+market.planetId,actor,market.planetId,market.api);
                out.add(new CoopColonyRecovery.Snapshot(event,CoopColonyManagement.capture("scan-management:"+actor+":"+market.planetId,actor,market.api)));
            }
            return out;
        }
        Market market(String planet,String id){var value=world.planets.get(planet);return value!=null&&(id.isBlank()||value.id.equals(id))?value:null;}
        @Override public CoopColonyRecovery.Target inspect(String planet,String market){
            var m=market(planet,market);if(m==null)return CoopColonyRecovery.Target.MISSING;
            if(m.conditionOnly&&!m.owned&&!m.inEconomy)return CoopColonyRecovery.Target.VACANT;
            if(!m.conditionOnly&&m.owned&&m.inEconomy)return CoopColonyRecovery.Target.COLONY;
            return CoopColonyRecovery.Target.OCCUPIED;
        }
        @Override public Object targetIdentity(String planet,String market){var m=market(planet,market);return m==null?null:m.api;}
        /** Explicit protocol input, not a native cargo scan: these service fixtures own no storage
         * submarket. Actual empty/nonempty/read-failure and Phase12 routing need separate tests. */
        @Override public boolean storageEmpty(String planet,String market){return declaredStorageEmpty;}
        @Override public boolean reserveTarget(String planet,String market,String token){
            var target=inspect(planet,market);var nativeMarket=market(planet,market);
            if(nativeMarket==null||token==null||!token.startsWith(identity+'\n')
                    ||(target!=CoopColonyRecovery.Target.VACANT&&target!=CoopColonyRecovery.Target.COLONY))return false;
            nativeMarket.memory.set(RESERVATION,token);
            return token.equals(nativeMarket.memory.get(RESERVATION));
        }
        @Override public boolean ownsReservation(String planet,String market,String token){
            var nativeMarket=market(planet,market);
            return nativeMarket!=null&&token!=null&&token.startsWith(identity+'\n')
                    &&token.equals(nativeMarket.memory.get(RESERVATION));
        }
        @Override public boolean apply(CoopColonyRecovery.Snapshot state){
            use();applyCalls++;var e=state.event();var m=market(e.planetId(),e.marketId());if(m==null)return false;
            if(e.kind()==CoopColonySync.Kind.ABANDONED){
                // Explicit native teardown boundary. The service's ordering/tombstone/permissions,
                // not DecivTracker's native algorithm, are the subject of these finite cases.
                m.owned=false;m.conditionOnly=true;m.inEconomy=false;m.size=1;m.industries.clear();m.industryData.clear();return true;
            }
            return CoopColonySync.tryApplyToEngine(e,state.management()); // Actual checked native composition; no test-only founding recipe.
        }
        @Override public CampaignUIAPI ui(){return world.sector.getCampaignUI();}
        @Override public void notice(String text){world.text.add(text);}
        @Override public void acceptedLive(CoopColonyRecovery.Snapshot state){liveStatistics++;}
    }
    static final class Rig implements AutoCloseable {
        final Room room;final Map<End,Adapter> adapters=new IdentityHashMap<>();
        final Map<End,CoopColonyRecovery> recovery=new IdentityHashMap<>();
        Rig(int count){
            room=new Room(count);
            for(var end:room.ends){end.world.add(PLANET);var adapter=new Adapter(end);adapters.put(end,adapter);adapter.use();
                // Public storage API is the explicit accepted-lineage input boundary. It is not a
                // substitute for the separate actual SEED_LOCK_ACK/Pump wiring verification.
                CoopSeedSync.storeCampaignId("campaign298");
                recovery.put(end,new CoopColonyRecovery(end.net,end.session,room.now::get,adapter));
            }
        }
        End h(){return room.host;}Adapter world(End e){return adapters.get(e);}CoopColonyRecovery service(End e){return recovery.get(e);}
        Market market(End e){return world(e).world.planets.get(PLANET);}
        void use(End e){world(e).use();}
        void tick(End e){use(e);service(e).tick();}
        void allTicks(){for(var e:room.ends)tick(e);}
        int route(){
            int count=0;for(var from:room.ends)for(var wire:from.net.take()){
                var targets=wire.to().isBlank()?(from==h()?room.ends.subList(1,room.ends.size()):List.of(h())):room.ends.stream().filter(e->e.id().equals(wire.to())).toList();
                for(var to:targets){if(!to.net.connected)continue;use(to);assertTrue(service(to).handle(wire.message()),"actual recovery envelope must be handled");count++;}
            }return count;
        }
        void drain(){for(int exchange=0;exchange<12;exchange++)if(route()==0)return;fail("bounded service message exchange did not quiesce");}
        void pump(){for(int step=0;step<4;step++){allTicks();drain();}}
        long revision(End end){use(end);return service(end).committedRevision(PLANET);}
        boolean storageBlocked(End end){use(end);return service(end).blocksStorageMarket(market(end).id);}
        Menu approval(){var w=world(h()).world;assertNotNull(w.current,"H must see an explicit recovery decision");return w.menus.stream().filter(m->m.dialog==w.current).reduce((a,b)->b).orElseThrow();}
        void approve(Menu menu){menu.click(CoopColonyRecovery298Test::positiveLabel);}
        List<Wire> states(){return h().net.wire.stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals("STATE")).toList();}
        long sent(End from,String action){return from.net.wire.stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals(action)).count();}
        void deliver(End to,CoopMessages.Message m){use(to);assertTrue(service(to).handle(m));}
        void local(End actor,CoopColonyRecovery.Snapshot state){use(actor);service(actor).onLocal(state);}
        void disconnect(End guest){guest.net.connected=false;h().net.connectedPeerIds.remove(guest.id());assertTrue(h().session.peerRegistry().markDisconnected(guest.id()));}
        void reconnect(End guest){
            h().session.hostAcceptGuest(new coop.session.CoopPlayerInfo(guest.id(), guest.session.localName()), 3);
            String sid=h().session.hostAcceptHandshakeForPeer(guest.id());var peer=h().session.peerRegistry().find(guest.id()).orElseThrow();
            h().session.peerRegistry().recordSeedLock(guest.id(),298,"MN-298-colony-world","terrain298");
            guest.session.guestAcceptHandshake(sid,peer.peerSessionId());guest.session.recordSeedLock(298,"MN-298-colony-world","terrain298");
            guest.net.connected=true;h().net.connectedPeerIds.add(guest.id());
        }
        void assertNoCosts(Map<End,Float> creditBefore,Map<End,Map<String,Float>> cargoBefore){
            for(var e:room.ends){var w=world(e).world;assertEquals(creditBefore.get(e).floatValue(),w.credits.get(),.0001f);assertEquals(cargoBefore.get(e),w.stock);assertTrue(w.debitCalls.isEmpty(),"recovery must not re-run the already-paid native founding cost");}
        }
        Map<End,Float> credits(){var out=new IdentityHashMap<End,Float>();for(var e:room.ends)out.put(e,world(e).world.credits.get());return out;}
        Map<End,Map<String,Float>> cargo(){var out=new IdentityHashMap<End,Map<String,Float>>();for(var e:room.ends)out.put(e,new LinkedHashMap<>(world(e).world.stock));return out;}
        @Override public void close(){for(var e:room.ends){use(e);service(e).close();}room.close();}
    }

    @TestFactory Collection<DynamicTest> everyGuestLegacyColonyNeedsTheActualHostDecisionAndImportsOnce(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++){int size=count,who=seat;tests.add(DynamicTest.dynamicTest(size+"p legacy "+"HABC".charAt(seat)+" Dagon, H confirms once",()->{
            try(var r=new Rig(size)){
                var guest=r.room.ends.get(who);r.market(guest).nativeFounded("旧档待补回基地");
                var beforeCredits=r.credits();var beforeCargo=r.cargo();r.pump();
                assertTrue(r.market(r.h()).conditionOnly);assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);
                assertTrue(r.storageBlocked(guest),"an unknown old colony cannot accept an H-empty Phase12 storage snapshot before consent");
                var menu=r.approval();assertTrue(r.world(r.h()).world.text.stream().anyMatch(s->s.contains(guest.session.localName())),"H must know who requested this legacy import");
                r.approve(menu);r.pump();
                assertTrue(r.market(r.h()).owned);assertEquals(3,r.market(r.h()).size);assertEquals("旧档待补回基地",r.market(r.h()).name);
                assertEquals(1,r.world(r.h()).applyCalls);for(var end:r.room.ends)assertTrue(r.market(end).owned,"H canonical result must reach every participating room copy");
                assertFalse(r.storageBlocked(guest),"an agreed empty legacy copy has a committed canonical colony");
                for(var end:r.room.ends)assertEquals(0,r.world(end).liveStatistics,"legacy import is not a newly founded-colony statistic");
                long durable=r.revision(r.h());assertTrue(durable>0);
                r.approve(menu);r.pump();assertEquals(1,r.world(r.h()).applyCalls);assertEquals(durable,r.revision(r.h()));
                r.assertNoCosts(beforeCredits,beforeCargo);
            }
        }));}
        return tests;
    }

    @TestFactory Collection<DynamicTest> rejectingOrReconnectingNeverCountsAsLegacyConsent(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++){int size=count,who=seat;tests.add(DynamicTest.dynamicTest(size+"p legacy requester "+seat+" rejected/rejoined",()->{
            try(var r=new Rig(size)){
                var guest=r.room.ends.get(who);r.market(guest).nativeFounded("拒绝恢复的本地残留");r.pump();var menu=r.approval();menu.escape();r.pump();
                assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);
                assertTrue(r.storageBlocked(guest),"rejecting H import must keep the personal old storage protected");
                r.disconnect(guest);r.pump();r.reconnect(guest);r.use(guest);r.service(guest).rearmBaselines();r.use(r.h());r.service(r.h()).rearmBaselines();r.pump();
                assertFalse(r.market(r.h()).owned,"a new connection and a repeated baseline are not H approval");
                r.approve(menu);r.pump();assertFalse(r.market(r.h()).owned,"old rejected dialog token cannot approve a new proposal");
            }
        }));}return tests;
    }

    @TestFactory Collection<DynamicTest> missingTargetRemainsPendingUntilEngineApplyReallySucceeds(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p normal live target resolves later",()->{
            try(var r=new Rig(size)){
                r.allTicks();r.drain();var guest=r.room.ends.get(1);r.market(guest).nativeFounded("正常新殖民");
                var missing=r.world(r.h()).world.planets.remove(PLANET);long before=r.revision(r.h());
                r.local(guest,snapshot(guest,r.market(guest),"live-found-1"));r.route();
                assertEquals(before,r.revision(r.h()),"received is not committed when the native target is missing");assertTrue(r.states().isEmpty());
                r.world(r.h()).world.planets.put(PLANET,missing);r.room.now.addAndGet(2_001);r.pump();
                assertTrue(r.market(r.h()).owned);assertEquals(3,r.market(r.h()).size);assertFalse(r.states().isEmpty());
            }
        }));}return tests;
    }

    @TestFactory Collection<DynamicTest> aPartialNativeApplyCanRetryOnlyItsOwnReservedMarket(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p temporary setSize failure then same target retry",()->{
            try(var r=new Rig(size)){
                r.allTicks();r.drain();var guest=r.room.ends.get(1);r.market(guest).nativeFounded("部分应用后恢复");r.market(r.h()).failSizeWrites=1;
                long before=r.revision(r.h());r.local(guest,snapshot(guest,r.market(guest),"live-partial-1"));r.route();
                assertEquals(before,r.revision(r.h()));assertTrue(r.states().isEmpty());assertEquals(1,r.market(r.h()).size);
                r.room.now.addAndGet(2_001);r.pump();assertEquals(3,r.market(r.h()).size);assertTrue(r.market(r.h()).owned);assertTrue(r.world(r.h()).applyCalls>=2);
            }
        }));}return tests;
    }

    @TestFactory Collection<DynamicTest> anExistingHostMarketAlwaysWinsOverAnOldLegacyDialog(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p legitimate H colony appears before approval",()->{
            try(var r=new Rig(size)){
                var guest=r.room.ends.get(1);r.market(guest).nativeFounded("不得覆盖的旧G副本");r.pump();var stale=r.approval();
                r.market(r.h()).nativeFounded("H已建立的新基地");r.market(r.h()).size=5;r.approve(stale);r.pump();
                assertEquals("H已建立的新基地",r.market(r.h()).name);assertEquals(5,r.market(r.h()).size);assertEquals(0,r.world(r.h()).applyCalls);
            }
        }));}return tests;
    }

    @TestFactory Collection<DynamicTest> authoritativeTombstonesSurviveServiceRecreationAndRejectStaleGuestColonies(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p durable abandoned market cannot be resurrected",()->{
            try(var r=new Rig(size)){
                r.market(r.h()).nativeFounded("H原有殖民");r.pump();assertTrue(r.market(r.room.ends.get(1)).owned);
                var hm=r.market(r.h());hm.owned=false;hm.conditionOnly=true;hm.inEconomy=false;hm.size=1;
                r.local(r.h(),abandoned(r.h(),hm,"host-abandon-1"));r.pump();assertFalse(r.market(r.room.ends.get(1)).owned);
                r.use(r.h());assertTrue(r.service(r.h()).isAbandoned(PLANET));long tombstone=r.revision(r.h());
                r.service(r.h()).close();r.recovery.put(r.h(),new CoopColonyRecovery(r.h().net,r.h().session,r.room.now::get,r.world(r.h())));
                assertTrue(r.service(r.h()).isAbandoned(PLANET));assertEquals(tombstone,r.revision(r.h()));
                var guest=r.room.ends.get(1);r.use(guest);r.service(guest).close();r.disconnect(guest);
                var old297=new World();old297.add(PLANET).nativeFounded("旧存档不能自动复活");r.world(guest).world=old297;old297.use();CoopSeedSync.storeCampaignId("campaign298");
                r.recovery.put(guest,new CoopColonyRecovery(guest.net,guest.session,r.room.now::get,r.world(guest)));r.reconnect(guest);
                r.use(r.h());r.service(r.h()).rearmBaselines();r.pump();
                assertFalse(r.market(r.h()).owned);assertTrue(r.world(r.h()).world.current==null,"known abandonment must not produce an actionable legacy approval");
                assertTrue(r.market(guest).owned,"a rejected old copy is kept for an explicit conflict decision; this is not a claim of full guest convergence");
                assertTrue(r.storageBlocked(guest));
            }
        }));}return tests;
    }

    @TestFactory Collection<DynamicTest> aHostBaselineRepairsOnlyAJoiningCopyAndNeverChargesNativeFoundingAgain(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;tests.add(DynamicTest.dynamicTest(size+"p H canonical existing colony baseline",()->{
            try(var r=new Rig(size)){
                r.market(r.h()).nativeFounded("H权威基地");var credits=r.credits();var cargo=r.cargo();r.pump();
                for(var end:r.room.ends){assertTrue(r.market(end).owned);assertEquals("H权威基地",r.market(end).name);}
                assertNull(r.world(r.h()).world.current);r.use(r.h());r.service(r.h()).rearmBaselines();r.pump();r.assertNoCosts(credits,cargo);
            }
        }));}return tests;
    }

    @TestFactory Collection<DynamicTest> everyGuestsNormalLiveEchoIsCommittedWithoutLegacyApprovalOrAnOutboxLoop(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++){
            int size=count,who=seat;tests.add(DynamicTest.dynamicTest(size+"p ordinary LIVE "+"HABC".charAt(who)+" receives its H echo",()->{
                try(var r=new Rig(size)){
                    r.pump();var guest=r.room.ends.get(who);r.market(guest).nativeFounded("本次已经正常支付的新殖民");
                    var credits=r.credits();var cargo=r.cargo();r.local(guest,snapshot(guest,r.market(guest),"normal-live"));assertFalse(r.storageBlocked(guest),"a normal durable LIVE intent is not an unknown legacy colony");r.pump();
                    assertTrue(r.market(r.h()).owned);assertTrue(r.revision(guest)>0,"the ordinary LIVE outbox nonce must authorize H's echo into the native origin copy");
                    assertEquals(r.revision(r.h()),r.revision(guest));assertNull(r.world(r.h()).world.current,"normal live action must not open a legacy consent dialog");
                    assertEquals(1,r.world(r.h()).liveStatistics);assertEquals(1,r.world(r.h()).applyCalls);
                    long sent=r.sent(guest,"LIVE");r.use(guest);r.service(guest).rearmBaselines();r.pump();
                    assertEquals(sent,r.sent(guest,"LIVE"),"a committed H echo clears the actual durable outbox");
                    for(var end:r.room.ends){assertTrue(r.market(end).owned);assertEquals("本次已经正常支付的新殖民",r.market(end).name);}
                    r.assertNoCosts(credits,cargo);
                }
            }));
        }return tests;
    }

    @Test void aLegacyStorageDeclarationThatIsNotProvablyEmptyCannotEnterTheConsentPath(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(2);r.market(guest).nativeFounded("仓储状态尚不满足空声明");r.world(guest).declaredStorageEmpty=false;r.pump();
            assertNull(r.world(r.h()).world.current);assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);assertTrue(r.storageBlocked(guest));
            // The capability input changes only to exercise the protocol branch. This does not
            // simulate moving native cargo or make any claim that a native storage scan ran.
            r.world(guest).declaredStorageEmpty=true;r.use(guest);r.service(guest).rearmBaselines();r.pump();r.approve(r.approval());r.pump();
            assertTrue(r.market(r.h()).owned);assertFalse(r.storageBlocked(guest));
        }
    }

    @Test void anAlreadyMatchingHostAndGuestColonyCanAcceptMetadataBaselineWithoutAnEmptyStorageDeclaration(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(2);r.market(r.h()).nativeFounded("两端原已一致的合法旧殖民");r.market(guest).nativeFounded("两端原已一致的合法旧殖民");
            r.world(guest).declaredStorageEmpty=false;var credits=r.credits();var cargo=r.cargo();r.pump();
            assertTrue(r.revision(r.h())>0);assertEquals(r.revision(r.h()),r.revision(guest));assertFalse(r.storageBlocked(guest),"matching canonical baseline needs metadata only, so a nonempty/unknown storage declaration must not isolate the legitimate old colony");
            assertEquals(0,r.world(guest).applyCalls);assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.sent(guest,"LEGACY"));assertNull(r.world(r.h()).world.current);
            assertTrue(r.market(guest).owned);assertEquals("两端原已一致的合法旧殖民",r.market(guest).name);assertEquals(0,r.world(r.h()).liveStatistics);r.assertNoCosts(credits,cargo);
            // declaredStorageEmpty is a protocol capability input. This assertion does not claim
            // that a real storage cargo read or actual Phase12 inventory snapshot was exercised.
        }
    }

    @Test void anEmptyMatchingGuestCanProposeBeforeTheHostsFirstBaselineWithoutPermanentlyBlockingTheExistingColony(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(3);r.market(r.h()).nativeFounded("初次tick顺序反转但原本一致的殖民");r.market(guest).nativeFounded("初次tick顺序反转但原本一致的殖民");
            r.world(guest).declaredStorageEmpty=true;var credits=r.credits();var cargo=r.cargo();
            // No H tick/bootstrap has run. Let G's actual LEGACY request reach H first.
            r.tick(guest);assertEquals(1,r.sent(guest,"LEGACY"));assertTrue(r.storageBlocked(guest));r.route();
            assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);
            r.tick(r.h());r.drain();r.pump();
            assertTrue(r.revision(r.h())>0);assertEquals(r.revision(r.h()),r.revision(guest));assertFalse(r.storageBlocked(guest),"H's actual same-canonical STATE must precede a market-exists result and prevent a permanent legacy-conflict fence");
            assertNull(r.world(r.h()).world.current);assertEquals(0,r.world(r.h()).applyCalls);assertEquals(0,r.world(guest).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);
            assertTrue(r.market(guest).owned);assertEquals("初次tick顺序反转但原本一致的殖民",r.market(guest).name);
            long proposals=r.sent(guest,"LEGACY");r.use(guest);r.service(guest).rearmBaselines();r.pump();assertEquals(proposals,r.sent(guest,"LEGACY"));assertFalse(r.storageBlocked(guest));r.assertNoCosts(credits,cargo);
        }
    }

    @TestFactory Collection<DynamicTest> anExistingSharedColonyCanAdoptOnlyTimingCompatibleMetadataWithoutReplayingConstruction(){
        var tests=new ArrayList<DynamicTest>();for(boolean hostBuilding:List.of(false,true)){
            tests.add(DynamicTest.dynamicTest("4p existing same queue, H BUILDING="+hostBuilding+", G BUILDING="+!hostBuilding+", storage not declared empty",()->{
                try(var r=new Rig(4)){
                    var guest=r.room.ends.get(2);r.market(r.h()).nativeFounded("只有完工时点不同的既有殖民");r.market(guest).nativeFounded("只有完工时点不同的既有殖民");
                    // Different native iteration order is not a management/content difference.
                    r.market(r.h()).addIndustry("population");var hi=r.market(r.h()).addIndustry("mining");
                    var gi=r.market(guest).addIndustry("mining");r.market(guest).addIndustry("population");
                    hi.building=hostBuilding;gi.building=!hostBuilding;hi.core=gi.core="alpha_core";hi.improved=gi.improved=true;
                    hi.special=new SpecialItemData("mantle_bore","");gi.special=new SpecialItemData("mantle_bore","");
                    r.market(r.h()).queue.addToEnd("spaceport",50_000);r.market(guest).queue.addToEnd("spaceport",50_000);r.world(guest).declaredStorageEmpty=false;
                    var credits=r.credits();var cargo=r.cargo();r.pump();
                    assertTrue(r.revision(r.h())>0);assertEquals(r.revision(r.h()),r.revision(guest));assertFalse(r.storageBlocked(guest));
                    assertEquals(0,r.world(guest).applyCalls);assertEquals(0,r.world(r.h()).applyCalls);assertEquals(!hostBuilding,gi.building,"metadata recognition must preserve the guest's actual current construction state");
                    assertEquals(0,gi.starts);assertEquals(0,gi.finishes);assertEquals(0,r.sent(guest,"LEGACY"));assertNull(r.world(r.h()).world.current);r.assertNoCosts(credits,cargo);
                }
            }));
        }return tests;
    }

    @TestFactory Collection<DynamicTest> timingCompatibilityDoesNotAdoptDifferentCoreItemOrQueueMetadata(){
        var tests=new ArrayList<DynamicTest>();for(String difference:List.of("core","item","queue")){
            tests.add(DynamicTest.dynamicTest("4p existing colony keeps storage isolated when "+difference+" differs",()->{
                try(var r=new Rig(4)){
                    var guest=r.room.ends.get(2);r.market(r.h()).nativeFounded("行业或队列不同不能仅当时点漂移");r.market(guest).nativeFounded("行业或队列不同不能仅当时点漂移");
                    var hi=r.market(r.h()).addIndustry("mining");var gi=r.market(guest).addIndustry("mining");gi.building=true;
                    hi.core=gi.core="alpha_core";hi.improved=gi.improved=true;hi.special=new SpecialItemData("mantle_bore","");gi.special=new SpecialItemData("mantle_bore","");
                    r.market(r.h()).queue.addToEnd("spaceport",50_000);r.market(guest).queue.addToEnd("spaceport",50_000);
                    switch(difference){case "core"->gi.core="beta_core";case "item"->gi.special=null;case "queue"->r.market(guest).queue.getItems().clear();default->throw new AssertionError(difference);}
                    String localCore=gi.core;SpecialItemData localItem=gi.special;var localQueue=snapshot(guest,r.market(guest),"before-timing-conflict").management().queue();
                    r.world(guest).declaredStorageEmpty=false;var credits=r.credits();var cargo=r.cargo();r.pump();
                    assertTrue(r.revision(r.h())>0);assertEquals(0,r.revision(guest),"a real item/core/queue difference must remain an unmerged conflict");assertTrue(r.storageBlocked(guest));
                    assertEquals(0,r.world(guest).applyCalls);assertEquals(0,r.world(r.h()).applyCalls);assertTrue(gi.building);assertEquals(localCore,gi.core);assertSame(localItem,gi.special);
                    assertEquals(localQueue,snapshot(guest,r.market(guest),"after-timing-conflict").management().queue());assertEquals(0,r.sent(guest,"LEGACY"));assertNull(r.world(r.h()).world.current);r.assertNoCosts(credits,cargo);
                }
            }));
        }return tests;
    }

    @Test void aLegacyBuildingIndustryAndItsInstalledItemsAreNotFinishedForFree(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(3);r.market(guest).nativeFounded("有在建行业的旧殖民");var source=r.market(guest).addIndustry("mining");
            source.building=true;source.core="alpha_core";source.improved=true;
            r.market(guest).freePort=true;r.market(guest).immigrationClosed=true;r.market(guest).immigrationIncentives=true;r.market(guest).useStockpiles=true;r.market(guest).queue.addToEnd("spaceport",50_000);
            r.pump();var menu=r.approval();r.approve(menu);r.pump();
            var recovered=r.market(r.h()).industryData.get("mining");assertNotNull(recovered);assertTrue(recovered.building,"legacy founding skeleton must leave BUILDING creation to the checked management recipe");
            assertEquals("alpha_core",recovered.core);assertTrue(recovered.improved);assertEquals(1,recovered.starts);assertEquals(0,recovered.finishes);
            assertTrue(r.market(r.h()).freePort);assertTrue(r.market(r.h()).immigrationClosed);assertTrue(r.market(r.h()).immigrationIncentives);assertTrue(r.market(r.h()).useStockpiles);
            assertEquals(snapshot(guest,r.market(guest),"verify-guest-queue").management().queue(),snapshot(r.h(),r.market(r.h()),"verify-host-queue").management().queue());
            r.approve(menu);r.use(r.h());r.service(r.h()).rearmBaselines();r.pump();
            assertTrue(recovered.building);assertEquals(1,recovered.starts);assertEquals(0,recovered.finishes);
        }
    }

    @Test void aPartialApplyCannotBeAdoptedByARejoinBaselineBeforeItsRetrySucceeds(){
        try(var r=new Rig(4)){
            r.pump();var guest=r.room.ends.get(2);r.market(guest).nativeFounded("未完成不能宣布成功");r.market(r.h()).failSizeWrites=1;
            r.local(guest,snapshot(guest,r.market(guest),"partial-during-baseline"));r.route();assertEquals(0,r.revision(r.h()));
            r.use(r.h());r.service(r.h()).rearmBaselines();r.pump();
            assertEquals(0,r.revision(r.h()));assertTrue(r.states().isEmpty());assertEquals(0,r.world(r.h()).liveStatistics);
            r.room.now.addAndGet(2_001);r.pump();assertEquals(3,r.market(r.h()).size);assertTrue(r.revision(r.h())>0);assertEquals(1,r.world(r.h()).liveStatistics);
        }
    }

    @Test void aPartialApplyCannotOverwriteAnExternallyReplacedMarketOnRetry(){
        try(var r=new Rig(4)){
            r.pump();var guest=r.room.ends.get(1);r.market(guest).nativeFounded("旧pending不能覆盖替换market");r.market(r.h()).failSizeWrites=1;
            r.local(guest,snapshot(guest,r.market(guest),"partial-replaced-market"));r.route();assertEquals(0,r.revision(r.h()));
            var replacement=r.world(r.h()).world.add(PLANET);replacement.nativeFounded("外部已替换为合法新市场");replacement.size=5;
            r.room.now.addAndGet(2_001);r.pump();assertEquals("外部已替换为合法新市场",replacement.name);assertEquals(5,replacement.size);
            assertEquals(1,r.world(r.h()).applyCalls);assertEquals(0,r.world(r.h()).liveStatistics);
        }
    }

    @Test void aDurableLiveIntentCanFinishAfterHostServiceRecreationWithoutAdoptingAPartialColony(){
        try(var r=new Rig(4)){
            r.pump();var guest=r.room.ends.get(3);r.market(guest).nativeFounded("重建服务后仍需完成的原始殖民");r.market(r.h()).failSizeWrites=1;
            var credits=r.credits();var cargo=r.cargo();r.local(guest,snapshot(guest,r.market(guest),"durable-partial"));r.route();
            assertEquals(0,r.revision(r.h()));assertEquals(1,r.market(r.h()).size);assertTrue(r.states().isEmpty());assertEquals(0,r.world(r.h()).liveStatistics);
            var original=guest.net.wire.stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals("LIVE")).findFirst().orElseThrow().message();
            String reservation=WORLD+'\n'+CoopMessages.payload(original).requiredString("nonce");var nativeTarget=r.market(r.h());var nativeWorld=r.world(r.h()).world;
            assertEquals(reservation,nativeTarget.memory.get(Adapter.RESERVATION),"the reservation must actually belong to the native target, not an adapter-side cache");
            r.use(r.h());r.service(r.h()).close();var replacementAdapter=new Adapter(r.h());r.adapters.put(r.h(),replacementAdapter);
            r.recovery.put(r.h(),new CoopColonyRecovery(r.h().net,r.h().session,r.room.now::get,replacementAdapter));
            assertSame(nativeWorld,replacementAdapter.world);assertSame(nativeTarget,r.market(r.h()));assertTrue(replacementAdapter.ownsReservation(PLANET,nativeTarget.id,reservation));
            r.use(guest);r.service(guest).rearmBaselines();r.room.now.addAndGet(2_001);r.pump();
            assertEquals(3,r.market(r.h()).size);assertEquals("重建服务后仍需完成的原始殖民",r.market(r.h()).name);assertEquals(1,r.revision(r.h()));
            assertEquals(1,r.world(r.h()).liveStatistics);assertEquals(r.revision(r.h()),r.revision(guest));r.assertNoCosts(credits,cargo);
        }
    }

    @Test void anExpiredHostDecisionCannotRestoreALegacyColony(){
        try(var r=new Rig(3)){
            var guest=r.room.ends.get(2);r.market(guest).nativeFounded("超时的旧请求");r.pump();var menu=r.approval();
            r.room.now.addAndGet(120_001);r.approve(menu);r.pump();assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);
        }
    }

    @Test void aRenewedAuthenticatedPeerLeaseInvalidatesTheOldHostApproval(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(3);r.market(guest).nativeFounded("旧连接的请求");r.pump();var menu=r.approval();
            String previous=r.h().session.peerRegistry().find(guest.id()).orElseThrow().peerSessionId();r.disconnect(guest);r.reconnect(guest);
            assertNotEquals(previous,r.h().session.peerRegistry().find(guest.id()).orElseThrow().peerSessionId());
            r.approve(menu);r.pump();assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);
        }
    }

    @Test void anotherOptionNonceIsNotAHostDecisionButTheRealOfferedTokenStillWorks(){
        try(var r=new Rig(2)){
            var guest=r.room.ends.get(1);r.market(guest).nativeFounded("确认令牌必须匹配");r.pump();var menu=r.approval();r.use(r.h());
            menu.plugin.optionSelected("确认补回这处殖民地","confirm:foreign-nonce");assertFalse(r.market(r.h()).owned);assertEquals(0,r.world(r.h()).applyCalls);
            r.approve(menu);r.pump();assertTrue(r.market(r.h()).owned);assertEquals(1,r.world(r.h()).applyCalls);
        }
    }

    @Test void replayingOneActualProposalNonceWithAnotherBodyCannotChangeTheOfferedColony(){
        try(var r=new Rig(4)){
            var guest=r.room.ends.get(1);r.market(guest).nativeFounded("H实际看到并确认的原始殖民");r.tick(guest);
            var actual=guest.net.wire.stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals("LEGACY")).findFirst().orElseThrow().message();
            r.drain();r.tick(r.h());var menu=r.approval();var body=CoopMessages.payload(actual);
            var altered=renamed(snapshot(guest,r.market(guest),"same-nonce-different-body"),"重复nonce不得换掉申请内容");
            var replay=CoopColonyRecovery.message(CoopMessages.Type.COLONY_FOUNDED,actual.sessionId(),guest.net.nextSeq(),r.room.now.get(),"LEGACY",WORLD,0,0,body.requiredString("nonce"),altered,"").withSenderId(guest.id());
            r.deliver(r.h(),replay);r.approve(menu);r.pump();assertEquals("H实际看到并确认的原始殖民",r.market(r.h()).name);assertEquals(1,r.world(r.h()).applyCalls);
        }
    }

    @Test void aNewNativeLiveFoundingCanAdvancePastAnAuthoritativeAbandonment(){
        try(var r=new Rig(4)){
            r.market(r.h()).nativeFounded("先前合法H殖民");r.pump();var hm=r.market(r.h());hm.owned=false;hm.conditionOnly=true;hm.inEconomy=false;hm.size=1;
            r.local(r.h(),abandoned(r.h(),hm,"abandon-before-new-live"));r.pump();long abandoned=r.revision(r.h());
            var guest=r.room.ends.get(2);r.market(guest).nativeFounded("弃置之后重新原生殖民");r.local(guest,snapshot(guest,r.market(guest),"new-native-refound"));r.pump();
            assertTrue(r.market(r.h()).owned);assertEquals("弃置之后重新原生殖民",r.market(r.h()).name);assertEquals(abandoned+1,r.revision(r.h()));
            r.use(r.h());assertFalse(r.service(r.h()).isAbandoned(PLANET));assertNull(r.world(r.h()).world.current);assertEquals(1,r.world(r.h()).liveStatistics);
        }
    }

    @Test void anUnacknowledgedFoundingThenNativeAbandonmentUsesOnePerPlanetFifoWithoutReplayingOldNativeState(){
        try(var r=new Rig(4)){
            r.pump();var guest=r.room.ends.get(3);var missing=r.world(r.h()).world.planets.remove(PLANET);var credits=r.credits();var cargo=r.cargo();
            var gm=r.market(guest);gm.nativeFounded("尚未确认就已原生弃置");r.local(guest,snapshot(guest,gm,"fifo-found"));
            // The native abandon has already happened before the original founding is acknowledged.
            // These mutations are the explicit native API boundary, not a second remote replay.
            gm.owned=false;gm.conditionOnly=true;gm.inEconomy=false;gm.size=1;gm.industries.clear();gm.industryData.clear();
            r.local(guest,abandoned(guest,gm,"fifo-abandon"));
            assertEquals(1,r.sent(guest,"LIVE"),"only the per-planet head may be transmitted before its H acknowledgement");
            r.route();assertEquals(0,r.revision(r.h()));assertTrue(r.states().isEmpty());

            r.world(r.h()).world.planets.put(PLANET,missing);r.room.now.addAndGet(2_001);r.tick(r.h());
            assertTrue(r.market(r.h()).owned);assertEquals(3,r.market(r.h()).size);assertEquals(1,r.revision(r.h()));assertEquals(1,r.world(r.h()).liveStatistics);
            var firstAck=r.states().stream().filter(w->w.to().equals(guest.id())&&CoopMessages.payload(w.message()).optionalLong("revision",0)==1).findFirst().orElseThrow().message();
            r.deliver(guest,firstAck);
            assertFalse(gm.owned);assertTrue(gm.conditionOnly);assertFalse(gm.inEconomy);assertEquals(0,r.world(guest).applyCalls,"an exact LIVE acknowledgement must save metadata only, preserving the newer native abandonment");
            assertEquals(1,r.revision(guest));assertEquals(2,r.sent(guest,"LIVE"),"the deferred abandonment must become the next head immediately after revision 1");
            var deferred=guest.net.wire.stream().map(Wire::message).filter(m->m.type()==CoopMessages.Type.COLONY_ABANDONED&&CoopMessages.payload(m).optionalString("colonyRecovery","").equals("LIVE")).findFirst().orElseThrow();
            assertEquals(1,CoopMessages.payload(deferred).optionalLong("baseRevision",-1));assertEquals("fifo-abandon",CoopColonySync.decode(CoopMessages.payload(deferred).requiredString("colony")).eventId());
            r.deliver(r.h(),deferred);r.pump();
            for(var end:r.room.ends){assertFalse(r.market(end).owned);assertTrue(r.market(end).conditionOnly);assertFalse(r.market(end).inEconomy);assertEquals(2,r.revision(end));}
            assertEquals(1,r.world(r.h()).liveStatistics);assertEquals(0,r.world(guest).applyCalls);r.assertNoCosts(credits,cargo);
        }
    }

    @Test void theSameHostRevisionWithDifferentContentCannotOverwriteTheCommittedGuestMarket(){
        try(var r=new Rig(3)){
            r.market(r.h()).nativeFounded("H合法已确认内容");r.pump();var guest=r.room.ends.get(2);long revision=r.revision(guest);
            var changed=renamed(snapshot(r.h(),r.market(r.h()),"different-content-same-revision"),"不能借同版本改写");
            var state=CoopColonyRecovery.message(CoopMessages.Type.COLONY_FOUNDED,r.h().session.sessionId(),r.h().net.nextSeq(),r.room.now.get(),"STATE",WORLD,revision,0,"different-operation",changed,"").withSenderId(r.h().id());
            int applies=r.world(guest).applyCalls;r.deliver(guest,state);assertEquals("H合法已确认内容",r.market(guest).name);assertEquals(applies,r.world(guest).applyCalls);assertEquals(revision,r.revision(guest));
        }
    }

    @Test void authenticatedGuestsStillCannotPublishAuthorityStateOrAProposalForAnotherWorld(){
        try(var r=new Rig(4)){
            r.pump();var guest=r.room.ends.get(2);r.market(guest).nativeFounded("未经授权的状态");var data=snapshot(guest,r.market(guest),"bad-authority");
            var forged=CoopColonyRecovery.message(CoopMessages.Type.COLONY_FOUNDED,r.h().session.sessionId(),guest.net.nextSeq(),r.room.now.get(),"STATE",WORLD,1,0,"forged-state",data,"").withSenderId(guest.id());
            r.deliver(r.h(),forged);r.deliver(r.room.ends.get(1),forged);
            var wrongWorld=CoopColonyRecovery.message(CoopMessages.Type.COLONY_FOUNDED,r.h().session.sessionId(),guest.net.nextSeq(),r.room.now.get(),"LEGACY",WORLD+"-other",0,0,"wrong-world",data,"").withSenderId(guest.id());
            r.deliver(r.h(),wrongWorld);r.tick(r.h());assertNull(r.world(r.h()).world.current);assertFalse(r.market(r.h()).owned);assertFalse(r.market(r.room.ends.get(1)).owned);
        }
    }

    @Test void wrongPeerCannotAdoptAnotherGuestsActualLegacyEnvelope() {
        try(var r=new Rig(4)){
            var a=r.room.ends.get(1);var b=r.room.ends.get(2);r.market(a).nativeFounded("属于A请求的旧副本");r.tick(a);
            var actual=a.net.take().stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals("LEGACY")).findFirst().orElseThrow().message();
            r.use(r.h());assertTrue(r.service(r.h()).handle(new CoopMessages.Message(actual.type(),actual.sessionId(),actual.seq(),actual.sentAtMillis(),actual.payloadJson(),b.id())));r.tick(r.h());assertNull(r.world(r.h()).world.current);assertFalse(r.market(r.h()).owned);
        }
    }

    @Test void oldHostDialogCannotApplyAfterItsExactSectorScopeIsGone(){
        try(var r=new Rig(2)){
            var g=r.room.ends.get(1);r.market(g).nativeFounded("旧世界残留");r.pump();var old=r.approval();
            var replacement=new World();replacement.add(PLANET);r.world(r.h()).world=replacement;r.world(r.h()).identity="campaign-new|MN-298-colony-world|terrain298";
            replacement.use();var accept=old.options.entrySet().stream().filter(e->positiveLabel(e.getValue())).findFirst().orElseThrow();
            old.plugin.optionSelected(accept.getValue(),accept.getKey());assertFalse(replacement.planets.get(PLANET).owned);assertTrue(replacement.saved.isEmpty());
        }
    }

    @Test void commercialImprovementCanUseSameHostRevisionWithoutAdoptingBlockedStorage() throws Exception {
        try(var r=new Rig(3)) {
            for(var e:r.room.ends) {
                var m=r.market(e);
                m.nativeFounded("Epsilon Warmunadoc I");m.addIndustry("population");
                if(e==r.h())m.addIndustry("commerce");
            }
            var g=r.room.ends.get(1);r.allTicks();r.drain();
            long rev=r.revision(r.h());
            r.use(g);var m=r.market(g);var recovery=r.service(g);
            assertTrue(r.storageBlocked(g));assertTrue(rev>0);
            m.addIndustry("commerce");
            var before=snapshot(g,m,"before").management();
            m.industryData.get("commerce").improved=true;
            var after=snapshot(g,m,"after").management();
            var edit=new CoopColonyManagement.Edit(before,after);
            assertEquals(rev,recovery.witnessedImprovementRevision(PLANET,edit));
            assertEquals(-1L,recovery.witnessedImprovementRevision(PLANET,new CoopColonyManagement.Edit(after,before)));
            assertEquals(-1L,recovery.witnessedImprovementRevision("wrong",edit));
            m.industryData.get("commerce").core="alpha_core";
            assertEquals(-1L,recovery.witnessedImprovementRevision(PLANET,new CoopColonyManagement.Edit(before,snapshot(g,m,"foreign").management())));
            m.industryData.get("commerce").core=null;
            r.world(g).declaredStorageEmpty=false;
            assertEquals(-1L,recovery.witnessedImprovementRevision(PLANET,edit));
            assertTrue(r.storageBlocked(g));assertEquals(0,r.revision(g));
        }
    }

    @Test void hostExistingMarketMustNotLeaveAnUnchangedRejectedProposalAsAnActiveFacilityEdit() {
        try(var r=new Rig(3)){
            for(var end:r.room.ends){
                var m=r.market(end);
                m.nativeFounded("Epsilon Warmunadoc I");
                m.addIndustry("population");
                if(end==r.h())m.addIndustry("commerce");
            }
            var guest=r.room.ends.get(2);
            r.allTicks();
            r.use(guest);
            String id=r.market(guest).id;
            assertFalse(r.service(guest).canProjectFacilities(PLANET,id),"still awaiting the host");
            r.drain();r.use(guest);
            assertTrue(r.service(guest).storageAuthorityConflicts(id));
            assertTrue(r.service(guest).canProjectFacilities(PLANET,id),"D3-02 exact unchanged, empty legacy proposal + HOST_MARKET_EXISTS");
            assertTrue(r.storageBlocked(guest),"never merge inventory or commit a new colony by facility proof");
            assertEquals(0,r.revision(guest));
            r.world(guest).declaredStorageEmpty=false;
            assertFalse(r.service(guest).canProjectFacilities(PLANET,id));
            r.world(guest).declaredStorageEmpty=true;
            r.market(guest).addIndustry("patrolhq");
            assertFalse(r.service(guest).canProjectFacilities(PLANET,id),"local edits are not the rejected proposal");
            assertFalse(r.service(guest).canProjectFacilities(PLANET,id+"-wrong"));
        }
    }
}

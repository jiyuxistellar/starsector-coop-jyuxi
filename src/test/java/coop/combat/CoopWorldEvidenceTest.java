package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CoopEncounterRounds;
import coop.fleet.CoopFleetSnapshot;
import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopMultiplayerLifecycle285Test.renew;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static coop.combat.CoopWorldEvidence.*;
import static org.junit.jupiter.api.Assertions.*;

/** Guest → host dispatch, host-issued authorization, native effects counted at the reconciler boundary. */
class CoopWorldEvidenceTest {
    static class Authority extends End implements CoopBattleResultReconciler.AuthoritativeFleets {
        boolean withdrawing;
        Observation held;
        public Observation pinned(String id,String encounter){return held;}
        public void releaseTargets(String encounter){held=null;}
        boolean pair; String version="roster-v1"; int writes,attempts;
        boolean fail,failPermit;
        int dispositions,bounties,milestones,wingCalls,credits;boolean dropSettlement,missingTerms;
        String interrupted="";
        final Map<String,Integer> effects=new LinkedHashMap<>();
        public Map<String,Runnable> witnessedEffects(CoopBattleResult result) {
            if (withdrawing) assertEquals("DISENGAGED",result.outcome());
            else assertTrue(Set.of("WIN","LOSS").contains(result.outcome()));
            var parts=new LinkedHashMap<String,Runnable>();
            for (var name:List.of("patrol","solo","scavenger","orbital","reconciled","statistics"))
                parts.put(name,()->{
                    effects.merge(name,1,Integer::sum);
                    if(interrupted.equals(name))throw new IllegalStateException("interrupted "+name);
                });
            return parts;
        }
        public boolean killTermsReady(CoopDelegatedBattleCoordinator.Binding b){return !missingTerms;}
        public void roundTargetKills(CoopDelegatedBattleCoordinator.Binding b,Map<String,CoopBattleEntityId> kills){
            assertEquals(1,kills.size());credits++;
        }
        final List<String> changes=new ArrayList<>();
        String occupied="";
        public boolean conflictsWithHost(String target,Set<String> players) {return occupied.equals(target);}
        boolean changedWing,secondFails;
        public boolean holdPursuitWings(CoopDelegatedBattleCoordinator.Binding b,String encounter,Set<String> wings) {
            return wings.equals(pair?Set.of("wing"):Set.of("wing","escort"));
        }
        public boolean attachActivePursuitWings(CoopDelegatedBattleCoordinator.Binding b,Set<String> wings) {
            return CoopEncounterRounds.includePursuitWings(CoopPursuitOrders.data(),b.battleId(),b.authority(),b.target(),wings);
        }
        coop.rewards.CoopSharedRewardService ledger;
        public String authorize(String t,String a,Set<String> ids,String battle) {
            return ledger.authorizeSharedBattle(t,a,ids,battle);
        }
        public void participation(String permit,String round,Map<String,String> ships){
            ledger.freezeParticipation(permit,round,ships);
        }
        public void committed(String permit,Set<String> players){ledger.sealBattleParticipants(permit,players);}
        public boolean permitMatches(CoopDelegatedBattleCoordinator.Binding b,boolean ready) {
            return ledger.verifiedBattlePermit(b.permit(),b.battleId(),b.target(),b.authority(),b.players(),ready);
        }
        public void settled(String permit){
            super.settled(permit);
            ledger.commitBattleSettlement(permit);
            if(failPermit)throw new IllegalStateException("interrupted after permit");
        }
        public void roundSettlementReady(CoopDelegatedBattleCoordinator.Binding b){
            dispositions++;if(dropSettlement)throw new IllegalStateException("interrupted after native callback");
        }
        public void roundNativeBountyWin(CoopDelegatedBattleCoordinator.Binding b){bounties++;}
        public void roundMilestonesReady(CoopDelegatedBattleCoordinator.Binding b,boolean victory){milestones++;}
        public void roundPursuitWingSettlement(CoopDelegatedBattleCoordinator.Binding b,String wing){wingCalls++;}
        boolean patrol,validPatrol=true,damaged;
        int resumed;
        public boolean resumeOriginalPatrol(CoopBattleResult result,String target){
            assertTrue(damaged);assertEquals("npc",target);resumed++;return true;
        }
        public boolean missionJournal(){return true;}
        public boolean verifyPatrol(CoopBattleResult result,String target,String encounter,String receipt) {
            if(damaged)return validPatrol && target.equals("npc") && receipt.equals("original") && result.destroyedFleetIds().isEmpty();
            return validPatrol && target.equals("npc") && receipt.isEmpty() && result.destroyedFleetIds().equals(List.of("npc"));
        }
        String missionStamp="archive-instance";
        public String missionVersion(String kind,String target,String encounter,String id,String actor,boolean arm) {
            return (patrol?"DIKTAT":"ARCHIVE").equals(kind) && target.equals("npc") ? missionStamp : "";
        }
        public String worldVersion(String target,String encounter){return changedWing && target.equals("wing")?"wing-changed":version;}
        public void roundCommitted(CoopDelegatedBattleCoordinator.Binding b,String parent,Set<String> players,Set<String> wings) {
            CoopEncounterRounds.seal(CoopPursuitOrders.data(),b.battleId(),parent,b.authority(),b.authority(),players,Set.of(b.target()));
        }
        public boolean applyWitnessed(CoopBattleResult result) {
            attempts++;
            return new CoopBattleResultReconciler(this).applyWitnessed(result,null,"");
        }
        String unavailable="";
        public boolean exists(String target){return !target.equals(unavailable);}
        public boolean despawn(String id){assertTrue(Set.of("npc","wing","escort").contains(id));changes.add(id);writes++;return !fail && !(secondFails && writes==2);}
        public boolean applySurvivingRoster(String id,List<CoopFleetSnapshot.Member> survivors){
            assertTrue(pair || withdrawing);assertEquals(withdrawing?"npc":"wing",id);
            assertEquals(List.of("survivor"),survivors.stream().map(CoopFleetSnapshot.Member::fleetMemberId).toList());
            changes.add(id);writes++;return true;
        }
        public void rebroadcastSet(){}
        public void restartEngageCooldown(String id){}
    }
    final Authority h=new Authority();
    final Map<String,Object> guest=new LinkedHashMap<>();
    Rig r;String battle;
    Map<String,Object> data;
    CoopMessages.Message report;
    void use(Map<String,Object> d){Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?d:null));}
    void host(){use(data);}
    void reset(){h.ledger=new coop.rewards.CoopSharedRewardService(r.h.net,r.h.session);r.h.co=new CoopDelegatedBattleCoordinator(r.h.net,r.h.session,r.now::get,h);}
    @BeforeEach void setup(TestInfo test) {
        r=new Rig(3);data=r.saved;reset();
        if(test.getTags().contains("heldNpc"))freezeNpc();
        if (test.getTags().contains("patrol")) {
            h.patrol=true;h.patrolBaseline="native-patrol";h.missionStamp="one-order";
        }
        if (test.getTags().contains("archive")) {
            r.a.protectedTarget="npc";r.a.requestedPatrolSeq=17;
            assertTrue(r.h.co.offerPersonalEncounter("npc",r.a.id(),17,"patrol","archive"));
            r.deliver(r.h,r.a);
            battle=r.a.binding.battleId();
            r.action(battle,r.a,START);r.action(battle,r.a,COMMIT);
        } else {battle=r.invite();r.active(battle);}
        assertEquals("GRANTED",read(data,battle).get("state"));
        report=make("WIN",4,"npc");
    }
    @AfterEach void finish(){r.close();}
    CoopMessages.Message make(String outcome,int size,String target) {
        var res=new CoopBattleResult(battle,r.a.id(),outcome,size,List.of(target),List.of());
        return CoopMessages.battleResult(r.h.session.sessionId(),size,r.now.get(),battle,r.a.id(),outcome,size,
                res.encodeBody()).withSenderId(r.a.id());
    }
    void returned() {
        r.action(battle,r.a,RETURN_BEGIN);r.loss(battle);r.action(battle,r.b,RETURN_READY);
        r.action(battle,r.a,RETURN_COMMIT);
        r.h.net.wire.clear();r.a.net.wire.clear();
        assertEquals("RETURNED",read(data,battle).get("state"));
        assertTrue(sameRound(data,read(data,battle)));
        assertEquals(0,h.settled);assertEquals(0,h.dispositions);
        assertFalse(CoopDelegatedBattleCoordinator.settledTargetWin(data,battle,r.a.id(),"npc"));
    }
    void prepare(){
        use(guest);r.a.co.rememberReport(report);host();
        r.deliver(r.a,r.h);
        assertEquals(PENDING,read(data,battle).get("state"));
        assertEquals(0,h.writes);
    }
    @SuppressWarnings("unchecked") void cold(){
        var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        data=(Map<String,Object>)xml.fromXML(xml.toXML(data));host();CoopPursuitOrders.loaded(Global.getSector());reset();renew(r,r.a);
    }
    void retry(long at){
        r.a.net.wire.clear();use(guest);r.a.co.queryWorldReceipts(at);host();r.deliver(r.a,r.h);
    }
    void ack() {
        use(guest);r.deliver(r.h,r.a);host();
        assertEquals(1,CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.GOT).size());
        assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT).isEmpty());
    }
    @Tag("patrol") @ParameterizedTest @ValueSource(strings={"resume","changed","wrong","receipt"})
    void originalDamagedPatrolCanFinishAfterNativeInterruption(String path){
        h.damaged=true;
        var ship=new CoopFleetSnapshot.Member("a","type","","","",.3f,.4f);
        var survivor=new CoopBattleResult.SurvivingFleet("npc",List.of(ship),true);
        var result=new CoopBattleResult(battle,r.a.id(),"WIN",4,List.of(),List.of(survivor));
        report=CoopMessages.battleResult(r.h.session.sessionId(),4,r.now.get(),battle,r.a.id(),"WIN",4,result.encodeBody(),"","original").withSenderId(r.a.id());
        returned();prepare();
        var row=read(data,battle);
        var original=begin(data,battle,r.a.id(),CoopDelegatedReceipt.signature(report),(String)row.get("version"));
        assertNotNull(original);assertNotNull(read(data,battle).get("patrolWriter"));cold();
        if(path.equals("changed"))h.missionStamp="other";
        if(path.equals("wrong"))h.validPatrol=false;
        if(path.equals("receipt"))retry(4100);else r.h.co.resumeMissingSources(4100);
        cold();retry(8100);
        boolean allowed=path.equals("resume")||path.equals("receipt");
        assertEquals(allowed?1:0,h.resumed);assertEquals(allowed?1:0,h.settled);
        assertEquals(0,h.attempts);assertEquals(allowed?DONE:APPLYING,read(data,battle).get("state"));
        assertEquals(!allowed,blocked(data,"npc"));
    }

    @Tag("patrol") @ParameterizedTest @ValueSource(strings={"original","wrong","rotation","conflict","receipt","absent"})
    void patrolRequiresOriginalEscrowAndIndependentDamage(String path) {
        returned();
        assertEquals("DIKTAT",read(data,battle).get("mission"));
        if (path.equals("wrong")) {
            h.validPatrol=false;r.h.co.admitWorldEvidence(report,true);
            assertEquals("RETURNED",read(data,battle).get("state"));assertEquals(0,h.writes);
            h.validPatrol=true;
        }
        prepare();
        if (path.equals("conflict")) r.h.co.admitWorldEvidence(make("LOSS",5,"npc"),false);
        if (path.equals("receipt")) {r.h.co.admitWorldEvidence(report,true);r.h.net.wire.clear();}
        cold();
        if (path.equals("rotation")) h.missionStamp="another-order";
        if (path.equals("absent")) h.validPatrol=false;
        retry(4000);cold();retry(8000);
        if (path.equals("absent")) {
            assertEquals(0,h.writes);assertTrue(blocked(data,"npc"));
            h.validPatrol=true;cold();retry(12000);
        }
        boolean payable=!path.equals("rotation")&&!path.equals("conflict");
        assertEquals(payable?1:0,h.writes);assertEquals(h.writes,h.settled);
        assertEquals(h.writes,h.dispositions);assertEquals(h.writes,h.bounties);
        if(payable)ack();else assertTrue(blocked(data,"npc"));
        System.out.println("SPECIAL DIKTAT "+path+" writes="+h.writes+" permits="+h.settled);
    }
    @Tag("archive") @ParameterizedTest @ValueSource(strings={"original","changed","conflict","receipt"})
    void archiveSoloReplaysOnlyTheOriginalMission(String path) {
        r.action(battle,r.a,RETURN_BEGIN);r.action(battle,r.a,RETURN_COMMIT);
        assertEquals("ARCHIVE",read(data,battle).get("mission"));
        assertEquals("RETURNED",read(data,battle).get("state"));
        assertEquals(0,h.settled);
        r.h.net.wire.clear();r.a.net.wire.clear();
        prepare();
        if (path.equals("conflict")) r.h.co.admitWorldEvidence(make("LOSS",5,"npc"),false);
        if (path.equals("receipt")) {r.h.co.admitWorldEvidence(report,true);r.h.net.wire.clear();}
        cold();
        if (path.equals("changed")) h.missionStamp="other-mission";
        retry(4000);cold();retry(8000);
        boolean payable=path.equals("original")||path.equals("receipt");
        assertEquals(payable?1:0,h.writes);
        assertEquals(h.writes,h.settled);assertEquals(h.writes,h.dispositions);assertEquals(h.writes,h.bounties);
        if (payable) ack();else assertTrue(blocked(data,"npc"));
        System.out.println("SPECIAL ARCHIVE "+path+" cold=2 writes="+h.writes+" permits="+h.settled);
    }
    @Test void localPredictionAndUnwitnessedOldReportCannotCreateVictory() {
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals("GRANTED",read(data,battle).get("state"));
        returned();
        use(guest);r.a.co.rememberReport(report);r.a.net.wire.clear();host();
        r.h.net.connected.remove(r.a.id());r.h.session.peerRegistry().markReconnecting(r.a.id());
        r.now.set(2000000);r.h.co.tick(null);r.now.set(5000000);r.h.co.tick(null);
        assertTrue(CoopPursuitOrders.blocked(data,"npc"));
        cold();retry(4000);
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals(0,h.attempts);assertFalse(CoopDelegatedReceipt.has(data,battle));
        System.out.println("R03 LOCAL noWitness=true expired=true writes=0");
    }
    @Test void liveAuthorizedWritesOnceAndLateDifferentResultKeepsBoth() {
        returned();prepare();
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals(1,h.attempts);assertEquals(1,h.writes);
        String receipt=CoopDelegatedReceipt.table(data,CoopDelegatedReceipt.KEY).get(battle);
        assertNotNull(receipt);
        r.h.co.admitWorldEvidence(make("LOSS",5,"npc"),true);
        assertEquals(1,h.writes);assertEquals(DISPUTE,read(data,battle).get("state"));
        assertEquals(receipt,CoopDelegatedReceipt.table(data,CoopDelegatedReceipt.KEY).get(battle));
        assertTrue(blocked(data,"npc"));assertFalse(blocked(data,"free"));
        System.out.println("R03 LIVE receiptRetained=true lateConflict=true writes=1");
    }
    @Test void missingOriginalWriteColdCurrentEvidenceTwiceNoReplay(){
        returned();prepare();assertTrue(blocked(data,"npc"));
        cold();retry(4000);assertEquals(1,h.writes);r.h.net.wire.clear();
        cold();retry(8000);ack();
        assertEquals(1,h.attempts);assertEquals(1,h.writes);
        assertEquals(DONE,read(data,battle).get("state"));assertFalse(blocked(data,"npc"));
        assertEquals(1,h.settled);assertEquals(1,h.dispositions);
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertTrue(CoopDelegatedBattleCoordinator.settledTargetWin(data,battle,r.a.id(),"npc"));
        System.out.println("R03 COLD originalReportDropped=true leaseRotated=2 ackDropped=true writes=1");
    }
    @Test void oldSocketAndOtherPlayerCannotConsumeStoredReport() throws Exception {
        returned();prepare();
        use(guest);r.a.co.queryWorldReceipts(4000);host();
        var request=r.a.net.wire.get(0).m();cold();
        r.h.co.handle(request);
        var payload=new org.json.JSONObject(request.payloadJson()).put("lease",r.b.session.peerSessionId());
        r.h.co.handle(new CoopMessages.Message(request.type(),request.sessionId(),5,5,payload.toString(),r.b.id()));
        assertEquals(0,h.attempts);retry(8000);assertEquals(1,h.writes);
        System.out.println("R03 STALE foreign=0 stale=0 current=1");
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void beforeWriteCompetingEnvelopesInEitherOrderNeverChooseFirst(boolean reverse) {
        returned();
        var first=report;var second=make("WIN",5,"npc");
        r.h.co.admitWorldEvidence(reverse?second:first,false);
        r.h.co.admitWorldEvidence(reverse?first:second,false);
        r.h.co.admitWorldEvidence(first,true);r.h.co.admitWorldEvidence(second,true);
        cold();var row=read(data,battle);
        assertEquals(DISPUTE,row.get("state"));
        assertEquals(Set.of(first.payloadJson(),second.payloadJson()),Set.of(row.get("payload"),row.get("conflictingReport")));
        assertEquals(0,h.attempts);assertEquals(0,h.settled);assertTrue(blocked(data,"npc"));assertFalse(blocked(data,"other"));
        System.out.println("R03 DUAL reverse="+reverse+" evidence=2 isolated=true writes=0");
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void opposingOutcomesAreRetainedInBothOrders(boolean reverse) {
        returned();
        var lost=make("LOSS",4,"npc");
        r.h.co.admitWorldEvidence(reverse?report:lost,false);
        r.h.co.admitWorldEvidence(reverse?lost:report,false);
        cold();
        var row=read(data,battle);
        assertEquals(DISPUTE,row.get("state"));
        assertEquals(Set.of(lost.payloadJson(),report.payloadJson()),Set.of(row.get("payload"),row.get("conflictingReport")));
        assertFalse(CoopPursuitOrders.select(data,r.h.session.sessionId(),battle,r.a.id(),"npc","child","v",
                Set.of(r.a.id()),50,"delegated"));
        assertNull(begin(data,battle,r.a.id(),CoopDelegatedReceipt.signature(report),"roster-v1"));
        assertEquals(0,h.attempts);
        System.out.println("R03 WIN_LOSS reverse="+reverse+" bothRetained=true writes=0");
    }
    @Test void pursuitUsesOneWorldCommitAndBothOriginalPermitsAfterCold() {
        String first=battle;
        returned();
        r.a.co.localClosed();r.b.co.localClosed();assertTrue(r.a.co.requestPursuit());
        r.deliver(r.a,r.h);CoopMultiplayerLifecycle285Test.health(r,1001);
        battle=r.a.co.binding().battleId();
        assertNotEquals(first,battle);
        r.active(battle);
        report=make("WIN",3,"npc");
        returned();prepare();cold();
        assertTrue(CoopPursuitOrders.blocked(data,"npc"));
        retry(4500);cold();retry(8700);ack();
        assertFalse(CoopPursuitOrders.blocked(data,"npc"),"confirmed child must release only its own chain");
        assertFalse(blocked(data,"npc"));
        assertEquals("ORIGINAL_CHILD_RECEIPT",CoopPursuitOrders.read(data,"npc",first).get("resolution"));
        assertEquals(1,h.writes);assertEquals(2,h.settled);assertEquals(2,h.dispositions);
        assertEquals(battle,read(data,first).get("confirmedBy"));
        assertEquals("RELEASED",read(data,first).get("awards"));
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertFalse(CoopDelegatedReceipt.has(data,first));
        System.out.println("R03 PURSUIT worldWrites=1 returnPermits=2 cold=2");
    }
    @Test void permitInterruptedAfterNativeWorldNeverDuplicatesOnColdRetry() {
        returned();prepare();h.failPermit=true;
        assertThrows(IllegalStateException.class,()->r.h.co.admitWorldEvidence(report,true));
        assertEquals("RELEASING",read(data,battle).get("awards"));
        assertTrue(CoopDelegatedReceipt.has(data,battle));
        cold();retry(4100);cold();retry(8500);
        assertEquals(1,h.attempts);assertEquals(1,h.writes);assertEquals(1,h.settled);
        assertEquals(1,h.dispositions);
        assertEquals("RELEASED",read(data,battle).get("awards"));
        System.out.println("R03 AWARD fault=afterPermit writes=1 permitCalls=1 permitReadback=1 disposition=1");
    }
    @Test void wrongRewardPermitStopsWorldWrite() {
        returned();prepare();
        ((Map<?,?>)data.get("coop.rewardBattlePermits.v1")).remove(read(data,battle).get("permit"));
        cold();retry(4100);
        assertEquals(0,h.writes);assertEquals(0,h.settled);assertTrue(blocked(data,"npc"));
    }
    @Test void changedIndividualLossAfterSealDoesNotReleaseAnyWorldOrAward() {
        returned();prepare();
        ((Map<?,?>)data.get("coop.delegatedBattleJournal.v1")).remove(battle+":loss:"+r.b.id());
        cold();retry(4100);
        assertEquals(0,h.writes);assertEquals(0,h.settled);assertEquals(0,h.dispositions);
        assertTrue(blocked(data,"npc"));
    }
    @Test void rosterChangeAndForeignTargetFailClosed(){
        returned();r.h.co.admitWorldEvidence(make("WIN",4,"other"),true);assertEquals(0,h.attempts);
        prepare();cold();h.version="new";retry(4000);
        assertEquals(0,h.attempts);assertEquals(0,h.settled);assertTrue(blocked(data,"npc"));
    }
    @Test void uncertainWriteNeverRetriesNativeMutation(){
        returned();prepare();h.fail=true;retry(4000);
        assertEquals(APPLYING,read(data,battle).get("state"));
        cold();retry(8000);
        assertEquals(1,h.attempts);assertEquals(1,h.writes);assertFalse(CoopDelegatedReceipt.has(data,battle));
    }

    CoopMessages.Message group(String outcome,String... ids) {
        var res=new CoopBattleResult(battle,r.a.id(),outcome,4,List.of(ids),List.of());
        return CoopMessages.battleResult(r.h.session.sessionId(),14,r.now.get(),battle,r.a.id(),outcome,4,
                res.encodeBody()).withSenderId(r.a.id());
    }
    @ParameterizedTest @ValueSource(strings={"wing","escort"})
    void hostedOverlapRejectsEntireLateConvoyAndCanOnlyRetryAsSameGroup(String busy) {
        h.occupied=busy;
        r.a.co.reportNativeWings(battle,Set.of("wing","escort"));r.deliver(r.a,r.h);
        assertEquals(Set.of("npc"),targets(read(data,battle)));
        assertFalse(r.h.co.conflictsWithDelegation("wing",Set.of()));
        var audit=(Map<?,?>)data.get("coop.delegatedBattleJournal.v1");
        assertTrue(audit.containsKey(battle+":heldWingConflict"));
        h.occupied="";
        r.a.co.reportNativeWings(battle,Set.of("wing"));r.deliver(r.a,r.h);
        assertTrue(audit.containsKey(battle+":heldWingConflict"));
        convoy();
        assertTrue(r.h.co.conflictsWithDelegation("escort",Set.of()));
        assertFalse(audit.containsKey(battle+":heldWingConflict"));
        prepare();cold();retry(4500);cold();retry(9000);
        assertEquals(3,h.writes);assertEquals(1,h.settled);
        System.out.println("GROUP-CONTEST first="+busy+" partial=0 original=3 settlement=1");
    }
    @Test void contestedWingCannotBeOmittedToSettlePrimaryAlone() {
        h.occupied="wing";r.a.co.reportNativeWings(battle,Set.of("wing","escort"));r.deliver(r.a,r.h);
        r.action(battle,r.a,RETURN_BEGIN);r.loss(battle);r.action(battle,r.b,RETURN_READY);r.action(battle,r.a,RETURN_COMMIT);
        assertTrue(blocked(data,"npc"));assertFalse(blocked(data,"wing"));assertFalse(blocked(data,"escort"));
        assertTrue(r.h.co.admitWorldEvidence(report,true));cold();retry(4900);
        assertEquals(0,h.writes);assertEquals(0,h.settled);
    }
    @Test void d12MissingWingTransmissionBeforeBChangesLease() {
        h.pair=true;
        String session=r.h.session.sessionId(),b=r.b.id();
        var tactical=CoopBattleIdentity.createId(session,b,559);
        assertTrue(r.h.co.replicaBattleNotice(CoopMessages.battleBegin(session,559,1,tactical,b,
                "Corvus","Fast Picket","npc",CoopMessages.BattleKind.PLAYER).withSenderId(b)));
        r.a.co.reportNativeWings(battle,Set.of("wing"));r.a.net.wire.clear();
        r.now.addAndGet(2100);r.a.co.tick(null);r.deliver(r.a,r.h);
        assertEquals(Set.of("npc","wing"),targets(read(data,battle)));
        r.h.net.wire.clear(); // lose the first host acknowledgement too
        r.now.addAndGet(2100);r.a.co.tick(null);r.deliver(r.a,r.h);r.deliver(r.h,r.a);
        assertEquals(Set.of("npc","wing"),targets(read(data,battle)));
        r.h.net.connected.remove(r.b.id());r.now.set(291679);r.h.co.tick(null);
        r.now.set(299332);renew(r,r.b);r.h.co.tick(null);
        r.now.set(721116);r.loss(battle);returned();
        r.now.set(815979);r.h.co.tick(null);
        var member=new CoopFleetSnapshot.Member("survivor","wolf","wolf_Assault","Wolf","",.6f,.35f);
        var result=new CoopBattleResult(battle,r.a.id(),"WIN",6,List.of("npc"),
                List.of(new CoopBattleResult.SurvivingFleet("wing",List.of(member),true)));
        report=CoopMessages.battleResult(r.h.session.sessionId(),8624,r.now.get(),battle,r.a.id(),"WIN",6,
                result.encodeBody()).withSenderId(r.a.id());
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals(DONE,read(data,battle).get("state"));
        for(int i=0;i<4;i++){
            renew(r,r.b);
            assertTrue(r.h.co.admitWorldEvidence(report,true));
        }
        assertEquals(List.of("npc","wing"),h.changes);
        assertEquals(1,h.settled);assertEquals(1,h.dispositions);
        System.out.println("D12 ACK loss+resend B renewed mixed result 8624 delay=94863ms edits=2 permit=1 replays=4");
    }
    void convoy() {
        r.a.co.reportNativeWings(battle,Set.of("wing","escort"));r.deliver(r.a,r.h);
        assertEquals(Set.of("npc","wing","escort"),targets(read(data,battle)));
        report=group("WIN","npc","wing","escort"); returned();
    }
    @Test void missingDuplicateOrForeignWingNeverReachesWorld() {
        convoy();
        for (var invalid: List.of(group("WIN","npc"),group("WIN","npc","wing","else"),
                group("WIN","npc","wing","escort","wing"))) {
            assertTrue(r.h.co.admitWorldEvidence(invalid,true));
            assertEquals(0,h.attempts);
        }
        prepare();cold();retry(4000);cold();retry(8000);ack();
        assertEquals(List.of("npc","wing","escort"),h.changes);
        assertEquals(1,h.settled);assertEquals(1,h.dispositions);
        assertTrue(targets(read(data,battle)).stream().noneMatch(id->blocked(data,id)));
        System.out.println("R03 MULTI targets=3 retries=2 worldCalls=1 permit=1");
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void contradictoryWingReportsBlockExactlyOriginalTargets(boolean reverse) {
        convoy();var losing=group("LOSS","npc","wing","escort");
        r.h.co.admitWorldEvidence(reverse?report:losing,false);r.h.co.admitWorldEvidence(reverse?losing:report,false);
        cold();var row=read(data,battle);
        assertEquals(DISPUTE,row.get("state")); assertEquals(Set.of(report.payloadJson(),losing.payloadJson()),
                Set.of(row.get("payload"),row.get("conflictingReport")));
        assertTrue(targets(row).stream().allMatch(id->blocked(data,id)));assertFalse(blocked(data,"bystander"));
        assertEquals(0,h.writes);assertEquals(0,h.settled);
    }
    @Test void wingChangedAfterSaveRefusesPrimaryToo() {
        convoy();prepare();cold();h.changedWing=true;retry(4000);
        assertEquals(0,h.attempts);assertEquals(0,h.writes);assertTrue(blocked(data,"wing"));
    }
    @ParameterizedTest @ValueSource(strings={"wing","escort","changed"})
    void canResumeOnlyTheUntouchedOriginalSuffix(String gap) {
        convoy();prepare();h.unavailable=gap.equals("changed")?"wing":gap;
        retry(4000);var interrupted=read(data,battle);
        assertEquals("WRITTEN",interrupted.get("edit/npc"));
        assertEquals("NOT_STARTED",interrupted.get("edit/"+h.unavailable));
        assertEquals(0,h.settled);assertTrue(blocked(data,"npc"));
        h.unavailable="";h.changedWing=gap.equals("changed");cold();retry(8000);cold();retry(12000);
        if(h.changedWing){
            assertEquals(List.of("npc"),h.changes);assertEquals(0,h.settled);
            assertEquals(APPLYING,read(data,battle).get("state"));return;
        }
        ack();assertEquals(List.of("npc","wing","escort"),h.changes);assertEquals(1,h.settled);
        for(String id:h.changes)assertEquals("WRITTEN",read(data,battle).get("edit/"+id));
        assertEquals(DONE,read(data,battle).get("state"));
        System.out.println("SPECIAL EDIT gap="+gap+" applied="+h.changes+" permits=1");
    }
    @Test void finalEditBeforeBatchMarkerNeedsNoSecondWriter() {
        convoy();prepare();
        var m=begin(data,battle,r.a.id(),CoopDelegatedReceipt.signature(report),h.version);
        assertTrue(h.applyWitnessed(result(m)));
        assertFalse(read(data,battle).containsKey("nativeDone"));
        h.changedWing=true;retry(4000);cold();retry(8000);ack();
        assertEquals(List.of("npc","wing","escort"),h.changes);
        assertEquals(1,h.attempts);assertEquals(1,h.settled);assertEquals(1,h.dispositions);
        assertEquals(DONE,read(data,battle).get("state"));
    }
    @Test void partialFleetApplicationDoesNotRepeatFirstWrite() {
        convoy();prepare();h.secondFails=true;retry(4000);cold();retry(8000);
        assertEquals(APPLYING,read(data,battle).get("state"));
        assertEquals(List.of("npc","wing"),h.changes);assertEquals(0,h.settled);
        assertTrue(blocked(data,"escort"));assertFalse(CoopDelegatedReceipt.has(data,battle));
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void afterWriterBeforeOrAfterSealCompletesOnlyOutstandingLedger(boolean sealed) {
        convoy();prepare();
        var m=begin(data,battle,r.a.id(),CoopDelegatedReceipt.signature(report),h.version);
        assertTrue(h.applyWitnessed(result(m)));writeFinished(data,m);
        if (sealed) CoopDelegatedReceipt.seal(data,m);
        cold();retry(4000);cold();retry(8000);ack();
        assertEquals(List.of("npc","wing","escort"),h.changes);
        assertEquals(1,h.attempts);assertEquals(1,h.settled);assertEquals(1,h.dispositions);
        assertEquals(DONE,read(data,battle).get("state"));
    }

    @Tag("archive") @ParameterizedTest @ValueSource(strings={"patrol","solo","scavenger","orbital","reconciled","statistics"})
    void recoverSiblingsWithoutRepeatingNativeWorldOrUncertainComponent(String callback) {
        r.action(battle,r.a,RETURN_BEGIN);r.action(battle,r.a,RETURN_COMMIT);
        r.h.net.wire.clear();r.a.net.wire.clear();prepare();h.interrupted=callback;
        assertThrows(IllegalStateException.class,()->r.h.co.admitWorldEvidence(report,true));
        assertEquals(1,h.writes);
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals("RECONCILING",read(data,battle).get("step/native/"+callback));
        cold();r.h.co.resumeMissingSources(4000);cold();retry(8100);ack();
        assertEquals(6,h.effects.size());assertEquals(Set.of(1),new HashSet<>(h.effects.values()));
        assertEquals(1,h.writes);assertEquals(1,h.dispositions);assertEquals(1,h.bounties);
        assertEquals(1,h.milestones);assertEquals("RELEASING",read(data,battle).get("awards"));
        assertFalse(completeSteps(data,battle));
        assertFalse(((Map<?,?>)data.get(WAITING)).containsKey(battle));
        System.out.println("SPECIAL EFFECTS interrupted="+callback+" native="+h.writes+" receipts="+h.effects+" held=1");
    }
    @Test void dispositionFaultIsIsolatedAndOtherCallbacksContinueOnlyOnce() {
        convoy();prepare();h.dropSettlement=true;
        reserveWings(data,battle,Set.of("wing","escort"));
        assertThrows(IllegalStateException.class,()->r.h.co.admitWorldEvidence(report,true));
        assertEquals("RECONCILING",read(data,battle).get("step/settlement"));
        assertEquals(0,h.bounties);assertEquals(0,h.milestones);
        cold();retry(4000);cold();retry(8000);
        assertEquals(1,h.attempts);assertEquals(1,h.dispositions);
        assertEquals(1,h.bounties);assertEquals(1,h.milestones);assertEquals(2,h.wingCalls);
        assertEquals("RELEASING",read(data,battle).get("awards"));
        assertEquals("RETURNED",read(data,battle).get("step/bounty"));
        assertEquals("RECONCILING",read(data,battle).get("step/settlement"));
        assertFalse(completeSteps(data,battle));
        System.out.println("R03 PARTS uncertain=settlement writes=1 settlementAttempts=1 bounty=1 wings=2 milestones=1");
    }
    @Test void missingQuoteCanBeRepairedBeforeAnActualCallWithoutRepeatingAnySibling() {
        returned();
        var row=read(data,battle);
        var kills=Map.of("victim",new CoopBattleEntityId(r.a.id(),"ship"));
        @SuppressWarnings("unchecked") var seats=(Map<String,String>)row.get("seats");
        var original=new CoopDelegatedBattleCoordinator.Binding(battle,r.a.id(),seats.keySet(),seats,
                "npc",(String)row.get("enemy"),(String)row.get("location"),(String)row.get("permit"));
        reserveAwards(data,original,kills);
        prepare();cold();h.missingTerms=true;retry(4000);
        assertEquals("WAITING_SOURCE",read(data,battle).get("step/kills"));
        assertEquals(0,h.credits);assertEquals(1,h.dispositions);assertEquals(1,h.bounties);
        ack();host();cold();
        r.h.co.resumeMissingSources(8000);assertEquals(0,h.credits);
        h.missingTerms=false;
        r.h.co.resumeMissingSources(11500);cold();r.h.co.resumeMissingSources(16000);
        assertTrue(((Map<?,?>)data.get(WAITING)).isEmpty());
        assertEquals(1,h.credits);assertEquals(1,h.writes);assertEquals(1,h.bounties);
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertEquals("RETURNED",read(data,battle).get("step/kills"));
    }
    @Test void duplicateAndReentrantCompletionDoNotReissueBountyOrRepairs() {
        returned();prepare();r.h.co.admitWorldEvidence(report,true);
        var calls=new int[1];
        assertTrue(step(data,battle,"repair-fixture",()->{
            calls[0]++;assertFalse(step(data,battle,"repair-fixture",()->fail("reentrant")));
        }));
        cold();retry(4000);
        assertTrue(step(data,battle,"repair-fixture",()->fail("repeat")));
        assertTrue(completeSteps(data,battle));
        assertEquals(1,calls[0]);assertEquals(1,h.dispositions);assertEquals(1,h.bounties);assertEquals(1,h.milestones);
    }
    static CoopMessages.Message witnessed(Rig room,String id,End pilot,CoopMessages.BattleTransitionAction phase,String first){
        var base=CoopMessages.battleTransition(room.h.session.sessionId(),10,room.now.get(),"st1."+id,id,phase,
                phase==RETURN_BEGIN?"WIN":"","enemy","Corvus","npc");
        var fields=new LinkedHashMap<>(CoopJson.parseObject(base.payloadJson()));
        fields.put("pilotMember",first);
        return new CoopMessages.Message(base.type(),base.sessionId(),10,room.now.get(),
                coop.compat.CoopNexCommandLedger.json(fields),pilot.id());
    }

    @ParameterizedTest @ValueSource(strings={"", "original"})
    void contradictoryDeploymentCannotChangeReturnOrConsumeLegitimateRetry(String pilot){
        assertTrue(r.h.co.relayControl(witnessed(r,battle,r.a,RETURN_BEGIN,pilot)));
        r.loss(battle);
        r.action(battle,r.b,RETURN_READY);
        var other=witnessed(r,battle,r.a,RETURN_COMMIT,pilot.isEmpty()?"invented":"");
        assertTrue(r.h.co.relayControl(other));
        assertNotEquals("RETURNED",read(data,battle).get("state"));
        assertEquals(0,h.settled);
        var valid=witnessed(r,battle,r.a,RETURN_COMMIT,pilot);
        assertTrue(r.h.co.relayControl(valid));
        assertEquals("RETURNED",read(data,battle).get("state"));
        assertEquals(0,h.settled,"world proof must precede all awards");
        r.h.net.wire.clear();r.a.net.wire.clear();
        prepare();
        r.h.co.admitWorldEvidence(report,true);
        assertEquals(1,h.writes);
        assertEquals(1,h.settled);
        assertTrue(r.h.co.relayControl(valid));
        assertTrue(r.h.co.relayControl(other));
        assertEquals(1,h.settled);
    }

    void zeroReplicaReturn(String result) {
        r.action(battle,r.a,RETURN_BEGIN,result);
        assertTrue(r.h.co.relayControl(CoopMessages.allyBattleResult(r.h.session.sessionId(),1,1,"shared:"+battle+":"+r.b.id(),
                r.a.id(),new CoopAllyBattleOutcome(r.b.id(),List.of(),List.of())).withSenderId(r.a.id())));
        r.action(battle,r.b,RETURN_READY);
        var commit=CoopMessages.battleTransition(r.h.session.sessionId(),10,1,"st1."+battle,battle,RETURN_COMMIT,"","enemy","Corvus","npc");
        var fields=new java.util.LinkedHashMap<>(CoopJson.parseObject(commit.payloadJson()));fields.put("pilotMember","74cf");
        var payload=coop.compat.CoopNexCommandLedger.json(fields);
        assertTrue(r.h.co.relayControl(new CoopMessages.Message(commit.type(),commit.sessionId(),10,1,payload,r.a.id())));
        assertEquals("RETURNED",read(data,battle).get("state"));
        r.h.net.wire.clear();r.a.net.wire.clear();
    }
    @Test void fullWithdrawalFromOriginalPilotSettlesOnceAndDoesNotCreateVictory() {
        h.withdrawing=true;
        zeroReplicaReturn("DISENGAGED");
        var survivor = new CoopFleetSnapshot.Member("survivor","wolf","wolf_Assault","","",.5f,1f);
        var result = new CoopBattleResult(battle,r.a.id(),"DISENGAGED",3,List.of(),
                List.of(new CoopBattleResult.SurvivingFleet("npc",List.of(survivor),true)));
        var m=CoopMessages.battleResult(r.h.session.sessionId(),1649,r.now.get(),battle,r.a.id(),
                result.outcome(),3,result.encodeBody()).withSenderId(r.a.id());
        assertTrue(r.h.co.admitWorldEvidence(m,false));
        assertEquals(PENDING,read(data,battle).get("state"));
        r.h.co.admitWorldEvidence(m,true);
        r.h.co.admitWorldEvidence(m,true);
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertEquals(1,h.writes);
        assertEquals(1,h.settled);
        assertEquals(0,h.milestones);
    }
    @Test void contradictingWithdrawalStillQuarantinesTheReport() {
        zeroReplicaReturn("WIN");
        var m=make("DISENGAGED",4,"npc");
        r.h.co.admitWorldEvidence(m,true);
        assertEquals(DISPUTE,read(data,battle).get("state"));
        assertEquals(0,h.writes);
        assertEquals(0,h.settled);
    }

    @Test void f48MirrorCannotResurrectTheFourDefeatedShips() {
        var ids=Set.of("94b5","94b9","94bb","94b7");
        var members=ids.stream().map(x->new CoopFleetSnapshot.Member(x,"lasher","lasher_Standard","","",.5f,1f)).toList();
        var submitted=new CoopBattleResult(battle,r.a.id(),"WIN",3,List.of(),
                List.of(new CoopBattleResult.SurvivingFleet("npc",members,true)));
        var m=CoopMessages.battleResult(r.h.session.sessionId(),1649,r.now.get(),battle,r.a.id(),
                submitted.outcome(),3,submitted.encodeBody()).withSenderId(r.a.id());
        returned();r.h.co.admitWorldEvidence(m,false);
        var pin=new Observation(h.version,"","native",ids);
        String digest=CoopDelegatedReceipt.signature(m);
        assertFalse(bindDefeat(data,battle,digest,pin,Set.of("94b5"),true));
        assertFalse(bindDefeat(data,battle,digest,pin,Set.of("foreign"),false));
        assertTrue(bindDefeat(data,battle,digest,pin,ids,true));
        assertEquals(4,result(m).survivingFleets().get(0).members().size());
        assertEquals(List.of("npc"),nativeResult(read(data,battle),result(m)).destroyedFleetIds());
        assertTrue(pin.sameBody(new Observation("changedCR","","native",ids)));
        assertFalse(pin.sameBody(new Observation("changedHP","","new",ids)));
        r.h.co.admitWorldEvidence(m,true);r.h.co.admitWorldEvidence(m,true);
        assertEquals(List.of("npc"),sealedResult(data,battle,read(data,battle)).destroyedFleetIds());
        assertEquals(1,h.writes);
    }

    @Test void f11LostPrepareAndCommitNewLeaseResubmitsExactOriginal() {
        returned();r.a.co.localClosed();
        use(guest);r.a.co.rememberReport(report);r.a.net.wire.clear();host();
        r.now.addAndGet(4600);renew(r,r.a);r.h.co.tick(null);r.deliver(r.h,r.a);
        retry(9200);retry(14000);
        assertEquals(1,h.writes);
        assertEquals(CoopDelegatedReceipt.signature(report),read(data,battle).get("digest"));
        ack();retry(18000);assertEquals(1,h.settled);
    }

    @Test void f44LostAckRotatedAfterCloseSavesWithCurrentProofOnly() {
        returned();r.a.co.localClosed();prepare();
        r.h.co.admitWorldEvidence(report,true);r.h.net.wire.clear();
        r.now.addAndGet(4500);renew(r,r.a);r.h.co.tick(null);
        retry(8100);ack();String proof=r.h.co.saveProof(r.a.id(),"cut-A");
        use(guest);assertTrue(r.a.co.needsOriginalScene("other",proof));
        assertFalse(r.a.co.needsOriginalScene("cut-A",proof));assertEquals(1,h.writes);
    }

    @Test void f50WaitReevaluatesOnlyCommittedWorldReportOnHostTick(){
        returned();h.version="";r.h.co.admitWorldEvidence(report,false);
        h.version="roster-v1";r.now.addAndGet(2400);r.h.co.tick(null);
        assertEquals(0,h.writes);
        h.version="";r.h.co.admitWorldEvidence(report,true);
        h.version="roster-v1";r.now.addAndGet(2400);r.h.co.tick(null);
        r.now.addAndGet(2400);r.h.co.tick(null);
        assertEquals(1,h.writes);assertEquals(1,h.settled);
    }

    @Test void zeroDeploymentSeatAndRenewalCannotOverlapOrStrandOriginal(){
        zeroReplicaReturn("WIN");
        String old=r.a.session.peerSessionId();
        r.now.addAndGet(4588);
        var fresh=renew(r,r.a);
        r.h.co.tick(null);
        r.deliver(r.h,r.a);
        assertEquals(fresh,r.a.co.binding().leases().get(r.a.id()));
        assertNotEquals(old,fresh);
        assertTrue(r.h.co.admitWorldEvidence(report,false));
        assertEquals(PENDING,read(data,battle).get("state"));
        assertEquals(old,read(data,battle).get("returnLease"));
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals(DONE,read(data,battle).get("state"));assertEquals(1,h.writes);assertEquals(1,h.settled);
    }
    @Test void d27OriginalLossCanBeVerifiedOnlyAfterAuthenticatedRotation(){
        zeroReplicaReturn("LOSS");
        String old=r.a.session.peerSessionId();
        var loss=make("LOSS",4,"npc");
        r.now.addAndGet(4588);var current=renew(r,r.a);
        r.h.co.admitWorldEvidence(loss,true);
        assertEquals(0,h.writes,"renewal has not reached the coordinator");
        r.h.co.tick(null);
        assertFalse(witness(data,loss,"foreign",h.version));
        r.h.co.admitWorldEvidence(loss,true);
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals(old,read(data,battle).get("returnLease"));
        assertEquals(current,read(data,battle).get("witnessLease"));
        assertNotEquals(current,old);assertEquals(1,h.settled);
        for(int i=0;i<4;i++)r.h.co.admitWorldEvidence(loss,true);
        assertEquals(1,h.writes);assertEquals(0,h.bounties);
        System.out.println("D27 LOSS renewed=1 sealed=original writes=1 permits=1 replays=4");
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void d08UnavailableVersionNeedsExactReadbackAndOriginalEvidence(boolean changed){
        zeroReplicaReturn("WIN");h.version="";
        r.h.co.admitWorldEvidence(report,true);
        assertTrue(blocked(data,"npc"));assertEquals(0,h.writes);assertEquals(0,h.settled);
        h.version=changed?"other":"roster-v1";r.h.co.admitWorldEvidence(report,true);
        assertEquals(changed?0:1,h.writes);assertEquals(h.writes,h.settled);
        h.version="roster-v1";r.h.co.admitWorldEvidence(report,true);
        assertEquals(changed?0:1,h.writes);
        System.out.println("D08 readable=true conflict="+changed+" writes="+h.writes+" permit="+h.settled);
    }

    @Test void idleProducerCanReportWitnessedAllyWithoutBecomingEligible(){
        r.action(battle,r.a,RETURN_BEGIN,"WIN");
        r.loss(battle);r.action(battle,r.b,RETURN_READY);
        var m=CoopMessages.battleTransition(r.h.session.sessionId(),10,1,"st1."+battle,battle,RETURN_COMMIT,"","enemy","Corvus","npc");
        var fields=new LinkedHashMap<>(CoopJson.parseObject(m.payloadJson()));fields.put("pilotMember","");
        var payload=coop.compat.CoopNexCommandLedger.json(fields);
        assertTrue(r.h.co.relayControl(new CoopMessages.Message(m.type(),m.sessionId(),10,1,payload,r.a.id())));
        r.h.net.wire.clear();r.a.net.wire.clear();
        assertEquals("RETURNED",read(data,battle).get("state"));
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals(1,h.writes);assertEquals(1,h.settled);
    }
    @Test void d08FreshReadAfterColdUsesOnlyAuthenticatedWorldReview(){
        zeroReplicaReturn("WIN");h.version="";
        use(guest);r.a.co.rememberReport(report);host();r.deliver(r.a,r.h);
        assertEquals("AWAIT_TARGET_PROOF",read(data,battle).get("state"));
        cold();retry(4000);assertEquals(0,h.writes);
        h.version="roster-v1";retry(9000);retry(14500);
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals(1,h.writes);assertEquals(1,h.settled);ack();
    }

    @Test void sameRoundAfterCampaignReceiptCanAnswerCommonSave() {

        returned(); r.a.co.localClosed(); r.b.co.localClosed();
        prepare();
        String one="save-01/a",two="save-01/b";
        assertEquals("",r.h.co.saveProof(r.a.id(),one));
        assertTrue(r.a.co.needsOriginalScene());
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        String a=r.h.co.saveProof(r.a.id(),one), b=r.h.co.saveProof(r.b.id(),two);
        assertEquals(128,a.length());
        assertEquals(128,b.length());
        assertEquals("",r.h.co.saveProof("outsider","other"));
        use(guest);
        assertTrue(r.a.co.needsOriginalScene(one,a),"must receive personal receipt");
        r.deliver(r.h,r.a);
        assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.GOT).containsKey(battle));
        assertEquals(1,h.writes);
        assertTrue(r.a.co.needsOriginalScene(one,b),"other seat");
        assertTrue(r.a.co.needsOriginalScene("otherCut",a),"stale proof");
        assertTrue(r.a.co.needsOriginalScene());
        assertFalse(r.a.co.needsOriginalScene(one,a),"return author still waiting after receipt");
        assertFalse(r.b.co.needsOriginalScene(two,b),"returned wing still waiting");
        assertFalse(r.a.co.needsOriginalScene(one,a));
        host();
        assertEquals(1,h.writes);
        r.h.co.admitWorldEvidence(make("LOSS",5,"npc"),true);
        assertEquals("",r.h.co.saveProof(r.a.id(),one),"dispute");
        assertEquals(1,h.writes);
    }
    private String expiredBeforeOriginalArrived() {return expiredBeforeOriginalArrived(false);}
    private String expiredBeforeOriginalArrived(boolean destroyed) {
        if (h.withdrawing) zeroReplicaReturn("DISENGAGED"); else returned();
        r.a.co.localClosed();
        use(guest);r.a.co.rememberReport(report);
        r.a.net.wire.clear();host();
        String old=r.a.session.peerSessionId();
        r.h.net.connected.remove(r.a.id());
        r.h.session.peerRegistry().markReconnecting(r.a.id());
        r.now.addAndGet(100);r.h.co.tick(null);
        r.now.addAndGet(61000);r.h.co.tick(null);
        if (!destroyed && !h.withdrawing) assertTrue(CoopPursuitOrders.blocked(data,"npc"));
        assertFalse(CoopDelegatedReceipt.has(data,battle));
        assertEquals(0,h.writes);
        String fresh=renew(r,r.a);
        assertNotEquals(old,fresh);
        r.h.co.tick(null);
        return fresh;
    }
    @Test void closedAuthorityAfterExpiryMayOnlySubmitItsOriginalWitnessedReturn(){
        String old=r.a.session.peerSessionId();
        String fresh=expiredBeforeOriginalArrived();
        // An ordinary result with a retired scope cannot take the recovery path.
        r.h.co.admitWorldEvidence(report,true);
        assertEquals(0,h.writes);
        retry(r.now.get()+4500);
        assertEquals(1,h.writes,"host-sealed return was lost when the authority expired");
        assertEquals(1,h.settled);
        assertEquals(old,read(data,battle).get("returnLease"));
        assertEquals(fresh,read(data,battle).get("witnessLease"));
        retry(r.now.get()+9000);ack();retry(r.now.get()+14000);
        assertEquals(1,h.writes);assertEquals(1,h.settled);
        assertFalse(CoopPursuitOrders.blocked(data,"npc"));
        String proof=r.h.co.saveProof(r.a.id(),"cut-after-expiry");
        assertFalse(proof.isEmpty(),"a closed world ticket still blocks the current cut");
        use(guest);assertFalse(r.a.co.needsOriginalScene("cut-after-expiry",proof));host();
    }
    @Test void noDelayedWorldWriteIfExpiredTargetVersionChanged(){
        expiredBeforeOriginalArrived();h.version="changed-independent-target";
        retry(r.now.get()+4500);retry(r.now.get()+9000);
        assertEquals(0,h.writes);assertEquals(0,h.settled);
        assertFalse(CoopDelegatedReceipt.has(data,battle));
    }
    @Test void staleOrForeignOutboxAfterExpiryCannotResolveTheHostBarrier() throws Exception {
        String old=r.a.session.peerSessionId();
        expiredBeforeOriginalArrived();
        r.a.net.wire.clear();use(guest);r.a.co.queryWorldReceipts(r.now.get()+4200);host();
        var request=r.a.net.wire.get(0).m();
        for (String wrong:List.of("retired","foreign","changedPayload")) {
            var payload=new org.json.JSONObject(request.payloadJson());
            if (wrong.equals("retired"))payload.put("lease",old);
            if (wrong.equals("foreign"))payload.put("lease",r.b.session.peerSessionId());
            if (wrong.equals("changedPayload"))payload.put("report",make("LOSS",7,"npc").payloadJson());
            r.h.co.handle(new CoopMessages.Message(request.type(),request.sessionId(),25,5,payload.toString(),
                    wrong.equals("foreign")?r.b.id():r.a.id()));
            assertEquals(0,h.attempts);
            assertFalse(read(data,battle).containsKey("digest"));
        }
        retry(r.now.get()+8600);ack();
        assertEquals(1,h.writes);assertEquals(1,h.settled);
    }
    @Test void conflictedExpiredReturnStaysIsolated() throws Exception {
        expiredBeforeOriginalArrived();
        r.a.net.wire.clear();use(guest);r.a.co.queryWorldReceipts(r.now.get()+4200);host();
        var request=r.a.net.wire.get(0).m();
        var other=make("LOSS",9,"npc");
        var payload=new org.json.JSONObject(request.payloadJson()).put("report",other.payloadJson())
                .put("digest",CoopDelegatedReceipt.signature(other));
        r.h.co.handle(new CoopMessages.Message(request.type(),request.sessionId(),25,5,payload.toString(),r.a.id()));
        retry(r.now.get()+8600);
        assertEquals(0,h.attempts);
        assertEquals(DISPUTE,read(data,battle).get("state"));
        assertEquals(other.payloadJson(),read(data,battle).get("conflictingReport"));
    }
    @Test void expiredWithdrawalClosesTheOriginalWithoutAnyMilestone(){
        h.withdrawing=true;
        var survivor = new CoopFleetSnapshot.Member("survivor","wolf","wolf_Assault","","",.5f,1f);
        var result = new CoopBattleResult(battle,r.a.id(),"DISENGAGED",3,List.of(),
                List.of(new CoopBattleResult.SurvivingFleet("npc",List.of(survivor),true)));
        report=CoopMessages.battleResult(r.h.session.sessionId(),1649,r.now.get(),battle,r.a.id(),
                result.outcome(),3,result.encodeBody()).withSenderId(r.a.id());
        expiredBeforeOriginalArrived();
        retry(r.now.get()+4500);retry(r.now.get()+9000);ack();
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertEquals(1,h.writes);assertEquals(1,h.settled);assertEquals(0,h.milestones);
    }
    @ParameterizedTest @ValueSource(strings={"same","missing","changed","otherShip"})
    void expiredLossesNeedTheOriginalHeldRosterAndAnUnchangedCurrentTarget(String mode){
        h.held=new Observation(h.version,"","native",Set.of(mode.equals("otherShip")?"foreign":"lost"));
        r.a.co.reportTargetDefeat(battle,"npc",true,Set.of("lost"));
        r.deliver(r.a,r.h);r.deliver(r.h,r.a);
        if(mode.equals("missing"))h.held=null;
        expiredBeforeOriginalArrived(true);
        assertNull(h.held,"host still pins the target after authority expires");
        if(mode.equals("changed"))h.version="a-new-fleet";
        retry(r.now.get()+4500);retry(r.now.get()+9000);
        int expected=mode.equals("same")?1:0;
        assertEquals(expected,h.writes);
        assertEquals(expected,h.settled);
        if(expected==1){
            assertEquals(List.of("lost"),read(data,battle).get("lostShips"));
            ack();
        }
    }
    final float[] npcState={1f,.7f};
    final CoopEncounterTargetHolds npcHolds=new CoopEncounterTargetHolds();
    final com.fs.starfarer.api.campaign.BattleAPI[] occupied={null};
    com.fs.starfarer.api.campaign.CampaignFleetAPI target;
    void freezeNpc() {
        target=CoopTargetVersion24Test.fleet(npcState,occupied);
        var memory=new LinkedHashMap<String,Object>();
        var sector=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?memory:null);
        assertTrue(npcHolds.hold(sector,"first","npc",target));
        var original=inspect(target);
        assertFalse(original.version().isBlank());
        h.version=npcHolds.compareHeld("first","npc",target,original);
        assertSame(original,npcHolds.pinned("first","npc"));
    }

    @Test @Tag("heldNpc")
    void f04f50WaitForExactHeldFleetThenAcceptReadinessDriftOnlyOnce() {
        var original=h.version;
        returned();prepare();
        occupied[0]=api(com.fs.starfarer.api.campaign.BattleAPI.class,(m,a)->null);
        h.version=npcHolds.compareHeld("first","npc",target,inspect(target));
        assertEquals("",h.version);
        r.h.co.admitWorldEvidence(report,true);
        assertEquals(0,h.writes);
        assertTrue(blocked(data,"npc"));
        occupied[0]=null;
        npcState[1]=Math.nextUp(npcState[1]);
        var fresh=inspect(target);
        assertNotEquals(original,fresh.version());
        assertEquals(fresh.version(),npcHolds.compareHeld("other","npc",target,fresh));
        var twin=CoopTargetVersion24Test.fleet(npcState,occupied);
        assertEquals("",npcHolds.compareHeld("first","npc",twin,inspect(twin)));
        npcState[0]=.9f;
        assertNotEquals(original,npcHolds.compareHeld("first","npc",target,inspect(target)));
        npcState[0]=1f;
        h.version=npcHolds.compareHeld("first","npc",target,inspect(target));
        assertEquals(original,h.version);
        r.now.addAndGet(2700);r.h.co.tick(null);
        assertEquals(1,h.writes);
        r.h.net.wire.clear();
        cold();retry(8000);ack();retry(12500);
        assertEquals(1,h.writes);assertEquals(1,h.settled);
        assertEquals(1,h.dispositions);
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertFalse(blocked(data,"npc"));
        assertTrue(CoopDelegatedBattleCoordinator.settledTargetWin(data,battle,r.a.id(),"npc"));
        npcHolds.release("first");
        assertNull(npcHolds.pinned("first","npc"));
        assertNotEquals(original,npcHolds.compareHeld("first","npc",target,inspect(target)));
    }

    @Test void f50DuplicatePrepareDuringWaitNeverErasesTheOriginalCommit() {
        returned();
        h.version="";
        r.h.co.admitWorldEvidence(report,true);
        assertEquals("AWAIT_TARGET_PROOF",read(data,battle).get("state"));
        h.version="roster-v1";
        r.h.co.admitWorldEvidence(report,false);
        assertEquals(0,h.writes);
        r.now.addAndGet(2400);r.h.co.tick(null);
        r.now.addAndGet(2400);r.h.co.tick(null);
        assertEquals(1,h.writes);assertEquals(1,h.settled);
    }
    @Test void f04PreparedThenReadableForeignRevisionIsNotTemporaryInvisibility() {
        returned();prepare();
        h.version="changed-body";r.h.co.admitWorldEvidence(report,true);
        assertEquals(0,h.writes);
        h.version="roster-v1";r.h.co.admitWorldEvidence(report,true);
        r.now.addAndGet(3200);r.h.co.tick(null);
        cold();retry(8300);
        assertEquals(0,h.writes);assertEquals(0,h.settled);
        assertEquals("TARGET_CHANGED",read(data,battle).get("state"));
        assertTrue(blocked(data,"npc"));
    }
    @Test void f50AuthenticatedReviewAlsoSurvivesUnavailableTargetAndLostSecondRequest() {
        returned();prepare();h.version="";
        retry(4500);assertEquals(0,h.writes);
        h.version="roster-v1";
        r.now.addAndGet(2500);r.h.co.tick(null);
        assertEquals(1,h.writes);
        r.h.net.wire.clear();cold();retry(9500);ack();
        assertEquals(1,h.writes);assertEquals(1,h.settled);
    }

    @Test @Tag("heldNpc")
    void f04f48IdenticalReplacementCannotInheritAnActiveNativeHold() {
        var original=h.version;
        returned();prepare();
        var twin=CoopTargetVersion24Test.fleet(npcState,occupied);
        assertNotSame(target,twin);
        assertEquals(original,inspect(twin).version());
        h.version=npcHolds.compareHeld("first","npc",twin,inspect(twin));
        r.h.co.admitWorldEvidence(report,true);
        r.now.addAndGet(2400);r.h.co.tick(null);
        assertEquals(0,h.writes);assertEquals(0,h.settled);
        assertTrue(blocked(data,"npc"));
        h.version=npcHolds.compareHeld("first","npc",target,inspect(target));
        r.now.addAndGet(2400);r.h.co.tick(null);
        assertEquals(1,h.writes);
        cold();retry(10100);ack();
        assertEquals(1,h.writes);assertEquals(1,h.settled);
        assertFalse(blocked(data,"npc"));
        npcHolds.release("first");
    }

    private void pilotReturn(boolean includeReplica) {
        r.action(battle,r.a,RETURN_BEGIN,"WIN");
        if (includeReplica) {
            r.loss(battle);
            r.action(battle,r.b,RETURN_READY);
        }
        var commit=CoopMessages.battleTransition(r.h.session.sessionId(),10,1,"st1."+battle,battle,RETURN_COMMIT,"","enemy","Corvus","npc");
        var fields=new LinkedHashMap<>(CoopJson.parseObject(commit.payloadJson()));
        fields.put("pilotMember","74cf");
        assertTrue(r.h.co.relayControl(new CoopMessages.Message(commit.type(),commit.sessionId(),10,1,
                coop.compat.CoopNexCommandLedger.json(fields),r.a.id())));
        assertEquals("RETURNED",read(data,battle).get("state"));
        r.h.net.wire.clear();r.a.net.wire.clear();
    }
    private void assertDeployment(String round, Set<String> expected) {
        var permit=(String)read(data,round).get("permit");
        var raw=((Map<?,?>)data.get("coop.rewardBattlePermits.v1")).get(permit);
        var roster=CoopJson.parseObject(assertDoesNotThrow(()->new org.json.JSONObject((String)raw).getString("deploymentShips")));
        assertEquals(expected,roster.keySet());
        assertEquals("74cf",roster.get(r.a.id()));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void f25f26PursuitStartsWithDeployedSeatsAndReleasesOnlyTheirTwoPermitsAfterCold(boolean bDeployed) {
        String parent=battle;
        var eligible=bDeployed?Set.of(r.a.id(),r.b.id()):Set.of(r.a.id());
        if (bDeployed) pilotReturn(true); else zeroReplicaReturn("WIN");
        assertDeployment(parent,eligible);
        r.a.co.localClosed();r.b.co.localClosed();
        assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);
        CoopMultiplayerLifecycle285Test.health(r,1001);
        battle=r.a.co.binding().battleId();
        assertNotEquals(parent,battle);
        assertEquals(eligible,r.a.co.binding().players());
        if (bDeployed) r.active(battle); else {
            r.action(battle,r.a,START);
            r.action(battle,r.a,COMMIT);
        }
        report=make("WIN",3,"npc");
        pilotReturn(bDeployed);assertDeployment(battle,eligible);
        prepare();cold();retry(4500);cold();retry(8900);ack();
        assertEquals(1,h.writes);assertEquals(2,h.settled);assertEquals(2,h.dispositions);
        assertFalse(blocked(data,"npc"));
        for (String id:List.of(parent,battle)) {
            assertDeployment(id,eligible);
            assertEquals("RELEASED",read(data,id).get("awards"));
        }
    }
}

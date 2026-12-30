package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import static coop.combat.CoopInvitationLifecycle293Test.call;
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
        boolean withdrawing,losingFleet;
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
            assertTrue(pair || withdrawing || losingFleet);assertEquals(withdrawing || losingFleet?"npc":"wing",id);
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
        } else if(test.getTags().contains("captureF47")){
            assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));
            oldPending=f47Wire(r,r.a,"PENDING");oldInvite=f47Wire(r,r.b,"INVITE");
            battle=CoopMessages.payload(oldPending).requiredString("battle");
            assertEquals(battle,CoopMessages.payload(oldInvite).requiredString("battle"));
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);
            r.b.co.decide(battle,true);r.deliver(r.b,r.h);
            oldConfig=f47Wire(r,r.a,"CONFIG");
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.active(battle);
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
    @ParameterizedTest @ValueSource(strings={"WIN","LOSS"})
    void terminalDecisionCanFileBeforeDialogClosesButCannotPayBeforeHostReview(String outcome){
        h.losingFleet=outcome.equals("LOSS");
        r.action(battle,r.a,RETURN_BEGIN,outcome);r.loss(battle);r.action(battle,r.b,RETURN_READY);
        r.action(battle,r.a,RETURN_COMMIT);
        r.h.net.wire.clear();r.a.net.wire.clear();
        var leave=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LEAVE;
        var chase=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE;
        var ship=new CoopFleetSnapshot.Member("survivor","wolf","wolf_Assault","","",.5f,1f);
        var survivor=new CoopBattleResult.SurvivingFleet("npc",List.of(ship),true);
        var res=outcome.equals("WIN")?new CoopBattleResult(battle,r.a.id(),outcome,3,List.of("npc"),List.of())
                :new CoopBattleResult(battle,r.a.id(),outcome,3,List.of(),List.of(survivor));
        assertFalse(CoopBattleBridge.terminalChoice(chase,res,battle,r.a.id(),outcome,List.of("npc")));
        assertFalse(CoopBattleBridge.terminalChoice(leave,res,battle,r.b.id(),outcome,List.of("npc")));
        assertFalse(CoopBattleBridge.terminalChoice(leave,res,battle,r.a.id(),outcome,List.of("npc","wing")));
        assertFalse(CoopBattleBridge.terminalChoice(leave,res,"older",r.a.id(),outcome,List.of("npc")));
        assertTrue(CoopBattleBridge.terminalChoice(leave,res,battle,r.a.id(),outcome,List.of("npc")));
        report=CoopMessages.battleResult(r.h.session.sessionId(),863026,r.now.get(),battle,r.a.id(),outcome,3,
                res.encodeBody()).withSenderId(r.a.id());
        var queue=new java.util.LinkedHashMap<String,Object>();
        CoopDelegatedReceipt.await(queue,report,r.a.id());
        assertTrue(CoopDelegatedReceipt.queued(queue,report.sessionId(),res));
        assertFalse(CoopDelegatedReceipt.queued(queue,"old",res));
        assertFalse(CoopDelegatedReceipt.queued(queue,report.sessionId(),
                new CoopBattleResult(battle,r.a.id(),outcome,4,res.destroyedFleetIds(),res.survivingFleets())));
        CoopDelegatedReceipt.table(queue,CoopDelegatedReceipt.WAIT).put(battle,"other");
        assertFalse(CoopDelegatedReceipt.queued(queue,report.sessionId(),res));
        prepare();
        assertEquals(0,h.settled);
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        assertEquals(DONE,read(data,battle).get("state"));
        assertEquals("RELEASED",read(data,battle).get("awards"));
        assertEquals(1,h.writes);assertEquals(1,h.settled);
        r.h.net.wire.clear();retry(5000);ack();
        assertEquals(1,h.writes);assertEquals(1,h.settled);
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void originalGuestTerminalClickStagesExactlyOneWitnessBeforeLoot(boolean won) throws Exception {
        terminalWithReconnect(won,"direct");
    }
    @ParameterizedTest @ValueSource(strings={"noEvidence","missingWrite","ackLost","claimIntentDrop","claimBodyDrop"})
    void terminalVictoryWithParentReplicaGoneAndTwoColdReviewCuts(String cut)throws Exception{
        terminalWithReconnect(true,cut);
    }
    @ParameterizedTest @ValueSource(strings={"lostPrepare","delayedPrepare"})
    void isolatedFirstReceipt(String cut) throws Exception {terminalWithReconnect(true,cut);}
    private void terminalWithReconnect(boolean won,String cut)throws Exception {
        String outcome=won?"WIN":"LOSS";
        h.losingFleet=!won;
        r.action(battle,r.a,RETURN_BEGIN,outcome);r.loss(battle);r.action(battle,r.b,RETURN_READY);
        r.action(battle,r.a,RETURN_COMMIT);
        var first=r.h.net.wire.stream().filter(w->w.to().equals(r.a.id()) &&
                w.m().type()==CoopMessages.Type.REWARD_POOL).map(Wire::m).toList();
        assertFalse(first.isEmpty());
        r.h.net.wire.clear();r.a.net.wire.clear();
        String id=r.a.id(),sid=r.a.session.sessionId(),target="npc";
        var permit=r.a.co.binding().permit();
        var transition=new CoopBattleTransition(sid,"st1."+battle,battle,id,r.b.id(),1);
        var actor=CoopBattleTransition.Action.class;
        for(String key:List.of("OFFER","ACCEPT","START","SCENE_READY","COMMIT","RETURN_BEGIN","RETURN_READY","RETURN_COMMIT")){
            var action=Enum.valueOf(actor,key);
            var from=Set.of("ACCEPT","SCENE_READY","RETURN_READY").contains(key)?r.b.id():id;
            assertTrue(transition.apply(action,from,key.equals("RETURN_BEGIN")?outcome:"",r.now.incrementAndGet()),key);
        }
        var prior=Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        try(var bridge=new CoopBattleBridge(r.a.net,r.a.session,r.now::get,new coop.time.CoopSharedPauseCoordinator())){
            var ship=coop.rewards.CoopSharedRewardServiceTest.ship();
            var twin=coop.rewards.CoopSharedRewardServiceTest.ship();
            var memory=coop.testing.ApiProxies.memory(new HashMap<>());
            memory.set(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG,target);
            var roster=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(ship):null);
            var enemy=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getFleetData"->roster;
                case "getMemoryWithoutUpdate"->memory;
                case "isAlive"->true;
                default->null;
            });
            var combat=api(BattleAPI.class,(m,a)->switch(m){
                case "getNonPlayerSideSnapshot" -> List.of(enemy);
                case "getSourceFleet" -> a[0]==ship?enemy:null;
                default -> null;
            });
            var ctx=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?combat:null);
            var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?ctx:null);
            var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> enemy;
                default -> null;
            });
            var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);

            Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
                case "getPersistentData" -> guest;
                case "getCampaignUI" -> ui;
                case "getPlayerFleet" -> enemy;
                default -> null;
            }));
            var svc=new coop.rewards.CoopSharedRewardService(r.a.net,r.a.session);
            first.forEach(svc::handle);
            set(bridge,"delegated",r.a.co);set(bridge,"sharedBattleTransition",transition);
            set(bridge,"rewards",svc);
            bridge.setNpcMemberResolver((t,f,member)->target.equals(t)&&f==enemy&&ship.getId().equals(member)?"survivor":"");
            var pending=Class.forName(CoopBattleBridge.class.getName()+"$PendingResult").getDeclaredConstructors()[0];
            pending.setAccessible(true);
            set(bridge,"pendingResult",pending.newInstance(battle,outcome,List.of(target),1L));
            if(cut.startsWith("claim")){
                guest.put(cut.equals("claimIntentDrop")?CoopDelegatedReceipt.WAIT:CoopDelegatedReceipt.OUTBOX,
                        new LinkedHashMap<String,String>(){
                            boolean first=true;
                            public String putIfAbsent(String k,String v){if(first){first=false;return null;}return super.putIfAbsent(k,v);}
                        });
            }
            var received=new ArrayList<CoopBattleResult>();
            bridge.setBattleResultSink(x->{
                received.add(x);
                report=CoopMessages.battleResult(sid,645,r.now.get(),battle,id,x.outcome(),x.engagingFleetSize(),
                        x.encodeBody()).withSenderId(id);
                if(cut.startsWith("claim")){
                    assertThrows(IllegalStateException.class,()->bridge.rememberDelegatedReport(report));
                }else r.a.co.rememberReport(report);
            });
            var losses=new ArrayList<com.fs.starfarer.api.fleet.FleetMemberAPI>();
            var side=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
                case "getDestroyed" -> losses;
                case "getDisabled" -> List.of();
                case "getFleet" -> enemy;
                default -> null;
            });
            var result=api(EngagementResultAPI.class,(m,a)->switch(m){
                case "getBattle" -> combat;
                case "didPlayerWin" -> won;
                case "getLoserResult","getWinnerResult" -> side;
                default -> null;
            });
            var sig=new Class<?>[]{InteractionDialogAPI.class,BattleAPI.class,EngagementResultAPI.class,
                    CoopDelegatedBattleCoordinator.Binding.class,SectorAPI.class};
            losses.add(twin);
            call(bridge,"witnessTerminalReport",sig,dialog,combat,result,r.a.co.binding(),Global.getSector());
            assertNull(get(bridge,"terminalReport"),"unbound casualty");
            if("noEvidence".equals(cut)){
                assertTrue(bridge.blockSharedGuestSettlementOption(dialog,OptionId.CONTINUE_LOOT));
                assertTrue(received.isEmpty());assertEquals(0,h.writes);assertEquals(0,h.settled);
                assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT).isEmpty());
            }
            losses.clear();
            if(won)losses.add(ship);
            call(bridge,"witnessTerminalReport",sig,dialog,combat,result,r.a.co.binding(),Global.getSector());
            assertNotNull(get(bridge,"terminalReport"),"original roster");
            var saved=get(bridge,"terminalReport");
            var stale=api(EngagementResultAPI.class,(m,a)->m.equals("getBattle")?api(BattleAPI.class,(n,b)->null):null);
            call(bridge,"witnessTerminalReport",sig,dialog,combat,stale,r.a.co.binding(),Global.getSector());
            assertSame(saved,get(bridge,"terminalReport"),"foreign callback erased original witness");
            assertEquals(permit,bridge.rewardPermit(dialog));
            var choice=won?OptionId.CONTINUE_LOOT:OptionId.CONTINUE_LEAVE;
            assertTrue(bridge.blockSharedGuestSettlementOption(dialog,choice));
            if(cut.startsWith("claim")){
                assertEquals(1,received.size());assertEquals(0,h.writes);
                assertFalse(CoopDelegatedReceipt.queued(guest,sid,received.get(0)));
                call(bridge,"onSessionEnded",new Class<?>[]{SectorAPI.class},Global.getSector());
                assertTrue(CoopDelegatedReceipt.queued(guest,sid,received.get(0)));
                assertNull(r.a.co.binding());assertEquals(0,h.writes);
                host();renew(r,r.a);CoopMultiplayerLifecycle285Test.health(r,3000);
                retry(r.now.get()+4500);retry(r.now.get()+9000);ack();
                verifyTwoWorldGenerations();
                assertEquals(1,h.writes);assertEquals(1,h.settled);assertEquals(1,received.size());return;
            }
            assertEquals(1,received.size(),"world report missing");
            assertTrue(bridge.blockSharedGuestSettlementOption(dialog,choice));
            assertTrue(bridge.blockSharedGuestSettlementOption(dialog,OptionId.PURSUE));
            assertEquals(1,received.size());
            assertEquals(0,h.writes);
            host();
            if(cut.endsWith("Prepare")){
                var delayed=r.a.net.wire.stream().map(Wire::m)
                    .filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE &&
                       "WORLD_PREPARE".equals(CoopMessages.payload(m).requiredString("action"))).findFirst().orElseThrow();
                r.a.net.wire.clear();
                r.b.co.localClosed();r.a.co.localClosed();
                assertEquals(0,h.writes);
                use(guest);r.a.co.queryWorldReceipts(4000);host();
                var old=r.a.net.wire.get(0).m();
                assertEquals(report.payloadJson(),CoopMessages.payload(old).requiredString("report"));
                try(var pump=new CoopNetPump(r.h.net,r.h.session,r.now::get)){
                    var live=(CoopBattleBridge)get(pump,"battleBridge");
                    set(live,"delegated",r.h.co);
                    assertEquals("",r.h.co.saveProof(r.a.id(),"before-first"));
                    assertThrows(IllegalStateException.class,pump::preflightRoomSave);
                    assertEquals("DELEGATED",live.saveHold("",""));
                    renew(r,r.a);CoopMultiplayerLifecycle285Test.health(r,3000);r.h.co.handle(old);
                    if(cut.equals("delayedPrepare"))r.h.co.handle(delayed);
                    assertEquals(0,h.writes);assertEquals(0,h.settled);
                    retry(9000);
                    assertEquals(1,h.writes);assertEquals(1,h.settled);
                    assertFalse(r.h.co.needsOriginalScene());
                    pump.preflightRoomSave();
                }
                r.h.net.wire.clear();
                cold();retry(14000);ack();retry(19000);
                assertEquals(1,h.writes);assertEquals(1,h.settled);assertEquals(1,received.size());
                assertEquals(CoopDelegatedReceipt.signature(report),read(data,battle).get("digest"));
                assertEquals("RELEASED",read(data,battle).get("awards"));
                assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT).isEmpty());
                assertEquals(1,CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.GOT).size());
                verifyTwoWorldGenerations();
                return;
            }
            r.deliver(r.a,r.h);
            if(cut.equals("missingWrite")||cut.equals("ackLost")){
                r.b.co.localClosed();r.a.co.localClosed();
                if(cut.equals("ackLost")){
                    assertTrue(r.h.co.admitWorldEvidence(report,true));
                    assertEquals(1,h.writes);r.h.net.wire.clear();
                }
                use(guest);r.a.co.queryWorldReceipts(4000);host();
                var staleRequest=r.a.net.wire.get(0).m();
                int writes=h.writes;
                cold();
                r.h.co.handle(staleRequest);
                var other=new org.json.JSONObject(staleRequest.payloadJson()).put("lease",r.b.session.peerSessionId());
                r.h.co.handle(new CoopMessages.Message(staleRequest.type(),sid,330,99,other.toString(),r.b.id()));
                assertEquals(writes,h.writes);
                retry(9000);assertEquals(1,h.writes);
                r.h.net.wire.clear();
                cold();retry(14000);ack();retry(19000);
                assertEquals(1,h.writes);assertEquals(1,h.settled);assertEquals(1,received.size());
                assertEquals(CoopDelegatedReceipt.signature(report),read(data,battle).get("digest"));
                assertEquals("RELEASED",read(data,battle).get("awards"));
                assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT).isEmpty());
                assertEquals(1,CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.GOT).size());
                return;
            }
            assertTrue(r.h.co.admitWorldEvidence(report,true));
            assertTrue(r.h.co.admitWorldEvidence(report,true));
            var ready=r.h.net.wire.stream().filter(w->w.to().equals(id) &&
                    w.m().type()==CoopMessages.Type.REWARD_POOL).map(Wire::m).toList();
            assertFalse(ready.isEmpty());
            ack();
            use(guest);
            assertTrue(bridge.blockSharedGuestSettlementOption(dialog,choice),"missing settlement permit");
            ready.forEach(svc::handle);
            assertFalse(bridge.blockSharedGuestSettlementOption(dialog,choice),"original callback can resume");
            first.forEach(svc::handle);
            assertFalse(bridge.blockSharedGuestSettlementOption(dialog,choice),"a stale pre-settlement offer cannot undo the receipt");
            ready.forEach(svc::handle);
            assertTrue(bridge.blockSharedGuestSettlementOption(dialog,OptionId.PURSUE));
            assertEquals(1,received.size());
            host();
            assertEquals(1,h.writes);
            assertEquals(1,h.settled);
        }finally{Global.setSettings(prior);}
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
    @ParameterizedTest @ValueSource(strings={"primary","wing","temporary"})
    void f04KnownForeignVersionCannotTurnIntoAnUnstartedOriginalOnNextRead(String cut) {
        boolean wing=cut.equals("wing");
        if(wing)convoy();else returned();
        prepare();
        assertNotNull(begin(data,battle,r.a.id(),CoopDelegatedReceipt.signature(report),h.version));
        if(wing){h.unavailable="wing";retry(4000);h.unavailable="";assertEquals(List.of("npc"),h.changes);}
        h.changedWing=wing;
        if(!wing) h.version=cut.equals("temporary")?"":"replacement";
        cold();retry(8000);assertEquals(0,h.settled);
        h.changedWing=false;h.version="roster-v1";cold();retry(12000);
        if(cut.equals("temporary")){ack();assertEquals(1,h.writes);assertEquals(1,h.settled);}
        else{
            assertEquals(wing?1:0,h.writes);assertEquals(0,h.settled);
            assertTrue(blocked(data,wing?"wing":"npc"));assertFalse(CoopDelegatedReceipt.has(data,battle));
        }
    }
    @ParameterizedTest @ValueSource(strings={"single","absent","convoy","changed","unknown","lostAck"})
    void f45BeforeFirstEditKeepsTheOriginalOrderAcrossLeaseAndColdRead(String cut) {
        boolean multiple="convoy".equals(cut);
        if(multiple)convoy();else returned();
        prepare();
        var msg=begin(data,battle,r.a.id(),CoopDelegatedReceipt.signature(report),h.version);
        assertNotNull(msg);
        assertTrue(blocked(data,"npc"));assertEquals(0,h.writes);
        assertFalse(CoopDelegatedReceipt.has(data,battle));
        if(cut.equals("unknown")) {
            // Pre-upgrade APPLYING never proves that the writer has not been entered.
            var legacy=read(data,battle);legacy.keySet().removeIf(k->k.startsWith("edit"));
            String raw=coop.compat.CoopNexCommandLedger.json(legacy);
            CoopDelegatedReceipt.table(data,KEY).put(battle,coop.handshake.CoopChecksum.sha256Text(raw)+raw);
        }
        cold();
        if(cut.equals("changed")) h.version="different";
        if(cut.equals("absent")) h.unavailable="npc";
        retry(4100);
        if(cut.equals("changed")||cut.equals("unknown")||cut.equals("absent")){
            assertEquals(0,h.writes);assertEquals(0,h.settled);assertTrue(blocked(data,"npc"));
            if(!cut.equals("absent"))return;
            h.unavailable="";retry(6300);assertEquals(0,h.writes);retry(7600);
        }
        assertEquals(multiple?3:1,h.writes);assertEquals(1,h.settled);
        if(cut.equals("lostAck"))r.h.net.wire.clear();
        cold();retry(11600);ack();cold();retry(16000);
        assertEquals(DONE,read(data,battle).get("state"));assertFalse(blocked(data,"npc"));
        verifyTwoWorldGenerations();
        assertEquals(multiple?3:1,h.writes);assertEquals(1,h.settled);assertEquals(1,h.dispositions);
    }
    @ParameterizedTest @ValueSource(strings={"APPLYING","CALLING","WRITTEN","nativeDone","APPLIED",
            "TARGET_CHANGED","always-CALLING","always-WRITTEN","always-APPLIED","SETTLING","SETTLED","RELEASED"})
    void f45NeverMutateWithoutADurableEditFenceOrUnlockBeforeDone(String cut) {
        returned();prepare();
        String digest=CoopDelegatedReceipt.signature(report);
        boolean persistent=cut.startsWith("always-");
        String stage=cut.replace("always-","");
        boolean conflict="TARGET_CHANGED".equals(stage);
        int[] drops={0};
        var rows=CoopDelegatedReceipt.table(data,KEY);
        if(conflict) assertNotNull(begin(data,battle,r.a.id(),digest,h.version));
        var fault=new LinkedHashMap<String,String>(rows){
            @Override public String put(String id,String value){
                var row=CoopJson.parseObject(value.substring(64));
                boolean hit=stage.equals(row.get("state")) || stage.equals(row.get("edit/npc"))
                        || "SETTLING".equals(stage) && "CALLING".equals(row.get("step/settlement"))
                        || "SETTLED".equals(stage) && "RETURNED".equals(row.get("step/settlement"))
                        || "RELEASED".equals(stage) && "RELEASED".equals(row.get("awards"))
                        || "nativeDone".equals(stage)&&row.containsKey("nativeDone");
                if(battle.equals(id)&&hit&&(persistent||drops[0]==0)){
                    drops[0]++;return get(id);
                }
                return super.put(id,value);
            }
        };
        data.put(KEY,fault);
        if(conflict) h.version="replacement";
        retry(4100);
        assertTrue(drops[0]>0);
        if(persistent){
            assertEquals("CALLING".equals(stage)?0:1,h.writes);
            assertTrue(blocked(data,"npc"));assertEquals(0,h.settled);
        }
        if (cut.equals("always-APPLIED")) {
            assertTrue(CoopDelegatedReceipt.has(data,battle));
            r.h.net.wire.clear();
            assertTrue(r.h.co.admitWorldEvidence(report,true));
            assertTrue(r.h.net.wire.isEmpty(),"a seal alone is not a ready world receipt");
        }
        data.put(KEY,new LinkedHashMap<>(fault));h.version="roster-v1";
        cold();retry(8100);cold();retry(12500);
        if(conflict || cut.equals("always-WRITTEN")){
            assertEquals(conflict?0:1,h.writes);assertEquals(0,h.settled);assertTrue(blocked(data,"npc"));
            assertEquals(conflict?"TARGET_CHANGED":"CALLING",read(data,battle).get("edit/npc"));
            return;
        }
        ack();assertEquals(1,h.writes);assertEquals(1,h.settled);assertEquals(1,h.dispositions);
        assertEquals(DONE,read(data,battle).get("state"));assertFalse(blocked(data,"npc"));
        assertEquals("RELEASED",read(data,battle).get("awards"));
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
    private void verifyTwoWorldGenerations() {
        for(int n=0;n<2;n++){
            host();
            Object previous=data.get("coop.room.saveCut.v1");
            try(var pump=new CoopNetPump(r.h.net,r.h.session,r.now::get)){
                pump.preflightRoomSave();pump.captureRoomSave(Global.getSector());pump.finishRoomSave(true);
            }
            assertNotEquals(previous,data.get("coop.room.saveCut.v1"));cold();use(guest);
            assertTrue(CoopNetPump.verifySavedRoom(data));host();
            assertNotNull(CoopWorldEvidence.sealedResult(data,battle,read(data,battle)));
            assertEquals("RELEASED",read(data,battle).get("awards"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"allWithdraw","paused","uplink","closed"})
    void archiveCutRecoversOnlyAfterARealReturnAndAnAuthenticatedReview(String condition){
        String old=r.a.session.peerSessionId();
        if(condition.equals("allWithdraw")){
            h.withdrawing=true;zeroReplicaReturn("DISENGAGED");
            var hull = new CoopFleetSnapshot.Member("survivor","wolf","wolf_Assault","","",.5f,1f);
            var res=new CoopBattleResult(battle,r.a.id(),"DISENGAGED",3,List.of(),
                    List.of(new CoopBattleResult.SurvivingFleet("npc",List.of(hull),true)));
            report=CoopMessages.battleResult(r.h.session.sessionId(),1649,r.now.get(),battle,r.a.id(),
                    res.outcome(),3,res.encodeBody()).withSenderId(r.a.id());
        }else returned();
        r.a.co.localClosed();use(guest);r.a.co.rememberReport(report);host();
        if(h.withdrawing){
            r.deliver(r.a,r.h);r.h.co.admitWorldEvidence(report,true);
            assertEquals(DONE,read(data,battle).get("state"));assertEquals(1,h.writes);
            assertFalse(r.h.net.wire.isEmpty());r.h.net.wire.clear();
        }else{
            r.a.net.wire.clear();
            if(!condition.equals("closed")){
                r.now.addAndGet(72000);r.h.co.tick(null);assertTrue(r.h.net.connected.contains(r.a.id()));
                assertEquals(0,h.writes);assertFalse(CoopDelegatedReceipt.has(data,battle));
            }
            if(!condition.equals("paused")){
                r.h.net.connected.remove(r.a.id());r.h.session.peerRegistry().markReconnecting(r.a.id());
                // The transport edge can fall inside the 1s host health throttle. An
                // unsubmitted terminal has an OFFLINE pursuit hold, not an edit index.
                r.h.co.observeDrop(r.h.session.sessionId(),r.a.id(),old,r.now.get()+60000);
                r.now.addAndGet(1);r.h.co.tick(null);
                r.now.addAndGet(61000);r.h.co.tick(null);
                assertTrue(CoopPursuitOrders.blocked(data,"npc"));
                assertEquals("RETURNED",read(data,battle).get("state"));
                assertEquals(0,h.settled);
            }
        }
        if(!condition.equals("paused"))assertNotEquals(old,renew(r,r.a));
        r.h.co.tick(null);retry(r.now.get()+4500);retry(r.now.get()+9000);ack();
        verifyTwoWorldGenerations();
        assertEquals(1,h.settled);assertEquals(1,h.writes);
        if(h.withdrawing){assertEquals(0,h.milestones);assertEquals(0,h.bounties);}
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
    @ParameterizedTest @ValueSource(strings={"done","wrong-payload","wrong-key","poison","foreign-seat","wrong-room"})
    void originalResultQueryNeverLosesEvidenceOrCorruptsASibling(String fault) {
        returned();
        report=make("WIN",4,"npc");
        String actor=r.a.id(),hash=CoopDelegatedReceipt.signature(report),sid=report.sessionId();
        use(guest);
        if(fault.equals("foreign-seat")||fault.equals("wrong-room")){
            var wrong=new CoopMessages.Message(report.type(),fault.equals("wrong-room")?"other":sid,42,0,
                    report.payloadJson(),fault.equals("foreign-seat")?r.b.id():actor);
            r.a.co.rememberReport(wrong);
            assertFalse(guest.containsKey(CoopDelegatedReceipt.WAIT));
            assertTrue(r.a.net.wire.isEmpty());
            return;
        }
        if(fault.equals("poison"))CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT).put("sibling","{");
        r.a.co.rememberReport(report);r.a.net.wire.clear();
        var pending=CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT);
        var sent=CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.OUTBOX);
        switch(fault){
            case "done" -> {
                CoopDelegatedReceipt.received(guest,actor,battle,hash);
                assertThrows(IllegalStateException.class,()->CoopDelegatedReceipt.await(guest,make("LOSS",2,"npc"),actor));
                assertTrue(pending.isEmpty());assertTrue(sent.isEmpty());
            }
            case "wrong-payload" -> {
                String copy=coop.compat.CoopNexCommandLedger.json(List.of(sid,pending.get(battle),"4",make("LOSS",4,"npc").payloadJson()));
                sent.put(battle,copy);
                var body=new HashMap<String,String>();
                CoopDelegatedReceipt.attach(guest,actor,battle,hash,sid,body);
                assertFalse(body.containsKey("report"));
                CoopDelegatedReceipt.received(guest,actor,battle,hash);
                assertEquals(copy,sent.get(battle));assertTrue(pending.containsKey(battle));
                assertThrows(IllegalStateException.class,()->CoopDelegatedReceipt.await(guest,report,actor));
            }
            case "wrong-key" -> {
                pending.put("foreign",pending.remove(battle));
                r.a.co.queryWorldReceipts(4100);
                assertTrue(r.a.net.wire.isEmpty());assertTrue(pending.containsKey("foreign"));
            }
            case "poison" -> {
                assertDoesNotThrow(()->retry(4100));
                assertEquals(1,h.writes);ackForSibling(pending);
            }
        }
    }
    void ackForSibling(Map<String,String> pending) {
        use(guest);r.deliver(r.h,r.a);host();
        assertEquals(Map.of("sibling","{"),pending);
        assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.GOT).containsKey(battle));
    }
    @ParameterizedTest @ValueSource(strings={"before","pending","committed","cold","duplicate"})
    void f47LostStageReplaysOnlyOriginalChild(String cut) {
        String parent=battle;
        zeroReplicaReturn("WIN");r.a.co.localClosed();r.b.co.localClosed();
        assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);CoopMultiplayerLifecycle285Test.health(r,1001);
        battle=r.a.co.binding().battleId();
        assertNotEquals(parent,battle);r.action(battle,r.a,START);r.action(battle,r.a,COMMIT);
        report=make("WIN",3,"npc");pilotReturn(false);r.a.co.localClosed();
        use(guest);r.a.co.rememberReport(report);host();
        if(!cut.equals("before"))r.deliver(r.a,r.h);
        if(cut.equals("committed")||cut.equals("cold")||cut.equals("duplicate")){
            assertTrue(r.h.co.admitWorldEvidence(report,true));r.h.net.wire.clear();
        }
        if(cut.equals("cold"))cold();
        if(cut.equals("duplicate"))assertTrue(r.h.co.admitWorldEvidence(report,true));
        retry(5000);ack();retry(9500);
        assertEquals(1,h.writes);assertEquals(2,h.settled);
        assertDeployment(parent,Set.of(r.a.id()));assertDeployment(battle,Set.of(r.a.id()));
        assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.OUTBOX).isEmpty());
    }

    @ParameterizedTest @ValueSource(strings={"same","renewed","wrong","missing","lost-kill","wrong-kill","old-lease"})
    void f47ParentSurvivalLostAckAfterChildCommit(String cut) throws Exception {
        String parent=battle;
        boolean casualty=cut.endsWith("-kill");
        if(casualty)r.a.co.reportTargetDefeat(parent,"npc",false,Set.of("fallen"));
        else r.a.co.reportUnchangedSurvivor(parent,Set.of("survivor"));
        if(!cut.equals("missing"))r.deliver(r.a,r.h);
        r.h.net.wire.clear();r.a.net.wire.clear();
        zeroReplicaReturn("WIN");r.a.co.localClosed();r.b.co.localClosed();
        assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);CoopMultiplayerLifecycle285Test.health(r,1001);
        battle=r.a.co.binding().battleId();assertNotEquals(parent,battle);
        r.action(battle,r.a,START);r.action(battle,r.a,COMMIT);
        report=make("WIN",3,"npc");pilotReturn(false);r.a.co.localClosed();
        prepare();assertTrue(r.h.co.admitWorldEvidence(report,true));ack();
        if(cut.equals("renewed")||cut.equals("lost-kill"))renew(r,r.a);
        String ca="ca",pa=r.h.co.saveProof(r.a.id(),ca);
        assertEquals(128,pa.length());
        use(guest);assertTrue(r.a.co.needsOriginalScene(ca,pa),"parent waiting for receipt");
        r.h.net.wire.clear();r.a.net.wire.clear();
        if(cut.equals("wrong-kill")){
            var prior=((Map<?,?>)get(r.a.co,"pendingDefeats")).get(parent);
            var ctor=prior.getClass().getDeclaredConstructors()[0];ctor.setAccessible(true);
            call(r.a.co,"sendDefeat",new Class<?>[]{String.class,prior.getClass()},parent,
                    ctor.newInstance("npc",false,Set.of("foreign"),""));
        } else if(cut.equals("wrong"))call(r.a.co,"sendSurvivor",new Class<?>[]{String.class,Set.class},parent,Set.of("foreign"));
        else call(r.a.co,"replayDefeats",new Class<?>[]{long.class},25000L);
        if(cut.equals("old-lease"))renew(r,r.a);
        host();r.deliver(r.a,r.h);
        use(guest);r.deliver(r.h,r.a);
        assertEquals(cut.startsWith("wrong")||cut.equals("missing")||cut.equals("old-lease"),r.a.co.needsOriginalScene(ca,pa),cut);
        host();assertEquals(1,h.writes);assertEquals(2,h.settled);
        assertDeployment(parent,Set.of(r.a.id()));assertDeployment(battle,Set.of(r.a.id()));
    }

    private CoopMessages.Message oldPending,oldInvite,oldConfig;
    private static CoopMessages.Message f47Wire(Rig game,End to,String action){
        return game.h.net.wire.stream().filter(w->to.id().equals(w.to())).map(Wire::m)
                .filter(msg->msg.type()==CoopMessages.Type.DELEGATED_BATTLE
                        && action.equals(CoopMessages.payload(msg).requiredString("action"))).findFirst().orElseThrow();
    }

    @Tag("captureF47")
    @ParameterizedTest @ValueSource(strings={"pending","invite","both","renewed","config"})
    void f47OldOfferCannotHoldReturnedSeatsOrReinstallAnArchivedParent(String mode) throws Exception {
        String parent=battle;
        f47SettleParentAndChild();
        assertNotEquals(parent,battle);
        if(mode.equals("renewed")){renew(r,r.a);renew(r,r.b);}
        String pa=r.h.co.saveProof(r.a.id(),"later-a"),pb=r.h.co.saveProof(r.b.id(),"later-b");
        assertEquals(128,pa.length());assertEquals(128,pb.length());
        use(guest);
        assertFalse(r.a.co.needsOriginalScene("later-a",pa));
        assertFalse(r.b.co.needsOriginalScene("later-b",pb));
        for(int i=0;i<2;i++){
            if(!mode.equals("invite"))r.a.co.handle(oldPending);
            if(!mode.equals("pending"))r.b.co.handle(oldInvite);
        }
        if(mode.equals("config"))
            assertThrows(IllegalArgumentException.class,()->r.a.co.handle(oldConfig),"old config cannot arm a closed parent");
        assertAll(
            ()->assertEquals("",get(r.a.co,"waiting")),
            ()->assertNull(get(r.b.co,"invitation")),
            ()->assertFalse(r.a.co.needsOriginalScene("later-a",pa)),
            ()->assertFalse(r.b.co.needsOriginalScene("later-b",pb)),
            ()->assertTrue(r.b.co.needsOriginalScene("later-b",pa)),
            ()->assertEquals(battle,r.a.co.binding().battleId()),
            ()->assertEquals(parent,r.b.co.binding().battleId()));
        host();assertEquals(1,h.writes);assertEquals(2,h.settled);
        assertDeployment(parent,Set.of(r.a.id()));assertDeployment(battle,Set.of(r.a.id()));
    }

    @ParameterizedTest @ValueSource(strings={"fault","decline","late"})
    void f47OldOfferCannotReplaceTheFirstInvitationOfTheNextEncounter(String end) throws Exception {
        try(var game=new Rig(3)){
            assertTrue(game.h.co.offer("first",game.a.id(),37,"enemy","Corvus"));
            var pending=f47Wire(game,game.a,"PENDING");var invitation=f47Wire(game,game.b,"INVITE");
            var prior=CoopMessages.payload(pending).requiredString("battle");
            if(!end.equals("late")){game.deliver(game.h,game.a);game.deliver(game.h,game.b);}
            else game.h.net.wire.clear();
            if(end.equals("decline")){
                game.b.co.decide(prior,false);game.deliver(game.b,game.h);
            } else assertTrue(game.h.co.cancelInvitationRequest(game.a.id(),"first",37));
            game.deliver(game.h,game.a);game.deliver(game.h,game.b);
            game.a.co.handle(pending);game.b.co.handle(invitation);
            assertEquals("",get(game.a.co,"waiting"));assertNull(get(game.b.co,"invitation"));
            assertTrue(game.h.co.offer("second",game.a.id(),38,"enemy","Corvus"));
            var second=CoopMessages.payload(f47Wire(game,game.a,"PENDING")).requiredString("battle");
            assertNotEquals(prior,second);
            game.deliver(game.h,game.a);game.deliver(game.h,game.b);
            game.a.co.handle(pending);game.b.co.handle(invitation);
            assertEquals(second,get(game.a.co,"waiting"));
            game.b.co.decide(second,true);game.deliver(game.b,game.h);
            game.deliver(game.h,game.a);game.deliver(game.h,game.b);
            assertEquals(second,game.a.co.binding().battleId());
            assertEquals(second,game.b.co.binding().battleId());
            game.active(second);
        }
    }

    @Test void f47DiagnosticCutNeverManufacturesAReceiptAndTheOriginalSurvivesRejection(){
        String prop="coop.cutAudit",previous=System.getProperty(prop);
        System.setProperty(prop,"true");
        try{
            String parent=battle;
            assertEquals("",r.h.co.saveProof(r.b.id(),"pending"));
            f47SettleParentAndChild();
            var child=battle;
            String ca="D3/A",cb="D3/B";
            String a=r.h.co.saveProof(r.a.id(),ca),b=r.h.co.saveProof(r.b.id(),cb);
            assertEquals(128,a.length());assertEquals(128,b.length());
            @SuppressWarnings("unchecked") var ledger=(Map<String,Object>)data.get("coop.delegatedBattleJournal.v1");
            var before=new LinkedHashMap<>(ledger);
            for(var field:List.of(child+":settlement",child+":committedParent",parent+":settlement")){
                var entry=ledger.remove(field);assertNotNull(entry);
                assertEquals("",r.h.co.saveProof(r.b.id(),cb));
                if(field.equals(child+":settlement"))assertEquals("",r.h.co.saveProof(r.a.id(),ca));
                ledger.put(field,entry);
                assertEquals(b,r.h.co.saveProof(r.b.id(),cb));
                assertEquals(a,r.h.co.saveProof(r.a.id(),ca));
            }
            assertEquals(before,ledger);
            assertEquals(1,h.writes);assertEquals(2,h.settled);
        }finally{if(previous==null)System.clearProperty(prop);else System.setProperty(prop,previous);}
    }

    @Test void f47ZeroDeploymentParentSeatAndChildWriterCanAnswerOnlyAfterBothReturns() {
        f47SettleParentAndChild();
    }
    private void f47SettleParentAndChild() {
        String parent=battle;
        zeroReplicaReturn("WIN");
        r.a.co.localClosed();r.b.co.localClosed();
        assertTrue(r.a.co.requestPursuit());
        r.deliver(r.a,r.h);
        CoopMultiplayerLifecycle285Test.health(r,1001);
        battle=r.a.co.binding().battleId();
        assertNotEquals(parent,battle);
        assertEquals(Set.of(r.a.id()),r.a.co.binding().players());
        r.action(battle,r.a,START);
        r.action(battle,r.a,COMMIT);
        String ca="f47/child",cb="f47/parent";
        assertEquals("",r.h.co.saveProof(r.b.id(),cb));
        report=make("WIN",3,"npc");
        pilotReturn(false);
        r.a.co.localClosed();
        prepare();
        assertEquals("",r.h.co.saveProof(r.b.id(),cb));
        assertTrue(r.h.co.admitWorldEvidence(report,true));
        String pa=r.h.co.saveProof(r.a.id(),ca),pb=r.h.co.saveProof(r.b.id(),cb);
        assertEquals(128,pa.length(),"child writer");
        assertEquals(128,pb.length(),"zero deployment parent");
        use(guest);
        assertTrue(r.a.co.needsOriginalScene(ca,pa),"lost receipt");
        ack();
        use(guest);
        assertFalse(r.a.co.needsOriginalScene(ca,pa),"child writer acknowledged");
        assertFalse(r.b.co.needsOriginalScene(cb,pb),"parent returned");
        assertTrue(r.b.co.needsOriginalScene(cb,pa));
        assertTrue(r.a.co.needsOriginalScene(ca,pb));
        assertTrue(r.b.co.needsOriginalScene("old",pb));
        host();
        assertEquals(1,h.writes);assertEquals(2,h.settled);
        assertDeployment(parent,Set.of(r.a.id()));
        assertDeployment(battle,Set.of(r.a.id()));
        assertEquals(pb,r.h.co.saveProof(r.b.id(),cb));
    }

    @ParameterizedTest @ValueSource(strings={"Bfirst","opFirst","lossNotice","dropPre","dropAfter","dropPair"})
    void f49PaidMenuThroughTwoCompleteRoundsAndTwoWorldRestores(String cut) throws Exception {
        String parent=battle;
        pilotReturn(true);r.a.co.localClosed();r.b.co.localClosed();
        var session=r.h.session.sessionId();var actor=r.a.id();var lease=r.a.session.peerSessionId();
        var scope=CoopGuestForce.scope(session,r.a.binding);
        var points=new java.util.concurrent.atomic.AtomicInteger(1);
        var archive=new coop.career.ForceArchiveFixture(actor,points);
        var frames=new ArrayList<coop.save.CoopGuestFleetImage.ForceImage>();
        var op=new CoopGuestForce(guest,scope,()->true,t->{
            var fr=archive.frame(session,10+frames.size());frames.add(fr);return fr;
        });
        coop.compat.CoopForceSourceTest.debit(points,op);
        String id=op.confirmed();assertFalse(id.isEmpty());assertEquals(0,points.get());
        boolean lost=cut.startsWith("drop");
        if(!lost||cut.equals("dropAfter"))assertTrue(r.h.co.observeForce(actor,lease,parent,scope.binding(),id,"BEFORE",frames.get(0),10));
        if(!lost||cut.equals("dropPre"))assertEquals(!lost,r.h.co.observeForce(actor,lease,parent,scope.binding(),id,"AFTER",frames.get(1),11));
        assertTrue(r.a.co.requestPursuit("npc",()->{},id));r.deliver(r.a,r.h);
        if(lost){
            assertTrue(CoopPursuitOrders.read(data,"npc",parent).isEmpty());assertEquals(0,points.get());
            r.a.retry=(original,charge)->{
                assertEquals(parent,original);assertEquals(id,charge);
                assertTrue(r.h.co.observeForce(actor,lease,parent,scope.binding(),id,"BEFORE",frames.get(0),30));
                assertTrue(r.h.co.observeForce(actor,lease,parent,scope.binding(),id,"AFTER",frames.get(1),31));
            };
            r.now.addAndGet(1001);r.a.co.tick(null);r.deliver(r.a,r.h);
        }
        CoopMultiplayerLifecycle285Test.health(r,lost?2200:1001);
        battle=r.a.co.binding().battleId();assertNotEquals(parent,battle);
        r.action(battle,r.b,ACCEPT);r.action(battle,r.a,START);
        if(!cut.equals("opFirst"))r.action(battle,r.b,SCENE_READY);
        var wallet=Map.of("storyPoints","0","credits","180");int[] calls={0};
        assertTrue(op.dispatch(battle,wallet,()->wallet,()->calls[0]++));
        r.a.co.notifyForceDispatch(id);
        if(cut.equals("lossNotice"))r.a.net.wire.clear();else r.deliver(r.a,r.h);
        if(cut.equals("opFirst"))r.action(battle,r.b,SCENE_READY);
        var msg=CoopMessages.battleTransition(session,20,r.now.get(),"st1."+battle,battle,
                COMMIT,"","enemy","Corvus","npc").withSenderId(actor);
        var commit=op.attach(msg,parent,"npc",actor,lease);
        assertNotSame(msg,commit);assertTrue(r.h.co.relayControl(commit));assertTrue(r.h.co.relayControl(commit));
        assertEquals("ENTERED",CoopPursuitOrders.read(data,"npc",parent).get("phase"));
        report=make("WIN",3,"npc");pilotReturn(true);
        prepare();cold();retry(4500);cold();retry(8900);ack();
        assertEquals(1,h.writes);assertEquals(2,h.settled);assertEquals(2,h.dispositions);
        assertFalse(blocked(data,"npc"));
        for(var round:List.of(parent,battle)) {
            assertDeployment(round,Set.of(actor,r.b.id()));assertEquals("RELEASED",read(data,round).get("awards"));
        }
        assertFalse(op.dispatch(battle,wallet,()->wallet,()->calls[0]++));assertEquals(1,calls[0]);
        assertEquals(0,points.get());assertEquals("",op.before());assertEquals(2,frames.size());
        assertTrue(CoopPursuitOrders.verifyGuest(data,CoopPursuitOrders.read(data,"npc",parent)));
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
    @ParameterizedTest @ValueSource(strings={"intent","raw"})
    void f47WorldPrepareRequiresAnOriginalJournalReadback(String cut) {
        returned();
        var actor=r.a.id();
        var first=make("WIN",4,"npc");
        use(guest);
        var dropping=new LinkedHashMap<String,String>(){
            boolean rejected;
            @Override public String putIfAbsent(String k,String v){
                if(!rejected){rejected=true;return null;}
                return super.putIfAbsent(k,v);
            }
        };
        guest.put(cut.equals("intent")?CoopDelegatedReceipt.WAIT:CoopDelegatedReceipt.OUTBOX,dropping);
        assertThrows(IllegalStateException.class,()->r.a.co.rememberReport(first));
        assertTrue(r.a.net.wire.isEmpty(),"a failed write must not reach H");
        assertFalse(CoopDelegatedReceipt.queued(guest,first.sessionId(),CoopWorldEvidence.result(first)));
        r.a.co.rememberReport(first);
        assertTrue(CoopDelegatedReceipt.queued(guest,first.sessionId(),CoopWorldEvidence.result(first)));
        assertThrows(IllegalStateException.class,()->r.a.co.rememberReport(make("LOSS",3,"npc")));
        host();r.deliver(r.a,r.h);assertTrue(r.h.co.admitWorldEvidence(first,true));ack();
        assertEquals(1,h.writes);assertEquals(1,h.settled);
        assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.WAIT).isEmpty());
        assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.OUTBOX).isEmpty());
    }

    @ParameterizedTest @ValueSource(strings={"normal","silent","before","queued","readGap","renewed","different","sector","wrongBinding","earlyAck","replaceOffer","replaceClick","replaceFallback","replaceInbound","gapId","gapTag","gapRow","gapLocation","gapAlive","failedIntentDrop","failedRawDrop","failedRawReplaced","failedTwice"})
    @SuppressWarnings("unchecked")
    void f47BridgeSoleChildReturnsBeforeDurableDispatch(String cut) throws Exception {
        String parent=battle;
        zeroReplicaReturn("WIN");r.a.co.localClosed();r.b.co.localClosed();
        assertTrue(r.a.co.requestPursuit());r.deliver(r.a,r.h);CoopMultiplayerLifecycle285Test.health(r,1001);
        battle=r.a.co.binding().battleId();assertNotEquals(parent,battle);
        assertEquals(Set.of(r.a.id()),r.a.co.binding().players());
        r.action(battle,r.a,START);r.action(battle,r.a,COMMIT);
        String sid=r.a.session.sessionId(),actor=r.a.id();
        var model=new CoopBattleTransition(sid,"st1."+battle,battle,actor,List.of(),1L);
        for(String key:List.of("OFFER","START","COMMIT"))
            assertTrue(model.apply(CoopBattleTransition.Action.valueOf(key),actor,"",r.now.incrementAndGet()),key);
        var prior=Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        try(var bridge=new CoopBattleBridge(r.a.net,r.a.session,r.now::get,new coop.time.CoopSharedPauseCoordinator())){
            var cover=new java.util.concurrent.atomic.AtomicBoolean(true);
            var gap=new java.util.concurrent.atomic.AtomicBoolean("readGap".equals(cut)||cut.startsWith("gap"));
            var unreadable=api(CampaignFleetAPI.class,(m,a)->{
                if(m.equals("getId")){
                    if(cut.equals("gapId")) throw new IllegalStateException("fleet id not loaded");
                    return cut.equals("gapAlive")?"npc":"local-mirror";
                }
                if(m.equals("getMemoryWithoutUpdate") && cut.equals("gapTag"))
                    throw new IllegalStateException("mirror identity not loaded");
                if(m.equals("isAlive") && cut.equals("gapAlive")) throw new IllegalStateException("liveness not loaded");
                if(m.equals("getFleetData"))return api(FleetDataAPI.class,(k,v)->k.equals("getMembersListCopy")?List.of():null);
                return null;
            });
            var partial=api(LocationAPI.class,(m,a)->m.equals("getFleets")
                    ?java.util.Collections.singletonList(cut.equals("gapRow")?null:unreadable):null);
            var ui=api(CampaignUIAPI.class,(m,a)->m.equals("isShowingDialog")?cover.get():null);
            var ships=new ArrayList<com.fs.starfarer.api.fleet.FleetMemberAPI>();
            ships.add(coop.rewards.CoopSharedRewardServiceTest.ship());
            var roster=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.copyOf(ships):null);
            var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?roster:null);
            var sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPersistentData" -> guest;
                case "getPlayerFleet" -> player;
                case "getCampaignUI" -> ui;
                case "getAllLocations" -> !gap.get()?List.of():cut.equals("readGap")?null:
                        java.util.Collections.singletonList(cut.equals("gapLocation")?null:partial);
                default -> null;
            });
            Global.setSector(sector);
            var linked=call(bridge,"delegation",new Class<?>[]{});
            var realHooks=(CoopDelegatedBattleCoordinator.Hooks)get(linked,"hooks");
            set(bridge,"delegated",r.a.co);set(bridge,"sharedBattleTransition",model);
            set(bridge,"localBattleId",battle);set(bridge,"localBattleActive",true);set(bridge,"localBattleSharesTransition",true);
            set(bridge,"pilotRound",battle);set(bridge,"pilotMember","a361");
            ((List<String>)get(bridge,"localBattleNpcFleetIds")).add("npc");
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
            if(cut.startsWith("failed")) {
                var refusal=new LinkedHashMap<String,String>(){
                    int misses=cut.equals("failedTwice")?2:1;
                    @Override public String putIfAbsent(String k,String v){
                        if(misses-->0)return null;
                        return super.putIfAbsent(k,v);
                    }
                };
                guest.put(cut.equals("failedIntentDrop")?CoopDelegatedReceipt.WAIT:CoopDelegatedReceipt.OUTBOX,refusal);
            }
            var seen=new ArrayList<CoopBattleResult>();
            bridge.setBattleResultSink(x->{
                seen.add(x);
                if(seen.size()==1){
                    if(cut.equals("before"))throw new IllegalStateException("injected before registration");
                    if(cut.startsWith("replace")||Set.of("silent","renewed","different","wrongBinding").contains(cut))return;
                }
                report=CoopMessages.battleResult(sid,645,r.now.get(),battle,actor,x.outcome(),x.engagingFleetSize(),
                        x.encodeBody()).withSenderId(actor);
                bridge.rememberDelegatedReport(report);
                if(cut.equals("earlyAck")&&seen.size()==1){
                    host();r.deliver(r.a,r.h);
                    assertTrue(r.h.co.admitWorldEvidence(report,true));
                    ack();Global.setSector(sector);
                }
                if(cut.equals("queued")&&seen.size()==1)throw new IllegalStateException("injected after registration");
            });
            r.a.net.wire.clear();
            call(bridge,"endLocalBattle",new Class<?>[]{String.class},"WIN");
            assertEquals(CoopBattleTransition.Phase.CLOSED,model.phase());
            var transitions=r.a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION).toList();
            assertEquals(2,transitions.size());
            assertTrue(r.a.net.wire.stream().anyMatch(w->w.m().type()==CoopMessages.Type.BATTLE_END));
            host();
            for(var m:transitions)assertTrue(r.h.co.relayControl(m));
            if(cut.startsWith("failed"))r.a.net.wire.clear(); // End and both return transitions have already been observed.
            assertEquals("RETURNED",read(data,battle).get("state"));
            assertEquals("",r.h.co.saveProof(r.a.id(),"cut-a"));
            assertEquals("",r.h.co.saveProof(r.b.id(),"cut-b"));
            Global.setSector(sector);
            var sig=new Class<?>[]{SectorAPI.class,long.class};
            call(bridge,"drivePendingResult",sig,sector,r.now.incrementAndGet());
            assertTrue(seen.isEmpty());
            cover.set(false);
            if(cut.equals("sector")){
                call(bridge,"drivePendingResult",sig,null,r.now.addAndGet(90000));
                assertTrue(seen.isEmpty());
            }else{
                try{call(bridge,"drivePendingResult",sig,sector,r.now.incrementAndGet());}
                catch(Exception ex){
                    Throwable t=ex;while(t.getCause()!=null)t=t.getCause();
                    if(!("injected before registration".equals(t.getMessage())||"injected after registration".equals(t.getMessage())))throw ex;
                }
            }
            if(cut.startsWith("failed")){
                assertEquals(1,seen.size());assertTrue(r.a.net.wire.isEmpty());
                assertFalse(CoopDelegatedReceipt.queued(guest,sid,seen.get(0)));
                assertEquals(0,h.writes);
                var copy=new LinkedHashMap<String,Object>();
                if(cut.equals("failedRawReplaced")){
                    var other=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?copy:null);
                    Global.setSector(other);
                    call(bridge,"onSessionEnded",new Class<?>[]{SectorAPI.class},other);
                    assertTrue(copy.isEmpty());assertFalse(CoopDelegatedReceipt.queued(guest,sid,seen.get(0)));return;
                }
                call(bridge,"onSessionEnded",new Class<?>[]{SectorAPI.class},sector);
                assertNull(r.a.co.binding());assertEquals(0,h.writes);
                if(cut.equals("failedTwice")){
                    assertTrue(bridge.needsOriginalSceneForSave());
                    bridge.tickCampaign(sector,false,r.now.addAndGet(2500));
                }
                assertTrue(CoopDelegatedReceipt.queued(guest,sid,seen.get(0)));
                assertFalse(bridge.needsOriginalSceneForSave());
                assertTrue(r.a.net.wire.isEmpty());
                host();renew(r,r.a);CoopMultiplayerLifecycle285Test.health(r,3000);
                retry(r.now.get()+4500);retry(r.now.get()+9000);ack();
                assertEquals(1,h.writes);assertEquals(2,h.settled);
                assertEquals(1,seen.size());verifyTwoWorldGenerations();return;
            }
            if(gap.get())assertTrue(seen.isEmpty(),"incomplete target image must not reach sender");
            gap.set(false);
            if(cut.equals("renewed")){
                renew(r,r.a);
                host();CoopMultiplayerLifecycle285Test.health(r,3000);Global.setSector(sector);
            }
            if(cut.startsWith("replace")){
                r.a.co.localClosed(); // tactical return is done, the result is not durable
                assertEquals("DELEGATED",bridge.saveHold("",""));
                var memory=coop.testing.ApiProxies.memory(new HashMap<>());
                memory.set(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG,"unrelated");
                var enemy=api(CampaignFleetAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?memory:null);
                var click=api(InteractionDialogAPI.class,(m,a)->m.equals("getInteractionTarget")?enemy:null);
                if(cut.equals("replaceOffer")){
                    var offer=new CoopMessages.BattleTransitionData("other","other-battle",OFFER,"fresh","other","system","unrelated");
                    var next=new CoopBattleInvitation(offer,r.h.id(),actor,r.h.id(),"",List.of("unrelated"));
                    call(bridge,"receiveSharedTransitionOffer",new Class<?>[]{CoopBattleInvitation.class,String.class},next,"direct");
                    assertSame(model,get(bridge,"sharedBattleTransition"),"a new offer must not retire the original writer");
                }else if(cut.equals("replaceInbound")){
                    assertTrue(realHooks.busy(),"PENDING and INVITE must see the unfinished writer");
                }else if(cut.equals("replaceClick")){
                    assertFalse(bridge.onGuestFleetEngageSelected(click,"engage",OptionId.ENGAGE,"native"));
                    assertNotNull(r.a.co.binding());assertEquals(battle,r.a.co.binding().battleId());
                }else{
                    assertTrue(bridge.shouldBlockStaleGuestEngage(click,OptionId.ENGAGE));
                    assertFalse(bridge.shouldBlockStaleGuestEngage(click,OptionId.LEAVE));
                }
                assertTrue(r.a.net.wire.stream().noneMatch(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST));
            }
            if(cut.equals("different"))r.a.session.reset();
            if(cut.equals("wrongBinding"))set(bridge,"delegated",r.b.co);
            if(!seen.isEmpty())ships.clear(); // a retry must preserve the original immutable image
            for(int i=0;i<3;i++)call(bridge,"drivePendingResult",sig,sector,r.now.addAndGet(5000));
            if(cut.equals("different")||cut.equals("wrongBinding")){
                assertEquals(1,seen.size());
                assertFalse(guest.containsKey(CoopDelegatedReceipt.OUTBOX));assertEquals(0,h.writes);return;
            }
            assertEquals(cut.startsWith("replace")||Set.of("silent","before","renewed").contains(cut)?2:1,seen.size(),"dispatches");
            assertEquals(1,seen.get(0).engagingFleetSize());assertEquals(seen.get(0),seen.get(seen.size()-1));
            if(cut.equals("earlyAck")){
                assertNull(get(bridge,"pendingResult"));
                assertTrue(CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.OUTBOX).isEmpty());
            } else assertTrue(CoopDelegatedReceipt.queued(guest,sid,seen.get(0)));
            assertEquals(List.of("npc"),seen.get(0).destroyedFleetIds());
            assertEquals(cut.equals("earlyAck")?1:0,h.writes);
            host();r.deliver(r.a,r.h);
            assertTrue(r.h.co.admitWorldEvidence(report,true));
            assertTrue(r.h.co.admitWorldEvidence(report,true));
            ack();
            assertEquals(1,h.writes);assertEquals(2,h.settled);
            assertEquals(128,r.h.co.saveProof(r.a.id(),"cut-a").length());
            assertEquals(128,r.h.co.saveProof(r.b.id(),"cut-b").length());
            assertDeployment(parent,Set.of(r.a.id()));
            var childPermit=(String)read(data,battle).get("permit");
            var childRaw=((Map<?,?>)data.get("coop.rewardBattlePermits.v1")).get(childPermit);
            assertEquals(Map.of(actor,"a361"),CoopJson.parseObject(new org.json.JSONObject((String)childRaw).getString("deploymentShips")));
            if(cut.startsWith("replace")){
                Global.setSector(sector);
                assertFalse(realHooks.busy(),"a verified original must release ordinary invitations");
                var offer=new CoopMessages.BattleTransitionData("later","later-battle",OFFER,"fresh","other","system","unrelated");
                var next=new CoopBattleInvitation(offer,r.h.id(),actor,r.h.id(),"",List.of("unrelated"));
                call(bridge,"receiveSharedTransitionOffer",new Class<?>[]{CoopBattleInvitation.class,String.class},next,"direct");
                assertEquals("later-battle",((CoopBattleTransition)get(bridge,"sharedBattleTransition")).battleId());
            }
        }finally{Global.setSettings(prior);}
    }
    @Test void f47ParentOnlyAndChildReceiptsAcrossRealCutFailureRetryAndTwoArchives(){
        String parent=battle;
        f47SettleParentAndChild();
        var pa=r.h.co.saveProof(r.a.id(),"cutA");
        var pb=r.h.co.saveProof(r.b.id(),"cutB");
        assertNotEquals(pa,pb);assertEquals(128,pa.length());assertEquals(128,pb.length());
        var parentRecord=new LinkedHashMap<>(read(data,parent));
        var childRecord=new LinkedHashMap<>(read(data,battle));
        var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        for(int i=0;i<2;i++){
            host();
            String prior=xml.toXML(data);
            try(var pump=new CoopNetPump(r.h.net,r.h.session,r.now::get)){
                pump.preflightRoomSave();
                pump.captureRoomSave(Global.getSector());
                assertNotEquals(prior,xml.toXML(data));
                pump.finishRoomSave(false);
                assertEquals(prior,xml.toXML(data));
                pump.captureRoomSave(Global.getSector());
                pump.finishRoomSave(true);
            }
            cold();
            use(guest);
            assertTrue(CoopNetPump.verifySavedRoom(data));
            @SuppressWarnings("unchecked") var m=(Map<String,Object>)data.get("coop.delegatedBattleJournal.v1");
            for(String field:List.of(parent+":settlement",battle+":settlement",battle+":committedParent")){
                var value=m.remove(field);assertNotNull(value);
                assertFalse(CoopNetPump.verifySavedRoom(data),field);
                m.put(field,value);assertTrue(CoopNetPump.verifySavedRoom(data));
            }
            host();
            // Fresh coordinators cannot manufacture an in-memory deployment binding.
            assertEquals("",r.h.co.saveProof(r.a.id(),"cutA"));assertEquals("",r.h.co.saveProof(r.b.id(),"cutB"));
            assertFalse(r.h.co.needsOriginalScene());
            assertEquals(parentRecord,read(data,parent));assertEquals(childRecord,read(data,battle));
            assertNotNull(CoopWorldEvidence.sealedResult(data,battle,read(data,battle)));
            assertEquals("RELEASED",read(data,parent).get("awards"));
            assertEquals("RELEASED",read(data,battle).get("awards"));
            use(guest);
            assertTrue(r.a.co.needsOriginalScene("newA",pa));assertTrue(r.b.co.needsOriginalScene("newB",pb));
            assertEquals(1,CoopDelegatedReceipt.table(guest,CoopDelegatedReceipt.GOT).size());
            assertEquals(1,h.writes);assertEquals(2,h.settled);
        }
    }
}

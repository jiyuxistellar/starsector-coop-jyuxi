package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import coop.career.CoopEncounterRounds;
import coop.combat.*;
import coop.fleet.*;
import coop.net.*;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopD11BKExperienceTest.body;
import static coop.rewards.CoopCrossRoundRecovery285Test.messages;
import static org.junit.jupiter.api.Assertions.*;

/** Three independent in-memory seats, real delegated reward routes and the B pump.
 * Direct-control completion is replayed from a matching sealed encounter journal. */
class CoopCrDelegatedFlowTest {
    static final class Hull {
        float hull=1,base=.7f;
        int repairs;
        final List<Float> writes=new ArrayList<>();
        final FleetMemberAPI member;
        final ShipAPI ship;
        Hull(String id,float cost){
            var fit=CoopSharedRewardServiceTest.ship();
            var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){
                case "getCR","getBaseCR"->base;case "getMaxCR"->.7f;
                case "applyCREvent"->{base+=(float)a[0];yield null;}
                case "setCR"->{base=(float)a[0];writes.add(base);yield null;}
                default->null;
            });
            var status=api(FleetMemberStatusAPI.class,(m,a)->switch(m){
                case "getNumStatuses"->1;case "getHullFraction"->hull;
                case "setHullFraction"->{hull=(float)a[a.length-1];yield null;}
                case "repairFully"->{repairs++;hull=1f;yield null;}
                case "needsRepairs"->hull<.9999f;default->null;
            });
            member=api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getId","getShipName"->id;case "getRepairTracker"->tracker;case "getStatus"->status;
                case "getHullSpec"->fit.getHullSpec();case "getVariant"->fit.getVariant();
                case "getDeployCost"->cost;case "getCrewFraction"->1f;default->null;
            });
            ship=api(ShipAPI.class,(m,a)->switch(m){
                case "getFleetMember"->member;case "getCurrentCR"->.7f;
                case "getMaxHitpoints"->100f;case "getHitpoints"->81f;default->null;
            });
        }
    }
    static CampaignFleetAPI source(List<Hull> hulls){
        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?
                hulls.stream().map(h->h.member).toList():null);
        var mem=api(MemoryAPI.class,(m,a)->m.equals("getBoolean")&&CoopMirrorTags.PLAYER_MIRROR_TAG.equals(a[0]));
        var loc=api(LocationAPI.class,(m,a)->null);
        return api(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getMemoryWithoutUpdate"->mem;case "getFleetData"->data;
            case "isAlive"->true;case "getContainingLocation"->loc;default->null;
        });
    }
    static CoopBattleBridge installOwner(End b,CoopNetPump pump)throws Exception{
        var field=CoopNetPump.class.getDeclaredField("battleBridge");field.setAccessible(true);
        var bridge=(CoopBattleBridge)field.get(pump);
        var method=CoopBattleBridge.class.getDeclaredMethod("rewardService");method.setAccessible(true);
        b.rewards=(CoopSharedRewardService)method.invoke(bridge);
        return bridge;
    }
    static List<CoopMessages.Message> take(End src,String kind){
        var list=messages(src,kind);
        src.net.queue.removeIf(w->list.contains(w.message()));
        return list;
    }
    static void select(Party p,String owner){
        p.deliver(p.host,p.b);
        p.deliver(p.host,p.a);
        var rows=CoopRepairRoundMembership295Test.ownedRows(p.pool(),owner);
        assertEquals(4,rows.size());
        assertEquals(4,p.pool().getJSONArray("items").length());
        var chosen=Set.of("repair:"+owner+":orig-0","repair:"+owner+":orig-2");
        assertTrue(rows.containsAll(chosen));
        p.b.use();p.b.rewards.submitChoice(p.pool().getString("id"),chosen);
        p.deliver(p.b,p.host);
        assertTrue(p.pool().getBoolean("resolved"));
        p.deliver(p.host,p.b);
    }
    @ParameterizedTest @CsvSource({"false,false","false,true","true,false","true,true"})
    void fourDelegatedSurvivorsRespectOriginalTacticalAckAndOwnerRepairChoice(boolean repairFirst,boolean audit)throws Exception{
        transfer(repairFirst,audit,"verified");
    }
    @ParameterizedTest @ValueSource(strings={"absent","excluded","otherAnchor","notReady"})
    void noAdditionalChargeWithoutHostParticipationProof(String proof)throws Exception{
        transfer(false,false,proof);
    }
    @ParameterizedTest @ValueSource(strings={"early","acked","ackedReplacement","legacy","earlyRebuild","ackedRebuild","normalGap","normalAlias","normalOld"})
    void authorizationAndOriginalAckCanOvertakeEachOtherWithoutReplayingLoss(String timing)throws Exception{
        transfer(true,false,"verified",timing);
    }
    @org.junit.jupiter.api.Test void delegatedOriginalsInDefaultConfiguration()throws Exception{
        transfer(true,false,"verified","normalDefault");
    }
    private void transfer(boolean repairFirst,boolean audit,String proof)throws Exception{
        transfer(repairFirst,audit,proof,"normal");
    }
    private void transfer(boolean repairFirst,boolean audit,String proof,String timing)throws Exception{
        var original=System.getProperty("coop.crSettlementV1");var env=new CoopNativeSideAccountingTest();
        var originals=new ArrayList<Hull>();var mirrors=new ArrayList<Hull>();var names=new HashMap<String,String>();
        var costs=new float[]{.1f,.1f,.16f,.02f,.16f};
        for(int i=0;i<5;i++){
            originals.add(new Hull("orig-"+i,costs[i]));mirrors.add(new Hull("mirror-"+i,costs[i]));
            names.put("mirror-"+i,"orig-"+i);
        }
        var source=source(mirrors);
        try(var log=new CoopAssetPairTrace(audit);var p=new Party(3)){
            if(timing.equals("normalDefault"))System.clearProperty("coop.crSettlementV1");else System.setProperty("coop.crSettlementV1","true");env.start();
            Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){
                case "getFloat"->.25f;case "getCurrentState"->GameState.CAMPAIGN;
                case "getColor"->java.awt.Color.WHITE;default->null;
            }));
            for(var e:p.all){
                if(e!=p.host)e.session.guestAcceptHandshake(p.host.session.sessionId(),
                        p.host.session.peerRegistry().peerSessionId(e.id()));
                if(e!=p.host&&!(e==p.b&&proof.equals("notReady")))p.host.session.peerRegistry().recordSeedLock(e.id(),123,"seed-a","fp");
                e.session.recordSeedLock(123,"seed-a","fp");e.session.releaseLobby();
                e.world.saved.put("coop.campaignId","campaign");e.world.saved.put("coop.seedString","seed-a");
            }
            var h=p.host;var a=p.a;var b=p.b;
            for(var hull:originals)b.world.ships.add(hull.member);
            String round=CoopBattleIdentity.createId(h.session.sessionId(),a.id(),127);
            var roster=Set.of(a.id(),b.id());
            b.use();
            try(var pump=new CoopNetPump(b.net,b.session,()->3000L)){
                var owner=installOwner(b,pump);
                CoopBattleAssetAudit.roster(b.session,round);
                h.use();
                String permit=h.rewards.authorizeSharedBattle("npc",a.id(),roster,round);
                h.rewards.sealBattleParticipants(permit,roster);
                if(!proof.equals("absent"))h.rewards.freezeParticipation(permit,round,proof.equals("excluded")
                        ?Map.of(a.id(),"pilot"):Map.of(a.id(),"pilot",b.id(),proof.equals("otherAnchor")?"foreign":"orig-0"));
                h.rewards.commitBattleSettlement(permit);
                CoopEncounterRounds.seal(h.world.saved,round,"",a.id(),a.id(),roster,Set.of("npc"));
                p.deliver(h,b);p.deliver(h,a);
                var battle=api(BattleAPI.class,(m,v)->m.equals("getSourceFleet")?source:null);
                var side=api(EngagementResultForFleetAPI.class,(m,v)->switch(m){
                    case "getFleet"->source;case "getGoal"->FleetGoal.ATTACK;
                    case "getDeployed"->List.of(mirrors.get(1).member,mirrors.get(3).member);
                    case "getRetreated"->List.of(mirrors.get(0).member,mirrors.get(2).member);
                    case "getReserves"->List.of(mirrors.get(4).member);
                    case "getDisabled","getDestroyed"->List.of();default->null;
                });
                var result=api(EngagementResultAPI.class,(m,v)->switch(m){
                    case "getBattle"->battle;case "getLoserResult"->side;default->null;
                });
                CoopGuestMirrorHandle.publish(b.id(),source,names);
                a.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(b.id(),names.get(m.getId())));
                a.rewards.bindRecoveryEncounter(battle,round,roster,permit);
                for(int i=0;i<4;i++){
                    a.rewards.observeRecoveryParticipant(battle,round,new CoopBattleEntityId(b.id(),"orig-"+i).wireKey(),mirrors.get(i).ship);
                }
                var sealed=a.rewards.finishRecoveryRound(battle);
                assertEquals(4,sealed.get(0).survivors().size());
                a.rewards.observeReturnedHulls(battle,side);
                a.rewards.auditNativeReadiness(result,false);
                var rc8=new CoopNativeSideAccountingTest.Ledger();rc8.setBattle(battle);rc8.applyCost(side);
                a.rewards.auditNativeReadiness(result,true);
                assertSame(sealed,a.rewards.finishRecoveryRound(battle));
                a.rewards.tick();
                var old=take(a,"LOSS_OFFER");var adjustments=take(a,"CR_OFFER");
                assertEquals(1,old.size());assertEquals(4,adjustments.size());
                var raw=body(old.get(0)).getJSONObject("loss").getString("payload");
                h.use();
                if(timing.equals("earlyRebuild")){
                    var out=new LinkedHashMap<String,Object>(a.world.saved);
                    var leaves=new LinkedHashMap<>(CoopCrGuard.rows(out));
                    assertEquals(4,leaves.size());
                    assertEquals(1,((Map<?,?>)out.get(CoopRewardLossDelivery.OUT)).size());
                    assertTrue(CoopCrGuard.canResume(out));
                    leaves.remove(leaves.keySet().iterator().next());
                    out.put(CoopCrGuard.KEY,leaves);
                    assertFalse(CoopCrGuard.canResume(out),"one known member cannot stand for all four");
                    out.put(CoopCrGuard.KEY,CoopCrGuard.rows(a.world.saved));
                    out.put("coop.campaignId","other");
                    assertFalse(CoopCrGuard.canResume(out));
                    assertTrue(CoopCrGuard.canResume(a.world.saved));
                }
                if(timing.startsWith("early")){
                    // The first authenticated LOSS_OFFER is held until the host has
                    // accepted RETURN_BEGIN. This is not yet authorization to relay.
                    h.rewards.handle(old.get(0));
                    assertTrue(take(h,"LOSS_STATE").isEmpty());
                    assertTrue(CoopCrGuard.rows(h.world.saved).isEmpty());
                }
                if(timing.equals("earlyRebuild")){
                    h.rewards=new CoopSharedRewardService(h.net,h.session);
                    assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(h.world.saved));
                    a.use();assertFalse(CoopRewardLossDelivery.waitingForOriginal(a.world.saved));
                    h.use();assertTrue(CoopRewardLossDelivery.waitingForOriginal(h.world.saved));
                }
                h.world.saved.put("coop.delegatedBattleJournal.v1",new LinkedHashMap<>(Map.of(
                        round+":phase","CLOSED",round+":settlement","READY",round+":loss:"+b.id(),raw)));
                h.rewards.handle(adjustments.get(0));assertTrue(take(h,"CR_STATE").isEmpty());
                if(timing.startsWith("normal"))h.rewards.handle(old.get(0));else h.rewards.tick();
                var loss=take(h,"LOSS_STATE");assertEquals(1,loss.size());
                boolean acked=timing.startsWith("acked")||timing.equals("legacy");
                if(timing.startsWith("early"))assertTrue(body(loss.get(0)).has("crSession"),"the original opt-in must survive deferral");
                if(acked){
                    // Only the independently sealed direct journal was available on H.
                    // B has a real write receipt before A's first marked envelope.
                    assertFalse(body(loss.get(0)).has("crSession"));
                    b.use();owner.handle(loss.get(0));assertEquals(1,messages(b,"LOSS_ACK").size());
                    p.deliver(b,h);
                    var acknowledged=Map.copyOf((Map<?,?>)h.world.saved.get(CoopRewardLossDelivery.ACK));
                    assertEquals(1,acknowledged.size());
                    assertTrue(CoopCrGuard.rows(h.world.saved).isEmpty());
                    var incoming=body(old.get(0));
                    if(timing.equals("legacy")){
                        incoming.remove("crSession");incoming.remove("crBranch");
                        h.rewards.handle(CoopD11BKExperienceTest.message(a,incoming));
                        assertEquals(1,messages(h,"LOSS_ACK").size());
                        for(var x:adjustments)h.rewards.handle(x);
                        assertTrue(CoopCrGuard.rows(h.world.saved).isEmpty());
                        assertTrue(CoopCrGuard.rows(b.world.saved).isEmpty());
                        assertTrue(take(h,"CR_STATE").isEmpty());
                        assertTrue(take(h,"LOSS_STATE").isEmpty());return;
                    }
                    h.rewards.handle(old.get(0));
                    assertEquals(1,messages(h,"LOSS_ACK").size());p.deliver(h,a);h.use();
                    assertTrue(take(h,"LOSS_STATE").isEmpty(),"never reissue a completed loss");
                    assertEquals(acknowledged,h.world.saved.get(CoopRewardLossDelivery.ACK));
                    assertEquals(4,CoopCrGuard.rows(h.world.saved).size(),"H must recognize the delayed opt-in");
                }
                for(var x:adjustments)h.rewards.handle(x);
                if(!proof.equals("verified")){
                    b.use();owner.handle(loss.get(0));assertEquals(1,messages(b,"LOSS_ACK").size());
                    p.deliver(b,h);h.rewards.tick();
                    assertTrue(take(h,"CR_STATE").isEmpty(),"extra fee lacks host deployment proof "+proof);
                    assertTrue(take(h,"CR_RECEIVED").isEmpty());
                    for(var hull:originals.subList(0,4))assertEquals(List.of(.7f),hull.writes);
                    assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(h.world.saved));
                    assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(b.world.saved));
                    System.out.println("G01 delegated proof="+proof+" original ACK retained, fee and publish held");
                    return;
                }
                var fees=take(h,"CR_STATE");assertEquals(4,fees.size());
                b.use();
                if(acked){
                    for(String key:List.of("lease","id","origin")){
                        var wrong=body(fees.get(0)).put(key,"stale");
                        owner.handle(CoopD11BKExperienceTest.message(h,wrong));
                        assertTrue(CoopCrGuard.rows(b.world.saved).isEmpty(),"stale "+key+" cannot bind owner");
                        assertTrue(messages(b,"CR_ACK").isEmpty());
                    }
                    if(timing.equals("ackedRebuild")){
                        try(var recovered=new CoopNetPump(b.net,b.session,()->5100L)){
                            var receiver=installOwner(b,recovered);
                            for(var fee:fees)receiver.handle(fee);
                            assertEquals(4,messages(b,"CR_ACK").size(),"first receipt after rebuilding original owner service");
                            assertTrue(messages(b,"LOSS_ACK").isEmpty());
                            var values=new float[]{.575f,.600f,.500f,.680f};
                            for(int i=0;i<4;i++){
                                assertEquals(values[i],originals.get(i).base,.00001f);
                                assertEquals(2,originals.get(i).writes.size());
                            }
                            CoopCrGuard.verifyArchive(b.world.saved);
                            return;
                        }
                    }
                    if(timing.equals("ackedReplacement")){
                        // Same id, same fit and matching tactical balances are insufficient.
                        var newer=new Hull("orig-0",.1f);newer.hull=.81f;
                        b.world.ships.set(0,newer.member);
                        for(var fee:fees)owner.handle(fee);
                        assertTrue(newer.writes.isEmpty());assertEquals(.7f,newer.base);
                        assertEquals(List.of(.7f),originals.get(0).writes);
                        assertFalse(CoopCrGuard.allowsRepair(b.world.saved,b.id(),"orig-0"));
                        assertTrue(CoopCrGuard.allowsRepair(b.world.saved,b.id(),"orig-2"));
                        assertEquals(3,messages(b,"CR_ACK").size());
                        assertTrue(messages(b,"LOSS_ACK").isEmpty());
                        assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(b.world.saved));
                        return;
                    }
                }
                if(!acked){
                    owner.handle(fees.get(0));assertTrue(take(b,"CR_ACK").isEmpty());
                    owner.handle(loss.get(0));
                }else assertTrue(messages(b,"LOSS_ACK").isEmpty());
                if(Set.of("normalGap","normalOld","normalAlias").contains(timing)){
                    var newer=new Hull("orig-0",.1f);newer.hull=.81f;
                    boolean retiredRound=timing.equals("normalOld");
                    if(retiredRound){
                        CoopBattleAssetAudit.roster(b.session,round+"-child");
                    }else{
                        if(timing.equals("normalGap"))b.world.ships.remove(0);
                        else b.world.ships.add(newer.member);
                        CoopBattleAssetAudit.roster(b.session,round);
                        if(timing.equals("normalGap"))b.world.ships.add(0,newer.member);
                        else b.world.ships.remove(0);
                    }
                    CoopBattleAssetAudit.roster(b.session,round);
                    for(var fee:fees){owner.handle(fee);owner.handle(fee);}
                    assertTrue(newer.writes.isEmpty(),"a roster refresh cannot transfer debt to a replacement");
                    assertEquals(List.of(.7f),originals.get(0).writes,"old round must not be renewed");
                    assertFalse(CoopCrGuard.allowsRepair(b.world.saved,b.id(),"orig-0"));
                    assertEquals(retiredRound?0:6,messages(b,"CR_ACK").size());
                    if(!retiredRound)for(int i=1;i<4;i++)assertEquals(2,originals.get(i).writes.size());
                    assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(b.world.saved));
                    return;
                }
                for(var hull:originals.subList(0,4)){
                    assertEquals(.81f,hull.hull,.00001f);assertEquals(List.of(.7f),hull.writes);
                }
                assertEquals(acked?0:1,messages(b,"LOSS_ACK").size());p.deliver(b,h);
                h.rewards.handle(old.get(0));
                assertTrue(take(h,"LOSS_STATE").isEmpty());assertEquals(1,messages(h,"LOSS_ACK").size());
                p.deliver(h,a);
                a.rewards.inNativeEncounter(battle,permit,()->a.rewards.captureDamagedFleetRepairs(roster,round));
                p.deliver(a,h);
                if(repairFirst){
                    select(p,b.id());
                    for(var hull:originals)assertEquals(0,hull.repairs);
                }
                b.use();assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(b.world.saved));
                if(repairFirst){
                    var charged=fees.stream().filter(x->"mirror-2".equals(body(x).getString("source")))
                            .findFirst().orElseThrow();
                    owner.handle(charged);
                    b.rewards.tick();
                    assertEquals(1,originals.get(2).repairs,"the resolved hull keeps its original repair");
                    assertEquals(0,originals.get(0).repairs,"the uncharged hull still waits");
                    assertFalse(CoopCrGuard.allowsRepair(b.world.saved,b.id(),"orig-0"));
                    assertTrue(CoopCrGuard.allowsRepair(b.world.saved,b.id(),"orig-2"));
                    assertThrows(IllegalStateException.class,()->CoopCrGuard.canPublish(b.world.saved));
                    for(var fee:fees)if(fee!=charged)owner.handle(fee);
                }else for(var fee:fees)owner.handle(fee);
                var expected=new float[]{.575f,.6f,.5f,.68f};
                for(int i=0;i<4;i++){
                    var hull=originals.get(i);
                    assertEquals(expected[i],hull.writes.get(1),.00001f);
                    assertEquals(expected[i],mirrors.get(i).base,.00001f);
                }
                assertEquals(4,messages(b,"CR_ACK").size());
                assertTrue(messages(b,"LOSS_ACK").isEmpty(),"fee delivery must not replay the tactical ACK");
                p.deliver(b,h);
                for(var x:adjustments)h.rewards.handle(x);
                assertEquals(4,messages(h,"CR_RECEIVED").size());p.deliver(h,a);
                if(!repairFirst)select(p,b.id());
                b.use();b.rewards.tick();
                assertEquals(1,originals.get(0).repairs,"owner periodic apply cannot require a fresh choice");
                var replay=CoopD11BKExperienceTest.message(h,new CoopRewardJson.ObjectValue().put("action","STATE").put("pool",p.pool()));
                b.rewards.handle(replay);
                for(int i=0;i<4;i++){
                    var hull=originals.get(i);boolean selected=i%2==0;
                    assertEquals(selected?1:0,hull.repairs);assertEquals(selected?.7f:expected[i],hull.base,.00001f);
                    assertEquals(selected?1f:.81f,hull.hull,.00001f);assertEquals(selected?3:2,hull.writes.size());
                    hull.base=.31f;
                }
                if(!acked)owner.handle(loss.get(0));
                for(var fee:fees)owner.handle(fee);b.rewards.handle(replay);
                for(int i=0;i<4;i++)assertEquals(.31f,originals.get(i).base);
                assertEquals(.7f,originals.get(4).base);assertEquals(0,originals.get(4).writes.size());
                assertTrue(h.world.ships.isEmpty());assertTrue(a.world.ships.isEmpty());
                for(var seat:p.all)CoopCrGuard.verifyArchive(seat.world.saved);
                System.out.println("G01 delegated repairFirst="+repairFirst+" audit="+audit+" writes="+
                        originals.stream().map(x->x.writes).toList()+" replay=.31 retained");
            }
        }finally{
            CoopGuestMirrorHandle.clearIfSame(source);env.end();coop.ui.CoopSessionIntelFeed.uninstall();
            if(original==null)System.clearProperty("coop.crSettlementV1");else System.setProperty("coop.crSettlementV1",original);
        }
    }
}

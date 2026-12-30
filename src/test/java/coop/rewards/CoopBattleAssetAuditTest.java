package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.*;
import coop.combat.CoopBattleEntityId;
import coop.fleet.CoopMirrorTags;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.rewards.CoopAssetPairTrace.field;
import static coop.rewards.CoopNativeSideAccountingTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** RC8 arithmetic with controlled source fleets. Never substitutes a guessed debit for a receipt. */
class CoopBattleAssetAuditTest {
    @ParameterizedTest
    @CsvSource({"false,Deployed","true,Deployed","false,Retreated","true,Retreated","false,Reserves","true,Reserves"})
    void originalSealAndNativeReturnRemainSeparate(boolean trace,String branch){
        var env=new CoopNativeSideAccountingTest();env.start();
        try(var log=new CoopAssetPairTrace(trace);var r=new CoopSharedRewardServiceTest.Rig()){
            float[] cr={.7f};
            var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){
                case "getCR","getBaseCR"->cr[0];
                case "applyCREvent"->{cr[0]+=(float)a[0];yield null;}
                default->null;
            });
            var member=api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getId"->"mirror-1";case "getRepairTracker"->tracker;case "getDeployCost"->.10f;default->null;
            });
            int[] count={258};
            var mirror=mirror(count);
            var battle=api(BattleAPI.class,(m,a)->m.equals("getSourceFleet")?mirror:null);
            var nativeCode=new Ledger();nativeCode.setBattle(battle);
            var side=side(mirror,member,branch);
            var result=result(battle,side);
            boolean reserve=branch.equals("Reserves");
            r.h.bindRecoveryEncounter(battle,"G01",Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"");
            if(!reserve)r.h.observeRecoveryParticipant(battle,"G01",new CoopBattleEntityId(r.gs.localPlayerId(),"original-1").wireKey(),
                    Coop274RecoverySettlementTest.ship(member,new boolean[]{false}));
            var outcome=r.h.finishRecoveryRound(battle);
            r.h.auditNativeReadiness(result,false);
            nativeCode.applyCost(side);
            r.h.auditNativeReadiness(result,true);
            r.h.auditNativeReadiness(result,true);
            float expected=switch(branch){case "Deployed"->.6f;case "Retreated"->.575f;default->.70f;};
            assertEquals(expected,cr[0],.0001f);assertEquals(258,count[0]);
            assertSame(outcome,r.h.finishRecoveryRound(battle));
            if(reserve)assertTrue(outcome.get(0).isEmpty());
            else assertEquals(.7f,outcome.get(0).survivors().get(0).cr());
            if(!trace){assertTrue(log.lines.isEmpty());return;}
            var before=log.one("stage=NATIVE_BEFORE ","source=mirror","cr=0.7 ","cost=0.1","class="+branch);
            var after=log.one("stage=NATIVE_AFTER ","source=mirror","cr="+cr[0]+" ","class="+branch);
            assertEquals(field(before,"ref"),field(after,"ref"));
            if(reserve){
                assertEquals("?",field(before,"owner"));
                assertEquals("?",field(before,"sealed"));
            }else{
                var sealed=log.one("stage=TACTICAL ","sealed=0.7");
                for(var key:List.of("seat","session","round","owner","member","op","ref"))
                    assertEquals(field(sealed,key),field(after,key),key);
                assertEquals("0.7",field(after,"sealed"));
                assertNotEquals(field(after,"member"),field(after,"engine"));
                assertFalse(after.contains(r.hs.localPlayerId()));
            }
        }finally{env.end();}
    }
    static CampaignFleetAPI mirror(int[] count){
        var memory=api(MemoryAPI.class,(m,a)->m.equals("getBoolean")&&CoopMirrorTags.PLAYER_MIRROR_TAG.equals(a[0]));
        var cargo=cargo(count);
        return api(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getCargo"->cargo;case "getMemoryWithoutUpdate"->memory;default->null;
        });
    }
    static EngagementResultAPI result(BattleAPI battle,EngagementResultForFleetAPI side){
        return api(EngagementResultAPI.class,(m,a)->switch(m){
            case "getBattle"->battle;case "getLoserResult"->side;default->null;
        });
    }
    @ParameterizedTest
    @CsvSource({"false,mirror","true,mirror","false,local","true,local","false,unknown","true,unknown"})
    void destroyedHullDoesNotProveWhoPaidForCrew(boolean trace,String source){
        var env=new CoopNativeSideAccountingTest();env.start();
        try(var log=new CoopAssetPairTrace(trace);var r=new CoopSharedRewardServiceTest.Rig()){
            int[] host={258},guest={258};
            var h=fleet(host,true);var a=mirror(guest);
            var sector=api(SectorAPI.class,(m,v)->switch(m){
                case "getPlayerFleet"->h;case "getPersistentData"->r.host.saved;default->null;
            });
            Global.setSector(sector);
            var people=crew(34);
            var hp=api(FleetMemberStatusAPI.class,(m,v)->null);
            var member=api(FleetMemberAPI.class,(m,v)->switch(m){
                case "getId"->"engine-g19";case "getCrewComposition"->people;case "getStatus"->hp;default->null;
            });
            var battle=api(BattleAPI.class,(m,v)->switch(m){
                case "getSourceFleet"->source.equals("unknown")?null:source.equals("local")?h:a;
                case "getPlayerSide"->List.of(h,a);default->null;
            });
            var context=new Ledger();context.setBattle(battle);
            var side=side(h,member,"Destroyed");
            var result=result(battle,side);
            r.h.bindRecoveryEncounter(battle,"G19",Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"");
            r.h.observeRecoveryParticipant(battle,"G19",new CoopBattleEntityId(r.gs.localPlayerId(),"a361").wireKey(),
                    Coop274RecoverySettlementTest.ship(member,new boolean[]{true}));
            var sealed=r.h.finishRecoveryRound(battle);
            r.h.auditNativeReadiness(result,false);
            context.calculateAndApplyCrewLosses(side,true);
            r.h.auditNativeReadiness(result,true);
            assertEquals(List.of("a361"),sealed.get(0).destroyedMemberIds());
            assertEquals(source.equals("local")?224:258,host[0]);assertEquals(source.equals("mirror")?224:258,guest[0]);
            if(!trace){assertTrue(log.lines.isEmpty());return;}
            var before=log.one("stage=NATIVE_BEFORE ","class=Destroyed","crew=34.0","source="+source);
            var after=log.one("stage=NATIVE_AFTER ","class=Destroyed","localCrew="+host[0],
                    "sourceCrew="+(source.equals("unknown")?"?":"224"));
            assertEquals(field(before,"fleet"),field(after,"fleet"));
            assertNotEquals(field(after,"seat"),field(after,"owner"));
            assertEquals("destroyed",field(after,"sealed"));
        }finally{env.end();}
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void parentRepairThenReplayAfterFurtherDamage(boolean trace){
        try(var log=new CoopAssetPairTrace(trace);var s=new CoopRepairRoundMembership295Test.Scene(2)){
            var a=s.room.a;var first=s.round(371);var all=s.roster(1);
            s.bind(first,all,false);
            s.room.host.rewards.observeRecoveryParticipant(s.battle,first,
                    new CoopBattleEntityId(a.id(),s.original.get(a).member.getId()).wireKey(),
                    Coop274RecoverySettlementTest.ship(s.mirrors.get(a).member,new boolean[]{false}));
            s.finish();s.bind(s.round(372),s.roster(0),true);s.finish();s.capture(s.roster(0));
            var pool=s.pools().stream().filter(p->!CoopRepairRoundMembership295Test.ownedRows(p,a.id()).isEmpty()).findFirst().orElseThrow();
            s.selectOwners(pool);
            assertEquals(1,s.original.get(a).repairs);
            s.injury(Set.of(a.id()));s.replayResolved(pool,Set.of(a.id()));
            assertEquals(1,s.original.get(a).repairs);
            if(!trace){assertTrue(log.lines.isEmpty());return;}
            var seal=log.one("stage=TACTICAL ");
            var pre=log.one("stage=REPAIR_BEFORE ","raw=0.01");
            var post=log.one("stage=REPAIR_AFTER ","raw="+s.original.get(a).cap);
            for(var key:List.of("round","member","owner")) {
                assertEquals(field(seal,key),field(pre,key));assertEquals(field(seal,key),field(post,key));
            }
            assertEquals(field(post,"seat"),field(post,"owner"));
            assertNotEquals(field(post,"seat"),field(seal,"seat"));
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void recoverCrewIsObservedAtTheOptionBoundaryWithoutASecondNativeCredit(boolean trace) {
        var env=new CoopNativeSideAccountingTest();env.start();
        try(var log=new CoopAssetPairTrace(trace);var r=new CoopSharedRewardServiceTest.Rig()){
            int[] crew={224},writes={0};
            var cargo=api(CargoAPI.class,(m,a)->switch(m){
                case "getCrew"->crew[0];
                case "addItems"->{writes[0]++;crew[0]+=((Number)a[2]).intValue();yield null;}
                default->null;
            });
            var h=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?cargo:null);
            var sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPlayerFleet"->h;case "getPersistentData"->r.host.saved;default->null;
            });
            Global.setSector(sector);
            var battle=api(BattleAPI.class,(m,a)->switch(m){
                case "getCombinedFor","getSourceFleet"->h;
                case "isPlayerSide"->true;default->null;
            });
            var context=new Ledger();context.setBattle(battle);
            context.getDataFor(h).getRecoverableCrewLosses().addCrew(8);
            var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);
            var roster=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());
            r.h.bindRecoveryEncounter(battle,"G19-R",roster,"");
            var member=api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"m19":null);
            r.h.observeRecoveryParticipant(battle,"G19-R",new CoopBattleEntityId(r.gs.localPlayerId(),"a361").wireKey(),
                    Coop274RecoverySettlementTest.ship(member,new boolean[]{true}));
            coop.compat.CoopAssetPairNativeCall.continueVictory(plugin,r.h,roster,()->context.recoverCrew(h));
            assertEquals(232,crew[0]);assertEquals(1,writes[0]);
            if(!trace){assertTrue(log.lines.isEmpty());return;}
            var before=log.one("stage=OPTION_BEFORE ","localCrew=224","event=CONTINUE_FROM_VICTORY_TRIGGERS");
            var after=log.one("stage=OPTION_AFTER ","localCrew=232","event=CONTINUE_FROM_VICTORY_TRIGGERS");
            assertEquals(field(before,"member"),field(after,"member"));
        }finally{env.end();}
    }
}

package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import coop.combat.CoopBattleEntityId;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** G01 RC8 source pairing. Producer evidence only; the owner receipt is a separate test. */
class CoopNativeCrProofTest {
    static final class Fleet {
        final List<FleetMemberAPI> members=new ArrayList<>(),snapshot=new ArrayList<>();
        final Map<String,String> ids=new HashMap<>();
        final CampaignFleetAPI fleet;
        final String owner;
        Fleet(String owner) {
            this.owner=owner;
            var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.copyOf(members):m.equals("getSnapshot")?snapshot:null);
            var memory=api(MemoryAPI.class,(m,a)->m.equals("getBoolean")&&CoopMirrorTags.PLAYER_MIRROR_TAG.equals(a[0]));
            fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getFleetData"->data;case "getMemoryWithoutUpdate"->memory;default->null;
            });
            CoopGuestMirrorHandle.publish(owner,fleet,ids);
        }
    }
    static final class Ship {
        float base=.7f,tactical=.7f,cap=1f,mult=1,cost;
        boolean track=true;
        final Fleet group;
        final String engine,original;
        final FleetMemberAPI member;
        final List<RepairTrackerAPI.CREvent> events=new ArrayList<>();
        Ship(Fleet f,int index,float expense){
            group=f;engine="mirror-"+index;original="source-"+index;cost=expense;
            var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){
                case "getBaseCR"->base;case "getCR"->base*mult;case "getMaxCR"->cap;
                case "getRecentEvents"->track?List.copyOf(events):null;
                case "applyCREvent"->{base=Math.max(0,base+(float)a[0]);
                    events.add(new RepairTrackerAPI.CREvent((float)a[0],(String)a[1]));yield null;}
                default->null;
            });
            member=api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getRepairTracker"->tracker;case "getId"->engine;case "getDeployCost"->cost;default->null;
            });
            f.members.add(member);f.ids.put(engine,original);
        }
        FleetMemberAPI namesake(){
            var separate=api(RepairTrackerAPI.class,(m,a)->null);
            return api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getId"->engine;case "getRepairTracker"->separate;case "getDeployCost"->cost;default->null;
            });
        }
        ShipAPI deployed(){return api(ShipAPI.class,(m,a)->switch(m){
            case "getFleetMember"->member;case "getCurrentCR"->tactical;
            case "getMaxHitpoints"->100f;case "getHitpoints"->81f;default->null;
        });}
    }
    static final class Scenario implements AutoCloseable {
        final CoopNativeSideAccountingTest env=new CoopNativeSideAccountingTest();
        final CoopSharedRewardServiceTest.Rig room=new CoopSharedRewardServiceTest.Rig();
        final CoopEncounterRecovery recovery;
        final CoopEncounterRecovery.Binding binding;
        final Map<FleetMemberAPI,CampaignFleetAPI> sources=new IdentityHashMap<>();
        final List<FleetMemberAPI> out=new ArrayList<>(),retreat=new ArrayList<>(),reserve=new ArrayList<>(),dead=new ArrayList<>();
        final List<FleetMemberAPI> combined=new ArrayList<>();
        final FleetDataAPI merged=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.copyOf(combined):null);
        final CampaignFleetAPI joint=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?merged:null);
        final BattleAPI battle=api(BattleAPI.class,(m,a)->m.equals("getSourceFleet")?sources.get(a[0]):
                m.equals("getPlayerCombined")?joint:null);
        final Fleet primary,other;
        final EngagementResultForFleetAPI side;
        final EngagementResultAPI callback;
        boolean won;
        FleetGoal goal=FleetGoal.ATTACK;
        Scenario(boolean delegated,boolean trio){
            env.start();
            var session=delegated?room.gs:room.hs;
            if(delegated)Global.setSector(room.guest.sector);
            recovery=new CoopEncounterRecovery(session);
            primary=new Fleet(session.remotePlayerId());
            other=new Fleet("other-seat");
            var players=new HashSet<>(Set.of(session.localPlayerId(),primary.owner));
            if(trio)players.add(other.owner);
            binding=recovery.bind(battle,"G01",players,delegated?"accepted-permit":"");
            side=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
                case "getFleet"->primary.fleet;case "getGoal"->goal;case "isWinner"->won;
                case "getDeployed"->out; case "getRetreated"->retreat;case "getDisabled"->List.of();
                case "getReserves"->reserve;case "getDestroyed"->dead;default->null;
            });
            callback=callback();
        }
        EngagementResultAPI callback(){return api(EngagementResultAPI.class,(m,a)->switch(m){
            case "getBattle"->battle;case "didPlayerWin"->won;
            case "getWinnerResult"->won?side:null;case "getLoserResult"->won?null:side;default->null;
        });}
        Ship add(Fleet group,float cost,List<FleetMemberAPI> list){
            var s=new Ship(group,sources.size(),cost);
            sources.put(s.member,group.fleet);list.add(s.member);
            if(list!=reserve)observe(s);
            return s;
        }
        void observe(Ship s){recovery.observe(battle,binding.current.id,
                new CoopBattleEntityId(s.group.owner,"fleet-member:"+s.original).wireKey(),s.deployed());}
        void seal(){
            recovery.finish(binding);
            binding.current.crProof=new CoopNativeCrProof(binding,battle);
        }
        void start(){assertTrue(binding.current.crProof.measure(binding,callback,false,false).isEmpty());}
        void charge(){
            var rc8=new CoopNativeSideAccountingTest.Ledger();rc8.setBattle(battle);rc8.applyCost(side);
        }
        List<CoopNativeCrProof.Receipt> end(){return binding.current.crProof.measure(binding,callback,true,false);}
        public void close(){
            CoopGuestMirrorHandle.clearIfSame(primary.fleet);CoopGuestMirrorHandle.clearIfSame(other.fleet);
            room.close();env.end();
        }
    }
    @ParameterizedTest @CsvSource({"false,false,false","true,false,false","false,true,false","true,true,false",
            "false,false,true","true,false,true","false,true,true","true,true,true"})
    void rc8MultipleCostsAndUnrelatedReserve(boolean delegated,boolean trio,boolean audit){
        try(var trace=new CoopAssetPairTrace(audit);var s=new Scenario(delegated,trio)){
            var one=s.add(s.primary,.1f,s.retreat);
            var two=s.add(s.primary,.1f,s.out);two.track=false;
            var three=s.add(trio?s.other:s.primary,.16f,s.retreat);
            var four=s.add(trio?s.other:s.primary,.02f,s.out);
            var unspent=s.add(s.primary,.1f,s.reserve);
            s.seal();var immutable=s.binding.current.outcomes;
            s.start();s.charge();var rows=s.end();
            assertEquals(4,rows.size());assertEquals(.7f,unspent.base);
            float[] expected={.575f,.6f,.50f,.68f};int i=0;
            for(var ship:List.of(one,two,three,four)){
                var row=rows.get(i);
                assertEquals(ship.group.owner,row.owner());assertEquals(ship.engine,row.source());
                assertEquals(ship.original,row.member());assertEquals("EXACT",row.verdict());
                assertEquals(.7f,row.tactical());assertEquals(.7f,row.beforeBase());
                assertEquals(expected[i++],row.afterBase(),.00001f);assertEquals(ship.base,row.afterEffective());
            }
            assertTrue(s.end().isEmpty());s.start();assertTrue(s.end().isEmpty());
            assertSame(immutable,s.recovery.finish(s.binding));
            for(var o:immutable)for(var survivor:o.survivors()){
                assertEquals(.7f,survivor.cr());assertEquals(.81f,survivor.hullFraction());
            }
            System.out.println("G01 rc8 producer delegated="+delegated+" trio="+trio+" audit="+audit+" "+rows);
        }
    }
    @ParameterizedTest @CsvSource({
        "merged,EXACT","mergedRebuilt,MIRROR_ROSTER","snapshotOnly,MIRROR_ROSTER",
        "mergedConflict,MIRROR_ROSTER","mergedUnknown,MIRROR_ROSTER","already,ZERO","noFee,ZERO","escape,EXACT","won,EXACT","exhausted,EXACT",
        "unknownOwner,MIRROR_ORIGIN","alias,MIRROR_ORIGIN","originSwapped,MIRROR_ORIGIN",
        "missingOrigin,MIRROR_ORIGIN","namesake,MIRROR_ROSTER","wrongMember,NO_UNIQUE_DEPLOYMENT",
        "reserve,NO_UNIQUE_DEPLOYMENT","duplicate,NO_UNIQUE_DEPLOYMENT","both,NO_UNIQUE_DEPLOYMENT",
        "destroyed,NO_UNIQUE_DEPLOYMENT","lostEligibility,UNAUTHORIZED_ROUND","crew,EFFECTIVE_OVERRIDE",
        "zeroCap,INVALID_CR","invalidBase,INVALID_CR","temporary,EFFECTIVE_OVERRIDE","capChange,SOURCE_CHANGED",
        "oldWrite,BEFORE_CHANGED","overlap,TACTICAL_OVERLAP","aborted,CALLBACK_ABORTED","refused,FEE_UNPROVEN",
        "unpaired,CALLBACK_PAIR","twice,CALLBACK_PAIR","callbackReplaced,CALLBACK_PAIR","costChange,SOURCE_CHANGED",
        "retreatChanged,DEPLOYMENT_CHANGED","unseenCharge,FEE_UNPROVEN","unrelated,FEE_UNPROVEN",
        "extended,FEE_UNPROVEN","doubled,FEE_UNPROVEN","damaged,EXACT","unknownGoal,NO_UNIQUE_DEPLOYMENT"})
    void conflictingOrMissingNativeFactsDoNotAuthorizeDebits(String mode,String expected){
        try(var s=new Scenario(false,true)){
            var h=s.add(s.primary,.1f,s.retreat);
            var other=s.add(s.other,.2f,s.out);
            switch(mode){
                case "merged","mergedRebuilt","snapshotOnly","mergedConflict","mergedUnknown"->{
                    h.group.members.clear();
                    if(!mode.equals("mergedUnknown"))h.group.snapshot.add(h.member);
                    if(!mode.equals("snapshotOnly"))s.combined.add(mode.equals("mergedRebuilt")?h.namesake():h.member);
                    if(mode.equals("mergedConflict"))h.group.members.add(h.namesake());
                }
                case "already"->h.tactical=.575f;
                case "overlap"->h.tactical=.69f;
                case "noFee"->h.cost=0;
                case "won"->s.won=true;
                case "escape"->s.goal=FleetGoal.ESCAPE;
                case "unknownGoal"->s.goal=null;
                case "exhausted"->{h.base=.05f;h.tactical=.05f;}
                case "unknownOwner"->CoopGuestMirrorHandle.clearIfSame(h.group.fleet);
                case "alias"->h.group.ids.put("other",h.original);
                case "missingOrigin"->s.sources.remove(h.member);
                case "wrongMember"->s.retreat.set(0,h.namesake());
                case "reserve"->{s.retreat.clear();s.reserve.add(h.member);}
                case "duplicate"->s.retreat.add(h.member);
                case "both"->s.out.add(h.member);
                case "destroyed"->s.dead.add(h.member);
                case "lostEligibility"->s.binding.current.unused.add(h.group.owner);
                case "crew"->h.mult=.5f;
                case "zeroCap"->h.cap=0;
                case "invalidBase"->h.base=Float.NaN;
            }
            s.seal();
            if(mode.equals("oldWrite"))h.base=.69f;
            if(!mode.equals("unpaired"))s.start();
            if(mode.equals("twice"))s.start();
            if(!mode.equals("refused"))s.charge();
            switch(mode){
                case "namesake"->h.group.members.set(0,h.namesake());
                case "originSwapped"->s.sources.put(h.member,s.other.fleet);
                case "temporary"->h.mult=.75f;
                case "capChange"->h.cap=.9f;
                case "costChange"->h.cost=.2f;
                case "retreatChanged"->{s.retreat.clear();s.out.add(h.member);}
                case "unseenCharge"->h.base-=.03f;
                case "doubled"->s.charge();
                case "extended","unrelated","damaged"->h.member.getRepairTracker().applyCREvent(-.03f,
                        mode.equals("damaged")?"hull damage sustained":mode.equals("extended")?"extended deployment":"radiation");
            }
            var rows=s.binding.current.crProof.measure(s.binding,mode.equals("callbackReplaced")?s.callback():s.callback,
                    true,mode.equals("aborted"));
            assertEquals(2,rows.size());
            assertEquals(expected,rows.get(0).verdict());
            assertEquals(other.original,rows.get(1).member());
            if(Set.of("namesake","originSwapped","wrongMember","oldWrite","temporary","crew","alias").contains(mode))
                assertEquals("EXACT",rows.get(1).verdict());
            if(mode.equals("damaged"))assertEquals(.545f,rows.get(0).afterBase(),.00001f);
            if(Set.of("won","escape").contains(mode))assertEquals(.6f,rows.get(0).afterBase(),.00001f);
            assertTrue(s.end().isEmpty());
            System.out.println("G01 rc8 proof "+mode+" "+rows.get(0));
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void replayOfParentCannotCloseOrChargePaidChild(boolean delegated){
        try(var s=new Scenario(delegated,false)){
            var h=s.add(s.primary,.1f,s.retreat);s.seal();s.start();s.charge();
            assertEquals("EXACT",s.end().get(0).verdict());
            h.tactical=h.base;
            var binding=s.recovery.bind(s.battle,"child",s.binding.players,delegated?"paid-permit":"",true);
            s.observe(h);s.seal();s.start();assertTrue(s.end().isEmpty());
            var child=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
                case "getFleet"->s.primary.fleet;case "getGoal"->FleetGoal.ESCAPE;
                case "getRetreated"->List.of(h.member);case "getDisabled","getDeployed","getDestroyed","getReserves"->List.of();
                default->null;
            });
            var returned=api(EngagementResultAPI.class,(m,a)->switch(m){
                case "getBattle"->s.battle;case "getLoserResult"->child;default->null;
            });
            var proof=binding.current.crProof;
            assertTrue(proof.measure(binding,returned,false,false).isEmpty());assertTrue(s.end().isEmpty());
            var rc8=new CoopNativeSideAccountingTest.Ledger();rc8.setBattle(s.battle);rc8.applyCost(child);
            var rows=proof.measure(binding,returned,true,false);
            assertEquals(1,rows.size());assertEquals("EXACT",rows.get(0).verdict());
            assertEquals(.575f,rows.get(0).beforeBase(),.00001f);assertEquals(.475f,rows.get(0).afterBase(),.00001f);
        }
    }
}

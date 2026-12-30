package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CoopEncounterRounds;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.*;
import static coop.combat.CoopAuthoritySealRetryTest.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopRemoteControlAuthority.Result.DEPLOYED;
import static org.junit.jupiter.api.Assertions.*;

class CoopClosedReturnTest {
    private String old;
    @BeforeEach void enable(){old=System.getProperty("coop.remoteBattleControl");System.setProperty("coop.remoteBattleControl","true");}
    @AfterEach void restore(){
        if(old==null)System.clearProperty("coop.remoteBattleControl");
        else System.setProperty("coop.remoteBattleControl",old);
    }
    private static long commits(Scene s){
        return s.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
                && CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.RETURN_COMMIT).count();
    }
    private static void begin(Scene s)throws Exception{
        assertEquals(DEPLOYED,s.f.deploy(s.a,1));
        s.scan();
        call(s.bridge,"beginAuthorityBattleReturn",new Class[]{String.class},"WIN");
    }
    @Test void rejectedCommitCannotAcknowledgeOrRelease()throws Exception{
        try(var s=new Scene(2)){
            begin(s);
            var method=new Class[]{String.class,String.class,long.class,String.class};
            assertEquals(false,call(s.bridge,"commitAuthorityReturn",method,s.h.id(),"too early",200L,"test"));
            for(var id:s.f.round.participantPlayerIds())
                assertTrue(s.f.round.apply(CoopBattleTransition.Action.RETURN_READY,id,"",300));
            assertEquals(false,call(s.bridge,"commitAuthorityReturn",method,s.a.id(),"wrong actor",400L,"test"));
            assertFalse(s.entry().closed());
            assertEquals(0,commits(s));
            assertEquals(0,s.count(CoopMessages.Type.BATTLE_END));
            assertSame(s.battle,get(s.bridge,"recoveryBattle"));
            assertEquals(CoopBattleTransition.Phase.RETURN_READY,s.f.round.phase());
        }
    }
    @ParameterizedTest @CsvSource({"2,1,false","3,3,false","2,1,true","3,1,true"})
    void resumeAfterDefeatBeforeOutcome(int seats,int faults,boolean throwAfterWrite)throws Exception{
        try(var s=new Scene(seats)){
            var data=s.f.room.saved;
            var owner=s.h.id();
            var members=new HashSet<>(s.f.round.committedParticipantPlayerIds());members.add(owner);
            CoopEncounterRounds.seal(data,"scene","",owner,owner,members,List.of("enemy"));
            assertNotNull(CoopEncounterRounds.confirmDefeat(data,"scene",owner,"enemy",1));
            var records=new LinkedHashMap<String,String>(){
                int attempts;
                @Override public String putIfAbsent(String k,String v){
                    attempts++;
                    if(attempts<=faults){
                        if(throwAfterWrite)super.putIfAbsent(k,v);
                        throw new IllegalStateException("injected campaign write interruption");
                    }
                    return super.putIfAbsent(k,v);
                }
            };
            data.put("coop.career.encounterReturnOutcomes.v1",records);
            begin(s);
            var round=s.f.round;
            for(var id:round.participantPlayerIds())
                assertTrue(round.apply(CoopBattleTransition.Action.RETURN_READY,id,"",100));
            call(s.bridge,"endLocalBattle",new Class[]{String.class},"WIN");
            // READY was deliberately stamped ahead of the local clock. A failed
            // local apply must retain the scene and emit no RETURN_COMMIT.
            assertEquals(CoopBattleTransition.Phase.RETURN_READY,round.phase());
            assertFalse(s.entry().closed());assertEquals(0,commits(s));
            assertSame(s.battle,get(s.bridge,"recoveryBattle"));
            assertEquals(0,s.count(CoopMessages.Type.BATTLE_END));
            s.bridge.tickCampaign(Global.getSector(),true,s.f.room.now.addAndGet(1000));
            long published=commits(s);
            assertTrue(published>0);
            assertEquals(CoopBattleTransition.Phase.CLOSED,round.phase());
            assertTrue(CoopEncounterRounds.defeat(data,"scene","enemy").returnSettled());
            assertTrue(s.entry().journalSealed());
            assertTrue(s.entry().closed());
            assertEquals(seats-1,s.entry().results().size());
            assertFalse(s.f.authority.owns(round,s.engine));
            var out=(Map<?,?>)data.get("coop.ownerLossOutbox.v1");
            assertEquals(seats-1,out.size());
            s.bridge.tickCampaign(CoopCombatEngineReplicaTest.api(SectorAPI.class,(m,x)->null),true,111);
            assertEquals(1,records.attempts);
            for(int i=0;i<faults;i++){
                assertSame(s.battle,get(s.bridge,"recoveryBattle"));
                assertEquals(0,s.count(CoopMessages.Type.BATTLE_END));
                assertEquals("REMOTE_RETURN",call(s.bridge,"computeSaveHold",new Class[]{String.class,String.class},"",""));
                s.bridge.tickCampaign(Global.getSector(),true,s.f.room.now.addAndGet(1000));
            }
            assertEquals(Map.of("scene","WIN"),records);
            assertEquals(throwAfterWrite?1:faults+1,records.attempts);
            assertNull(get(s.bridge,"campaignReturn"));assertNull(get(s.bridge,"pendingAuthorityReturn"));
            assertNull(get(s.bridge,"recoveryBattle"));
            assertEquals(false,get(s.bridge,"localBattleActive"));
            assertEquals(published,commits(s));
            for(var id:round.committedParticipantPlayerIds())
                assertFalse(round.apply(CoopBattleTransition.Action.RETURN_READY,id,"",10000));
            call(s.bridge,"endLocalBattle",new Class[]{String.class},"LOSS");
            assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
            assertEquals(seats-1,s.count(CoopMessages.Type.ALLY_BATTLE_RESULT));
            assertEquals(585f,s.f.ledger.pool.remaining());
        }
    }
    @Test void lastReadyAfterLocalExitRetainsOnlyCampaignWork()throws Exception{
        try(var s=new Scene(2)){
            var data=s.f.room.saved;
            var owner=s.h.id();
            CoopEncounterRounds.seal(data,"scene","",owner,owner,Set.of(owner,s.a.id()),List.of("target"));
            var records=new LinkedHashMap<String,String>(){
                int attempts;
                @Override public String putIfAbsent(String k,String v){
                    if(++attempts==1)return null;
                    return super.putIfAbsent(k,v);
                }
            };
            data.put("coop.career.encounterReturnOutcomes.v1",records);
            begin(s);
            call(s.bridge,"endLocalBattle",new Class[]{String.class},"WIN");
            assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
            assertNull(get(s.bridge,"pendingAuthorityReturn"));
            for(var id:s.f.round.participantPlayerIds())
                assertTrue(s.f.round.apply(CoopBattleTransition.Action.RETURN_READY,id,"",100));
            var method=new Class[]{String.class,String.class,long.class,String.class};
            assertEquals(false,call(s.bridge,"commitAuthorityReturn",method,owner,"ready",200L,"late"));
            assertTrue(records.isEmpty());
            assertTrue(s.entry().closed());
            assertNotNull(get(s.bridge,"campaignReturn"));
            long published=commits(s);
            assertTrue(published>0);
            assertEquals(false,call(s.bridge,"commitAuthorityReturn",method,owner,"duplicate",300L,"late"));
            assertEquals(1,records.attempts);
            s.bridge.tickCampaign(Global.getSector(),true,s.f.room.now.addAndGet(1000));
            assertNull(get(s.bridge,"campaignReturn"));
            assertEquals(Map.of("scene","WIN"),records);
            assertEquals(published,commits(s));
            assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
            assertEquals(1,s.count(CoopMessages.Type.ALLY_BATTLE_RESULT));
        }
    }
}

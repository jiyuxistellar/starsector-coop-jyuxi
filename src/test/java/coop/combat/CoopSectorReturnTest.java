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

class CoopSectorReturnTest {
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
 @ParameterizedTest @CsvSource({"same","absent","other","parallel","disconnect","reset","missingRecord","reusedId"})
 void late(String mode)throws Exception{
  try(var s=new Scene(2)){
   var data=s.f.room.saved;var owner=s.h.id();var round=s.f.round;
   if(!mode.equals("missingRecord"))CoopEncounterRounds.seal(data,"scene","",owner,owner,Set.of(owner,s.a.id()),List.of("target"));
   begin(s);
   call(s.bridge,"endLocalBattle",new Class[]{String.class},"WIN");
   assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));assertTrue(s.entry().journalSealed());
   var sector=Global.getSector();
   Map<String,Object> other=new LinkedHashMap<>();
   if(mode.equals("parallel") || mode.equals("reusedId"))CoopEncounterRounds.seal(other,"scene","",owner,owner,Set.of(owner,s.a.id()),List.of("different"));
   var foreign=CoopCombatEngineReplicaTest.api(SectorAPI.class,(m,x)->m.equals("getPersistentData")?other:null);
   s.f.room.now.addAndGet(1000);
   var msg=CoopMessages.battleTransition(round.sessionId(),5,1000,round.transitionId(),"scene",CoopMessages.BattleTransitionAction.RETURN_READY,"ready","","","").withSenderId(s.a.id());
   var original=new LinkedHashMap<>(data);
   try{
    if(mode.equals("reusedId")){data.clear();data.putAll(other);}
    else if(!mode.equals("same"))Global.setSector(mode.equals("absent")?null:foreign);
    if(mode.equals("disconnect")){
     s.h.net.connected.remove(s.a.id());
     call(s.bridge,"pruneDisconnectedBattleGuests",new Class[]{long.class},s.f.room.now.get());
    }else call(s.bridge,"handleSharedBattleTransition",new Class[]{CoopMessages.Message.class},msg);
    if(!mode.equals("same")){
     assertEquals(CoopBattleTransition.Phase.RETURN_READY,round.phase());
     assertEquals(0,commits(s));
     assertFalse(s.entry().closed());
     assertEquals("REMOTE_RETURN",call(s.bridge,"computeSaveHold",new Class[]{String.class,String.class},"",""));
     if(mode.equals("reset"))s.h.session.reset();
     s.bridge.tickCampaign(Global.getSector(),true,s.f.room.now.addAndGet(1000));
     assertFalse(CoopEncounterRounds.confirmedReturn(other,"scene",owner,true));
    }
   }finally{
    if(mode.equals("reusedId")){data.clear();data.putAll(original);}
    Global.setSector(sector);
   }
   for(int i=0;i<4;i++)s.bridge.tickCampaign(sector,true,s.f.room.now.addAndGet(1000));
   boolean ok=CoopEncounterRounds.confirmedReturn(data,"scene",owner,true);
   assertNull(get(s.bridge,"sealedCampaign"));
   assertNull(get(s.bridge,"campaignReturn"));
   assertNotEquals("REMOTE_RETURN",call(s.bridge,"computeSaveHold",new Class[]{String.class,String.class},"",""));
   assertFalse(CoopEncounterRounds.confirmedReturn(other,"scene",owner,true));
   assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
   if(mode.equals("reset")){
    assertFalse(ok);assertEquals(0,commits(s));return;
   }
   assertEquals(!mode.equals("missingRecord"),ok);
   assertTrue(s.entry().closed());
   assertEquals(CoopBattleTransition.Phase.CLOSED,round.phase());
   call(s.bridge,"handleSharedBattleTransition",new Class[]{CoopMessages.Message.class},msg);
   assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
  }
 }
}

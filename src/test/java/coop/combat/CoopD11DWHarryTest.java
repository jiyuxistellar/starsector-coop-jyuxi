package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DWHarryTest {
 @TestFactory Collection<DynamicTest> everyGuestInitiatorCanReceiveTheNativeHarryChoice(){
  var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++)for(int i=0;i<n-1;i++){int owner=i;tests.add(DynamicTest.dynamicTest("players="+n+" initiator="+i,()->{
   var previous=Global.getSector();var settings=new CoopD11CSStationInitialTest();settings.setup();try(var r=new Rig()){
    r.h.session.recordSeedLock(123,"seed","fp");var guest=List.of(r.a,r.b,r.c).get(owner);var ui=new CoopD11DFNativePursuitTest.UI(r,false,true);ui.options.add(OptionId.HARRY_PURSUE);var player=ui.battle.getPlayerCombined();var enemy=ui.battle.getNonPlayerCombined();
    var battle=api(BattleAPI.class,(m,a)->switch(m){case "getPlayerSide","getPlayerSideSnapshot","getSideOne","getSideOneSnapshot"->List.of(player);case "getNonPlayerSide","getNonPlayerSideSnapshot","getSideTwo","getSideTwoSnapshot"->List.of(enemy);case "getPlayerCombined"->player;case "getNonPlayerCombined"->enemy;case "isPlayerInvolved"->true;default->null;});
    var menu=new CoopD11DERegressionTest.NativeMenu(battle);var wrapper=new coop.compat.CoopFleetInteractionDialogWrapper(menu,null);wrapper.attachExisting(ui.dialog);ui.plugin.set(wrapper);
    var c=new CoopEncounterContinuation(r.h.net,r.h.session);assertTrue(c.offerCopy(ui.dialog,guest.id()));var wire=r.h.net.wire.get(0);assertEquals(guest.id(),wire.to());var payload=coop.net.CoopMessages.payload(wire.m());assertTrue(CoopCombatEngineReplica.unpack(payload.requiredString("choices")).contains("HARRY_PURSUE"));
    c.handle(new coop.net.CoopMessages.Message(coop.net.CoopMessages.Type.ENCOUNTER_CONTINUATION,r.h.session.sessionId(),4,1000,new org.json.JSONObject(Map.of("action","SELECT","token",payload.requiredString("token"),"choices","HARRY_PURSUE")).toString()).withSenderId(guest.id()));assertEquals(1,menu.calls);assertFalse(c.blocks(ui.dialog));
   }finally{settings.reset();Global.setSector(previous);}
  }));}return tests;
 }
}

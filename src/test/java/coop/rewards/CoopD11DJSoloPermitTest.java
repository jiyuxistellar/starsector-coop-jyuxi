package coop.rewards;
import coop.combat.*;
import coop.time.CoopSharedPauseCoordinator;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import java.util.*;
import java.lang.reflect.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJSoloPermitTest {
 static void set(Object object,String name,Object value)throws Exception{var f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value);}
 @Test void soloRewardPermitIsBoundBeforeTheEntryTargetIsCleared()throws Exception{try(var r=new Rig()){
  String permit=r.h.authorizeBattle("enemy",r.gs.localPlayerId(),Set.of(r.gs.localPlayerId()));Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));assertTrue(r.g.ownsRewardPermit(permit));
  var battle=api(BattleAPI.class,(m,a)->null);var fleet=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(p,m,a)->m.getName().equals("getBattle")?battle:m.invoke(r.guest.fleet,a));
  var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?fleet:m.invoke(r.guest.sector,a));Global.setSector(sector);
  var bridge=new CoopBattleBridge(r.gn,r.gs,()->1000L,new CoopSharedPauseCoordinator());set(bridge,"rewards",r.g);set(bridge,"permittedGuestSoloFleetId","enemy");set(bridge,"permittedGuestSoloPermit",permit);
  var method=CoopBattleBridge.class.getDeclaredMethod("beginLocalBattle",com.fs.starfarer.api.combat.CombatEngineAPI.class,coop.net.CoopMessages.BattleKind.class,String.class,List.class);method.setAccessible(true);method.invoke(bridge,null,coop.net.CoopMessages.BattleKind.PLAYER,"enemy",List.of("enemy"));
  var field=CoopBattleBridge.class.getDeclaredField("soloRewardPermits");field.setAccessible(true);assertEquals(permit,((Map<?,?>)field.get(bridge)).get(battle));
 }}
}

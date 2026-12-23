package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.fleet.*;
import coop.rewards.CoopRewardJson.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Four independent API worlds and durable journals; not native four-process game acceptance. */
class CoopD11DBRepairMatrixTest {
 static FleetMemberAPI hull(String id){var base=ship();var name=new AtomicReference<>(id);return (FleetMemberAPI)Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class[]{FleetMemberAPI.class},(p,m,a)->{
  if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "equals"->p==a[0];case "hashCode"->System.identityHashCode(p);default->name.get();};
  if(m.getName().equals("getId"))return name.get();if(m.getName().equals("setId")){name.set((String)a[0]);return null;}return m.invoke(base,a);
 });}
 @TestFactory Stream<DynamicTest> everyParticipantAndRestoreOrAbandonCombination(){var cases=new ArrayList<DynamicTest>();
  for(int mask=1;mask<16;mask++)for(int chosen=0;chosen<16;chosen++)if((chosen&~mask)==0){int m=mask,c=chosen;cases.add(DynamicTest.dynamicTest("repair-mask="+m+" restore-mask="+c,()->run(m,c)));}return cases.stream();
 }
 static void run(int mask,int chosen){run(mask,chosen,4);}
 static void run(int mask,int chosen,int seats){var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();try(var p=new Party(seats)){
  var all=p.all;var members=new ArrayList<FleetMemberAPI>();var owners=new IdentityHashMap<FleetMemberAPI,CoopSharedRewardService.RecoveryOwner>();var players=new LinkedHashSet<String>();
  for(int i=0;i<seats;i++)if((mask&(1<<i))!=0){var member=hull("original-"+i);members.add(member);players.add(all.get(i).id());owners.put(member,new CoopSharedRewardService.RecoveryOwner(all.get(i).id(),member.getId()));}
  var template=ship();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?hull("new-instance"):null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?template.getVariant():m.equals("getHullSpec")?template.getHullSpec():null));
  p.host.use();p.host.rewards.setRecoveryOwner(owners::get);var callbacks=new AtomicInteger();
  java.util.function.Consumer<List<FleetMemberAPI>> callback=selected->{callbacks.incrementAndGet();p.host.world.ships.addAll(selected);};
  p.host.rewards.captureShips(members,callback,players);String id=p.pool().getString("id");assertTrue(p.host.world.ships.isEmpty());
  for(var e:p.guests)p.deliver(p.host,e);
  for(int i=0;i<seats;i++)if((mask&(1<<i))!=0){var e=all.get(i);e.use();e.rewards.submitChoice(id,(chosen&(1<<i))!=0?Set.of("ship-original-"+i):Set.of());if(e!=p.host)p.deliver(e,p.host);}
  p.host.use();var state=p.pool();assertTrue(state.getBoolean("resolved"));assertEquals(Integer.bitCount(chosen),state.getJSONArray("awards").length());
  for(int i=0;i<state.getJSONArray("awards").length();i++){var award=state.getJSONArray("awards").getJSONObject(i);assertFalse(award.getJSONObject("rolls").keys().hasNext());}
  for(var e:p.guests)p.deliver(p.host,e);
  for(int i=0;i<seats;i++){var e=all.get(i);e.use();e.rewards.tick();assertEquals((chosen&(1<<i))!=0?1:0,e.world.ships.size());if(!e.world.ships.isEmpty())assertEquals("original-"+i,e.world.ships.get(0).getId());}
  p.host.use();p.host.rewards.captureShips(members,callback,players);assertEquals(1,callbacks.get());
  for(var e:p.guests){e.rewards=new CoopSharedRewardService(e.net,e.session);p.deliver(p.host,e);e.use();e.rewards.tick();e.rewards.tick();}
  assertEquals(Integer.bitCount(chosen),all.stream().mapToInt(e->e.world.ships.size()).sum());
 }finally{Global.setFactory(oldFactory);Global.setSettings(oldSettings);}}
}

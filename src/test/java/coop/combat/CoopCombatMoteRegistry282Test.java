package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import com.fs.starfarer.api.impl.combat.*;
import com.fs.starfarer.api.plugins.ShipSystemStatsScript.State;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.lwjgl.util.vector.Vector2f;
class CoopCombatMoteRegistry282Test {
    static int checks;
    static void check(boolean value,String reason){checks++;if(!value)throw new AssertionError(reason);}
    @SuppressWarnings("unchecked")
    static <T>T api(Class<T> type,BiFunction<String,Object[],Object> answer){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(self,m,args)->{
            if(m.getName().equals("hashCode"))return System.identityHashCode(self);
            if(m.getName().equals("equals"))return self==args[0];
            if(m.getName().equals("toString"))return type.getSimpleName()+"Fixture@"+System.identityHashCode(self);
            Object value=answer.apply(m.getName(),args==null?new Object[0]:args);
            if(value!=null||!m.getReturnType().isPrimitive())return value;
            if(m.getReturnType()==boolean.class)return false;
            if(m.getReturnType()==float.class)return 0f;
            if(m.getReturnType()==double.class)return 0d;
            if(m.getReturnType()==long.class)return 0L;
            if(m.getReturnType()==byte.class)return (byte)0;
            if(m.getReturnType()==short.class)return (short)0;
            if(m.getReturnType()==char.class)return (char)0;
            if(m.getReturnType()==void.class)return null;
            return 0;
        });
    }

 static class Script extends MoteControlScript { void due(){launchInterval.nextInterval();launchInterval.forceIntervalElapsed();} }
 static final class Missile {
  ShipAPI source; final Vector2f position=new Vector2f();
  final EnumSet<CombatEngineLayers> layers=EnumSet.of(CombatEngineLayers.FF_INDICATORS_LAYER,CombatEngineLayers.ABOVE_SHIPS_LAYER);
  MissileAIPlugin ai; String weapon; boolean flamed;float damage=-1;CollisionClass collision;
  Missile(ShipAPI source,String weapon){this.source=source;this.weapon=weapon;}
  final MissileAPI api=api(MissileAPI.class,(m,a)->switch(m){
   case "getSource"->source; case "getLocation","getVelocity"->position;
   case "getActiveLayers"->layers;case "getProjectileSpecId"->weapon.equals("motelauncher_hf")?"mote_hf":"mote";
   case "getWeaponSpec"->api(WeaponSpecAPI.class,(x,y)->x.equals("getWeaponId")?weapon:null);
   case "setWeaponSpec"->{weapon=(String)a[0];yield null;}
   case "setMissileAI"->{ai=(MissileAIPlugin)a[0];yield null;}
   case "getMissileAI"->ai;case "setDamageAmount"->{damage=(float)a[0];yield null;}
   case "setCollisionClass"->{collision=(CollisionClass)a[0];yield null;}
   case "flameOut"->{flamed=true;yield null;} default->null;});
 }
 static final class Hull {
  String name;boolean hf;boolean hulk,phase;int phaseWrites;String systemId="mote_control";
  com.fs.starfarer.api.plugins.ShipSystemStatsScript nativeScript=new MoteControlScript();
  final Script script=new Script();
  Hull(String name,boolean hf){this.name=name;this.hf=hf;}
  final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
   case "toString"->name;case "isHulk"->hulk;case "isAlive"->!hulk;case "isPhased"->phase;
   case "getLocation","getVelocity"->new Vector2f();case "getAllWeapons"->List.of();
   case "getSystem"->api(ShipSystemAPI.class,(x,y)->x.equals("getId")?systemId:x.equals("getScript")?nativeScript:null);
   case "setPhased","setExtraAlphaMult","setExtraAlphaMult2"->{phaseWrites++;yield null;}
   case "getFluxTracker"->api(FluxTrackerAPI.class,(x,y)->null);
   case "getVariant"->api(ShipVariantAPI.class,(x,y)->x.equals("hasHullMod")?hf:null);
   case "getHullSpec"->api(ShipHullSpecAPI.class,(x,y)->x.equals("getAllWeaponSlotsCopy")?List.of(this.slot):null);
   default->null;
  });
  final WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->switch(m){case "isSystemSlot"->true;case "getSlotSize"->WeaponAPI.WeaponSize.SMALL;case "computePosition"->new Vector2f();default->null;});
  void tick(){script.due();script.apply(api(MutableShipStatsAPI.class,(m,a)->m.equals("getEntity")?ship:null),"mote_control",State.IDLE,0);}
 }
 static final class Rig implements AutoCloseable {
  final CombatEngineAPI previousEngine=Global.getCombatEngine();final SoundPlayerAPI previousSound=Global.getSoundPlayer();
  boolean paused;
  final Map<String,Object> custom=new HashMap<>();final List<MissileAPI> live=new ArrayList<>();final List<Missile> all=new ArrayList<>();
  final List<ShipAPI> hulls=new ArrayList<>();int spawned;
  final CollisionGridAPI grid=api(CollisionGridAPI.class,(m,a)->m.equals("getCheckIterator")?Collections.emptyIterator():null);
  final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
   case "isPaused"->paused;case "getCustomData"->custom;case "getElapsedInLastFrame"->.016f;
   case "getAiGridShips","getAiGridAsteroids"->grid;
   case "getShips"->hulls;case "getProjectiles"->List.of();case "getMissiles"->live;
   case "isMissileAlive","isEntityInPlay"->live.stream().anyMatch(v->v==a[0])||hulls.stream().anyMatch(v->v==a[0]);
   case "removeEntity"->{live.removeIf(v->v==a[0]);yield null;}
   case "spawnProjectile"->{spawned++;yield missile((ShipAPI)a[0],(String)a[2]).api;}
   default->null;
  });
  Rig(){Global.setCombatEngine(engine);Global.setSoundPlayer(api(SoundPlayerAPI.class,(m,a)->null));}
  Missile missile(ShipAPI source,String weapon){var result=new Missile(source,weapon);all.add(result);live.add(result.api);return result;}
  Hull hull(String name,boolean hf){var h=new Hull(name,hf);hulls.add(h.ship);return h;}
  public void close(){Global.setCombatEngine(previousEngine);Global.setSoundPlayer(previousSound);}
 }

 static CoopCombatAuthorityFrame.EntityState state(boolean hf){return CoopS7MinePresentationTest.mine(hf?"mote_hf":"mote")
  .withOrigin(CoopS7MinePresentationTest.SOURCE,"",hf?"motelauncher_hf":"motelauncher");}
 static MoteControlScript.SharedMoteAIData data(Rig r,Hull h){return (MoteControlScript.SharedMoteAIData)r.custom.get(h.ship+"_mote_AI_shared");}
 @Test void actualNativeCapIncludesFallbackForOrdinaryAndHighFrequencyMotes(){
  for(boolean hf:new boolean[]{false,true})try(var r=new Rig()){
   var h=r.hull("source",hf);var registry=new CoopCombatMoteRegistry(r.engine);int cap=hf?50:30;
   for(int i=0;i<cap;i++){var m=r.missile(h.ship,hf?"motelauncher_hf":"motelauncher");registry.present(state(hf),h.ship,m.api);
    assertFalse(m.layers.contains(CombatEngineLayers.FF_INDICATORS_LAYER));assertTrue(m.layers.contains(CombatEngineLayers.ABOVE_SHIPS_LAYER));}
   assertEquals(cap,data(r,h).motes.size());h.tick();assertEquals(0,r.spawned,"real native apply must see full cap");
   var first=r.live.remove(0);registry.maintain();assertEquals(cap-1,data(r,h).motes.size());
   h.tick();assertEquals(1,r.spawned);assertEquals(cap,data(r,h).motes.size());assertFalse(data(r,h).motes.contains(first));
   registry.clear();assertEquals(1,data(r,h).motes.size(),"native's own unclaimed replacement survives our teardown");
  }
 }
 @Test void existingNativeMoteIsNotRegisteredTwiceOrRemovedByOurCleanup(){
  try(var r=new Rig()){
   var h=r.hull("source",false);h.tick();var m=r.all.get(0);var d=data(r,h);var registry=new CoopCombatMoteRegistry(r.engine);
   assertEquals(1,d.motes.size());registry.present(state(false),h.ship,m.api);registry.present(state(false),h.ship,m.api);
   assertEquals(1,d.motes.size());assertTrue(registry.statistics().contains("moteRegistered=0"));
   registry.remove(m.api);registry.forgetShip(h.ship);registry.clear();assertEquals(List.of(m.api),d.motes);
  }
 }
 @Test void exactSourceSpecWeaponAndNativeScriptAreRequired(){
  try(var r=new Rig()){
   var h=r.hull("source",false);var other=r.hull("other",false);var m=r.missile(h.ship,"motelauncher");var registry=new CoopCombatMoteRegistry(r.engine);
   registry.present(state(false),other.ship,m.api);assertNull(data(r,h));assertNull(data(r,other));
   registry.present(state(true),h.ship,m.api);assertNull(data(r,h));
   registry.present(state(false).withOrigin(CoopS7MinePresentationTest.SOURCE,"slot","motelauncher"),h.ship,m.api);assertNull(data(r,h));
   h.systemId="other";registry.present(state(false),h.ship,m.api);assertNull(data(r,h));h.systemId="mote_control";
   h.nativeScript=new MoteControlScript(){};registry.present(state(false),h.ship,m.api);assertNull(data(r,h));
   h.nativeScript=new MoteControlScript();m.weapon="wrong";registry.present(state(false),h.ship,m.api);assertNull(data(r,h));
   m.weapon="motelauncher";registry.present(state(false),h.ship,m.api);assertEquals(1,data(r,h).motes.size());
   registry.present(state(false),other.ship,m.api);assertTrue(data(r,h).motes.isEmpty());assertNull(data(r,other),"same wire identity cannot transfer old object to rebound source");
  }
 }
 @Test void differentSourcesEngineBindingsAndPhaseDoNotCrossContaminate(){
  try(var r=new Rig()){
   var a=r.hull("a",false);var b=r.hull("b",true);a.phase=true;var registry=new CoopCombatMoteRegistry(r.engine);
   for(int i=0;i<30;i++)registry.present(state(false),a.ship,r.missile(a.ship,"motelauncher").api);
   Global.setCombatEngine(api(CombatEngineAPI.class,(m,x)->m.equals("getCustomData")?new HashMap<>():null));
   registry.present(state(true),b.ship,r.missile(b.ship,"motelauncher_hf").api);
   assertEquals(30,data(r,a).motes.size());assertEquals(1,data(r,b).motes.size());assertNotSame(data(r,a),data(r,b));
   Global.setCombatEngine(r.engine);a.tick();b.tick();assertEquals(1,r.spawned,"full A cannot suppress under-cap B");
   assertTrue(a.phase);assertEquals(0,a.phaseWrites);assertEquals(0,b.phaseWrites);
   assertEquals(.016f,data(r,a).elapsed,.00001f,"native script's original amount is unchanged");
  }
 }
 @Test void sourceRemovalAndHulkDetachOnlyOurEntriesBeforeNativeHulkFlameout(){
  try(var r=new Rig()){
   var h=r.hull("source",false);h.tick();var nativeMote=r.all.get(0);var owned=r.missile(h.ship,"motelauncher");
   var registry=new CoopCombatMoteRegistry(r.engine);registry.present(state(false),h.ship,owned.api);h.hulk=true;registry.maintain();
   assertEquals(List.of(nativeMote.api),data(r,h).motes);h.tick();assertTrue(nativeMote.flamed);assertFalse(owned.flamed);
   h.hulk=false;registry.present(state(false),h.ship,owned.api);r.hulls.remove(h.ship);registry.maintain();assertTrue(data(r,h).motes.isEmpty());
  }
 }
 @Test void registryReplacementAndForgetShipReleaseOnlyOwnedIdentities(){
  try(var r=new Rig()){
   var h=r.hull("source",false);var m=r.missile(h.ship,"motelauncher");var registry=new CoopCombatMoteRegistry(r.engine);
   registry.present(state(false),h.ship,m.api);var first=data(r,h);var replacement=new MoteControlScript.SharedMoteAIData();
   r.custom.put(h.ship+"_mote_AI_shared",replacement);registry.maintain();assertTrue(first.motes.isEmpty());
   registry.present(state(false),h.ship,m.api);assertEquals(List.of(m.api),replacement.motes);registry.forgetShip(h.ship);assertTrue(replacement.motes.isEmpty());
   assertTrue(registry.statistics().contains("moteRegistryEntries=0"));
  }
 }
 @Test void actualPresentationBaselineKeepsLiveRegistryAndPausedCleanupRemovesIt(){
  try(var r=new Rig()){
   var h=r.hull("source",false);var p=new CoopCombatNativePresentation(r.engine,id->h.ship);
   p.offer(CoopS7MinePresentationTest.frame(1,state(false)),1000);p.advance(1000);
   assertEquals(1,r.spawned);var m=r.all.get(0);assertEquals(List.of(m.api),data(r,h).motes);
   assertEquals(0,m.damage);assertEquals(CollisionClass.NONE,m.collision);assertNull(m.ai);
   p.baseline();assertEquals(List.of(m.api),data(r,h).motes);r.paused=true;p.advance(1050);assertEquals(1,r.spawned);
   p.cleanup();assertTrue(data(r,h).motes.isEmpty());assertTrue(r.live.isEmpty());p.cleanup();
  }
 }
 @Test void presentationAuthorityRemovalAndStaleStreamDetachFallback(){
  for(boolean terminal:new boolean[]{false,true})try(var r=new Rig()){
   var h=r.hull("source",false);var p=new CoopCombatNativePresentation(r.engine,id->h.ship);
   p.offer(CoopS7MinePresentationTest.frame(1,state(false)),1000);p.advance(1000);
   if(terminal)p.offer(new CoopCombatAuthorityFrame("session","battle","host",2,200,List.of(),List.of(),List.of(),List.of(),
    List.of(new CoopCombatAuthorityFrame.Removal(state(false).entityId(),2,true)),List.of()),1100);
   p.advance(terminal?1100:1501);assertTrue(data(r,h).motes.isEmpty());assertTrue(r.live.isEmpty());p.cleanup();
  }
 }
 @Test void registryFailureCannotPreventExistingMotionOrCleanup(){
  try(var r=new Rig()){
   var h=r.hull("source",false);var malformed=new MoteControlScript.SharedMoteAIData();malformed.motes=List.of();r.custom.put(h.ship+"_mote_AI_shared",malformed);
   var p=new CoopCombatNativePresentation(r.engine,id->h.ship);p.offer(CoopS7MinePresentationTest.frame(1,state(false)),1000);p.advance(1000);
   assertEquals(1,r.live.size());assertTrue(p.statistics().contains("missileAuthorityHandoffs=1"));assertTrue(p.statistics().contains("moteRegistryFailures=1"));
   p.cleanup();assertTrue(r.live.isEmpty());
   malformed.motes=new ArrayList<>();var q=new CoopCombatNativePresentation(r.engine,id->h.ship);q.offer(CoopS7MinePresentationTest.frame(1,state(false)),1000);q.advance(1000);
   assertEquals(1,malformed.motes.size());malformed.motes=List.copyOf(malformed.motes);q.cleanup();assertTrue(r.live.isEmpty());
   assertTrue(q.statistics().contains("moteRegistryEntries=0"));
  }
 }
}

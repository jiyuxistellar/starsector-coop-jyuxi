package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.*;
import coop.session.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
public class CoopSharedRewardServiceTest {
 interface Call{Object get(String name,Object[] args);}
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call action){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(p,m,a)->{if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "equals"->p==a[0];case "hashCode"->System.identityHashCode(p);default->type.getSimpleName();};Object v=action.get(m.getName(),a==null?new Object[0]:a);if(v!=null||!m.getReturnType().isPrimitive())return v;if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;});}
 static class Net extends CoopNetService{final CoopConnectionRole r;final String sender;final List<CoopMessages.Message> sent=new ArrayList<>();Net(CoopConnectionRole role,String s){r=role;sender=s;}public CoopConnectionRole role(){return r;}public boolean isConnected(){return true;}public void send(CoopMessages.Message m){sent.add(new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),m.payloadJson(),sender));}public boolean sendToPeerIfConnected(String p,CoopMessages.Message m){send(m);return true;}}
 static class World{com.fs.starfarer.api.characters.MutableCharacterStatsAPI characterStats;final Map<String,Object> saved=new LinkedHashMap<>();final MutableValue credits=new MutableValue(0);final Map<String,Float> cargoItems=new LinkedHashMap<>();final List<FleetMemberAPI> ships=new ArrayList<>(),snapshot=new ArrayList<>();
  final CargoAPI cargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->cargoItems.entrySet().stream().map(e->stack(e.getKey(),e.getValue())).toList();case "addItems"->{cargoItems.merge((String)a[1],(float)a[2],Float::sum);yield null;}default->null;});
  final FleetDataAPI fleetData=api(FleetDataAPI.class,(m,a)->switch(m){case "getMembersListCopy"->new ArrayList<>(ships);case "getSnapshot"->new ArrayList<>(snapshot);case "removeFleetMember"->{ships.remove(a[0]);yield null;}case "addFleetMember"->{ships.add((FleetMemberAPI)a[0]);yield null;}default->null;});
  final CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?cargo:m.equals("getFleetData")?fleetData:null);
  final SectorAPI sector=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?saved:m.equals("getPlayerFleet")?fleet:m.equals("getPlayerStats")?characterStats:null);
 }
 static class Rig implements AutoCloseable{final SectorAPI old=Global.getSector();final World host=new World(),guest=new World();final CoopSessionState hs=new CoopSessionState(),gs=new CoopSessionState();final Net hn,gn;final CoopSharedRewardService h,g;
  Rig(){hs.startHost("主机甲");gs.startGuest("客机乙");hs.hostAcceptGuest(new CoopPlayerInfo(gs.localPlayerId(),"客机乙"));String sid=hs.hostAcceptHandshake();gs.guestAcceptLobby(hs.provisionalLobbyId(),new CoopPlayerInfo(hs.localPlayerId(),"主机甲"));gs.guestAcceptHandshake(sid,"lease");hn=new Net(CoopConnectionRole.HOST,hs.localPlayerId());gn=new Net(CoopConnectionRole.GUEST,gs.localPlayerId());h=new CoopSharedRewardService(hn,hs);g=new CoopSharedRewardService(gn,gs);Global.setSector(host.sector);}
  ObjectValue state(){return new ObjectValue(CoopMessages.payload(hn.sent.get(hn.sent.size()-1)).requiredString("body")).getJSONObject("pool");}
  void claim(String player,String id,Set<String> wanted){Global.setSector(host.sector);h.handle(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,hs.sessionId(),1,1,new ObjectValue().put("body",new ObjectValue().put("action","CLAIM").put("id",id).put("items",new ArrayValue(wanted)).toString()).toString(),player));}
  public void close(){Global.setSector(old);}
 }
 static CargoAPI loot(List<CargoStackAPI> stacks){var credits=new MutableValue(0);return api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->new ArrayList<>(stacks);case "clear"->{stacks.clear();yield null;}default->null;});}
 static CargoStackAPI stack(String id,float size){return api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->size;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getData","getDisplayName"->id;default->null;});}
 @Test void aPublishedPoolKeepsItsCommittedRosterAcrossReconnect() {
  try (var room = new Rig()) {
   var roster = Set.of(room.hs.localPlayerId(), room.gs.localPlayerId());
   room.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies", 20)))), () -> {}, roster);
   var oldState = room.hn.sent.get(room.hn.sent.size() - 1);
   String id = room.state().getString("id");
   Global.setSector(room.guest.sector);
   room.g.handle(oldState);
   room.g.submitChoice(id, Set.of("cargo-0"));

   var incoming = new ObjectValue(CoopMessages.payload(oldState).requiredString("body"));
   var oldPool = incoming.getJSONObject("pool");
   var replacement = new ArrayValue(List.of(room.hs.localPlayerId(), room.gs.localPlayerId(), "nonparticipant"));
   incoming.put("pool", oldPool.put("players", replacement));
   var changedRoster = new CoopMessages.Message(oldState.type(), oldState.sessionId(), oldState.seq() + 1,
           oldState.sentAtMillis(), new ObjectValue().put("body", incoming.toString()).toString(), oldState.senderId());
   new CoopSharedRewardService(room.gn, room.gs).handle(changedRoster);
   var saved = (Map<?, ?>) room.guest.saved.get("coop.sharedRewardPools.v1");
   assertEquals(2, new ObjectValue((String) saved.get(id)).getJSONArray("players").length());
   assertTrue(room.guest.cargoItems.isEmpty());

   room.claim(room.hs.localPlayerId(), id, Set.of());
   room.claim(room.gs.localPlayerId(), id, Set.of("cargo-0"));
   Global.setSector(room.guest.sector);
   var resolved = room.hn.sent.get(room.hn.sent.size() - 1);
   var reopened = new CoopSharedRewardService(room.gn, room.gs);
   reopened.handle(resolved);
   reopened.handle(resolved);
   assertEquals(20f, room.guest.cargoItems.get("supplies"));
  }
 }
 @Test void nativeCargoEscrowIsSingleStockAndResolvedGuestGrantAppliesOnceAcrossReplayAndRecreation(){try(var r=new Rig()){var stacks=new ArrayList<>(List.of(stack("supplies",20)));var closed=new AtomicInteger();r.h.captureCargo(loot(stacks),closed::incrementAndGet,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));assertTrue(stacks.isEmpty());assertEquals(1,closed.get());var p=r.state();String id=p.getString("id");r.claim(r.hs.localPlayerId(),id,Set.of());r.claim(r.gs.localPlayerId(),id,Set.of("cargo-0"));var message=r.hn.sent.get(r.hn.sent.size()-1);Global.setSector(r.guest.sector);r.g.handle(message);r.g.handle(message);new CoopSharedRewardService(r.gn,r.gs).handle(message);assertEquals(20,r.guest.cargoItems.get("supplies"));assertTrue(r.host.cargoItems.isEmpty());assertTrue(r.guest.saved.containsKey("coop.sharedRewardReceipts.v1"));}}
 @Test void sealedClaimCannotBeChangedAndNonParticipantDoesNotReceiveAnAward(){try(var r=new Rig()){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");r.claim("stranger",id,Set.of("cargo-0"));r.claim(r.hs.localPlayerId(),id,Set.of());assertThrows(IllegalStateException.class,()->r.claim(r.hs.localPlayerId(),id,Set.of("cargo-0")));r.claim(r.gs.localPlayerId(),id,Set.of());assertTrue(r.state().getBoolean("resolved"));assertEquals(0,r.state().getJSONArray("awards").length());}}
 @Test void nativeGeneratedCreditsAreDebitedToEscrowAndGrantedExactlyOnce(){try(var r=new Rig()){r.host.credits.set(500);r.h.captureGeneratedCredits(100,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));assertEquals(400,r.host.credits.get());String id=r.state().getString("id");r.claim(r.hs.localPlayerId(),id,Set.of());r.claim(r.gs.localPlayerId(),id,Set.of("credits"));Global.setSector(r.guest.sector);var msg=r.hn.sent.get(r.hn.sent.size()-1);r.g.handle(msg);r.g.handle(msg);assertEquals(100,r.guest.credits.get());assertEquals(400,r.host.credits.get());}}
 @Test void unsupportedModCargoNeverClearsNativeStockOrInvokesDismissCallback(){try(var r=new Rig()){var bad=api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->1f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getDisplayName"->"unsupported";case "getData"->new Object();default->null;});var stock=new ArrayList<>(List.of(bad));var callback=new AtomicInteger();assertThrows(IllegalArgumentException.class,()->r.h.captureCargo(loot(stock),callback::incrementAndGet,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId())));assertEquals(1,stock.size());assertEquals(0,callback.get());}}
 static ShipVariantAPI rewardVariant(ShipHullSpecAPI hull){
  var groups=new ArrayList<com.fs.starfarer.api.loading.WeaponGroupSpec>();
  return api(ShipVariantAPI.class,(m,a)->switch(m){
   case "clone"->rewardVariant(hull);
   case "getSMods"->new LinkedHashSet<>();
   case "getHullMods"->Set.of();
   case "getWings","getNonBuiltInWeaponSlots"->new ArrayList<>();
   case "getWeaponGroups"->groups;
   case "getHullSpec"->hull;
   default->null;
  });
 }

 public static FleetMemberAPI ship(){
  var hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"wolf":m.equals("getHullName")?"Wolf":null);
  var variant=new java.util.concurrent.atomic.AtomicReference<>(rewardVariant(hull));
  var hp=new java.util.concurrent.atomic.AtomicReference<>(.33f);var cr=new java.util.concurrent.atomic.AtomicReference<>(.2f);
  var status=api(FleetMemberStatusAPI.class,(m,a)->switch(m){case "getHullFraction"->hp.get();case "setHullFraction"->{hp.set(((Number)a[a.length-1]).floatValue());yield null;}case "repairFully","repairFullyNoNewFighters"->{hp.set(1f);yield null;}case "needsRepairs"->hp.get()<.9999f;default->null;});
  var repair=api(RepairTrackerAPI.class,(m,a)->switch(m){case "getCR","getBaseCR"->cr.get();case "getMaxCR"->.7f;case "setCR"->{cr.set((float)a[0]);yield null;}default->null;});
  return api(FleetMemberAPI.class,(m,a)->switch(m){case "getId"->"captured-ship";case "getShipName"->"缴获舰";case "getHullSpec"->hull;case "getVariant"->variant.get();case "setVariant"->{variant.set((ShipVariantAPI)a[0]);yield null;}case "getStatus"->status;case "getRepairTracker"->repair;default->null;});
 }
 @Test void nativeRecoveredShipIsEscrowedAndGrantedToGuestOnlyOnce(){var factory=Global.getFactory();var settings=Global.getSettings();try(var r=new Rig()){var ship=ship();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));var calls=new AtomicInteger();java.util.function.Consumer<List<FleetMemberAPI>> recover=chosen->{calls.incrementAndGet();r.host.ships.addAll(chosen);};r.h.captureShips(List.of(ship),recover,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));assertTrue(r.host.ships.isEmpty());String id=r.state().getString("id");r.h.captureShips(List.of(ship),recover,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));assertEquals(1,calls.get());r.claim(r.hs.localPlayerId(),id,Set.of());r.claim(r.gs.localPlayerId(),id,Set.of("ship-captured-ship"));Global.setSector(r.guest.sector);var message=r.hn.sent.get(r.hn.sent.size()-1);r.g.handle(message);r.g.handle(message);assertEquals(1,r.guest.ships.size());assertEquals("captured-ship",r.guest.ships.get(0).getId());assertTrue(r.host.ships.isEmpty());}finally{Global.setFactory(factory);Global.setSettings(settings);}}
 @Test void resolvedRewardsWaitForCampaignBeforeMutatingCargo(){var old=Global.getSettings();try(var r=new Rig()){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");r.claim(r.hs.localPlayerId(),id,Set.of());r.claim(r.gs.localPlayerId(),id,Set.of("cargo-0"));Global.setSector(r.guest.sector);Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.COMBAT:null));r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));assertTrue(r.guest.cargoItems.isEmpty());Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));r.g.tick();assertEquals(20,r.guest.cargoItems.get("supplies"));r.g.tick();assertEquals(20,r.guest.cargoItems.get("supplies"));}finally{Global.setSettings(old);}}
 @Test void recoveryOfOwnPreEncounterShipRequiresOwnerChoiceWithoutContest(){try(var r=new Rig()){var ship=ship();r.host.snapshot.add(ship);r.h.captureShips(List.of(ship),r.host.ships::addAll,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));assertTrue(r.host.ships.isEmpty());assertEquals(r.hs.localPlayerId(),r.state().getJSONArray("items").getJSONObject(0).getString("fixedOwner"));assertFalse(r.state().getBoolean("resolved"));}}
 @Test
 void aRepeatedPickerSelectionPublishesTheSamePoolWithoutRecoveringTheShipAgain() {
  try (var room = new Rig()) {
   var candidates = List.of(ship());
   var participants = Set.of(room.hs.localPlayerId(), room.gs.localPlayerId());
   var nativeCalls = new AtomicInteger();
   var cleanupCalls = new AtomicInteger();
   room.h.captureShips(candidates, selected -> {
    nativeCalls.incrementAndGet();
    room.host.ships.addAll(selected);
   }, participants, cleanupCalls::incrementAndGet);
   var poolId = room.state().getString("id");
   room.h.captureShips(candidates, selected -> nativeCalls.incrementAndGet(), participants,
           cleanupCalls::incrementAndGet);
   assertEquals(1, nativeCalls.get());
   assertEquals(1, cleanupCalls.get());
   assertEquals(Set.of(poolId), ((Map<?, ?>) room.host.saved.get(CoopSharedRewardService.ROOT)).keySet());
   assertEquals(poolId, room.state().getString("id"));
   assertTrue(room.host.ships.isEmpty());
  }
 }
 @Test void unacknowledgedChoiceSurvivesReceiverRecreationAndCannotBeChanged(){try(var r=new Rig()){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));r.g.submitChoice(id,Set.of("cargo-0"));r.gn.sent.clear();var recreated=new CoopSharedRewardService(r.gn,r.gs);recreated.tick();assertTrue(r.gn.sent.stream().anyMatch(m->CoopMessages.payload(m).requiredString("body").contains("CLAIM")));assertThrows(IllegalStateException.class,()->recreated.submitChoice(id,Set.of()));}}
 @Test void acceptedChoiceRemovesDurablePendingIntent(){try(var r=new Rig()){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));r.g.submitChoice(id,Set.of("cargo-0"));r.claim(r.gs.localPlayerId(),id,Set.of("cargo-0"));Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));assertTrue(((Map<?,?>)r.guest.saved.get("coop.sharedRewardPendingClaims.v1")).isEmpty());}}
 @Test void seenResultResendsAckWhenHostRepeatsState(){try(var r=new Rig()){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");r.claim(r.hs.localPlayerId(),id,Set.of());r.claim(r.gs.localPlayerId(),id,Set.of("cargo-0"));Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));((Map<String,String>)r.guest.saved.get("coop.sharedRewardReceipts.v1")).put("seen:"+id,"YES");r.gn.sent.clear();new CoopSharedRewardService(r.gn,r.gs).handle(r.hn.sent.get(r.hn.sent.size()-1));assertTrue(r.gn.sent.stream().anyMatch(m->CoopMessages.payload(m).requiredString("body").contains("ACK")));assertEquals(20,r.guest.cargoItems.get("supplies"));}}
 @Test void pendingChoiceFromAnotherHostIsNotResent(){try(var r=new Rig()){r.h.captureCargo(loot(new ArrayList<>(List.of(stack("supplies",20)))),()->{},Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()));String id=r.state().getString("id");Global.setSector(r.guest.sector);r.g.handle(r.hn.sent.get(r.hn.sent.size()-1));r.g.submitChoice(id,Set.of("cargo-0"));Map<String,String> pending=(Map<String,String>)r.guest.saved.get("coop.sharedRewardPendingClaims.v1");pending.replaceAll((k,v)->new ObjectValue(v).put("authority","different-host").toString());r.gn.sent.clear();new CoopSharedRewardService(r.gn,r.gs).tick();assertFalse(r.gn.sent.stream().anyMatch(m->CoopMessages.payload(m).requiredString("body").contains("CLAIM")));}}
}

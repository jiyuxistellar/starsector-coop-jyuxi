package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.*;
import coop.session.*;
import coop.rewards.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AMLateRewardTest {
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,java.util.function.BiFunction<String,Object[],Object> f){return (T)java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(p,m,a)->{if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "equals"->p==a[0];case "hashCode"->System.identityHashCode(p);default->type.getSimpleName();};Object value=f.apply(m.getName(),a);return value!=null?value:coop.testing.ProxyDefaults.defaultValue(m.getReturnType());});}
 @BeforeAll static void initialize()throws Exception{var old=Global.getSettings();try{Global.setSettings(coop.testing.ApiProxies.whiteSettings());Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl");}finally{Global.setSettings(old);}}
 static final class World implements AutoCloseable {
  final SectorAPI old=Global.getSector();final FactoryAPI oldFactory=Global.getFactory();final SettingsAPI oldSettings=Global.getSettings();
  final Map<String,Object> saved=new LinkedHashMap<>();final MutableValue wallet=new MutableValue(0),lootCredits=new MutableValue(0);final List<FleetMemberAPI> ships=new ArrayList<>();final List<Object> listeners=new ArrayList<>();final List<CargoStackAPI> stacks=new ArrayList<>();
  final CargoAPI loot=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->lootCredits;case "getStacksCopy"->new ArrayList<>(stacks);case "clear"->{stacks.clear();yield null;}default->null;});
  final CargoAPI cargo=api(CargoAPI.class,(m,a)->m.equals("getCredits")?wallet:null);
  final FleetDataAPI data=api(FleetDataAPI.class,(m,a)->switch(m){case "getSnapshot"->new ArrayList<>();case "getMembersListCopy"->new ArrayList<>(ships);case "removeFleetMember"->{ships.remove(a[0]);yield null;}default->null;});
  final CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:m.equals("getCargo")?cargo:null);
  final ListenerManagerAPI manager=coop.testing.ApiProxies.listenerManager(listeners);
  final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->null);
  final CoopSessionState session=new CoopSessionState();final CoopSharedRewardService rewards;
  final FleetEncounterContext context;
  final InteractionDialogPlugin plugin;
  int nativeCalls,lootEvents;
  World(){Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?loot:null));Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->saved;case "getPlayerFleet"->fleet;case "getListenerManager"->manager;case "reportEncounterLootGenerated"->{lootEvents++;yield null;}default->null;}));
   context=new FleetEncounterContext(){@Override public CargoAPI getLoot(){return loot;}@Override public List<FleetMemberAPI> getRecoverableShips(BattleAPI b,CampaignFleetAPI a,CampaignFleetAPI e){throw new AssertionError("must not reroll recovery");}};
   plugin=new InteractionDialogPlugin(){public void init(InteractionDialogAPI d){throw new AssertionError("must not init again");}public void optionSelected(String s,Object o){nativeCalls++;}public void advance(float a){}public void optionMousedOver(String s,Object o){}public void backFromEngagement(EngagementResultAPI r){}public Object getContext(){return context;}public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap(){return Map.of();}};
   session.startHost("H");session.hostAcceptGuest(new CoopPlayerInfo("g","G"));session.hostAcceptHandshake();rewards=new CoopSharedRewardService(new CoopNetService(){public CoopConnectionRole role(){return CoopConnectionRole.HOST;}},session);
  }
  Set<String> players(){return Set.of(session.localPlayerId(),"g");}
  void run(Object option,Runnable action){CoopNativeRewardHooks.run(plugin,dialog,rewards,players(),option,"",action);}
  int pools(){Object value=saved.get("coop.sharedRewardPools.v1");return value==null?0:((Map<?,?>)value).size();}
  public void close(){Global.setSector(old);Global.setFactory(oldFactory);Global.setSettings(oldSettings);}
 }
 static FleetMemberAPI ship(){var hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"wolf":m.equals("getHullName")?"Wolf":null);var variant=api(ShipVariantAPI.class,(m,a)->switch(m){case "getSMods","getHullMods"->new LinkedHashSet<>();case "getWings","getWeaponGroups","getNonBuiltInWeaponSlots"->new ArrayList<>();case "getHullSpec"->hull;default->null;});var status=api(FleetMemberStatusAPI.class,(m,a)->m.equals("getHullFraction")?.3f:null);var repair=api(RepairTrackerAPI.class,(m,a)->m.equals("getCR")?.2f:null);return api(FleetMemberAPI.class,(m,a)->switch(m){case "getId"->"captured";case "getShipName"->"Wolf";case "getHullSpec"->hull;case "getVariant"->variant;case "getStatus"->status;case "getRepairTracker"->repair;default->null;});}
 @Test void latePursuitCargoEntersSharedPoolOnceWithoutCallingNativeLootUI(){try(var w=new World()){w.stacks.add(api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->20f;case "getData","getDisplayName"->"supplies";case "getType"->CargoAPI.CargoItemType.RESOURCES;default->null;}));w.run(FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LOOT,()->fail("native picker would bypass pool"));assertEquals(1,w.pools());assertTrue(w.stacks.isEmpty());assertEquals(1,w.nativeCalls);assertEquals(1,w.lootEvents);w.run(FleetInteractionDialogPluginImpl.OptionId.CONTINUE_LOOT,()->fail("replay"));assertEquals(1,w.pools());assertEquals(1,w.nativeCalls);assertEquals(1,w.lootEvents);}}
 @Test void nativeRecoveryCompletesBeforeSelectedShipsAreEscrowedAndNeverRerolled(){try(var w=new World()){var member=ship();w.run(FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT,()->{});assertEquals(1,w.listeners.size(),"listener installed");w.ships.add(member);var selected=new ArrayList<>(List.of(member));((ShipRecoveryListener)w.listeners.get(0)).reportShipsRecovered(selected,w.dialog);assertEquals(0,w.pools());assertEquals(List.of(member),w.ships);CoopLateRewardCapture.poll(w.plugin);assertEquals(1,w.pools(),"recovered escrow");assertTrue(w.ships.isEmpty());assertEquals(List.of(member),selected);assertTrue(w.listeners.isEmpty());CoopLateRewardCapture.poll(w.plugin);assertEquals(1,w.pools());}}
 @Test void recoveryCancellationUnregistersListenerAndCannotCaptureUnrelatedShips(){try(var w=new World()){w.run(FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT,()->{});w.run(FleetInteractionDialogPluginImpl.OptionId.RECOVERY_CONTINUE,()->w.nativeCalls++);assertTrue(w.listeners.isEmpty());w.ships.add(ship());CoopLateRewardCapture.poll(w.plugin);assertEquals(0,w.pools());assertEquals(1,w.ships.size());}}
}

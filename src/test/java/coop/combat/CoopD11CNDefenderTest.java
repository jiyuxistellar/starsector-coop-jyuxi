package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.net.*;
import coop.testing.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CNDefenderTest {
 static final String ID="defender-entity:planet-1";
 record World(SectorAPI sector,CampaignFleetAPI fleet,Map<String,Object> memory){}
 static MemoryAPI memory(Map<String,Object> values){return api(MemoryAPI.class,(n,a)->switch(n){case "get","getFleet"->values.get(a[0]);case "set"->{values.put((String)a[0],a[1]);yield null;}case "contains"->values.containsKey(a[0]);default->null;});}
 static World world(String rawId){
  var values=new HashMap<String,Object>();var fleetMem=memory(new HashMap<>());var location=new LocationAPI[1];
  var fleet=api(CampaignFleetAPI.class,(n,a)->switch(n){case "getId"->rawId;case "getMemoryWithoutUpdate"->fleetMem;case "getBattle"->values.get("battle");default->null;});values.put("$defenderFleet",fleet);
  var entity=api(SectorEntityToken.class,(n,a)->switch(n){case "getId"->"planet-1";case "getMemoryWithoutUpdate"->memory(values);case "getContainingLocation"->location[0];case "getLocation"->new org.lwjgl.util.vector.Vector2f(12,34);default->null;});
  location[0]=api(LocationAPI.class,(n,a)->switch(n){case "getId"->"system-1";case "getAllEntities"->List.of(entity);case "getFleets"->rawId.equals("also-map")?List.of(fleet):List.of();default->null;});
  var player=api(CampaignFleetAPI.class,(n,a)->null);
  var sector=api(SectorAPI.class,(n,a)->switch(n){case "getAllLocations"->List.of(location[0]);case "getEntityById"->"planet-1".equals(a[0])?entity:null;case "getPlayerFleet"->player;default->null;});
  return new World(sector,fleet,values);
 }
 static void refresh(SectorAPI sector){try{Class.forName("coop.campaign.CoopExplorationDefenders").getMethod("refresh",SectorAPI.class).invoke(null,sector);}catch(ClassNotFoundException before){}catch(Exception ex){throw new RuntimeException(ex);}}
 @AfterEach void clear(){Global.setSector(null);}
 @TestFactory Collection<DynamicTest> memoryHeldDefendersResolveDespiteDifferentNativeIds(){
  var tests=new ArrayList<DynamicTest>();for(int i=0;i<4;i++){int index=i;tests.add(DynamicTest.dynamicTest("player "+i,()->{
   var w=world("local-generated-"+index);Global.setSector(w.sector);refresh(w.sector);
   assertSame(w.fleet,CoopBattleBridge.findNpcMirror(w.sector,ID));
   assertSame(w.fleet,CoopBattleBridge.lookUpBattleFleet(w.sector,ID).fleet());
  }));}return tests;
 }
 @Test void explicitExplorationAttackDoesNotRequireOrdinaryMapHostilityFlags(){
  var w=world("host-native");Global.setSector(w.sector);refresh(w.sector);
  var bridge=new CoopBattleBridge(new RecordingNetService(CoopConnectionRole.HOST),TestSessions.activeHostSession(),()->1000,new CoopSharedPauseCoordinator());
  assertTrue(bridge.shouldInterceptHostFleetInteraction(w.fleet));
 }
 @Test void destroyedDefenderCannotBeResolvedAgain(){
  var w=world("native");Global.setSector(w.sector);refresh(w.sector);assertNotNull(CoopBattleBridge.findNpcMirror(w.sector,ID));
  w.memory.remove("$defenderFleet");refresh(w.sector);assertNull(CoopBattleBridge.findNpcMirror(w.sector,ID));
 }
 @TestFactory Collection<DynamicTest> replicationCollectsOffMapAndDeduplicatesAlreadyMappedDefenders(){
  var tests=new ArrayList<DynamicTest>();for(String raw:List.of("off-map","also-map"))tests.add(DynamicTest.dynamicTest(raw,()->{
   var w=world(raw);w.memory.put("battle",api(BattleAPI.class,(n,a)->null));Global.setSector(w.sector);refresh(w.sector);
   var replication=new coop.fleet.CoopNpcFleetReplicator(new RecordingNetService(CoopConnectionRole.HOST),TestSessions.activeHostSession(),()->1000,new CoopStreamClock(),d->{});
   var collected=new ArrayList<CampaignFleetAPI>();var method=replication.getClass().getDeclaredMethod("forEachReplicatedFleet",SectorAPI.class,java.util.function.Consumer.class);method.setAccessible(true);
   method.invoke(replication,w.sector,(java.util.function.Consumer<CampaignFleetAPI>)collected::add);assertEquals(List.of(w.fleet),collected);
  }));return tests;
 }

 @TestFactory Collection<DynamicTest> explicitDefenderAttackOffersTheStableTargetToAllReadyGuests(){
  var tests=new ArrayList<DynamicTest>();for(int count=1;count<=3;count++){int guests=count;tests.add(DynamicTest.dynamicTest("ready guests "+count,()->{
   var w=world("local-native");Global.setSector(w.sector);refresh(w.sector);var session=TestSessions.activeHostSession();
   var net=new RecordingNetService(CoopConnectionRole.HOST,guests);net.connectedPeerIds.add("guest-player");
   for(int i=1;i<guests;i++){String id="G"+i;session.hostAcceptGuest(new coop.session.CoopPlayerInfo(id,id),3);session.hostAcceptHandshakeForPeer(id);session.peerRegistry().recordSeedLock(id,123,"seed-a","fp");net.connectedPeerIds.add(id);}
   var bridge=new CoopBattleBridge(net,session,()->1000,new CoopSharedPauseCoordinator());
   var dialog=api(InteractionDialogAPI.class,(n,a)->n.equals("getInteractionTarget")?w.fleet:null);
   assertTrue(bridge.onHostFleetEngageSelected(dialog,"交战",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,"native"));
   var offers=net.sent.stream().filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION).toList();assertEquals(guests==1?1:guests,offers.size());
   for(var offer:offers)assertEquals(ID,CoopMessages.parseBattleTransition(offer).npcFleetIds());
  }));}return tests;
 }
 @Test void unreadableDefenderMemoryMustNotBecomeAFalseDeathReport(){
  var sector=api(SectorAPI.class,(n,a)->{if(n.equals("getEntityById"))throw new IllegalStateException("loading");return null;});
  var result=CoopBattleBridge.lookUpBattleFleet(sector,ID);assertTrue(result.unreadable());assertNull(result.fleet());
 }

 @Test void dormantExplorationFleetsAreNotRevealedAsExtraMapFleets()throws Exception{
  var w=world("off-map");Global.setSector(w.sector);refresh(w.sector);
  var replication=new coop.fleet.CoopNpcFleetReplicator(new RecordingNetService(CoopConnectionRole.HOST),TestSessions.activeHostSession(),()->1000,new CoopStreamClock(),d->{});
  var collected=new ArrayList<CampaignFleetAPI>();var method=replication.getClass().getDeclaredMethod("forEachReplicatedFleet",SectorAPI.class,java.util.function.Consumer.class);method.setAccessible(true);
  method.invoke(replication,w.sector,(java.util.function.Consumer<CampaignFleetAPI>)collected::add);assertTrue(collected.isEmpty());
 }

}

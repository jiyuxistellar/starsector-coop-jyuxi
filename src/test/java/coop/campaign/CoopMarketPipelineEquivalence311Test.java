package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.net.*;
import coop.session.*;
import coop.testing.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
/** Actual baseline entry points. Ordered native and transport observations. Opaque listeners get
 * stable first-observation identity tokens; the comparator never sorts an inner trace or message. */
class CoopMarketPipelineEquivalence311Test {
 @TempDir static Path temporary;
 @BeforeAll static void prismFixture()throws Exception{CoopMarketApplyEquivalence309Test.temporary=temporary;CoopMarketApplyEquivalence309Test.prismFixture();}
 @AfterEach void cleanup(){Global.setSector(null);Global.setFactory(null);Global.setSettings(null);coop.seed.CoopWorldIdentityRegistry.invalidate();}
 @TestFactory List<DynamicTest> marketOpenGateAndReusableCleanup(){
  var tests=new ArrayList<DynamicTest>();
  for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))for(String mode:List.of("plain","restock","repeat","snapshot","partial-batch","timeout","claim-denied","claim-accepted","null-ui","gate-failure","close-observer","dispose-register"))tests.add(DynamicTest.dynamicTest(role+"/"+mode,()->{
   var r=new Rig(role,Submarkets.SUBMARKET_OPEN,2);
   if(mode.equals("claim-denied")||mode.equals("claim-accepted")){r.allowed.set(false);r.rep.setMarketAccessCheck(m->{r.trace.add("claim="+r.allowed.get());return r.allowed.get();});}
   r.trace.clear();r.rep.onPlayerOpenedMarket(r.nativeRig.firstMarket,mode.equals("restock"));r.rep.tickMarketSyncGate();
   switch(mode){
    case "repeat"->{r.trace.add("boundary/reopen");r.rep.onPlayerOpenedMarket(r.nativeRig.firstMarket,false);r.rep.tickMarketSyncGate();}
    case "snapshot","partial-batch"->{r.rep.handle(CoopMessages.marketSnapshot("session-a",50,1500,"market",Submarkets.SUBMARKET_OPEN,mode.equals("snapshot")?1:2,CoopMarketSync.encodeStock(List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY,"existing",21,0)))));if(role==CoopConnectionRole.GUEST){assertEquals(21,r.nativeRig.commodities.get("existing"));assertEquals(mode.equals("snapshot"),r.rep.marketSyncGate().pendingMarketId()==null);}}
    case "timeout"->{r.clock.set(1000+CoopMarketSyncGate.TIMEOUT_MILLIS);r.trace.add("boundary/timeout");r.rep.tickMarketSyncGate();}
    case "claim-accepted"->{r.allowed.set(true);r.clock.set(1500);r.trace.add("boundary/claim-accepted");r.rep.tickMarketSyncGate();r.rep.handle(CoopMessages.marketSnapshot("session-a",50,1500,"market",Submarkets.SUBMARKET_OPEN,1,CoopMarketSync.encodeStock(List.of())));}
    case "null-ui"->{r.uiPresent=false;r.trace.add("boundary/no-ui");r.rep.tickMarketSyncGate();}
    case "gate-failure"->{r.failOptions=true;r.trace.add("boundary/failing-options");r.rep.tickMarketSyncGate();if(role==CoopConnectionRole.GUEST)assertNull(r.rep.marketSyncGate().pendingMarketId());}
    case "close-observer"->{r.rep.setMarketCloseObserver((entity,market)->r.trace.add("observer/"+entity+"/"+market));r.rep.onPlayerClosedMarket(r.nativeRig.firstMarket);assertTrue(r.trace.stream().anyMatch(x->x.startsWith("observer/")));}
    case "dispose-register"->{r.trace.add("boundary/dispose");r.rep.dispose(null);r.trace.add("boundary/register");r.rep.registerOn(Global.getSector());assertTrue(r.rep.isRegistered());r.rep.onPlayerOpenedMarket(r.nativeRig.firstMarket,false);r.rep.tickMarketSyncGate();r.rep.dispose(Global.getSector());assertFalse(r.rep.isRegistered());}
   }
   if(mode.equals("repeat")&&role==CoopConnectionRole.GUEST)assertEquals(1,r.net.sent.stream().filter(m->m.type()==CoopMessages.Type.MARKET_OPEN).count());
   assertFalse(r.rep.replayGuard().isReplaying());emit("lifecycle/"+role+"/"+mode,r.result());
  }));return tests;
 }
 @TestFactory List<DynamicTest> roleAndReplayRemainLazyAcrossNativeCallbacks(){
  var tests=new ArrayList<DynamicTest>();
  for(String mode:List.of("poll-role-change","access-role-change","transaction-role-change","replay-hold","inactive"))for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))tests.add(DynamicTest.dynamicTest(role+"/"+mode,()->{
   var r=new Rig(role,Submarkets.SUBMARKET_OPEN,2);
   if(mode.equals("poll-role-change"))r.net.connectedAction=()->{r.trace.add("callback/role->GUEST");r.net.current=CoopConnectionRole.GUEST;};
   if(mode.equals("access-role-change"))r.rep.setMarketAccessCheck(m->{r.trace.add("callback/access-role->NONE");r.net.current=CoopConnectionRole.NONE;return true;});
   if(mode.equals("replay-hold"))r.rep.replayGuard().begin();if(mode.equals("inactive"))r.session.reset();r.trace.clear();
   if(mode.equals("transaction-role-change")){r.txRoleChange=true;r.rep.onPlayerMarketTransaction(r.transaction());}else r.rep.onPlayerOpenedMarket(r.nativeRig.firstMarket,true);
   if(mode.equals("replay-hold")){assertTrue(r.net.sent.isEmpty());r.rep.replayGuard().end();}emit("lazy/"+role+"/"+mode,r.result());
  }));return tests;
 }
 @TestFactory List<DynamicTest> canonicalTransactionsAndRecipientIsolation(){
  var tests=new ArrayList<DynamicTest>();
  for(int players:List.of(2,3))for(String sub:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_STORAGE))for(String mode:List.of("ordinary","duplicate","missing-market","native-failure","bad-price","different-sender"))tests.add(DynamicTest.dynamicTest(players+"/"+sub+"/"+mode,()->{
   var r=new Rig(CoopConnectionRole.HOST,sub,players);
   for(int n=2;n<players;n++){String id="peer-"+n;r.session.hostAcceptGuest(new CoopPlayerInfo(id,id),players-1);r.session.hostAcceptHandshakeForPeer(id);r.session.peerRegistry().recordSeedLock(id,TestSessions.SEED,"seed-a","fingerprint-a");}
   if(mode.equals("missing-market"))r.nativeRig.noMarket=true;if(mode.equals("native-failure"))r.nativeRig.fail="cargo.removeCommodity";
   var message=CoopMessages.marketTxn("session-a",77,1000,"market",sub,"COMMODITY","existing",2,7,"guest-player","").withSenderId("guest-player");
   if(mode.equals("bad-price"))message=new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),new org.json.JSONObject(message.payloadJson()).put("unitPrice","bad").toString(),message.senderId());
   r.trace.clear();String failure="";try{r.rep.handle(message);if(mode.equals("duplicate"))r.rep.handle(message);if(mode.equals("different-sender"))r.rep.handle(new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),message.payloadJson(),"peer-2"));}catch(RuntimeException error){failure=error.getClass().getName()+":"+error.getMessage();}
   if(mode.equals("ordinary")||mode.equals("duplicate")){assertEquals(8,r.nativeRig.commodities.get("existing"));assertEquals(players-2,r.net.sent.size());}
   if(mode.equals("bad-price")){assertFalse(failure.isEmpty());assertEquals(10,r.nativeRig.commodities.get("existing"));}if(mode.equals("different-sender"))assertEquals(6,r.nativeRig.commodities.get("existing"));if(mode.equals("native-failure")||mode.equals("missing-market"))assertEquals(10,r.nativeRig.commodities.get("existing"));
   emit("txn/"+players+"/"+sub+"/"+mode,failure+"\n"+r.result());
  }));return tests;
 }
 @Test void quantityOutsideTheNativeIntegerRangeCannotMutateStock() throws Exception {
  var room = new Rig(CoopConnectionRole.HOST, Submarkets.SUBMARKET_OPEN, 2);
  var line = CoopMessages.marketTxn("session-a", 77, 1000, "market", Submarkets.SUBMARKET_OPEN,
          "COMMODITY", "existing", 2, 7, "guest-player", "").withSenderId("guest-player");
  var body = new org.json.JSONObject(line.payloadJson()).put("qty", (long) Integer.MAX_VALUE + 1L);
  var oversized = new CoopMessages.Message(line.type(), line.sessionId(), line.seq(), line.sentAtMillis(),
          body.toString(), line.senderId());
  assertThrows(ArithmeticException.class, () -> room.rep.handle(oversized));
  assertEquals(10, room.nativeRig.commodities.get("existing"));
  assertTrue(room.net.sent.isEmpty());
  assertFalse(room.trace.stream().anyMatch(event -> event.startsWith("stats/trade/")));
 }
 @TestFactory List<DynamicTest> blockedStorageCommitUsesOriginalNativeProofAndGate(){
  var tests=new ArrayList<DynamicTest>();for(String mode:List.of("blocking","expired","already-requested","other-market","native-not-colony"))tests.add(DynamicTest.dynamicTest(mode,()->{
   var r=new Rig(CoopConnectionRole.GUEST,Submarkets.SUBMARKET_STORAGE,2);OwnedState.set(r.rep,"blockedStorageMarket",mode.equals("other-market")?"different":"market");OwnedState.set(r.rep,"blockedStorageCount",2);OwnedState.set(r.rep,"blockedStorageRequested",mode.equals("already-requested"));OwnedState.set(r.rep,"openRequestedFor","market");r.rep.marketSyncGate().onOpenRequested("market",1000);if(mode.equals("expired"))r.clock.set(7000);if(mode.equals("native-not-colony"))r.colonyNative=false;
   var recovery=(CoopColonyRecovery)invoke(r.rep,"colonyRecovery",new Class<?>[0]);Field world=CoopColonyRecovery.class.getDeclaredField("world");world.setAccessible(true);var port=(CoopColonyRecovery.World)world.get(recovery);
   var event=new CoopColonySync.Event("commit-311",CoopColonySync.Kind.FOUNDED,"planet","market","guest-player","colony","player",3,false,"FULL",true,List.of(),List.of(),List.of(Submarkets.SUBMARKET_STORAGE),List.of());var snapshot=new CoopColonyRecovery.Snapshot(event,null);
   r.trace.clear();port.stateCommitted(snapshot);port.stateCommitted(snapshot);assertEquals(mode.equals("blocking")?1:0,r.net.sent.stream().filter(m->m.type()==CoopMessages.Type.MARKET_OPEN).count());if(mode.equals("expired"))assertTrue(r.trace.stream().anyMatch(x->x.contains("殖民地已确认")));emit("storage-commit/"+mode,r.result());
  }));return tests;
 }
 @TestFactory List<DynamicTest> hiddenBaseTransactionsKeepMappingFailureAndCleanupOrder(){
  var tests=new ArrayList<DynamicTest>();for(String mode:List.of("paired","unrelated","clear-during-flush","send-failure","remapped","dispose","dispose-register"))tests.add(DynamicTest.dynamicTest(mode,()->{
   var r=new Rig(CoopConnectionRole.GUEST,Submarkets.SUBMARKET_OPEN,2);r.hidden=true;r.trace.clear();
   invoke(r.rep,"sendMarketTxn",new Class<?>[]{String.class,String.class,CoopMarketSync.ItemKind.class,String.class,int.class,String.class},"market",Submarkets.SUBMARKET_OPEN,CoopMarketSync.ItemKind.COMMODITY,"first",3,"");
   invoke(r.rep,"sendMarketTxn",new Class<?>[]{String.class,String.class,CoopMarketSync.ItemKind.class,String.class,int.class,String.class},"market",Submarkets.SUBMARKET_OPEN,CoopMarketSync.ItemKind.COMMODITY,"second",-2,"");
   assertEquals(2,((List<?>)OwnedState.get(r.rep,"heldTransactions")).size());assertTrue(r.net.sent.isEmpty());r.trace.add("boundary/"+mode);
   switch(mode){
    case "paired"->r.rep.marketIds().learn("host-market","market");
    case "unrelated"->r.rep.marketIds().learn("other-host","other-local");
    case "clear-during-flush"->{r.net.sendAction=()->{r.trace.add("callback/clear-mapping");r.rep.marketIds().clear();};r.rep.marketIds().learn("host-market","market");}
    case "send-failure"->{r.net.sendAction=()->{r.trace.add("callback/fail-send");throw new IllegalStateException("scripted send failure");};assertTrue(r.rep.marketIds().learn("host-market","market"));}
    case "remapped"->{r.rep.marketIds().learn("host-market","previous-local");r.rep.marketIds().learn("host-market","market");}
    case "dispose","dispose-register"->{r.rep.dispose(null);if(mode.equals("dispose-register")){r.rep.registerOn(Global.getSector());r.rep.marketIds().learn("host-market","market");invoke(r.rep,"sendMarketTxn",new Class<?>[]{String.class,String.class,CoopMarketSync.ItemKind.class,String.class,int.class,String.class},"market",Submarkets.SUBMARKET_OPEN,CoopMarketSync.ItemKind.COMMODITY,"fresh",1,"");assertTrue(r.rep.isRegistered());}}
   }
   int sent=switch(mode){case "paired","remapped"->2;case "clear-during-flush","send-failure","dispose-register"->1;default->0;};int held=switch(mode){case "unrelated"->2;case "clear-during-flush"->1;default->0;};
   assertEquals(sent,r.net.sent.size());assertEquals(held,((List<?>)OwnedState.get(r.rep,"heldTransactions")).size());if(mode.equals("send-failure"))assertTrue(r.rep.marketIds().isMappedLocal("market"));if(mode.equals("paired")||mode.equals("remapped"))assertTrue(r.net.sent.stream().allMatch(m->m.payloadJson().contains("host-market")));assertFalse(r.rep.replayGuard().isReplaying());emit("hidden-base/"+mode,r.result());
  }));return tests;
 }
 static Object invoke(Object target,String name,Class<?>[] types,Object...args)throws Exception{try{return OwnedState.invoke(target,name,types,args);}catch(Exception x){throw x;}catch(Throwable x){throw new AssertionError(x);}}
 static void emit(String id,String data){System.out.println("COOP_EQUIVALENCE market311/"+id+" "+Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)));}
 static final class Rig{
  final CoopMarketApplyEquivalence309Test.Rig nativeRig;final List<String> trace;final Net net;final CoopSessionState session;final CoopCampaignReplicator rep;
  final AtomicLong clock=new AtomicLong(1000);final AtomicBoolean allowed=new AtomicBoolean(true);final LinkedHashMap<String,Boolean> optionState=new LinkedHashMap<>();final IdentityHashMap<Object,String> identities=new IdentityHashMap<>();
  boolean failOptions,uiPresent=true,txRoleChange,colonyNative=true,hidden;int nextIdentity;final PlanetAPI planet;final MarketAPI nativeColony;final CampaignUIAPI ui;
  Rig(CoopConnectionRole role,String sub,int players)throws Exception{
   nativeRig=new CoopMarketApplyEquivalence309Test.Rig(sub,players-1);trace=nativeRig.trace;net=new Net(role,trace,players-1);session=role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession();rep=new CoopCampaignReplicator(net,session,()->{trace.add("clock/"+clock.get());return clock.get();});
   nativeColony=api(MarketAPI.class,"native-colony",(method,args)->switch(method.getName()){case "getId"->"market";case "getPrimaryEntity"->planet();case "isPlanetConditionMarketOnly"->!colonyNative;case "isPlayerOwned","isInEconomy"->colonyNative;default->call(nativeRig.firstMarket,method,args);});
   planet=api(PlanetAPI.class,"planet",(method,args)->switch(method.getName()){case "getId"->"planet";case "getMarket"->nativeRig.noMarket?null:nativeColony;case "isStar"->false;default->null;});
   var options=api(OptionPanelAPI.class,"options",(method,args)->{if(failOptions&&method.getName().equals("hasOption"))throw new IllegalStateException("scripted options unavailable");if(method.getName().equals("hasOption"))return Set.of("marketOpenCoreUI","marketOpenCargo","marketOpenRefit","marketOpenFleet").contains(args[0]);if(method.getName().equals("setEnabled"))optionState.put(String.valueOf(args[0]),(Boolean)args[1]);return null;});
   var text=api(TextPanelAPI.class,"text",(method,args)->null);var dialog=api(InteractionDialogAPI.class,"dialog",(method,args)->switch(method.getName()){case "getOptionPanel"->options;case "getTextPanel"->text;case "getInteractionTarget"->planet;default->null;});
   ui=api(CampaignUIAPI.class,"ui",(method,args)->method.getName().equals("getCurrentInteractionDialog")?dialog:null);
   var managerType=SectorAPI.class.getMethod("getListenerManager").getReturnType();Object manager=api(managerType,"listeners",(method,args)->null);
   MarketAPI hiddenMarket=api(MarketAPI.class,"hidden-market",(method,args)->method.getName().equals("isHidden")?hidden:call(nativeRig.firstMarket,method,args));
   EconomyAPI economy=api(EconomyAPI.class,"economy-live",(method,args)->method.getName().equals("getMarket")&&hidden&&!nativeRig.noMarket?hiddenMarket:call(nativeRig.sector.getEconomy(),method,args));
   SectorAPI sector=api(SectorAPI.class,"sector-live",(method,args)->switch(method.getName()){case "getEconomy"->economy;case "getCampaignUI"->uiPresent?ui:null;case "getEntityById"->planet;case "getListenerManager"->manager;case "addTransientListener","removeListener"->null;default->call(nativeRig.sector,method,args);});Global.setSector(sector);coop.seed.CoopWorldIdentityRegistry.invalidate();rep.setStatsSink(new Stats(trace));trace.clear();
  }
  PlanetAPI planet(){return planet;}
  PlayerMarketTransaction transaction(){
   var transaction=new PlayerMarketTransaction(nativeRig.firstMarket,nativeRig.firstMarket.getSubmarket(nativeRig.submarket),com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode.OPEN){
    @Override public MarketAPI getMarket(){trace.add("transaction.getMarket");if(txRoleChange){txRoleChange=false;net.current=net.current==CoopConnectionRole.HOST?CoopConnectionRole.GUEST:CoopConnectionRole.HOST;trace.add("callback/transaction-role="+net.current);}return nativeRig.firstMarket;}
   };transaction.setCreditValue(17f);return transaction;
  }
  String result(){var snapshot=List.copyOf(trace);Object state=OwnedState.get(rep,"marketSession");return "trace="+snapshot+"\noptions="+optionState+"\nmessages="+net.sent.stream().map(CoopMarketApplyEquivalence309Test::wire).toList()+"\nopen="+OwnedState.get(state,"openRequestedFor")+"\nheld="+OwnedState.get(state,"heldTransactions")+"\nledger="+OwnedState.get(state,"appliedTransactions")+"\ngate="+rep.marketSyncGate().pendingMarketId()+"/access="+OwnedState.get(rep,"marketAccessHeld")+"/enforce="+OwnedState.get(rep,"enforceMarketAccess")+"\nblocked="+OwnedState.get(rep,"blockedStorageMarket")+"/"+OwnedState.get(rep,"blockedStorageCount")+"/"+OwnedState.get(rep,"blockedStorageRequested")+"\nreplay="+rep.replayGuard().isReplaying()+"\n"+nativeRig.result(true);}
  @SuppressWarnings("unchecked") <T>T api(Class<T> type,String label,BiFunction<Method,Object[],Object> behavior){return(T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(proxy,method,arguments)->{Object[] args=arguments==null?new Object[0]:arguments;if(method.getName().equals("toString"))return label;if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);if(method.getName().equals("equals"))return proxy==args[0];trace.add(label+"."+method.getName()+"("+Arrays.stream(args).map(this::describe).toList()+")");Object result=behavior.apply(method,args);return result==null?ProxyDefaults.defaultValue(method.getReturnType()):result;});}
  String describe(Object value){if(value==null||value instanceof String||value instanceof Number||value instanceof Boolean||value instanceof Enum<?>||Proxy.isProxyClass(value.getClass()))return String.valueOf(value);if(value instanceof java.awt.Color)return value.toString();return identities.computeIfAbsent(value,v->v.getClass().getName()+"#"+(++nextIdentity));}
  static Object call(Object target,Method method,Object[] args){try{return method.invoke(target,args);}catch(InvocationTargetException e){if(e.getCause()instanceof RuntimeException x)throw x;if(e.getCause()instanceof Error x)throw x;throw new AssertionError(e.getCause());}catch(ReflectiveOperationException e){throw new AssertionError(e);}}
 }
 static final class Stats implements CoopCampaignReplicator.StatsSink{final List<String> trace;Stats(List<String> trace){this.trace=trace;}public void onTrade(String player,String market,long credits){trace.add("stats/trade/"+player+"/"+market+"/"+credits);}public void onMissionClaimed(String player){trace.add("stats/mission/"+player);}public void onSalvageConsumed(){trace.add("stats/salvage");}public void onColonyFounded(String player){trace.add("stats/colony/"+player);}}
 static final class Net implements CoopMessageTransport{
  final List<String> trace;final List<CoopMessages.Message> sent=new ArrayList<>();final int capacity;CoopConnectionRole current;long seq;Runnable connectedAction,sendAction;
  Net(CoopConnectionRole role,List<String> trace,int capacity){current=role;this.trace=trace;this.capacity=capacity;}
  public CoopConnectionRole role(){trace.add("role/"+current);return current;}public boolean isConnected(){trace.add("connected");if(connectedAction!=null){var action=connectedAction;connectedAction=null;action.run();}return true;}public boolean isPeerConnected(String id){trace.add("peer-connected/"+id);return true;}public int peerCapacity(){return capacity;}
  public long nextSeq(){trace.add("seq/"+(seq+1));return ++seq;}public void send(CoopMessages.Message m){trace.add("send/"+CoopMarketApplyEquivalence309Test.wire(m));sent.add(m);if(sendAction!=null){var action=sendAction;sendAction=null;action.run();}}public void sendTo(String to,CoopMessages.Message m){trace.add("sendTo/"+to+"/"+CoopMarketApplyEquivalence309Test.wire(m));sent.add(m);}public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){trace.add("sendPeer/"+to+"/"+CoopMarketApplyEquivalence309Test.wire(m));sent.add(m);return true;}public boolean sendDatagramToPeerIfConnected(String to,String payload){throw new AssertionError("market must not send UDP");}public void setOutboundDiscardListener(CoopOutboundDiscardListener listener){}
 }
}

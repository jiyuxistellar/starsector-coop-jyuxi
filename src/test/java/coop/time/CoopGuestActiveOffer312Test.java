package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.*;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.loading.BarEventSpec;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.*;
import coop.net.*;
import coop.testing.TestSessions;
import coop.testing.ApiProxies;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;

/** Native wrapper/spec/display/BarCMD pipeline, not a fabricated empty list.
 * Mission body is a normal HubMissionWithBarEvent content plugin; native wrapper creation,
 * person switch, pool mutation/lookup and BarCMD acceptance execute without overrides. */
class CoopGuestActiveOffer312Test {
 @TempDir static Path temporary;
 @BeforeAll static void runtime() throws Exception {CoopBarReturnMemory297Test.nativeRoot=temporary;CoopBarReturnMemory297Test.nativeRuntime();}
 @AfterAll static void close() throws Exception {CoopBarReturnMemory297Test.closeNativeRuntime();}
 SettingsAPI oldSettings;SectorAPI oldSector;FactoryAPI oldFactory;
 @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();oldFactory=Global.getFactory();Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));}
 @AfterEach void after(){Global.setSettings(oldSettings);Global.setSector(oldSector);Global.setFactory(oldFactory);}
 static CoopMissionBoardSync.Entry offer(String id,long seed){return CoopMissionBoardSync.Entry.barOffer(id,"HubMissionBarEventWrapper",seed,"market",30);}
 static final class Mission extends HubMissionWithBarEvent {
  final PersonAPI giver;int created,accepted,aborted,displayed;
  Mission(PersonAPI giver){this.giver=giver;}
  @Override protected boolean create(MarketAPI market,boolean bar){created++;return true;}
  @Override public boolean shouldShowAtMarket(MarketAPI market){return true;}
  @Override public void updateInteractionData(InteractionDialogAPI dialog,Map<String,MemoryAPI> map){displayed++;}
  @Override public PersonAPI getPerson(){return created>0?giver:null;}
  @Override public void accept(InteractionDialogAPI dialog,Map<String,MemoryAPI> map){accepted++;}
  @Override public void abort(){aborted++;}
 }
 static final class Page extends RuleBasedInteractionDialogPluginImpl {
  final Map<String,MemoryAPI> map;final Rig rig;
  Page(Rig rig){this.rig=rig;map=rig.map;}
  @Override public Map<String,MemoryAPI> getMemoryMap(){return map;}
  @Override public void updateMemory(){map.put("local",rig.activePerson==null?rig.entityMemory:rig.personMemory);if(rig.activePerson==null)map.remove("entity");else map.put("entity",rig.entityMemory);}
 }
 static final class NativeBar extends BarCMD {NativeBar(Rig r){dialog=r.dialog;originalPlugin=r.page;memoryMap=r.map;entity=r.target;}}
 static final class Rig {
  final CoopBarPoolInjector injector=new CoopBarPoolInjector();final Map<String,MemoryAPI> map=new LinkedHashMap<>();final List<Mission> missions=new ArrayList<>();
  final Set<Object> options=new LinkedHashSet<>();
  final MemoryAPI entityMemory,personMemory,world;final MarketAPI market;final PersonAPI giver;final SectorEntityToken target;final InteractionDialogAPI dialog;final Page page;final NativeBar bar;final SectorAPI sector;final SettingsAPI settings;final FactoryAPI factory;
  boolean failWitness;String failingOption;Runnable beforeFreshWrapper;
  PersonAPI activePerson;MarketAPI currentMarket;InteractionDialogPlugin plugin;InteractionDialogAPI currentDialog;
  Rig()throws Exception {
   CoopBarReturnMemory297Test.pause(true);entityMemory=CoopBarReturnMemory297Test.memory();personMemory=CoopBarReturnMemory297Test.memory();world=CoopBarReturnMemory297Test.memory();map.put("local",entityMemory);
   market=api(MarketAPI.class,(m,a)->m.equals("getId")?"market":null);currentMarket=market;
   var faction=api(FactionAPI.class,(m,a)->m.equals("getMemory")?world:null);
   giver=api(PersonAPI.class,(m,a)->switch(m){case "getId"->"giver";case "getMemory","getMemoryWithoutUpdate"->personMemory;case "getFaction"->faction;default->null;});
   target=api(SectorEntityToken.class,(m,a)->switch(m){case "getMarket"->currentMarket;case "getId"->"target";case "getActivePerson"->{if(failWitness)throw new IllegalStateException("scripted UI transition");yield activePerson;}case "setActivePerson"->{activePerson=(PersonAPI)a[0];yield null;}case "getMemory","getMemoryWithoutUpdate"->entityMemory;default->null;});
   page=new Page(this);plugin=page;
   var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
    case "hasOption"->{
     if(Objects.equals(a[0],failingOption))throw new IllegalStateException("option panel changed during rebuild");
     yield options.contains(a[0]);
    }
    case "addOption"->{options.add(a[1]);yield null;}
    case "removeOption"->{options.remove(a[0]);yield null;}
    case "clearOptions"->{options.clear();yield null;}
    default->null;
   });
   dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin;case "setPlugin"->{plugin=(InteractionDialogPlugin)a[0];yield null;}case "getMemoryMap"->map;case "getInteractionTarget"->target;case "getOptionPanel"->panel;case "getVisualPanel"->api(VisualPanelAPI.class,(n,b)->null);default->null;});currentDialog=dialog;
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?currentDialog:null);
   var economy=api(EconomyAPI.class,(m,a)->m.equals("getMarket")?market:null);
   sector=api(SectorAPI.class,(m,a)->switch(m){case "getMemoryWithoutUpdate","getMemory"->world;case "getCampaignUI"->ui;case "getEconomy"->economy;case "getRules"->api(RulesAPI.class,(n,b)->{
    if(!n.equals("getBestMatching")||!"DialogOptionSelected".equals(b[1]))return null;
    String selected=map.get("local").getString("$option");if(selected==null)return null;
    int separator=selected.indexOf('_',selected.startsWith("nex_")?4:0);
    if(separator<0)return null;
    String id=selected.substring(0,separator);
    return api(RuleAPI.class,(rule,args)->switch(rule){case "getOptions","getScriptCopy"->List.of();case "getId"->id+"_lookBar";case "pickText"->"";case "runScript"->{map.get("local").set("$missionId",id);yield null;}default->null;});
   });default->null;});
   factory=api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null);
   var white=ApiProxies.whiteSettings();settings=(SettingsAPI)Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),new Class<?>[]{SettingsAPI.class},(p,m,a)->switch(m.getName()){
    case "getAllBarEventSpecs"->List.of();case "getBarEventSpec"->{
     if(beforeFreshWrapper!=null)beforeFreshWrapper.run();
     yield new BarEventSpec(new JSONObject().put("bar event id",a[0]).put("plugin","fixture-mission"));
    }
    case "getInstanceOfScript"->{var mission=new Mission(giver);missions.add(mission);yield mission;}
    default->m.invoke(white,a);
   });use();new PortsideBarData();new BarEventManager();bar=new NativeBar(this);
  }
  void use(){Global.setSector(sector);Global.setSettings(settings);Global.setFactory(factory);}
  List<PortsideBarEvent> pool(){use();return PortsideBarData.getInstance().getEvents();}
  HubMissionBarEventWrapper wrapper(String id){return(HubMissionBarEventWrapper)pool().stream().filter(e->id.equals(e.getBarEventId())).findFirst().orElse(null);}
  void initial(){use();injector.apply(List.of(offer("a",11),offer("b",22)));}
  HubMissionBarEventWrapper publish(String id){
   use();var w=wrapper(id);assertNull(w.getMission(),"actual constructor must leave mission uncreated");
   assertTrue(w.shouldShowAtMarket(market));w.addPromptAndOption(dialog,map);w.wasShownAtMarket(market);
   var mission=(Mission)w.getMission();assertEquals(1,mission.created);assertEquals(1,mission.displayed);
   return w;
  }
  HubMissionBarEventWrapper display(){var w=publish("a");bar.optionSelected("查看任务","a_lookBar");assertSame(giver,activePerson,"actual native BarCMD switches active person");assertSame(bar,entityMemory.get("$BarCMD"));assertSame(page,plugin);assertSame(personMemory,map.get("local"));assertSame(w,bar.getWrapperFor("a"));return w;}
  boolean accept(){use();try{return new BarCMD().execute("contactMissionAcceptGenericBar",dialog,Misc.tokenize("accept a"),map);}catch(RuntimeException e){throw e;}}
 }
 @Test void unchangedDisplayedOfferSurvivesAChangedSnapshotAndActuallyAccepts()throws Exception {
  var r=new Rig();r.initial();var original=r.display();var mission=(Mission)original.getMission();r.injector.apply(List.of(offer("b",23),offer("a",11)));
  var order=r.pool().stream().map(PortsideBarEvent::getBarEventId).toList();var actual=r.wrapper("a");var lookup=r.bar.getWrapperFor("a");boolean accepted=r.accept();System.out.println("GUEST_OFFER_NATIVE_PIPELINE retained="+(actual==original)+" newMissionNull="+(actual==null||actual.getMission()==null)+" nativeAcceptReturn="+accepted+" actualMissionAccepts="+mission.accepted);
  assertAll(()->assertSame(original,actual,"unchanged displayed offer must retain initialized native mission"),()->assertSame(original,lookup),()->assertEquals(List.of("b","a"),order),()->assertTrue(accepted),()->assertEquals(1,mission.accepted));assertNull(r.wrapper("a"));
 }
 @TestFactory List<DynamicTest> changedOrUnownedOffersAreNeverKept() {
  var tests=new ArrayList<DynamicTest>();for(String mode:List.of("same-snapshot","remote-claim","absent","changed-seed","changed-market-pin","other-person","other-market-object","return-unset","map-owner-changed","wrong-plugin","reset","closed-dialog","task-id-switched","ui-witness-fails","unknown-seed"))tests.add(DynamicTest.dynamicTest(mode,()->{
   var r=new Rig();if(mode.equals("unknown-seed")){r.injector.apply(List.of(offer("a",0),offer("b",22)));}else r.initial();var original=r.display();var mission=(Mission)original.getMission();List<CoopMissionBoardSync.Entry> incoming=List.of(offer("b",23),offer("a",11));
   switch(mode){case "same-snapshot"->incoming=List.of(offer("a",11),offer("b",22));case "remote-claim"->incoming=List.of(offer("a",11).withAcceptedBy("another-player"),offer("b",23));case "absent"->incoming=List.of(offer("b",23));case "changed-seed"->incoming=List.of(offer("a",99),offer("b",23));case "changed-market-pin"->incoming=List.of(CoopMissionBoardSync.Entry.barOffer("a","HubMissionBarEventWrapper",11,"elsewhere",30));case "other-person"->r.activePerson=api(PersonAPI.class,(m,a)->m.equals("getId")?"giver":null);case "other-market-object"->r.currentMarket=api(MarketAPI.class,(m,a)->m.equals("getId")?"market":null);case "return-unset"->r.entityMemory.unset("$BarCMD");case "map-owner-changed"->r.plugin=new RuleBasedInteractionDialogPluginImpl(){public Map<String,MemoryAPI> getMemoryMap(){return new LinkedHashMap<>(r.map);}};case "wrong-plugin"->r.plugin=r.bar;case "reset"->r.injector.reset();case "closed-dialog"->r.currentDialog=null;case "task-id-switched"->r.personMemory.set("$missionId","another-task");case "ui-witness-fails"->r.failWitness=true;case "unknown-seed"->incoming=List.of(offer("a",0),offer("b",23));}
   r.injector.apply(incoming);
   if(mode.equals("same-snapshot")){assertSame(original,r.wrapper("a"));assertTrue(r.accept());assertEquals(1,mission.accepted);}else{assertNotSame(original,r.wrapper("a"));assertNull(r.bar.getWrapperFor("a"));assertTrue(r.accept(),"native missing wrapper path silently returns true");assertEquals(0,mission.accepted);}
  }));return tests;
 }
 static final class QuietTransport implements CoopMessageTransport {
  public CoopConnectionRole role(){return CoopConnectionRole.GUEST;}public boolean isConnected(){return true;}public boolean isPeerConnected(String id){return true;}public int peerCapacity(){return 3;}public long nextSeq(){return 1;}public void send(CoopMessages.Message m){}public void sendTo(String to,CoopMessages.Message m){}public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){return true;}public boolean sendDatagramToPeerIfConnected(String to,String p){throw new AssertionError("bar offers are TCP only");}public void setOutboundDiscardListener(CoopOutboundDiscardListener l){}
 }
 @Test void actualReplicatorStillAppliesChangedPoolWhileGuestTaskIsNativelyPaused()throws Exception {
  var r=new Rig();var session=TestSessions.activeGuestSession();var rep=new CoopCampaignReplicator(new QuietTransport(),session,()->1000L);
  rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),1,1000,"coop:bar-pool",CoopMissionBoardSync.encodePool(List.of(offer("a",11),offer("b",22))),0).withSenderId(session.remotePlayerId()));
  var original=r.display();var mission=(Mission)original.getMission();assertTrue(CoopBarReturnMemory297Test.paused());
  rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),2,1001,"coop:bar-pool",CoopMissionBoardSync.encodePool(List.of(offer("b",23),offer("a",11))),0).withSenderId(session.remotePlayerId()));
  assertTrue(CoopBarReturnMemory297Test.paused());var actual=r.wrapper("a");var lookup=r.bar.getWrapperFor("a");assertTrue(r.accept());assertAll(()->assertSame(original,actual),()->assertSame(original,lookup),()->assertEquals(1,mission.accepted));
 }
 @Test void realRemoteClaimWinsEvenIfAnOlderUnclaimedSnapshotIsReplayed()throws Exception {
  var r=new Rig();var session=TestSessions.activeGuestSession();var rep=new CoopCampaignReplicator(new QuietTransport(),session,()->1000L);
  var entries=List.of(offer("a",11),offer("b",22));rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),1,1000,"coop:bar-pool",CoopMissionBoardSync.encodePool(entries),0).withSenderId(session.remotePlayerId()));var original=r.display();var mission=(Mission)original.getMission();
  r.options.add("a_confirmPurchase");
  rep.handle(CoopMessages.missionClaimAccept(session.sessionId(),2,1001,"a",session.remotePlayerId(),7).withSenderId(session.remotePlayerId()));assertNull(r.wrapper("a"));
  assertReturnedToBar(r,mission);
  rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),3,1002,"coop:bar-pool",CoopMissionBoardSync.encodePool(List.of(offer("a",11),offer("b",23))),0).withSenderId(session.remotePlayerId()));assertNull(r.wrapper("a"));assertNull(r.bar.getWrapperFor("a"));assertTrue(r.accept());assertEquals(0,mission.accepted);assertEquals(session.remotePlayerId(),rep.missionBoard().claimHolder("a"));
 }
 @Test void remoteClaimWithdrawsItsVisibleOptionBeforeOpeningTheTask() throws Exception {
  var r=new Rig();var session=TestSessions.activeGuestSession();
  var rep=new CoopCampaignReplicator(new QuietTransport(),session,()->1000L);
  var entries=List.of(offer("hijack",41),offer("cheapCom",42));
  rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),1,1000,"coop:bar-pool",
      CoopMissionBoardSync.encodePool(entries),0).withSenderId(session.remotePlayerId()));
  r.publish("hijack");var other=r.publish("cheapCom");r.plugin=r.bar;
  r.options.addAll(List.of("hijack_startBar","cheapCom_startBar","barLeave"));
  rep.handle(CoopMessages.missionClaimAccept(session.sessionId(),2,1001,"hijack",session.remotePlayerId(),7)
      .withSenderId(session.remotePlayerId()));
  assertFalse(r.options.contains("hijack_startBar"));
  assertTrue(r.options.containsAll(List.of("cheapCom_startBar","barLeave")));
  assertSame(other,r.bar.getWrapperFor("cheapCom_startBar"));
 }
 @TestFactory List<DynamicTest> activeTaskTracksHostOfferChangesWithoutLeavingStaleActions() {
  var tests=new ArrayList<DynamicTest>();
  for(String mode:List.of("first-active","changed-seed","removed","same-offer-new-market-pin")){
   tests.add(DynamicTest.dynamicTest(mode,()->{
    var r=new Rig();
    if(mode.equals("first-active")){
     var local=new HubMissionBarEventWrapper("a");
     assertTrue(CoopBarSync.writeEventSeed(local,11));PortsideBarData.getInstance().addEvent(local);
    }else r.injector.apply(List.of(CoopMissionBoardSync.Entry.barOffer("a","HubMissionBarEventWrapper",11,"",30)));
    var original=r.display();var mission=(Mission)original.getMission();
    r.options.add("a_confirmPurchase");
    var incoming=switch(mode){
     case "changed-seed"->List.of(offer("a",66));
     case "removed"->List.of(offer("b",22));
     default->List.of(offer("a",11));
    };
    r.injector.apply(incoming);
    if(mode.equals("same-offer-new-market-pin")){
     assertSame(original,r.bar.getWrapperFor("a"));assertTrue(r.options.contains("a_confirmPurchase"));
     assertSame(r.giver,r.activePerson);assertTrue(r.accept());assertEquals(1,mission.accepted);
    }else{
     assertReturnedToBar(r,mission);assertNotSame(original,r.wrapper("a"));
    }
   }));
  }
  return tests;
 }
 private static void assertReturnedToBar(Rig r,Mission obsolete){
  assertAll(()->assertSame(r.bar,r.plugin),()->assertEquals(Set.of("barContinue"),r.options),
      ()->assertNull(r.activePerson),()->assertSame(r.entityMemory,r.map.get("local")),
      ()->assertFalse(r.entityMemory.contains("$BarCMD")),()->assertEquals(1,obsolete.aborted),
      ()->assertEquals(0,obsolete.accepted));
 }
 @Test void twoGuestWorldsKeepOnlyTheirOwnNativeMissionAndPerson()throws Exception {
  var a=new Rig();a.initial();var aw=a.display();var b=new Rig();b.initial();var bw=b.display();a.use();a.injector.apply(List.of(offer("a",11),offer("b",23)));assertSame(aw,a.wrapper("a"));b.use();assertSame(bw,b.wrapper("a"));b.injector.apply(List.of(offer("b",24),offer("a",11)));assertSame(bw,b.wrapper("a"));assertNotSame(aw,bw);assertNotSame(aw.getMission(),bw.getMission());
 }

 @TestFactory List<DynamicTest> snapshotWhileBarListVisibleKeepsTheNativeOptionUsable() {
  // These are actual stock opening option IDs from the RC8 cpc/mcb/motr _optionBar rules.
  var tests=new ArrayList<DynamicTest>();
  for(var row:List.of(List.of("cpc","cpc_startBar"),List.of("mcb","mcb_startBar"),
          List.of("motr","motr_textBar1"))) {
   String id=row.get(0),option=row.get(1);
   tests.add(DynamicTest.dynamicTest(id,()->{
    var r=new Rig();var session=TestSessions.activeGuestSession();
    var rep=new CoopCampaignReplicator(new QuietTransport(),session,()->1000L);
    rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),1,1000,"coop:bar-pool",
        CoopMissionBoardSync.encodePool(List.of(offer(id,11),offer("b",22))),0)
        .withSenderId(session.remotePlayerId()));
    var original=r.publish(id);var mission=(Mission)original.getMission();
    r.plugin=r.bar;r.dialog.getOptionPanel().addOption("查看任务",option);
    assertNull(r.activePerson,"task has not yet been selected");
    assertNull(r.personMemory.getString("$missionId"));
    assertSame(original,r.bar.getWrapperFor(option));
    rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),2,1001,"coop:bar-pool",
        CoopMissionBoardSync.encodePool(List.of(offer("b",23),offer(id,11))),0)
        .withSenderId(session.remotePlayerId()));
    var lookup=r.bar.getWrapperFor(option);
    r.bar.optionSelected("查看任务",option);
    assertAll(()->assertSame(r.giver,r.activePerson,"native click must enter the displayed giver's scope"),
        ()->assertSame(original,lookup),()->assertSame(mission,r.wrapper(id).getMission()),
        ()->assertEquals(id,r.personMemory.getString("$missionId")),
        ()->assertEquals(List.of("b",id),r.pool().stream().map(PortsideBarEvent::getBarEventId).toList()));
   }));
  }
  return tests;
 }

 @TestFactory List<DynamicTest> visibleButtonAloneCannotRetainAStaleOrDifferentOffer() {
  var tests=new ArrayList<DynamicTest>();
  for(String mode:List.of("other-option","other-market","closed-dialog","changed-seed","remote-claim","missing")){
   tests.add(DynamicTest.dynamicTest(mode,()->{
    var r=new Rig();r.injector.apply(List.of(offer("cpc",41),offer("b",22)));
    var original=r.publish("cpc");r.plugin=r.bar;
    r.options.add(mode.equals("other-option")?"cpc_pickContactBP":"cpc_startBar");
    var incoming=List.of(offer("b",23),offer("cpc",41));
    switch(mode){
     case "other-market"->r.currentMarket=api(MarketAPI.class,(m,a)->m.equals("getId")?"market":null);
     case "closed-dialog"->r.currentDialog=null;
     case "changed-seed"->incoming=List.of(offer("b",23),offer("cpc",43));
     case "remote-claim"->incoming=List.of(offer("b",23),offer("cpc",41).withAcceptedBy("other"));
     case "missing"->incoming=List.of(offer("b",23));
     default->{}
    }
    r.injector.apply(incoming);
    assertNotSame(original,r.wrapper("cpc"));
    assertNull(r.bar.getWrapperFor("cpc_startBar"));
   }));
  }
  return tests;
 }

 @Test void multipleUnchangedVisibleOffersSurviveInTheHostsSnapshotOrder() throws Exception {
  var r=new Rig();r.injector.apply(List.of(offer("cpc",41),offer("mcb",42),offer("b",22)));
  var cpc=r.publish("cpc");var mcb=r.publish("mcb");r.plugin=r.bar;
  r.options.add("cpc_startBar");r.options.add("mcb_startBar");
  r.injector.apply(List.of(offer("mcb",42),offer("b",23),offer("cpc",41)));
  assertAll(()->assertSame(cpc,r.bar.getWrapperFor("cpc_startBar")),
      ()->assertSame(mcb,r.bar.getWrapperFor("mcb_startBar")),
      ()->assertEquals(List.of("mcb","b","cpc"),r.pool().stream().map(PortsideBarEvent::getBarEventId).toList()));
 }

 @TestFactory List<DynamicTest> firstHostSnapshotReconcilesAnAlreadyOpenNativeBar() {
  var tests=new ArrayList<DynamicTest>();
  for(String mode:List.of("same-seed","unpinned-host","changed-seed","different-market","absent","remote-claim")){
   tests.add(DynamicTest.dynamicTest(mode,()->{
    var r=new Rig();
    var wrapper=new HubMissionBarEventWrapper("hijack");
    assertTrue(CoopBarSync.writeEventSeed(wrapper,41));
    PortsideBarData.getInstance().addEvent(wrapper);
    assertSame(wrapper,r.publish("hijack"));
    var mission=(Mission)wrapper.getMission();
    r.plugin=r.bar;r.options.add("hijack_startBar");r.options.add("barLeave");
    var session=TestSessions.activeGuestSession();
    var rep=new CoopCampaignReplicator(new QuietTransport(),session,()->1000L);
    var entry=switch(mode){
     case "unpinned-host"->CoopMissionBoardSync.Entry.barOffer("hijack","HubMissionBarEventWrapper",41,"",30);
     case "changed-seed"->offer("hijack",42);
     case "different-market"->CoopMissionBoardSync.Entry.barOffer("hijack","HubMissionBarEventWrapper",41,"elsewhere",30);
     case "remote-claim"->offer("hijack",41).withAcceptedBy(session.remotePlayerId());
     default->offer("hijack",41);
    };
    var incoming=mode.equals("absent")?List.of(offer("b",22)):List.of(offer("b",22),entry);
    rep.handle(CoopMessages.missionPoolSnapshot(session.sessionId(),1,1000,"coop:bar-pool",
        CoopMissionBoardSync.encodePool(incoming),0).withSenderId(session.remotePlayerId()));
    assertTrue(r.options.contains("barLeave"));
    assertEquals("b",r.pool().get(0).getBarEventId(),"host snapshot order is preserved");
    if(mode.equals("same-seed")||mode.equals("unpinned-host")){
     assertTrue(r.options.contains("hijack_startBar"));
     assertSame(wrapper,r.bar.getWrapperFor("hijack_startBar"));
     r.bar.optionSelected("查看任务","hijack_startBar");
     assertSame(r.giver,r.activePerson);
     assertTrue(new BarCMD().execute("contactMissionAcceptGenericBar",r.dialog,Misc.tokenize("accept hijack"),r.map));
     assertEquals(1,mission.accepted);assertEquals(0,mission.aborted);
    }else{
     assertFalse(r.options.contains("hijack_startBar"),"stock string buttons cannot remain clickable without their offer");
     assertNotSame(wrapper,r.wrapper("hijack"));
     assertNull(r.activePerson);
     assertEquals(1,mission.aborted);assertEquals(0,mission.accepted);assertNull(wrapper.getMission());
    }
   }));
  }
  return tests;
 }

 @TestFactory List<DynamicTest> everyAuditedOpeningKeepsOnlyItsCompatibleNativeOffer() throws Exception {
  List<String> profiles;
  try(var data=Objects.requireNonNull(getClass().getResourceAsStream("/bar-profiles-116.tsv"))){
   profiles=new String(data.readAllBytes(),StandardCharsets.UTF_8).lines().toList();
  }
  assertEquals(30,profiles.size());
  var tests=new ArrayList<DynamicTest>();
  for(var row:profiles){
   var parts=row.split("\t");
   String source=parts[0],id=parts[1],option=parts[2];
   for(boolean compatible:List.of(true,false)){
    tests.add(DynamicTest.dynamicTest(source+"/"+option+"/compatible="+compatible,()->{
     var r=new Rig();
     var shown=new HubMissionBarEventWrapper(id);
     assertTrue(CoopBarSync.writeEventSeed(shown,41));
     PortsideBarData.getInstance().addEvent(shown);r.publish(id);
     r.plugin=r.bar;r.options.addAll(List.of(option,"barLeave"));
     assertSame(shown,r.bar.getWrapperFor(option));
     r.injector.apply(List.of(offer(id,compatible?41:42)));
     assertTrue(r.options.contains("barLeave"));
     if(compatible){
      assertTrue(r.options.contains(option));assertSame(shown,r.bar.getWrapperFor(option));
      r.bar.optionSelected("查看任务",option);
      assertSame(r.giver,r.activePerson);assertEquals(id,r.personMemory.getString("$missionId"));
      assertSame(r.bar,r.entityMemory.get("$BarCMD"));
     }else{
      assertFalse(r.options.contains(option));
      assertNull(shown.getMission());assertNull(r.bar.getWrapperFor(option));
     }
    }));
   }
  }
  return tests;
 }

 @Test void failingOptionWitnessDuringAppendDoesNotAbortTheRestOfTheSnapshot() throws Exception {
  var r=new Rig();r.injector.apply(List.of(offer("cpc",41),offer("mcb",42),offer("b",22)));
  var cpc=r.publish("cpc");var mcb=r.publish("mcb");r.plugin=r.bar;
  r.options.add("cpc_startBar");r.options.add("mcb_startBar");
  // The first changed offer runs native construction after all old wrappers were removed.
  r.beforeFreshWrapper=()->r.failingOption="cpc_startBar";
  var rebuilt=r.injector.apply(List.of(offer("b",23),offer("cpc",41),offer("mcb",42)));
  assertNotNull(rebuilt);
  assertEquals(3,rebuilt.injected());
  assertNotSame(cpc,r.wrapper("cpc"),"a missing witness does not keep an obsolete native object");
  assertSame(mcb,r.wrapper("mcb"),"one unavailable option is isolated from the other displayed offer");
  assertEquals(List.of("b","cpc","mcb"),r.pool().stream().map(PortsideBarEvent::getBarEventId).toList());
 }
}

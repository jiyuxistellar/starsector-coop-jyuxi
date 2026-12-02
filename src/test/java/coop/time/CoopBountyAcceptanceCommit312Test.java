package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.cb.*;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator.CustomBountyData;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.missions.SurplusShipHull;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.*;
import coop.net.*;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Real native BarCMD->BaseCustomBounty.accept->BaseHubMission.accept; only external engine services
 * and an intentional acceptImpl failure are substituted. No accept override in the audited cases. */
class CoopBountyAcceptanceCommit312Test {
    @TempDir static Path fixture;
    SettingsAPI oldSettings;SectorAPI oldSector;FactoryAPI oldFactory;
    @BeforeAll static void nativeRuntime()throws Exception{CoopBarReturnMemory297Test.nativeRoot=fixture;CoopBarReturnMemory297Test.nativeRuntime();}
    @AfterAll static void closeRuntime()throws Exception{CoopBarReturnMemory297Test.closeNativeRuntime();}
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();oldFactory=Global.getFactory();Global.setSettings(CoopBarDecisionMemory304Test.nativeSettings(false));Global.setFactory(api(FactoryAPI.class,(n,a)->n.equals("createCargo")?emptyCargo():null));}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);coop.ui.CoopSessionIntelFeed.uninstall();}
    static CargoAPI emptyCargo(){return api(CargoAPI.class,(n,a)->n.equals("getStacksCopy")?List.of():null);}

    @TestFactory Collection<DynamicTest> actualNativeAcceptanceCommitForTwoToFourPlayers(){
        var tests=new ArrayList<DynamicTest>();
        for(int players:List.of(2,3,4))for(int seat=0;seat<players;seat++)for(String mode:List.of("success","missing-difficulty","acceptImpl-failure","cargo-failure")){
            int count=players,who=seat;tests.add(DynamicTest.dynamicTest(count+"p seat="+who+" "+mode,()->{
                try(var r=new Rig(count,who,mode)){
                    var bounty=bounty("ucb",r,mode);r.add(bounty);r.baseline();
                    boolean success=mode.equals("success");Throwable failure=r.acceptNative("ucb");
                    if(success){assertNull(failure);assertTrue(r.intel.contains(bounty));assertTrue(r.scripts.contains(bounty));assertNull(bounty.getStartingStage());}
                    else{assertNotNull(failure);assertFalse(r.intel.contains(bounty));assertFalse(r.scripts.contains(bounty));
                        if(mode.equals("missing-difficulty")){assertInstanceOf(NullPointerException.class,failure);assertEquals("Name is null",failure.getMessage());assertTrue(Arrays.stream(failure.getStackTrace()).anyMatch(f->f.getClassName().equals(BaseCustomBounty.class.getName())&&f.getMethodName().equals("accept")&&f.getLineNumber()==377));assertNull(bounty.getCurrentStage());}
                        else{assertInstanceOf(IllegalStateException.class,failure);assertNotNull(bounty.getCurrentStage(),"stage was set before the failure, so stage alone is not a commit");}}
                    assertTrue(PortsideBarData.getInstance().getEvents().isEmpty(),"BarCMD consumed the offer before entering native accept");
                    r.replicator.tickBarAcceptance();r.replicator.tickBarAcceptance();
                    assertEquals(success?1:0,r.claimTraffic());if(success)r.settleGuestClaimIfNeeded();assertEquals(success?r.localId:null,r.replicator.missionBoard().claimHolder("ucb"));
                    assertEquals(success?1:0,r.enrolled.size(),"failed native accept cannot enroll shared mission rewards");
                    if(success){assertSame(bounty,r.enrolled.get(0));assertEquals(1,r.nativeNotifications);}
                    else assertTrue(r.enrolled.isEmpty());
                }
            }));
        }
        return tests;
    }
    @TestFactory Collection<DynamicTest> auditedCoreBountyImplementationsKeepTheirNativeAcceptanceBody(){
        var tests=new ArrayList<DynamicTest>();
        for(String id:List.of("ucb","mcb"))for(boolean success:List.of(false,true))tests.add(DynamicTest.dynamicTest(id+" core native success="+success,()->{
            try(var r=new Rig(2,0,success?"success":"missing-difficulty");var content=new NativeBountyAcceptFixture(id,r.view.local)){
                // Keep this test's real manager/pool/Intel/script view around the fixture's generated content.
                Global.setSector(r.sector);r.add(content.bounty);r.baseline();Throwable failure=r.acceptNative(id);
                if(success){assertNull(failure);assertSame(content.alternatives.get(BaseCustomBounty.DifficultyChoice.NORMAL),content.notifiedData);assertTrue(content.generatorAlternativesReleased());}
                else{assertInstanceOf(NullPointerException.class,failure);assertNull(content.notifiedData);}
                r.replicator.tickBarAcceptance();assertEquals(success?1:0,r.claimTraffic());
                assertEquals(success,r.intel.contains(content.bounty));assertEquals(success,r.scripts.contains(content.bounty));
            }
        }));return tests;
    }
    @Test void intelWithoutExactScriptCannotCommitAndSameClassOtherInstanceCannotProveIt()throws Exception{
        try(var r=new Rig(2,0,"script-failure")){
            var unrelated=new NativeBounty("other",r,"success");r.intel.add(unrelated);r.scripts.add(unrelated);
            var bounty=new NativeBounty("ucb",r,"script-failure");r.add(bounty);r.baseline();assertNotNull(r.acceptNative("ucb"));
            assertTrue(r.intel.contains(bounty));assertFalse(r.scripts.contains(bounty));assertNotNull(bounty.getCurrentStage());
            r.replicator.tickBarAcceptance();assertEquals(0,r.claimTraffic());assertNull(r.replicator.missionBoard().claimHolder("ucb"));
        }
    }
    @Test void unknownHubMissionKeepsItsExistingAcceptanceRule()throws Exception{
        try(var r=new Rig(2,0,"success")){
            var mission=new UnknownMission();mission.setMissionId("unknown");
            r.add(mission);r.baseline();assertNull(r.acceptNative("unknown"));r.replicator.tickBarAcceptance();assertEquals(1,mission.accepted);assertEquals(1,r.claimTraffic());
        }
    }
    @Test void nativeImmediateBaseHubMissionWithoutIntelRemainsClaimable()throws Exception{
        try(var r=new Rig(2,0,"success")){
            var mission=new SurplusShipHull();mission.setMissionId("surplusHull");r.add(mission);r.baseline();
            assertNull(r.acceptNative("surplusHull"));assertNotNull(mission.getCurrentStage());assertFalse(r.intel.contains(mission));assertFalse(r.scripts.contains(mission));
            r.replicator.tickBarAcceptance();assertEquals(1,r.claimTraffic());assertEquals(r.localId,r.replicator.missionBoard().claimHolder("surplusHull"));
        }
    }
    @Test void modReplacingNativeBountyAcceptRetainsItsOwnContract()throws Exception{
        try(var r=new Rig(2,0,"success")){
            var mission=new ReplacedAcceptBounty("mod-bounty",r);r.add(mission);r.baseline();assertNull(r.acceptNative("mod-bounty"));
            assertFalse(r.intel.contains(mission));assertFalse(r.scripts.contains(mission));r.replicator.tickBarAcceptance();assertEquals(1,mission.accepted);assertEquals(1,r.claimTraffic());
        }
    }
    static final class UnknownMission extends HubMissionWithBarEvent {
        int accepted;@Override protected boolean create(MarketAPI market,boolean bar){return true;}
        @Override public void accept(InteractionDialogAPI d,Map<String,MemoryAPI> map){accepted++;}
    }
    static final class Offer extends HubMissionBarEventWrapper {Offer(HubMissionWithBarEvent mission){super(mission.getMissionId());this.mission=mission;}}
    static class NativeBounty extends BaseCustomBounty {
        final Rig rig;final String fault;
        NativeBounty(String id,Rig r,String mode)throws Exception{
            rig=r;fault=mode;missionId=id;isBarEvent=true;interactionMemory=r.view.local;setPersonOverride(r.giver);setStartingStage(Stage.BOUNTY);
            CustomBountyCreator creator=api(CustomBountyCreator.class,(n,a)->{if(n.equals("notifyAccepted")){r.nativeNotifications++;r.trace.add("native-notify");}return null;});
            creatorLow=creatorNormal=creatorHigh=creator;dataLow=data(r);dataNormal=data(r);dataHigh=data(r);
            cargoOnAccept=api(CargoAPI.class,(n,a)->{if(n.equals("sort")&&fault.equals("cargo-failure"))throw new IllegalStateException("fixture cargo failure");return n.equals("getStacksCopy")?List.of():null;});
        }
        static CustomBountyData data(Rig r){var data=new CustomBountyData();data.fleet=r.target;data.baseReward=100;return data;}
    }
    static NativeBounty bounty(String id,Rig r,String mode)throws Exception{return mode.equals("acceptImpl-failure")?new InterruptedBounty(id,r):new NativeBounty(id,r,mode);}
    static final class InterruptedBounty extends NativeBounty {
        InterruptedBounty(String id,Rig r)throws Exception{super(id,r,"acceptImpl-failure");}
        @Override public void acceptImpl(InteractionDialogAPI dialog,Map<String,MemoryAPI> map){throw new IllegalStateException("fixture acceptImpl failure");}
    }
    static final class ReplacedAcceptBounty extends NativeBounty {
        int accepted;ReplacedAcceptBounty(String id,Rig r)throws Exception{super(id,r,"success");}
        @Override public void accept(InteractionDialogAPI d,Map<String,MemoryAPI> map){accepted++;}
    }
    static final class Rig implements AutoCloseable {
        final CoopBarReturnMemory297Test.View view;final CoopCampaignReplicator replicator;final SectorAPI sector;final String localId,mode;
        final coop.session.CoopSessionState hostSession,localSession;final BarEventManager poolManager;List<CoopMissionBoardSync.Entry> offers;
        final Set<IntelInfoPlugin> intel=Collections.newSetFromMap(new IdentityHashMap<>());final List<EveryFrameScript> scripts=new ArrayList<>();final List<HubMission> enrolled=new ArrayList<>();
        final List<String> trace=new ArrayList<>();final PersonAPI giver;final CampaignFleetAPI target;int nativeNotifications;
        Rig(int players,int seat,String mode)throws Exception{
            this.mode=mode;var room=new CoopBarReturnMemory297Test.Room(players);var session=room.players.get(seat);hostSession=room.host;localSession=session;localId=session.localPlayerId();
            view=new CoopBarReturnMemory297Test.View(session,true,true);
            var mem=CoopBarReturnMemory297Test.memory();var faction=api(FactionAPI.class,(n,a)->switch(n){case "isNeutralFaction"->true;case "getId"->"neutral";default->null;});
            var market=api(MarketAPI.class,(n,a)->switch(n){case "getId"->"market-a";case "getFaction"->faction;default->null;});
            giver=api(PersonAPI.class,(n,a)->switch(n){case "getMarket"->market;case "getFaction"->faction;case "getMemoryWithoutUpdate","getMemory"->mem;default->null;});
            target=api(CampaignFleetAPI.class,(n,a)->switch(n){case "getCommander"->giver;case "getFaction"->faction;case "getMemoryWithoutUpdate","getMemory"->mem;case "getCargo"->emptyCargo();default->null;});
            var manager=api(IntelManagerAPI.class,(n,a)->switch(n){
                case "addIntel"->{intel.add((IntelInfoPlugin)a[0]);trace.add("intel-add");yield null;}
                case "hasIntel"->intel.contains(a[0]);case "getIntel"->new ArrayList<>(intel);default->null;});
            sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},(p,m,a)->switch(m.getName()){
                case "getIntelManager"->manager;case "getScripts"->scripts;case "getTransientScripts"->List.of();case "getPlayerFleet"->target;
                case "hasScript"->scripts.stream().anyMatch(o->((Class<?>)a[0]).isInstance(o));
                case "addScript"->{if(mode.equals("script-failure")&&a[0] instanceof NativeBounty)throw new IllegalStateException("fixture script failure");scripts.add((EveryFrameScript)a[0]);trace.add("script-add");yield null;}
                default->{try{yield m.invoke(view.sector,a);}catch(InvocationTargetException ex){throw ex.getCause();}}
            });Global.setSector(sector);new PortsideBarData();poolManager=new BarEventManager();
            replicator=new CoopCampaignReplicator(view.net,session,()->1000L);replicator.setAcceptedMissionObserver(enrolled::add);
        }
        @SuppressWarnings("unchecked") void add(HubMissionWithBarEvent mission)throws Exception{
            var event=new Offer(mission);PortsideBarData.getInstance().getEvents().add(event);
            if(localSession.role()==CoopConnectionRole.HOST){
                // Prepared native generator state: the host owns the original offer; guests have injected offers.
                var field=BarEventManager.class.getDeclaredField("barEventCreators");field.setAccessible(true);
                var creator=api(BarEventManager.GenericBarEventCreator.class,(n,a)->n.equals("createBarEvent")?event:null);
                ((Map<com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent,BarEventManager.GenericBarEventCreator>)field.get(poolManager)).put(event,creator);
                poolManager.getActive().add(event,30f);assertSame(creator,poolManager.getCreatorFor(event));
            }
        }
        void baseline(){var entries=new ArrayList<CoopMissionBoardSync.Entry>();for(var event:PortsideBarData.getInstance().getEvents())entries.add(new CoopMissionBoardSync.Entry("market-a",CoopMissionBoardSync.SourceType.BAR,event.getBarEventId(),"offer","","","",1L,1L,"HubMissionBarEventWrapper"));
            offers=List.copyOf(entries);replicator.missionBoard().applySnapshot(entries);replicator.tickBarAcceptance();view.net.sent.clear();}
        void settleGuestClaimIfNeeded(){
            if(localSession.role()!=CoopConnectionRole.GUEST)return;
            var hostNet=new coop.testing.RecordingNetService(CoopConnectionRole.HOST);var hostRep=new CoopCampaignReplicator(hostNet,hostSession,()->1000L);
            hostRep.missionBoard().applySnapshot(offers);hostRep.handle(view.net.sent.get(0).withSenderId(localId));
            var accepted=hostNet.sent.stream().filter(m->m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT).findFirst().orElseThrow();
            replicator.handle(accepted.withSenderId(hostSession.localPlayerId()));
        }
        Throwable acceptNative(String id){view.local.set("$missionId",id);if(!mode.equals("missing-difficulty"))view.local.set("$"+id+"_difficulty","NORMAL");
            try{assertTrue(new BarCMD().execute("contactMissionAcceptGenericBar",view.dialog,Misc.tokenize("accept $missionId"),view.map));return null;}catch(Throwable t){return t;}}
        long claimTraffic(){return view.net.sent.stream().filter(m->m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT||m.type()==CoopMessages.Type.MISSION_CLAIM_REQUEST).count();}
        public void close(){replicator.dispose(sector);view.close();}
    }
}

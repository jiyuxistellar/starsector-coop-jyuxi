package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import coop.session.*;
import coop.testing.*;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Stream;
import org.json.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite actual-110/candidate entry replay. Full ordered business wire/native traces are captured.
 * Model fixtures establish explicit phases, leases and native encounters before the observed call;
 * they do not simulate graphical clients or claim real multiplayer/game acceptance.
 */
class CoopGuestEntryEquivalence311Test {
    @BeforeAll static void initializeEngineConstants() throws Exception {
        var old=Global.getSettings();
        try {Global.setSettings(ApiProxies.whiteSettings());Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl");}
        finally {Global.setSettings(old);}
    }
    @org.junit.jupiter.api.Test void soloManualChoiceWithoutNegotiationMustNotIssueFreshInvite() throws Exception {
        try(var r=new Rig(false,2)){
            var owner=r.session.localPlayerId();
            var round=CoopBattleIdentity.createId(r.session.sessionId(),owner,103);
            var scope=new CoopGuestForce.Scope(r.session.sessionId(),round,owner,r.session.peerSessionId(),"npc","original");
            set(r.bridge,"soloOrigin",scope);set(r.bridge,"soloBattle",r.battle);
            set(r.bridge,"soloVictory",true);set(r.bridge,"soloUntil",60_000L);
            ((Map<BattleAPI,String>)get(r.bridge,"soloRewardPermits")).put(r.battle,scope.permit());
            r.bridge.onGuestFleetEngageSelected(r.dialog,"pursue",OptionId.PURSUE,"native");
            assertTrue(r.net.sent.isEmpty(), "N04 ordinary invite lost the parent " + r.net.sent);
            assertTrue(r.bridge.shouldBlockStaleGuestEngage(r.dialog,OptionId.PURSUE));
            assertFalse(r.bridge.dispatchPursuit(r.dialog,()->fail("unauthorized native dispatch")));
            assertFalse(r.trace.stream().anyMatch(t->t.startsWith("battle.finish")||t.startsWith("dialog.dismiss")));
            assertEquals(scope,get(r.bridge,"soloOrigin"));
        }
    }
    @TestFactory Stream<DynamicTest> deniedChildDoesNotAbandonSoloParent() {
        return Stream.of("active","expired","preparation","wrong-sequence","other-dialog").map(mode->
            DynamicTest.dynamicTest("cn04-"+mode,()->{
                try(var r=new Rig(false,2)){
                    var sender=r.session.remotePlayerId();
                    var ui=r.nativeApi("original-ui",CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?r.dialog:null);
                    Global.setSector(r.nativeApi("scope-sector",SectorAPI.class,(m,a)->switch(m){
                        case "getCampaignUI"->ui;case "getPersistentData"->r.data;case "getPlayerFleet"->r.player;default->null;
                    }));
                    var owner=r.session.localPlayerId();
                    var round=CoopBattleIdentity.createId(r.session.sessionId(),owner,103);
                    var scope=new CoopGuestForce.Scope(r.session.sessionId(),round,owner,r.session.peerSessionId(),"npc","original");
                    boolean stock=!mode.equals("preparation");
                    var original=mode.equals("other-dialog")?r.nativeApi("other",BattleAPI.class,(m,a)->null):r.battle;
                    if(stock){
                        set(r.bridge,"soloOrigin",scope);set(r.bridge,"soloBattle",original);
                        set(r.bridge,"soloVictory",true);set(r.bridge,"soloUntil",mode.equals("expired")?900L:60_000L);
                        ((Map<BattleAPI,String>)get(r.bridge,"soloRewardPermits")).put(original,scope.permit());
                    }
                    set(r.bridge,"requestedGuestFleetId","npc");set(r.bridge,"requestedGuestInviteSeq",7L);
                    var message=CoopMessages.battleInvite(r.session.sessionId(),100,1000,true,"npc",mode.equals("wrong-sequence")?6L:7L).withSenderId(sender);
                    r.clear();
                    r.bridge.handle(message);r.bridge.handle(message);
                    assertEquals(mode.equals("wrong-sequence")?"npc":"",get(r.bridge,"requestedGuestFleetId"));
                    boolean dismiss=!stock || mode.equals("other-dialog");
                    assertEquals(dismiss?1:0,r.trace.stream().filter(s->s.startsWith("dialog.dismiss")).count(),r.trace.toString());
                    if(!dismiss){
                        assertFalse(r.trace.stream().anyMatch(s->s.startsWith("battle.finish")||s.startsWith("battle.leave")));
                        assertSame(original,get(r.bridge,"soloBattle"));
                        assertEquals("original",((Map<?,?>)get(r.bridge,"soloRewardPermits")).get(original));
                        assertTrue(r.net.sent.isEmpty());
                    }
                }
            }));
    }
    @TestFactory Stream<DynamicTest> unresolvedPaidSoloTargetSurvivesLossOfAllLiveNegotiationState() {
        return Stream.of("paid","entered","settled","unreserved","corrupt","race").map(mode->
            DynamicTest.dynamicTest("cold-"+mode,()->{
                try(var r=new Rig(true,2)){
                    var owner=r.peers.get(0);
                    var other=r.peers.get(1);
                    var sid=r.session.sessionId();
                    String parent=CoopBattleIdentity.createId(sid,owner,81), child=CoopBattleIdentity.createId(sid,owner,82);
                    var scope=new CoopGuestForce.Scope(sid,parent,owner,"old-lease","npc","original");
                    String op=UUID.randomUUID().toString();
                    var stored=new TreeMap<String,Object>();
                    var request=CoopMessages.battleInvite(sid,100,900,false,"npc",91).withSenderId(other);
                    if(mode.equals("race")){
                        r.bridge.handle(request);assertEquals("npc",get(r.bridge,"requestedHostFleetId"));
                    }
                    assertTrue(CoopGuestForce.record(stored,scope,op,false,
                        new coop.save.CoopGuestFleetImage.ForceImage("r1","r0",20,"same","before"),1));
                    assertTrue(CoopGuestForce.record(stored,scope,op,true,
                        new coop.save.CoopGuestFleetImage.ForceImage("r2","r1",19,"same","after"),2));
                    if(!mode.equals("unreserved"))assertTrue(CoopGuestForce.reserveSolo(stored,scope,op,child));
                    if(mode.equals("entered")||mode.equals("settled"))assertTrue(CoopGuestForce.enterSolo(stored,scope,op,child));
                    if(mode.equals("settled"))CoopGuestForce.closeSolo(stored,parent,child);
                    String wire=coop.compat.CoopNexCommandLedger.json(stored);
                    r.data.putAll(CoopJson.parseObject(wire));
                    if(mode.equals("corrupt")){
                        var rows=(Map<String,String>)r.data.get("coop.career.guestForceReceipts.v1");
                        rows.put(parent,rows.get(parent).replace("before","corrupted"));
                    }
                    boolean block=!Set.of("settled","unreserved").contains(mode);
                    r.clear();
                    if(mode.equals("race")){
                        var original=get(r.bridge,"queuedRequest");
                        var valid=r.bridge.getClass().getDeclaredMethod("currentRequest",original.getClass());
                        valid.setAccessible(true);assertEquals(false,valid.invoke(r.bridge,original));
                    } else {
                        r.bridge.handle(request);
                        assertEquals(block?"":"npc",get(r.bridge,"requestedHostFleetId"));
                        if(block)assertTrue(r.net.sent.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_INVITE_DECLINE));
                    }
                    assertEquals(block,r.bridge.holdsBattleEncounterTargetId("npc"));
                    assertEquals(block,r.bridge.holdsEncounterTarget(r.target));
                    assertFalse(r.bridge.holdsBattleEncounterTargetId("nearby"));
                    var stale=CoopBattleIdentity.createId(sid,other,400);
                    r.bridge.handle(CoopMessages.battleBegin(sid,119,990,stale,other,"Corvus","enemy","npc",
                            CoopMessages.BattleKind.PLAYER,"unrelated").withSenderId(other));
                    assertEquals(!block,r.bridge.isRemotePlayerInCombat(other),"a standalone BEGIN must not take a protected target");
                    if(block){
                        r.bridge.handle(CoopMessages.battleBegin(sid,120,991,child,owner,"Corvus","enemy","npc",
                                CoopMessages.BattleKind.PLAYER,"original").withSenderId(owner));
                        assertFalse(r.bridge.isRemotePlayerInCombat(owner),"a receipt is not live permission after reload");
                        var distinct=CoopBattleIdentity.createId(sid,other,401);
                        r.bridge.handle(CoopMessages.battleBegin(sid,121,992,distinct,other,"Corvus","enemy","nearby",
                                CoopMessages.BattleKind.PLAYER).withSenderId(other));
                        assertTrue(r.bridge.isRemotePlayerInCombat(other));
                    }
                    if(!mode.equals("corrupt"))assertEquals("19",CoopGuestForce.read(r.data,parent).get("remaining"));
                }
            }));
    }
    @TestFactory Stream<DynamicTest> explicitGuestEngage() {
        var tests=new ArrayList<DynamicTest>();
        for(int guests=1;guests<=3;guests++) for(String mode:List.of("fresh","duplicate","offered-consent","offered-no-consent","accepted","starting","active","wrong-target","disconnected","drop-second-poll","wrong-option","null-dialog","target-throws","native-retarget")) {
            final int n=guests;
            tests.add(DynamicTest.dynamicTest("guest-"+n+"-"+mode,()->guest(n,mode)));
        }
        return tests.stream();
    }
    @TestFactory Stream<DynamicTest> invitationReceive() {
        var tests=new ArrayList<DynamicTest>();
        for(int guests=1;guests<=3;guests++) for(String mode:List.of("fresh","duplicate","busy","foreign-player","foreign-session","unready","malformed","blank-fleet","negative-request","decline-current","decline-initial","decline-shared","decline-accepted","decline-wrong-seq")) {
            final int n=guests;
            tests.add(DynamicTest.dynamicTest("invite-host-"+n+"-"+mode,()->invite(n,true,mode)));
        }
        for(int guests=1;guests<=3;guests++) for(String mode:List.of("allow-solo","deny-solo","wrong-seq","wrong-fleet","foreign-player","request-on-guest")) {
            final int n=guests;
            tests.add(DynamicTest.dynamicTest("invite-guest-"+n+"-"+mode,()->invite(n,false,mode)));
        }
        return tests.stream();
    }
    @TestFactory Stream<DynamicTest> initialBattlePublication() {
        var tests=new ArrayList<DynamicTest>();
        for(int guests=1;guests<=3;guests++) for(boolean host:List.of(false,true)) for(String mode:List.of("fresh","null-ids","empty-ids","null-kind","reuse-offered","reuse-active","mismatch","notify-abort","notify-disconnect","send-throws")) {
            final int n=guests;
            tests.add(DynamicTest.dynamicTest("begin-"+host+"-"+n+"-"+mode,()->begin(n,host,mode)));
        }
        return tests.stream();
    }
    @TestFactory Stream<DynamicTest> delegatedPursuitSelection() {
        var tests=new ArrayList<DynamicTest>();
        for(int guests=1;guests<=3;guests++) for(String mode:List.of("known","empty-side","unknown","station","second-data-throws")) {
            final int n=guests;
            tests.add(DynamicTest.dynamicTest("pursuit-"+n+"-"+mode,()->pursuit(n,mode)));
        }
        return tests.stream();
    }

    private static void guest(int guests,String mode) throws Exception {
        try(var r=new Rig(false,guests)) {
            if(!Set.of("fresh","duplicate","disconnected","drop-second-poll","wrong-option","null-dialog","target-throws","native-retarget").contains(mode)) {
                var phase=mode.equals("accepted")?CoopBattleTransition.Phase.ACCEPTED:mode.equals("starting")?CoopBattleTransition.Phase.STARTING:mode.equals("active")?CoopBattleTransition.Phase.ACTIVE:CoopBattleTransition.Phase.OFFERED;
                r.model(phase);
                if(!mode.equals("offered-no-consent"))set(r.bridge,"consentGrantedTransitionId",r.transition.transitionId());
                if(mode.equals("wrong-target"))((List<String>)get(r.bridge,"sharedTransitionNpcFleetIds")).clear();
            }
            if(mode.equals("duplicate")){set(r.bridge,"requestedGuestFleetId","npc");set(r.bridge,"requestedGuestInviteAt",1000L);}
            if(mode.equals("disconnected"))r.net.connected=false;
            if(mode.equals("drop-second-poll"))r.net.disconnectAt=2;
            if(mode.equals("target-throws"))r.targetThrows=true;
            if(mode.equals("native-retarget"))r.retarget=true;
            r.clear();Throwable failure=null;boolean result=false;
            try {result=r.bridge.onGuestFleetEngageSelected(mode.equals("null-dialog")?null:r.dialog,"engage",mode.equals("wrong-option")?OptionId.LEAVE:OptionId.ENGAGE,"native-311");}
            catch(RuntimeException ex){failure=ex;}
            if(mode.equals("fresh")){assertTrue(result);assertEquals(1,r.net.sent.size());assertEquals(CoopMessages.Type.BATTLE_INVITE_REQUEST,r.net.sent.get(0).type());}
            if(mode.equals("offered-consent")){assertTrue(result);assertEquals(CoopBattleTransition.Phase.ACCEPTED,r.transition.phase());assertTrue(r.net.sent.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION));}
            if(Set.of("offered-no-consent","wrong-target","disconnected","drop-second-poll","wrong-option","null-dialog").contains(mode))assertFalse(result);
            if(Set.of("accepted","starting").contains(mode)){assertTrue(result);assertTrue(r.net.sent.isEmpty());}
            if(mode.equals("duplicate")){assertTrue(result);assertTrue(r.net.sent.isEmpty());}
            emit("guest/"+guests+"/"+mode,r.observe(result,failure));
        }
    }

    private static void invite(int guests,boolean host,String mode) throws Exception {
        try(var r=new Rig(host,guests)) {
            String sender=host?r.peers.get(guests-1):r.session.remotePlayerId();String fleet="npc";long request=7;
            boolean decline=mode.startsWith("decline")||!host&&!mode.equals("request-on-guest");
            if(host) {
                if(!mode.equals("fresh")) {set(r.bridge,"requestedHostInvitePlayerId",sender);set(r.bridge,"requestedHostInviteSeq",7L);set(r.bridge,"requestedHostFleetId",mode.equals("busy")?"old-npc":"npc");}
                if(mode.equals("busy"))set(r.bridge,"localBattleActive",true);
                if(mode.equals("unready"))r.session.peerRegistry().markReconnecting(sender);
                if(mode.startsWith("decline-")) {
                    String actual=Set.of("decline-initial","decline-shared","decline-accepted").contains(mode)?"old-npc":"npc";
                    set(r.bridge,"requestedHostFleetId","");
                    r.bridge.handle(CoopMessages.battleInvite(r.session.sessionId(),99,1000,false,actual,7L).withSenderId(sender));
                    assertEquals(actual,get(r.bridge,"requestedHostFleetId"));assertNotNull(get(r.bridge,"queuedRequest"));
                    if(mode.equals("decline-initial")){set(r.bridge,"pendingEncounterInitiator",sender);set(r.bridge,"initialInitiatorTarget","npc");}
                    if(mode.equals("decline-shared")){set(r.bridge,"sharedEncounterInitiator",sender);set(r.bridge,"pendingPreEngageTargetId","npc");}
                    if(mode.equals("decline-accepted")){set(r.bridge,"acceptedHostEntryOwner",sender);set(r.bridge,"acceptedHostEntryTarget","npc");}
                    if(mode.equals("decline-wrong-seq"))request=99;
                }
            } else {set(r.bridge,"requestedGuestFleetId","npc");set(r.bridge,"requestedGuestInviteSeq",7L);}
            if(mode.equals("foreign-player"))sender="foreign";
            if(mode.equals("blank-fleet"))fleet=" ";
            if(mode.equals("wrong-fleet"))fleet="other";
            if(mode.equals("negative-request"))request=-1;
            if(mode.equals("wrong-seq"))request=99;
            var message=CoopMessages.battleInvite(mode.equals("foreign-session")?"foreign-session":r.session.sessionId(),100,1000,decline,fleet,request,mode.equals("allow-solo"),"permit-fixed").withSenderId(sender);
            if(mode.equals("malformed"))message=new CoopMessages.Message(CoopMessages.Type.BATTLE_INVITE_REQUEST,r.session.sessionId(),100,1000,"{broken",sender);
            r.clear();invoke(r.bridge,"handleBattleInvite",new Class<?>[]{CoopMessages.Message.class},message);
            if(host&&mode.equals("fresh"))assertEquals("npc",get(r.bridge,"requestedHostFleetId"));
            if(host&&mode.equals("duplicate"))assertTrue(r.net.sent.isEmpty());
            if(host&&mode.equals("busy"))assertEquals(CoopMessages.Type.BATTLE_INVITE_DECLINE,r.net.sent.get(0).type());
            if(host&&mode.equals("decline-current"))assertEquals("",get(r.bridge,"requestedHostFleetId"));
            if(host&&mode.equals("decline-wrong-seq"))assertEquals("npc",get(r.bridge,"requestedHostFleetId"));
            if(host&&Set.of("decline-initial","decline-shared","decline-accepted").contains(mode)){
                assertEquals("old-npc",get(r.bridge,"requestedHostFleetId"),"a different target with the same number cannot cancel the live request");
                r.bridge.handle(CoopMessages.battleInvite(r.session.sessionId(),101,1001,true,"old-npc",7L).withSenderId(sender));
                assertEquals("",get(r.bridge,"requestedHostFleetId"));
            }
            if(!host&&mode.equals("allow-solo")){assertEquals("npc",get(r.bridge,"permittedGuestSoloFleetId"));assertEquals("permit-fixed",get(r.bridge,"permittedGuestSoloPermit"));}
            if(!host&&mode.equals("deny-solo")){assertEquals("",get(r.bridge,"permittedGuestSoloFleetId"));assertEquals("",get(r.bridge,"permittedGuestSoloPermit"));}
            emit("invite/"+host+"/"+guests+"/"+mode,r.observe(true,null));
        }
    }

    private static void begin(int guests,boolean host,String mode) throws Exception {
        try(var r=new Rig(host,guests)) {
            if(mode.startsWith("reuse")||mode.equals("mismatch")||mode.equals("notify-abort")) {
                r.model(mode.equals("reuse-offered")?CoopBattleTransition.Phase.OFFERED:CoopBattleTransition.Phase.ACTIVE);
                set(r.bridge,"pendingPreEngageBattleId",r.transition.battleId());set(r.bridge,"pendingPreEngageTargetId",mode.equals("mismatch")?"other":"npc");
            }
            final String selectedMode=mode;
            r.bridge.setBattleFleetSink(new CoopBattleBridge.BattleFleetListener(){
                public void onLocalBattleBegun(List<String> ids){r.trace.add("native-begun:"+ids);r.notified++;if(selectedMode.equals("notify-abort")&&r.transition!=null)r.transition.apply(CoopBattleTransition.Action.ABORT,r.transition.authorityPlayerId(),"callback",1001);if(selectedMode.equals("notify-disconnect"))r.net.connected=false;}
                public void onBattleConcluded(List<String> ids,boolean local){r.trace.add("native-concluded:"+ids+":"+local);}
            });
            if(mode.equals("send-throws"))r.net.failSend=true;
            List<String> ids=mode.equals("null-ids")?null:mode.equals("empty-ids")?List.of():List.of("npc");
            r.clear();Throwable failure=null;
            try {invoke(r.bridge,"beginLocalBattle",new Class<?>[]{CombatEngineAPI.class,CoopMessages.BattleKind.class,String.class,List.class},r.engine,mode.equals("null-kind")?null:CoopMessages.BattleKind.ENGAGE_GUEST,"Enemy",ids);}
            catch(RuntimeException ex){failure=ex;}
            assertEquals(true,get(r.bridge,"localBattleActive"));assertFalse(((String)get(r.bridge,"localBattleId")).isBlank());
            assertTrue(r.net.sent.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_BEGIN));
            assertEquals(mode.equals("send-throws")?0:1,r.notified);
            if(mode.equals("send-throws"))assertInstanceOf(IllegalStateException.class,failure);
            emit("begin/"+host+"/"+guests+"/"+mode,r.observe(true,failure));
        }
    }

    private static void pursuit(int guests,String mode) throws Exception {
        try(var r=new Rig(false,guests)) {
            var co=new CoopDelegatedBattleCoordinator(r.net,r.session,()->1000L,new CoopDelegatedBattleCoordinator.Hooks(){
                public boolean busy(){return false;}public String authorize(String t,String p,Set<String> players,String b){return "permit";}public void solo(String t,String p,long q){}public void activate(CoopDelegatedBattleCoordinator.Binding b){}public void control(CoopMessages.Message m){}public void settled(String p){}public void fault(String x){}
            });
            var players=new LinkedHashSet<String>();players.add(r.session.localPlayerId());for(int i=2;i<=guests;i++)players.add("support-"+i);
            var leases=new LinkedHashMap<String,String>();players.forEach(id->leases.put(id,"lease-"+id));
            set(co,"local",new CoopDelegatedBattleCoordinator.Binding("delegated-fixed",r.session.localPlayerId(),players,leases,"station","Enemy","Corvus","permit"));
            set(r.bridge,"delegated",co);
            var entry=(CoopBattleEntryState<InteractionDialogAPI,?>)get(r.bridge,"battleEntryState");
            entry.stageOffer("delegated-fixed","station",null,1000);
            ((Deque<BattleAPI>)get(r.bridge,"sharedCampaignBattles")).add(r.battle);
            ((List<String>)get(r.bridge,"sharedTransitionNpcFleetIds")).addAll(List.of("station","guard"));
            r.enemies.clear();if(!mode.equals("empty-side")) {
                r.enemies.add(null);r.enemies.add(r.enemy("empty",0,false,false));r.enemies.add(r.enemy("station-only",1,true,false));
                r.enemies.add(r.enemy(mode.equals("known")||mode.equals("second-data-throws")?"guard":"unknown",1,mode.equals("station"),mode.equals("second-data-throws")));
            }
            r.clear();boolean result=false;Throwable failure=null;
            try {result=r.bridge.onGuestFleetEngageSelected(r.dialog,"pursue",OptionId.PURSUE,"native-311");}catch(RuntimeException ex){failure=ex;}
            if(!mode.equals("second-data-throws")){assertTrue(result);assertTrue(co.pursuitPending());assertSame(r.dialog,get(r.bridge,"pendingPreEngageDialog"));assertEquals(mode.equals("known")?"guard":"station",CoopMessages.payload(r.net.sent.get(0)).requiredString("target"));}
            else {assertFalse(result);assertInstanceOf(IllegalStateException.class,failure);assertEquals(2,r.trace.stream().filter(t->t.equals("guard.getFleetData[]")).count());}
            emit("pursuit/"+guests+"/"+mode,r.observe(result,failure));
        }
    }

    private static final class Net extends RecordingNetService {
        final List<String> trace;int polls,disconnectAt;boolean failSend;
        Net(CoopConnectionRole role,int guests,List<String> trace){super(role,guests);this.trace=trace;}
        @Override public boolean isConnected(){polls++;if(disconnectAt==polls)connected=false;trace.add("connected:"+connected);return connected;}
        @Override public boolean isPeerConnected(String player){boolean yes=super.isPeerConnected(player);trace.add("peer:"+player+":"+yes);return yes;}
        @Override public long nextSeq(){long n=super.nextSeq();trace.add("sequence:"+n);return n;}
        @Override public void send(CoopMessages.Message m){trace.add("send:"+message(m));super.send(m);if(failSend)throw new IllegalStateException("send-failed");}
        @Override public boolean sendToPeerIfConnected(String player,CoopMessages.Message m){trace.add("route:"+player);return super.sendToPeerIfConnected(player,m);}
        @Override public void flushOutbound(){trace.add("flush");super.flushOutbound();}
    }

    private static final class Rig implements AutoCloseable {
        final SettingsAPI oldSettings=Global.getSettings();final SectorAPI oldSector=Global.getSector();final CombatEngineAPI oldEngine=Global.getCombatEngine();
        final List<String> trace=new ArrayList<>();final Map<String,Object> data=new LinkedHashMap<>();final List<String> peers=new ArrayList<>();final List<CampaignFleetAPI> enemies=new ArrayList<>();
        final CoopSessionState session;final Net net;final CoopSharedPauseCoordinator pause=new CoopSharedPauseCoordinator();final CoopBattleBridge bridge;
        final BattleAPI battle;final InteractionDialogAPI dialog;final SectorAPI sector;final CombatEngineAPI engine;final CampaignFleetAPI player,target;
        CoopBattleTransition transition;boolean targetThrows,retarget;String targetId="npc";int targetReads,notified;
        Rig(boolean host,int guests)throws Exception {
            Global.setSector(null);Global.setCombatEngine(null);Global.setSettings(ApiProxies.whiteSettings());
            session=host?TestSessions.activeHostSession():TestSessions.activeGuestSession();
            peers.add(session.remotePlayerId());
            if(host)for(int i=2;i<=guests;i++){String id="guest-"+i;peers.add(id);session.hostAcceptGuest(new CoopPlayerInfo(id,"Guest "+i),3);session.hostAcceptHandshakeForPeer(id);session.recordHostSeedLockOfferForPeer(id,TestSessions.SEED,"seed-a","fingerprint-a");assertTrue(session.confirmPeerSeedLock(id));}
            fixedLeases(session);net=new Net(host?CoopConnectionRole.HOST:CoopConnectionRole.GUEST,Math.max(1,guests),trace);net.connectedPeerIds.addAll(peers);
            bridge=new CoopBattleBridge(net,session,()->{trace.add("clock:1000");return 1000L;},pause);
            var fd=nativeApi("player-data",FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():m.equals("getNumMembers")?1:null);
            var location=nativeApi("location",LocationAPI.class,(m,a)->m.equals("getId")?"corvus":m.equals("getName")?"Corvus":null);
            battle=nativeApi("battle",BattleAPI.class,(m,a)->switch(m){case "getNonPlayerSide"->enemies;case "getPlayerSide","getPlayerSideSnapshot"->List.of();case "isInvolved","isPlayerInvolved"->true;default->null;});
            player=nativeApi("player",CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->fd;case "getBattle"->battle;case "getContainingLocation"->location;case "getId"->"player";default->null;});
            var memory=nativeApi("target-memory",MemoryAPI.class,(m,a)->{if(targetThrows)throw new IllegalStateException("target-memory-failed");return m.equals("contains")?"$coopNpcFleetId".equals(a[0]):m.equals("get")?targetId:null;});
            target=nativeApi("target",CampaignFleetAPI.class,(m,a)->switch(m){case "getMemoryWithoutUpdate"->memory;case "getId"->"native-target";case "getName"->"Enemy";case "getBattle"->battle;case "getFleetData"->fd;default->null;});
            var context=nativeApi("encounter-context",FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);
            var plugin=nativeApi("encounter-plugin",InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);
            dialog=nativeApi("dialog",InteractionDialogAPI.class,(m,a)->{if(m.equals("getPlugin"))return plugin;if(m.equals("getInteractionTarget")){targetReads++;if(retarget&&targetReads>1)targetId="retargeted";return target;}return null;});
            var ui=nativeApi("ui",CampaignUIAPI.class,(m,a)->null);
            sector=nativeApi("sector",SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->player;case "getPersistentData"->data;case "getCampaignUI"->ui;default->null;});
            engine=nativeApi("engine",CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.of():null);
            Global.setSector(sector);clear();
        }
        <T>T nativeApi(String label,Class<T> type,NativeCall call){return proxy(label,type,trace,call);}
        CampaignFleetAPI enemy(String id,int count,boolean station,boolean throwSecond) {
            int[] reads={0};var fd=nativeApi(id+"-data",FleetDataAPI.class,(m,a)->m.equals("getNumMembers")?count:null);
            var memory=nativeApi(id+"-memory",MemoryAPI.class,(m,a)->m.equals("contains")?"$coopNpcFleetId".equals(a[0]):m.equals("get")?id:null);
            return nativeApi(id,CampaignFleetAPI.class,(m,a)->{if(m.equals("getFleetData")){if(throwSecond&&++reads[0]==2)throw new IllegalStateException("second-data-failed");return fd;}return switch(m){case "getMemoryWithoutUpdate"->memory;case "getId"->id;case "isStationMode"->station;default->null;};});
        }
        void model(CoopBattleTransition.Phase phase)throws Exception {
            String authority=net.role()==CoopConnectionRole.HOST?session.localPlayerId():session.remotePlayerId();
            var participants=new LinkedHashSet<String>();if(net.role()==CoopConnectionRole.HOST)participants.addAll(peers);else participants.add(session.localPlayerId());
            String id=CoopBattleIdentity.createId(session.sessionId(),authority,77);transition=new CoopBattleTransition(session.sessionId(),"st1."+id,id,authority,participants,1);
            transition.apply(CoopBattleTransition.Action.OFFER,authority,"",1);
            if(phase!=CoopBattleTransition.Phase.OFFERED){for(String p:participants)transition.apply(CoopBattleTransition.Action.ACCEPT,p,"",1);}
            if(phase==CoopBattleTransition.Phase.STARTING||phase==CoopBattleTransition.Phase.ACTIVE){transition.apply(CoopBattleTransition.Action.START,authority,"",1);}
            if(phase==CoopBattleTransition.Phase.ACTIVE){for(String p:participants)transition.apply(CoopBattleTransition.Action.SCENE_READY,p,"",1);transition.apply(CoopBattleTransition.Action.COMMIT,authority,"",1);}
            set(bridge,"sharedBattleTransition",transition);set(bridge,"sharedTransitionLocationName","Corvus");set(bridge,"sharedTransitionEnemySummary","Enemy");
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).clear();((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
        }
        void clear(){trace.clear();net.sent.clear();net.flushed.clear();net.polls=0;}
        String observe(boolean result,Throwable failure)throws Exception {
            var out=new JSONArray().put(result).put(failure==null?JSONObject.NULL:failure.getClass().getName()+":"+failure.getMessage()).put(new JSONArray(trace));
            var state=new JSONArray();for(String name:List.of("requestedGuestFleetId","requestedGuestInviteSeq","requestedGuestInviteAt","requestedHostFleetId","requestedHostInvitePlayerId","requestedHostInviteSeq","requestedHostInviteAt","hostInvitePromptVisible","permittedGuestSoloFleetId","permittedGuestSoloPermit","permittedGuestSoloUntil","sessionWasActive","localBattleActive","localBattleEndSent","sawCombatFrame","localBattleId","localBattleKind","localBattleSharesTransition","localEnemySummary","localBattleLocationName","localBattleBeganAtMillis","localStatusSeq","nextStatusAtMillis","pendingOutcome","pendingPreEngageBattleId","pendingPreEngageTargetId","consentGrantedTransitionId","consentTransitionId","consentDialogVisible","fleetCommandLedgerBattleId"))state.put(new JSONArray().put(name).put(value(get(bridge,name))));
            out.put(state).put(modelState((CoopBattleTransition)get(bridge,"sharedBattleTransition"))).put(pause.eitherInCombat()).put(notified);
            out.put(get(bridge,"pendingPreEngageDialog")==dialog).put(new JSONArray((Collection<?>)get(bridge,"sharedTransitionNpcFleetIds")));
            out.put(new JSONArray((Collection<?>)get(bridge,"localBattleNpcFleetIds"))).put(new JSONArray((Collection<?>)get(bridge,"pendingBanners")));
            var messages=new JSONArray();for(var m:net.sent)messages.put(message(m));out.put(messages);
            return out.toString();
        }
        public void close(){try{bridge.close();}finally{Global.setSector(oldSector);Global.setCombatEngine(oldEngine);Global.setSettings(oldSettings);}}
    }
    private static Object modelState(CoopBattleTransition m) {
        if(m==null)return JSONObject.NULL;
        return new JSONArray().put(m.sessionId()).put(m.transitionId()).put(m.battleId()).put(m.authorityPlayerId())
                .put(new JSONArray(m.participantPlayerIds())).put(new JSONArray(m.acceptedParticipantPlayerIds()))
                .put(new JSONArray(m.committedParticipantPlayerIds())).put(m.phase().name()).put(m.createdAtMillis())
                .put(m.lastProgressAtMillis()).put(m.abortReason()).put(m.outcome()).put(m.acceptedActions().toString());
    }
    @FunctionalInterface private interface NativeCall{Object call(String method,Object[] args);}
    @SuppressWarnings("unchecked") private static <T>T proxy(String label,Class<T> type,List<String> trace,NativeCall call) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "toString"->label;case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->null;};
            Object[] args=a==null?new Object[0]:a;trace.add(label+"."+m.getName()+Arrays.toString(args));Object v=call.call(m.getName(),args);return v!=null?v:ProxyDefaults.defaultValue(m.getReturnType());
        });
    }
    private static Object value(Object x){return x==null?JSONObject.NULL:x instanceof Enum<?> e?e.name():x;}
    private static String message(CoopMessages.Message m){return new JSONArray().put(m.type().name()).put(value(m.sessionId())).put(m.seq()).put(m.sentAtMillis()).put(value(m.senderId())).put(m.payloadJson()).toString();}
    private static void emit(String id,String data){System.out.println("COOP_EQUIVALENCE battle311/"+id+" "+Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)));}
    private static Object get(Object object,String name)throws Exception{return coop.testing.CoopBattleStreamTestFields.get(object, name);}
    private static void set(Object object,String name,Object value)throws Exception{coop.testing.CoopBattleStreamTestFields.set(object, name, value);}
    private static void invoke(Object object,String name,Class<?>[] types,Object...args)throws Exception{Method m=object.getClass().getDeclaredMethod(name,types);m.setAccessible(true);try{m.invoke(object,args);}catch(InvocationTargetException e){if(e.getCause() instanceof Exception x)throw x;throw e;}}
    private static void fixedLeases(CoopSessionState session)throws Exception{var peers=(Map<?,?>)get(session.peerRegistry(),"peers");for(var e:peers.entrySet())set(e.getValue(),"peerSessionId","lease-"+e.getKey());}
}

package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import coop.combat.CoopAcceptedNativeEntry292Test.NativeUI;
import coop.combat.CoopDelegatedBattleCoordinatorTest.Rig;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopAcceptedNativeEntry292Test.nativeField;
import static org.junit.jupiter.api.Assertions.*;

class CoopRemoteCampaignRelease56Test {
    final CoopAcceptedNativeEntry292Test setup=new CoopAcceptedNativeEntry292Test();
    final boolean nex=System.getProperty("coop.test.nexConfig")!=null;
    final SectorAPI previousSector=Global.getSector();
    final CombatEngineAPI previousEngine=Global.getCombatEngine();
    @BeforeEach void install() throws Exception {
        Global.setCombatEngine(null);
        setup.setup();
        if(nex)CoopInvitationLifecycle293Test.call(setup,"installNexVersion",new Class<?>[]{String.class},"0.12.2d");
    }
    @AfterEach void close() {
        setup.restore();
        Global.setSector(previousSector);
        Global.setCombatEngine(previousEngine);
    }
    NativeUI open(Rig room) {
        return new NativeUI(room,room.a,false,null,nex).trackRelease();
    }
    // NativeUI attaches *after* the FID was built. Supply the same origin
    // witness as init for interrupted-cleanup tests, never infer it from sides.
    private void seedOrigin(NativeUI a,boolean ongoing){
        nativeField(a.wrapper,"initTarget",a.enemy);
        nativeField(a.wrapper,"initBattle",a.battle);
        nativeField(a.wrapper,"joinedExisting",ongoing);
    }
    CoopRemoteCampaignRelease capture(NativeUI guest) {
        var receipt=CoopRemoteCampaignRelease.capture(Global.getSector(),guest.dialog);
        assertNotNull(receipt);
        assertTrue(receipt.valid());
        return receipt;
    }
    static void counts(NativeUI ui,int leave,int finish,int dismiss) {
        assertEquals(leave,ui.leaves);
        assertEquals(finish,ui.finishes);
        assertEquals(dismiss,ui.dismissals);
        assertTrue(ui.starts.isEmpty());
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void nativeCleanupPreservesAnOngoingNpcBattle(boolean ongoing) {
        try(var room=new Rig(2);var a=open(room)) {
            nativeField(a.nativeDialog,"ongoingBattle",ongoing);
            var token=capture(a);
            assertTrue(token.release());
            assertNull(a.activeDialog);
            assertNull(a.own.getBattle());
            assertEquals(ongoing?0:1,a.finishes);
            if(ongoing)assertSame(a.battle,a.enemy.getBattle());else assertNull(a.enemy.getBattle());
            assertFalse(token.valid());
            assertTrue(token.release());
            counts(a,1,ongoing?0:1,1);
        }
    }
    @Test void emptyContactCannotAcquireANewBattle() {
        try(var room=new Rig(3);var a=open(room)) {
            var c=(FleetEncounterContext)a.nativeDialog.getContext();
            c.setBattle(null);
            a.attachedPlayer=a.attachedTarget=null;
            var token=capture(a);
            a.attachedPlayer=a.attachedTarget=a.battle;
            c.setBattle(a.battle);
            assertFalse(token.valid());assertFalse(token.release());
            counts(a,0,0,0);
            a.attachedPlayer=a.attachedTarget=null;
            c.setBattle(null);
            assertTrue(token.release());assertTrue(token.release());
            counts(a,0,0,1);
        }
    }
    @Test void noMutationAcrossDifferentSectorContactOwnerBattleOrNativeDispatch() {
        try(var room=new Rig(3);var b=new NativeUI(room,room.b).trackRelease();var a=open(room)) {
            var sector=Global.getSector();
            var x=capture(a);
            b.show();
            assertFalse(x.release());counts(b,0,0,0);
            Global.setSector(sector);
            a.activeDialog=b.dialog;assertFalse(x.release());a.activeDialog=a.dialog;
            a.target.set(b.enemy);assertFalse(x.release());a.target.set(a.enemy);
            a.plugin.set(b.wrapper);assertFalse(x.release());a.plugin.set(a.wrapper);
            a.attachedPlayer=b.battle;assertFalse(x.release());a.attachedPlayer=a.battle;
            a.attachedTarget=b.battle;assertFalse(x.release());a.attachedTarget=a.battle;
            nativeField(a.wrapper,"nativeBattleEntryRequested",true);
            assertFalse(x.release());
            assertNull(CoopRemoteCampaignRelease.capture(sector,a.dialog));
            nativeField(a.wrapper,"nativeBattleEntryRequested",false);
            Global.setCombatEngine(api(CombatEngineAPI.class,(m,args)->null));
            assertFalse(x.release());assertNull(CoopRemoteCampaignRelease.capture(sector,a.dialog));
            Global.setCombatEngine(null);
            counts(a,0,0,0);counts(b,0,0,0);
            assertTrue(x.release());counts(a,1,1,1);
            b.show();assertTrue(x.release());counts(b,0,0,0);
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void originalLeaseCleanupResumesAtFirstUnconfirmedStep(boolean afterLeave) {
        try(var room=new Rig(2);var a=open(room)) {
            seedOrigin(a,false);
            var x=capture(a);
            a.faultBeforeLeave=!afterLeave;
            a.faultAfterLeave=afterLeave;
            assertFalse(x.release());assertFalse(x.valid());counts(a,afterLeave?1:0,0,0);
            a.faultBeforeLeave=a.faultAfterLeave=false;
            a.faultAfterDismiss=true;
            assertFalse(x.release());counts(a,1,1,1);
            assertTrue(x.release());assertTrue(x.release());
            counts(a,1,1,1);
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void leaveRetryNeverFinishesAnOngoingNpcBattle(boolean afterLeave) {
        try(var room=new Rig(2);var a=open(room)) {
            nativeField(a.nativeDialog,"ongoingBattle",true);
            seedOrigin(a,true);
            var x=capture(a);
            a.faultBeforeLeave=!afterLeave;
            a.faultAfterLeave=afterLeave;
            assertFalse(x.release());
            a.faultBeforeLeave=a.faultAfterLeave=false;
            assertTrue(x.release());assertTrue(x.release());
            assertSame(a.battle,a.enemy.getBattle());assertNull(a.own.getBattle());
            counts(a,1,0,1);
        }
    }
    @Test void onlyOwnUnexecutedChoiceIsDiscardedOnDismiss() {
        try(var room=new Rig(3);var b=new NativeUI(room,room.b).trackRelease();var a=open(room)) {
            a.bridge.setBattleEntryFleetSync(fleet->null,(roster,now)->false,()->100);
            a.wrapper.optionSelected("Attack",
                    com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
            assertTrue(a.wrapper.hasDeferredEngage());
            var receipt=capture(a);
            assertFalse(a.wrapper.releaseRemoteEntry(b.dialog));
            assertTrue(a.wrapper.hasDeferredEngage());
            nativeField(a.wrapper,"nativeBattleEntryRequested",true);
            assertFalse(a.wrapper.releaseRemoteEntry(a.dialog));
            assertTrue(a.wrapper.hasDeferredEngage());
            nativeField(a.wrapper,"nativeBattleEntryRequested",false);
            assertTrue(receipt.release());
            assertFalse(a.wrapper.hasDeferredEngage());
            counts(a,1,1,1);counts(b,0,0,0);
        }
    }
    @Test void disappearingContactIsNotProofOfAReleasedFleet() {
        try(var room=new Rig(2);var a=open(room)) {
            var x=capture(a);
            a.activeDialog=null;
            assertFalse(x.release());counts(a,0,0,0);
            a.attachedPlayer=null;
            nativeField(a.wrapper,"nativeBattleEntryRequested",true);
            assertFalse(x.release());counts(a,0,0,0);
            nativeField(a.wrapper,"nativeBattleEntryRequested",false);
            assertTrue(x.release());counts(a,0,0,0);
        }
    }
    @Test void stationRefreshWaitsAndKeepsLatestWhileOtherMarketsAdvance(){
        var pending=new java.util.LinkedHashMap<String,Integer>();
        pending.put("original",1);
        for(int i=0;i<40;i++)pending.put("other"+i,i);
        pending.put("original",42);
        CoopBattleBridge.trimStationInbox(pending,"original"::equals);
        assertEquals(32,pending.size());assertEquals(42,pending.get("original").intValue());
        assertFalse(pending.containsKey("other0"));assertTrue(pending.containsKey("other39"));
        pending.put("new",50);
        CoopBattleBridge.trimStationInbox(pending,id->false);
        assertEquals(32,pending.size());assertFalse(pending.containsKey("original"));
    }
    @Test void sameMemberOnStationModuleIsNotAnExtraDeployment(){
        try(var f=new CoopRemoteControlAuthority56Test.Arena(2,20)){
            var a=f.room.a;f.late=true;
            assertEquals(CoopRemoteControlAuthority.Result.WAIT,f.deploy(a,1));
            var parent=f.bodies.get(f.first);
            var module=api(com.fs.starfarer.api.combat.ShipAPI.class,(method,args)->switch(method){
                case "getParentStation" -> parent;
                case "getFleetMember" -> f.first;
                case "isStationModule" -> true;
                default -> null;
            });
            f.live.add(module);f.live.add(parent);
            assertTrue(CoopRemoteControlAuthority.module(module));
            assertTrue(f.authority.observe(f.ledger,f::identity));
            assertTrue(f.authority.hasLaunch(f.key(a),parent));
            assertFalse(f.authority.hasLaunch(f.key(a),module));
            assertEquals(580f,f.ledger.remoteRemaining());
        }
    }

    static CombatEngineAPI idleEngine(){
        var empty=new com.fs.starfarer.api.combat.BattleCreationContext(null,null,null,null);
        return api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getContext" -> empty;
            case "getShips" -> java.util.List.of();
            case "isMission" -> true; // RC8 defaults to Title Screen State
            default -> null;
        });
    }

    @ParameterizedTest @ValueSource(strings={"idle","campaign","sim","transition","ui","elapsed","ship",
            "unknown","fault","mission","unpublished","ended","noState","swap","bind","context","multi","ongoing","leaveFailure","actual"})
    void engineOwnership(String mode) {
        try(var room=new Rig(2);var a=open(room)){
            Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,args)->m.equals("getCurrentState")
                    ?mode.equals("noState")?null:mode.equals("transition") || mode.equals("unpublished")
                    ?com.fs.starfarer.api.GameState.COMBAT:com.fs.starfarer.api.GameState.CAMPAIGN:null));
            var empty=new com.fs.starfarer.api.combat.BattleCreationContext(null,null,null,null);
            var bound=new com.fs.starfarer.api.combat.BattleCreationContext(a.own,null,a.enemy,null);
            var ctx=new java.util.concurrent.atomic.AtomicReference<>(empty);
            var e=api(CombatEngineAPI.class,(m,args)->switch(m){
                case "getContext" -> {
                    if(mode.equals("fault"))throw new IllegalStateException("unavailable");
                    yield mode.equals("unknown")?null:ctx.get();
                }
                case "getShips" -> mode.equals("ship")?java.util.List.of(api(com.fs.starfarer.api.combat.ShipAPI.class,(n,x)->null)):java.util.List.of();
                case "getMissionId" -> mode.equals("mission")?"battle":null;
                case "isCombatOver" -> mode.equals("ended");
                case "isInCampaign" -> mode.equals("campaign");
                case "isSimulation" -> mode.equals("sim");
                case "isMission" -> true;
                case "getCombatUI" -> mode.equals("ui")?api(com.fs.starfarer.api.combat.CombatUIAPI.class,(n,x)->null):null;
                case "getTotalElapsedTime" -> mode.equals("elapsed")?1f:0f;
                default -> null;
            });
            Global.setCombatEngine(mode.equals("unpublished")?null:e);
            if(mode.equals("actual"))ctx.set(bound);
            boolean multi=java.util.Set.of("multi","ongoing","leaveFailure").contains(mode);
            if(multi){
                a.additionalEnemy=api(CampaignFleetAPI.class,(n,x)->null);
                nativeField(a.nativeDialog,"ongoingBattle",!mode.equals("multi"));
            }
            var token=CoopRemoteCampaignRelease.capture(Global.getSector(),a.dialog);
            if(!multi && !java.util.Set.of("idle","swap","bind","context").contains(mode)){
                assertNull(token);counts(a,0,0,0);return;
            }
            assertNotNull(token);assertTrue(token.canPrepare());
            if(mode.equals("swap"))Global.setCombatEngine(idleEngine());
            if(mode.equals("bind"))ctx.set(bound);
            if(mode.equals("context"))ctx.set(new com.fs.starfarer.api.combat.BattleCreationContext(null,null,null,null));
            if(java.util.Set.of("swap","bind","context").contains(mode)){
                assertFalse(token.canPrepare());assertFalse(token.release());counts(a,0,0,0);
                Global.setCombatEngine(e);ctx.set(empty);
            }
            if(mode.equals("leaveFailure")){
                a.faultAfterLeave=true;assertFalse(token.release());a.faultAfterLeave=false;
            }
            assertTrue(token.release());assertTrue(token.release());
            counts(a,1,multi?0:1,1);assertSame(e,Global.getCombatEngine());
            if(multi)assertSame(a.battle,a.enemy.getBattle());
        }
    }
}

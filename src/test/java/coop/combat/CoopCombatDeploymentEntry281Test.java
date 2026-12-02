package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import com.fs.starfarer.api.fleet.*;
import coop.net.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatDeploymentEntry281Test {
    static SettingsAPI oldSettings;
    @BeforeAll static void settings(){oldSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterAll static void restore(){Global.setSettings(oldSettings);}
    static class Body {
        final FleetMemberAPI member;final Vector2f at=new Vector2f(),velocity=new Vector2f(2,3);
        float facing=270,angular=4;boolean fighter,drone,station,module,shuttle,hulk;ShipAPI parent;int owner;
        final Map<String,MutableStat> stats=new HashMap<>();ShipAIPlugin ai;
        final ShipAPI ship;
        Body(FleetMemberAPI member,float y){this.member=member;at.y=y;ship=api(ShipAPI.class,(m,a)->switch(m){
            case "getFleetMember"->member;case "getFleetMemberId"->member.getId();case "getOwner"->owner;case "setOwner"->{owner=(int)a[0];yield null;}
            case "isAlive"->!hulk;case "isHulk"->hulk;case "isFighter"->fighter;case "isDrone"->drone;case "isStation"->station;case "isStationModule"->module;case "isShuttlePod"->shuttle;case "getParentStation"->parent;
            case "getLocation"->at;case "getVelocity"->velocity;case "getCollisionRadius"->300f;case "getFacing"->facing;case "setFacing"->{facing=(float)a[0];yield null;}case "getAngularVelocity"->angular;case "setAngularVelocity"->{angular=(float)a[0];yield null;}
            case "getAllWeapons","getWeaponGroupsCopy","getChildModulesCopy"->List.of();case "getMutableStats"->api(MutableShipStatsAPI.class,(n,b)->stats.computeIfAbsent(n,k->new MutableStat(1)));
            case "getShipAI"->ai;case "setShipAI"->{ai=(ShipAIPlugin)a[0];yield null;}default->null;
        });}
    }
    static class Scene {
        final List<ShipAPI> ships=new ArrayList<>(),pending=new ArrayList<>();final List<Object> listeners=new ArrayList<>();
        final List<FleetMemberAPI> roster=new ArrayList<>(),selected=new ArrayList<>();final Map<String,Object> data=new HashMap<>();
        final Map<FleetMemberAPI,ShipAPI> deployed=new IdentityHashMap<>();final Map<ShipAPI,Body> bodies=new IdentityHashMap<>();
        boolean uiOpen=true,simulation,failAfterCallback;int spawns,moduleUpdates;Body fx;
        final CombatFleetManagerAPI manager=api(CombatFleetManagerAPI.class,(m,a)->switch(m){
            case "getDeployedCopy"->new ArrayList<>(deployed.keySet());case "getReservesCopy"->roster;case "getDestroyedCopy","getDisabledCopy"->List.of();case "getShipFor"->deployed.get(a[0]);
            case "spawnFleetMember"->{spawns++;var b=body((FleetMemberAPI)a[0],((Vector2f)a[1]).y);b.at.set((Vector2f)a[1]);b.facing=(float)a[2];deployed.put(b.member,b.ship);pending.add(b.ship);report(b);if(failAfterCallback)throw new IllegalStateException("native failure after deployment event");yield b.ship;}
            default->null;});
        final CombatListenerManagerAPI lm=api(CombatListenerManagerAPI.class,(m,a)->switch(m){case "addListener"->{listeners.add(a[0]);yield null;}case "removeListener"->{listeners.remove(a[0]);yield null;}case "getListeners"->listeners.stream().filter(x->((Class<?>)a[0]).isInstance(x)).toList();default->null;});
        final CombatUIAPI ui=api(CombatUIAPI.class,(m,a)->switch(m){case "isShowingDeploymentDialog"->uiOpen;case "getCurrentlySelectedInFleetDeploymentDialog"->selected;default->null;});
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "isInCampaign"->true;case "isSimulation"->simulation;case "getMapWidth","getMapHeight"->12000f;case "getShips"->ships;case "getFleetManager"->manager;case "getCombatUI"->ui;case "getListenerManager"->lm;case "getCustomData"->data;
            case "isEntityInPlay"->ships.contains(a[0])||pending.contains(a[0]);case "getContext"->new BattleCreationContext(null,FleetGoal.ATTACK,CoopCombatAuthorityExit281Test.enemy("npc"),FleetGoal.ESCAPE);
            case "updateStationModuleLocations"->{moduleUpdates++;yield null;}
            case "createFXDrone"->fx.ship;case "addEntity"->{ships.add((ShipAPI)a[0]);yield null;}case "removeEntity"->{ships.remove(a[0]);yield null;}default->null;
        });
        Body body(FleetMemberAPI member,float y){var b=new Body(member,y);bodies.put(b.ship,b);return b;}
        FleetMemberAPI member(String id){var m=CoopD11DTDeploymentPoolTest.member(id,40);roster.add(m);return m;}
        void report(Body b){var d=api(DeployedFleetMemberAPI.class,(m,a)->switch(m){case "getShip"->b.ship;case "getMember"->b.member;default->null;});for(var listener:List.copyOf(listeners))if(listener instanceof FleetMemberDeploymentListener l)l.reportFleetMemberDeployed(d);}
        void add(Body b){ships.add(b.ship);deployed.put(b.member,b.ship);}
        void local(Map<String,Object> saved){var loc=api(LocationAPI.class,(m,a)->m.equals("getName")?"Corvus":null);var fd=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")||m.equals("getSnapshot")?roster:null);var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->fd;case "getContainingLocation"->loc;default->null;});Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;case "getPersistentData"->saved;default->null;}));}
        CoopCombatDeploymentEntry listen(java.util.function.Predicate<ShipAPI> remote,boolean initial){return new CoopCombatDeploymentEntry(engine,()->true,roster::contains,remote,initial,new ArrayList<>());}
    }
    static void bottom(Body b){assertTrue(b.at.y< -6000,"manual/regular player entry must be below map");assertEquals(90,b.facing);assertEquals(0,b.velocity.length());assertEquals(0,b.angular);}
    @Test void oneManuallySelectedShipAndQueuedBatchEnterBottomWithoutDependingOnEntityInPlay(){var s=new Scene();FleetMemberAPI a=s.member("a"),b=s.member("b"),c=s.member("c");s.selected.addAll(List.of(a,b,c));try(var entry=s.listen(x->false,true)){
        var first=s.body(a,4800);assertFalse(s.engine.isEntityInPlay(first.ship));s.report(first);bottom(first);
        Body second=s.body(b,4800),third=s.body(c,4800);s.pending.add(second.ship);assertTrue(s.engine.isEntityInPlay(second.ship));assertFalse(s.ships.contains(second.ship));s.report(second);s.report(third);bottom(second);bottom(third);assertTrue(Vector2f.sub(first.at,second.at,null).length()>=750);assertTrue(Vector2f.sub(second.at,third.at,null).length()>=750);assertEquals(3,s.moduleUpdates);
        first.at.set(111,4500);first.facing=12;s.report(first);assertEquals(new Vector2f(111,4500),first.at);assertEquals(12,first.facing,"same instance's later native report is not a new deployment");
    }}
    @Test void exactProgrammaticSourcePreservesUpperSupportWhileUiSelectsSameMemberAndFinallyRestores(){var s=new Scene();FleetMemberAPI a=s.member("a"),b=s.member("b");s.selected.addAll(List.of(a,b));try(var entry=s.listen(x->true,true)){
        var top=CoopCombatDeploymentEntry.explicit(s.engine,a,()->s.manager.spawnFleetMember(a,new Vector2f(0,4800),270,0));assertEquals(4800,top.getLocation().y);s.report(s.bodies.get(top));assertEquals(4800,top.getLocation().y);
        s.failAfterCallback=true;assertThrows(IllegalStateException.class,()->CoopCombatDeploymentEntry.explicit(s.engine,a,()->s.manager.spawnFleetMember(a,new Vector2f(1000,4800),270,0)));var thrown=s.bodies.values().stream().filter(x->x.at.x==1000).findFirst().orElseThrow();s.report(thrown);assertEquals(4800,thrown.at.y);
        s.failAfterCallback=false;var manual=s.body(b,4800);s.report(manual);bottom(manual);
    }}
    @Test void exactSourceDoesNotExcludeAnotherMemberAndMixedExplicitManualQueueReservesSlots(){var s=new Scene();FleetMemberAPI a=s.member("a"),b=s.member("b");s.selected.addAll(List.of(a,b));try(var entry=s.listen(x->false,true)){
        var nested=s.body(b,4800);CoopCombatDeploymentEntry.explicit(s.engine,a,()->{s.report(nested);return s.manager.spawnFleetMember(a,new Vector2f(2000,-6500),90,0);});bottom(nested);
        var next=s.body(b,4800);s.report(next);bottom(next);assertTrue(Vector2f.sub(nested.at,next.at,null).length()>=750);assertTrue(Vector2f.sub(new Vector2f(2000,-6500),next.at,null).length()>=750);
    }}
    @Test void initialNativePendingAndPrecreatedRemoteArePlacedButLateBodiesAndNpcAreNot(){var s=new Scene();FleetMemberAPI remote=s.member("remote"),npc=s.member("npc");Body before=s.body(remote,4800),pending=s.body(remote,4800),other=s.body(npc,4800);s.add(before);s.deployed.put(remote,pending.ship);s.add(other);
        try(var entry=s.listen(x->x.getFleetMember()==remote,true)){bottom(before);bottom(pending);assertEquals(4800,other.at.y);
            before.at.set(500,4500);s.report(before);assertEquals(4500,before.at.y);var late=s.body(remote,4200);s.add(late);assertEquals(4200,late.at.y,"no local selected-UI or discovery scan can move an unreported body");
        }
        try(var entry=s.listen(x->true,false)){assertEquals(4500,before.at.y);assertEquals(4200,s.bodies.values().stream().filter(x->x.at.y==4200).findFirst().orElseThrow().at.y);}
    }
    @Test void fightersModulesStationsShuttlesHulksAndEnemiesRetainNativePlacement(){var s=new Scene();var member=s.member("member");s.selected.add(member);try(var entry=s.listen(x->true,true)){
        for(String type:List.of("fighter","drone","station","module","parent","shuttle","hulk","enemy")){var b=s.body(member,4800);switch(type){case "fighter"->b.fighter=true;case "drone"->b.drone=true;case "station"->b.station=true;case "module"->b.module=true;case "parent"->b.parent=s.body(member,100).ship;case "shuttle"->b.shuttle=true;case "hulk"->b.hulk=true;case "enemy"->b.owner=1;}s.report(b);assertEquals(4800,b.at.y,type);}
    }}
    @Test void callbackGetterFailureCannotEscapeIntoNativeDeployment(){var s=new Scene();try(var entry=s.listen(x->true,true)){var broken=api(DeployedFleetMemberAPI.class,(m,a)->{throw new IllegalStateException("unreadable native deployment");});assertDoesNotThrow(()->entry.reportFleetMemberDeployed(broken));}}
    static void scope(CoopBattleBridge b)throws Exception{CoopCombatAuthorityExit281Test.match(b);}
    static void drive(CoopBattleBridge b,Scene s,String battle)throws Exception{var m=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);m.setAccessible(true);m.invoke(b,s.engine,100L,battle);}
    @TestFactory Collection<DynamicTest> actualBridgeInitialAndCallbackPlacementWorksForHostAndEveryGuest(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int count=n;tests.add(DynamicTest.dynamicTest(n+" players",()->{try(var p=new CoopCombatPause280Test.Party(count)){
        var s=new Scene();var local=s.member("host-member");s.local(p.room.saved);var b=p.host();scope(b);var identities=new IdentityHashMap<ShipAPI,String>();b.setCombatEntityMapper(identities::get);
        for(var actor:p.players.subList(1,count)){var m=s.member("engine-"+actor.id());var remote=s.body(m,4800);identities.put(remote.ship,new CoopBattleEntityId(actor.id(),"owner-member").wireKey());s.add(remote);}
        b.setRemoteCombatMemberResolver(id->null); // equipment resolver can defer; registry ownership already exists
        b.prepareCombatScene(s.engine);for(var ship:s.ships)bottom(s.bodies.get(ship));var manual=s.body(local,4800);s.selected.add(local);s.report(manual);bottom(manual);
        for(var ship:s.ships)ship.getLocation().set(200,4000);drive(b,s,p.battle);for(var ship:s.ships)assertEquals(4000,ship.getLocation().y,"discovery must not re-enter a moving ship");
        ((Set<?>)get(b,"deployedRemoteEntityIds")).clear();drive(b,s,p.battle);for(var ship:s.ships)assertEquals(4000,ship.getLocation().y,"network/input reset cannot reset native instance provenance");
    }}));}return tests;}
    @Test void actualSharedSupportRequestStaysTopThroughUiCallbackAndBridgeDiscovery()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var s=new Scene();var member=s.member("support");s.local(p.room.saved);s.selected.add(member);var b=p.host();scope(b);String id=new CoopBattleEntityId(p.room.a.id(),"owned-support").wireKey();b.setCombatEntityMapper(ship->ship.getFleetMember()==member?id:null);b.setRemoteCombatMemberResolver(key->key.equals(id)?member:null);b.prepareCombatScene(s.engine);
        var rt=new CoopSharedDeploymentRuntime(p.room.h.net,p.room.h.session);set(b,"deploymentRuntime",rt);rt.tick(s.engine,p.battle,true,p.room.h.id(),Set.of(p.room.h.id(),p.room.a.id()),ship->id,key->member,1);
        var body=new org.json.JSONObject(Map.of("action","REQUEST","battleId",p.battle,"nonce","one","members",new org.json.JSONArray(List.of("owned-support"))));rt.handle(new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,p.room.h.session.sessionId(),1,1,body.toString(),p.room.a.id()),2);
        assertEquals(1,s.spawns);var support=s.pending.get(0);assertTrue(rt.isReinforcement(support));assertTrue(support.getLocation().y>3000);s.ships.addAll(s.pending);s.pending.clear();drive(b,s,p.battle);assertTrue(support.getLocation().y>3000);assertEquals(270,s.bodies.get(support).facing);
    }}
    @Test void guestLocalUiAndNewPursuitUseFreshListenerButOldCallbackCannotMoveAnything()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.bridges.get(p.room.a);var s=new Scene();var m=s.member("one");s.local(p.room.saved);s.selected.add(m);scope(b);b.prepareCombatScene(s.engine);var first=s.body(m,4800);s.report(first);bottom(first);var oldListener=(FleetMemberDeploymentListener)s.listeners.get(0);
        var end=CoopBattleBridge.class.getDeclaredMethod("onSessionEnded",SectorAPI.class);end.setAccessible(true);end.invoke(b,Global.getSector());assertTrue(s.listeners.isEmpty());first.at.y=4000;oldListener.reportFleetMemberDeployed(api(DeployedFleetMemberAPI.class,(name,a)->name.equals("getShip")?first.ship:name.equals("getMember")?m:null));assertEquals(4000,first.at.y);
        CoopCombatPause280Test.activate(b,p.room.a.session,p.room.h.id(),Set.of(p.room.a.id()),"pursuit-next");scope(b);var next=new Scene();var nm=next.member("one");next.selected.add(nm);next.local(p.room.saved);b.prepareCombatScene(next.engine);var ship=next.body(nm,4800);next.report(ship);bottom(ship);
    }}
    @Test void anotherMatchingEngineCannotTakeTheSameBattleListener()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.host();scope(b);var first=new Scene();var m=first.member("host");first.selected.add(m);first.local(p.room.saved);b.prepareCombatScene(first.engine);
        var other=new Scene();other.roster.add(m);other.selected.add(m);b.prepareCombatScene(other.engine);assertTrue(other.listeners.isEmpty());assertEquals(1,first.listeners.size());
        var ship=first.body(m,4800);first.report(ship);bottom(ship);
    }}
    @Test void realPumpRegistryMapperIsReadyAtPluginInitWithoutManifestOrEquipmentResolver()throws Exception{try(var r=new Rig()){
        r.h.session.recordSeedLock(123,"seed","fp");var scene=new Scene();scene.member("host");scene.local(r.saved);
        try(var pump=new CoopNetPump(r.h.net,r.h.session,r.now::get)){
            var bridge=(CoopBattleBridge)get(pump,"battleBridge");String battle=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),77);
            CoopCombatPause280Test.activate(bridge,r.h.session,r.h.id(),Set.of(r.a.id()),battle);scope(bridge);
            var registry=(coop.fleet.CoopPlayerFleetMirrorRegistry)get(pump,"playerFleetMirrorRegistry");var mirror=new coop.fleet.CoopFleetMirror();
            set(mirror,"playerMirror",true);set(mirror,"ownerPlayerId",r.a.id());set(mirror,"senderIdsByEngineId",Map.of("native-remote","owner-remote"));
            assertTrue(registry.ensurePeer(r.a.id(),"A",mirror,null,null));assertEquals(r.a.id(),registry.identityForEngineMemberId("native-remote").playerId());
            assertNull(mirror.combatMemberForOwner("owner-remote"),"deployment equipment resolver is unavailable; native ownership still has an exact registry binding");
            var member=CoopD11DTDeploymentPoolTest.member("native-remote",40);var precreated=scene.body(member,4800);scene.add(precreated);
            new CoopBattleStatusCombatPlugin().init(scene.engine);bottom(precreated);assertEquals(0,scene.spawns,"no manifest/input-triggered respawn is needed");
            precreated.at.y=4300;scene.report(precreated);drive(bridge,scene,battle);assertEquals(4300,precreated.at.y);
        }
    }}
    @TestFactory Collection<DynamicTest> delegatedAuthorityAndEachReplicaUseTheSameEntryRules(){var tests=new ArrayList<DynamicTest>();for(int n:new int[]{2,3})tests.add(DynamicTest.dynamicTest("delegated "+n,()->{try(var p=new CoopCombatPause280Test.DelegatedParty(n)){
        for(var actor:p.players){var b=p.bridges.get(actor);scope(b);var s=new Scene();var own=s.member("own-"+actor.id());s.selected.add(own);s.local(p.room.saved);var identities=new IdentityHashMap<ShipAPI,String>();b.setCombatEntityMapper(identities::get);
            if(actor==p.room.a)for(var remoteActor:p.players.subList(1,n)){var member=CoopD11DTDeploymentPoolTest.member("engine-"+remoteActor.id(),40);var ship=s.body(member,4800);identities.put(ship.ship,new CoopBattleEntityId(remoteActor.id(),"source-member").wireKey());s.add(ship);}
            b.prepareCombatScene(s.engine);for(var ship:s.ships)bottom(s.bodies.get(ship));var manual=s.body(own,4800);s.report(manual);bottom(manual);
        }
    }}));return tests;}
    @Test void manifestReusesInitiallyPendingNativeMemberWithoutRespawnOrLaterRelocation()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.host();scope(b);var s=new Scene();s.member("host");s.local(p.room.saved);var member=CoopD11DTDeploymentPoolTest.member("engine-guest",40);var nativeShip=s.body(member,4800);s.deployed.put(member,nativeShip.ship);s.pending.add(nativeShip.ship);
        String id=new CoopBattleEntityId(p.room.a.id(),"guest-member").wireKey();b.setCombatEntityMapper(ship->ship==nativeShip.ship?id:null);b.setRemoteCombatMemberResolver(key->key.equals(id)?member:null);b.prepareCombatScene(s.engine);bottom(nativeShip);
        @SuppressWarnings("unchecked") var requests=(Map<String,String>)get(b,"remoteDeploymentRequests");requests.put(id,p.room.a.id());drive(b,s,p.battle);assertEquals(0,s.spawns);assertSame(nativeShip.ship,s.manager.getShipFor(member));bottom(nativeShip);
        nativeShip.at.set(333,4200);((Set<?>)get(b,"deployedRemoteEntityIds")).clear();((Map<?,?>)get(b,"remoteDeployRetryAt")).clear();drive(b,s,p.battle);assertEquals(0,s.spawns);assertEquals(new Vector2f(333,4200),nativeShip.at);
    }}
    @Test void actualNetworkReplicaSpawnWhileSameAssetIsSelectedKeepsAuthorityPosition()throws Exception{var old=Global.getSector();var settings=Global.getSettings();try{
        var s=new Scene();var member=s.member("a");s.selected.add(member);s.local(new HashMap<>());s.fx=s.body(member,4800);var variant=api(ShipVariantAPI.class,(m,a)->null);Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?variant:null));
        try(var entry=s.listen(x->false,true)){
            var f=CoopCombatEngineReplicaTest.frame();var e=f.entities().get(0);var state=new CoopCombatAuthorityFrame.EntityState(e.entityId(),e.ownerPlayerId(),e.kind(),e.side(),e.specId(),e.displayName(),e.x(),4800,e.velocityX(),e.velocityY(),e.facing(),e.angularVelocity(),e.hullFraction(),e.fluxLevel(),e.shieldPresent(),e.shieldActive(),e.shieldType(),e.shieldFacing(),e.shieldRadius(),e.shieldArc(),e.alive(),e.sourceEntityId(),e.sourceSlotId(),e.sourceWeaponId());
            var frame=new CoopCombatAuthorityFrame(f.sessionId(),f.battleId(),f.authorityPlayerId(),f.authorityTick(),f.simulationMillis(),List.of(state),f.weapons(),f.hitEvents(),f.shipStates(),f.removals());
            var replica=new CoopCombatEngineReplica(s.engine,e.ownerPlayerId(),r->{});replica.offer(frame);replica.advance(1000);assertEquals(4800,s.fx.at.y,"FX recreation does not represent native manual deployment");assertEquals(0,s.moduleUpdates);replica.cleanup();
        }
    }finally{Global.setSector(old);Global.setSettings(settings);}}
}

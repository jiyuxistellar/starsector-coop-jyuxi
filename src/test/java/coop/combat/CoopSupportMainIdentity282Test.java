package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopMessages;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopCombatDeploymentEntry281Test.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real deployment control messages and Bridge admission; native API fixtures, not game FPS. */
class CoopSupportMainIdentity282Test {
    static SettingsAPI previous;
    @BeforeAll static void settings(){previous=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterAll static void restore(){Global.setSettings(previous);}
    static String key(End owner,String member){return new CoopBattleEntityId(owner.id(),member).wireKey();}
    static FleetMemberAPI member(Scene scene,String id,int cost){var member=CoopD11DTDeploymentPoolTest.member(id,cost);scene.roster.add(member);return member;}
    static CoopSharedDeploymentRuntime runtime(CoopBattleBridge bridge)throws Exception{
        var method=CoopBattleBridge.class.getDeclaredMethod("deploymentRuntime");method.setAccessible(true);
        return (CoopSharedDeploymentRuntime)method.invoke(bridge);
    }
    static CoopMessages.Message request(End owner,String battle,String nonce,String... members){
        return new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,owner.session.sessionId(),1,1,
                new JSONObject(Map.of("action","REQUEST","battleId",battle,"nonce",nonce,"members",new JSONArray(List.of(members)))).toString(),owner.id());
    }
    static List<String> members(CoopMessages.Message message)throws Exception{var array=new JSONObject(message.payloadJson()).getJSONArray("members");var result=new ArrayList<String>();for(int i=0;i<array.length();i++)result.add(array.getString(i));return result;}
    static CoopMessages.Message latestRequest(End end){return end.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.DEPLOYMENT_POOL&&new CoopCombatSyncJson(m.payloadJson()).optString("action").equals("REQUEST")).reduce((a,b)->b).orElseThrow();}
    static CoopCombatInputCommand manifest(End owner,String battle,String... members){return new CoopCombatInputCommand(owner.session.sessionId(),battle,owner.id(),owner.session.peerSessionId(),10,10,
            CoopCombatInputCommand.deploymentIdentity(owner.id()),0,0,0,0,-1,false,false,"").withAutopilot(true).withDeployment(List.of(members));}
    static void deliver(Rig room,End authority,CoopBattleBridge bridge,CoopMessages.Message request){
        if(authority==room.h)bridge.handle(request);
        else {assertTrue(room.h.co.relayControl(request));var forwarded=room.h.net.wire.stream().filter(w->authority.id().equals(w.to())).toList();room.h.net.wire.removeAll(forwarded);assertFalse(forwarded.isEmpty());for(var wire:forwarded)bridge.handle(wire.m());}
    }
    static void lateManifestFlow(Rig room,End authority,End owner,CoopBattleBridge bridge,CoopBattleBridge replica,String battle)throws Exception{
        var source=new Scene();var main=member(source,"owner-main",80);member(source,"owner-reserve",40);source.local(room.saved);source.selected.add(main);scope(replica);replica.prepareCombatScene(source.engine);
        var localMain=source.body(main,4800);source.deployed.put(main,localMain.ship);source.pending.add(localMain.ship);source.report(localMain);bottom(localMain);
        assertTrue(source.engine.isEntityInPlay(localMain.ship));assertFalse(source.ships.contains(localMain.ship));
        var sourceRuntime=runtime(replica);var players=Set.of(authority.id(),owner.id());
        sourceRuntime.tick(source.engine,battle,false,authority.id(),players,s->null,id->null,1);
        sourceRuntime.request(2);var request=latestRequest(owner);assertEquals(List.of("owner-reserve"),members(request));

        var target=new Scene();target.local(room.saved);scope(bridge);
        var mirrorMain=CoopD11DTDeploymentPoolTest.member("engine-main",80);var mirrorReserve=CoopD11DTDeploymentPoolTest.member("engine-reserve",40);
        Map<String,FleetMemberAPI> resolved=Map.of(key(owner,"owner-main"),mirrorMain,key(owner,"owner-reserve"),mirrorReserve);
        java.util.function.Function<ShipAPI,String> mapper=s->s.getFleetMember()==mirrorMain?key(owner,"owner-main"):s.getFleetMember()==mirrorReserve?key(owner,"owner-reserve"):null;
        bridge.setCombatEntityMapper(mapper::apply);bridge.setRemoteCombatMemberResolver(resolved::get);bridge.prepareCombatScene(target.engine);
        var authorityRuntime=runtime(bridge);authorityRuntime.tick(target.engine,battle,true,authority.id(),players,mapper,resolved::get,1);
        // No ordinary manifest has reached authority yet. Only the distinct reserve can be top.
        deliver(room,authority,bridge,request);assertEquals(1,target.spawns);var support=target.pending.get(0);assertSame(mirrorReserve,support.getFleetMember());assertTrue(support.getLocation().y>3000);
        assertEquals(Set.of(key(owner,"owner-reserve")),authorityRuntime.pool.snapshot().keySet());assertEquals(560,authorityRuntime.pool.remaining());
        target.ships.addAll(target.pending);target.pending.clear();
        bridge.enqueueCombatInput(owner.id(),manifest(owner,battle,"owner-main"),10);assertEquals(1,((Deque<?>)get(bridge,"queuedCombatInputs")).size());
        drive(bridge,target,battle);assertEquals(2,target.spawns);var authorityMain=target.manager.getShipFor(mirrorMain);assertNotNull(authorityMain);assertTrue(authorityMain.getLocation().y< -6000);assertTrue(support.getLocation().y>3000);
        target.ships.addAll(target.pending);target.pending.clear();authorityRuntime.tick(target.engine,battle,true,authority.id(),players,mapper,resolved::get,200);
        assertEquals(480,authorityRuntime.pool.remaining());assertEquals(Set.of(key(owner,"owner-main"),key(owner,"owner-reserve")),authorityRuntime.pool.snapshot().keySet());
        deliver(room,authority,bridge,request);assertEquals(2,target.spawns);assertEquals(480,authorityRuntime.pool.remaining());
        // Subsequent movement is not an admission. Nothing drags a fighting main back down.
        authorityMain.getLocation().set(100,4000);drive(bridge,target,battle);assertEquals(new Vector2f(100,4000),authorityMain.getLocation());bottom(localMain);
    }
    @Test void hostReceivesSupportBeforeLateGuestManifestWithoutTakingTheMainShip()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){lateManifestFlow(p.room,p.room.h,p.room.a,p.host(),p.bridges.get(p.room.a),p.battle);}}
    @Test void delegatedAReceivesBsSupportThroughHostRelayBeforeLateManifest()throws Exception{try(var p=new CoopCombatPause280Test.DelegatedParty(2)){lateManifestFlow(p.room,p.room.a,p.room.b,p.bridges.get(p.room.a),p.bridges.get(p.room.b),p.battle);}}

    @Test void sourceRetryDropsMembersManuallyAdmittedAfterItsOriginalRequest()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var owner=p.room.a;var source=new Scene();var main=member(source,"main",80);member(source,"reserve",40);source.local(p.room.saved);source.selected.add(main);scope(p.bridges.get(owner));p.bridges.get(owner).prepareCombatScene(source.engine);
        var rt=runtime(p.bridges.get(owner));var players=Set.of(p.room.h.id(),owner.id());rt.tick(source.engine,p.battle,false,p.room.h.id(),players,s->null,id->null,1);rt.request(2);var first=latestRequest(owner);assertEquals(List.of("main","reserve"),members(first));
        var ship=source.body(main,4800);source.pending.add(ship.ship);source.deployed.put(main,ship.ship);source.report(ship);bottom(ship);
        // Even after removal from both native collections, this scene remembers its admission.
        source.pending.clear();source.deployed.clear();rt.tick(source.engine,p.battle,false,p.room.h.id(),players,s->null,id->null,1003);var retry=latestRequest(owner);
        assertEquals(new JSONObject(first.payloadJson()).getString("nonce"),new JSONObject(retry.payloadJson()).getString("nonce"));assertEquals(List.of("reserve"),members(retry));
        rt.tick(source.engine,p.battle,false,p.room.h.id(),players,s->null,id->null,2004);assertEquals(List.of("reserve"),members(latestRequest(owner)));
    }}
    @Test void queuedAuthenticatedOrdinaryManifestDefeatsAnOlderSupportRoster()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.host();var s=new Scene();s.local(p.room.saved);scope(b);var main=CoopD11DTDeploymentPoolTest.member("mirror-main",80);var reserve=CoopD11DTDeploymentPoolTest.member("mirror-reserve",40);
        var owner=p.room.a;Map<String,FleetMemberAPI> map=Map.of(key(owner,"main"),main,key(owner,"reserve"),reserve);b.setRemoteCombatMemberResolver(map::get);b.setCombatEntityMapper(ship->ship.getFleetMember()==main?key(owner,"main"):key(owner,"reserve"));b.prepareCombatScene(s.engine);
        var rt=runtime(b);rt.tick(s.engine,p.battle,true,p.room.h.id(),Set.of(p.room.h.id(),owner.id()),ship->ship.getFleetMember()==main?key(owner,"main"):key(owner,"reserve"),map::get,1);
        b.enqueueCombatInput(owner.id(),manifest(owner,p.battle,"main"),10);assertEquals(1,((Deque<?>)get(b,"queuedCombatInputs")).size());
        var old=request(owner,p.battle,"old-click","main","reserve");b.handle(old);assertEquals(1,s.spawns);assertSame(reserve,s.pending.get(0).getFleetMember());assertFalse(rt.pool.contains(key(owner,"main")));
        s.ships.addAll(s.pending);s.pending.clear();drive(b,s,p.battle);assertEquals(2,s.spawns);assertTrue(s.manager.getShipFor(main).getLocation().y< -6000);b.handle(old);assertEquals(2,s.spawns);
    }}
    @Test void supportCommittedFirstKeepsItsExactInstanceWhenALaterManifestNamesThatAsset()throws Exception{try(var p=new CoopCombatPause280Test.Party(2)){
        var b=p.host();var s=new Scene();s.local(p.room.saved);scope(b);var member=CoopD11DTDeploymentPoolTest.member("mirror-support",40);String id=key(p.room.a,"owner-support");
        b.setRemoteCombatMemberResolver(key->id.equals(key)?member:null);b.setCombatEntityMapper(ship->ship.getFleetMember()==member?id:null);b.prepareCombatScene(s.engine);
        var rt=runtime(b);var players=Set.of(p.room.h.id(),p.room.a.id());rt.tick(s.engine,p.battle,true,p.room.h.id(),players,ship->id,key->member,1);
        var request=request(p.room.a,p.battle,"first-admission","owner-support");var plan=new JSONObject(request.payloadJson());plan.put("action","PLAN");b.handle(new CoopMessages.Message(request.type(),request.sessionId(),2,2,plan.toString(),request.senderId()));
        b.handle(request);assertEquals(1,s.spawns);var support=s.pending.get(0);assertTrue(support.getLocation().y>3000);assertTrue(rt.isReinforcement(support));assertEquals(Set.of(id),rt.pool.snapshot().keySet());assertEquals(560,rt.pool.remaining());
        var state=p.room.h.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.DEPLOYMENT_POOL&&new CoopCombatSyncJson(m.payloadJson()).optString("action").equals("STATE")).reduce((a,c)->c).orElseThrow();assertEquals(0,new JSONObject(state.payloadJson()).getJSONObject("plans").optDouble(p.room.a.id(),0),.001);
        s.ships.addAll(s.pending);s.pending.clear();support.getLocation().set(321,3100);support.getVelocity().set(7,8);
        b.enqueueCombatInput(p.room.a.id(),manifest(p.room.a,p.battle,"owner-support"),10);drive(b,s,p.battle);s.report(s.bodies.get(support));
        assertEquals(1,s.spawns);assertSame(support,s.manager.getShipFor(member));assertEquals(new Vector2f(321,3100),support.getLocation());assertEquals(new Vector2f(7,8),support.getVelocity());
        rt.tick(s.engine,p.battle,true,p.room.h.id(),players,ship->id,key->member,200);b.handle(request);b.handle(request(p.room.a,p.battle,"second-click","owner-support"));assertEquals(1,s.spawns);assertEquals(560,rt.pool.remaining());
    }}
    @TestFactory Collection<DynamicTest> authorityRejectsPendingAbsentAndHistoricallyAdmittedMainShips(){var tests=new ArrayList<DynamicTest>();for(String state:List.of("pending","absent","history","ledger"))tests.add(DynamicTest.dynamicTest(state,()->{try(var r=new Rig()){
        var s=new Scene();s.local(r.saved);var member=CoopD11DTDeploymentPoolTest.member("mirror-main",80);var main=s.body(member,4300);String id=key(r.a,"owner-main");
        try(var listener=s.listen(ship->ship.getFleetMember()==member,true)){
            if(state.equals("history")){s.report(main);main.at.set(123,4300);}else if(!state.equals("ledger")){s.deployed.put(member,main.ship);if(state.equals("pending"))s.pending.add(main.ship);}
            var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);rt.tick(s.engine,"battle",true,r.h.id(),Set.of(r.h.id(),r.a.id()),ship->id,key->member,1);if(state.equals("ledger"))rt.pool.charge(id,80);
            rt.handle(request(r.a,"battle","click","owner-main"),2);assertEquals(0,s.spawns);assertEquals(4300,main.at.y);assertFalse(rt.isReinforcement(main.ship));assertFalse(rt.pool.contains(key(r.a,"mirror-main")));
        }
    }}));return tests;}
    @Test void hostManualMainCannotBecomeItsOwnOneClickSupport(){try(var r=new Rig()){
        var s=new Scene();var main=member(s,"main",80);var reserve=member(s,"reserve",40);s.local(r.saved);s.selected.add(main);
        try(var listener=s.listen(ship->false,true)){var body=s.body(main,4800);s.report(body);bottom(body);s.deployed.put(main,body.ship);s.pending.add(body.ship);
            var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);rt.tick(s.engine,"battle",true,r.h.id(),Set.of(r.h.id(),r.a.id()),ship->null,key->null,1);rt.request(2);
            assertEquals(1,s.spawns);assertSame(reserve,s.pending.get(1).getFleetMember());bottom(body);assertFalse(rt.isReinforcement(body.ship));assertTrue(s.pending.get(1).getLocation().y>3000);
        }
    }}
    @Test void returningAnExistingDifferentBodyCannotMarkOrRepositionTheMain(){try(var r=new Rig()){
        var s=new Scene();s.local(r.saved);var main=s.body(CoopD11DTDeploymentPoolTest.member("main",80),-6500);s.add(main);var reserve=CoopD11DTDeploymentPoolTest.member("reserve",40);
        var manager=api(CombatFleetManagerAPI.class,(method,args)->method.equals("spawnFleetMember")?main.ship:invoke(CombatFleetManagerAPI.class,s.manager,method,args));
        var engine=api(CombatEngineAPI.class,(method,args)->method.equals("getFleetManager")?manager:invoke(CombatEngineAPI.class,s.engine,method,args));
        var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);rt.tick(engine,"battle",true,r.h.id(),Set.of(r.h.id(),r.a.id()),ship->key(r.a,"main"),id->reserve,1);float before=rt.pool.remaining();
        assertThrows(IllegalArgumentException.class,()->rt.handle(request(r.a,"battle","bad-native","reserve"),2));assertEquals(-6500,main.at.y);assertEquals(new Vector2f(2,3),main.velocity);assertEquals(270,main.facing);assertFalse(rt.isReinforcement(main.ship));assertEquals(before,rt.pool.remaining());
    }}
    static Object invoke(Class<?> type,Object target,String name,Object[] args){try{return Arrays.stream(type.getMethods()).filter(m->m.getName().equals(name)&&m.getParameterCount()==args.length).findFirst().orElseThrow().invoke(target,args);}catch(ReflectiveOperationException ex){throw new RuntimeException(ex);}}
    @Test void aNewBattleReleasesPreviousMemberHistoryAndRejectsOldRequests(){try(var r=new Rig()){
        var first=new Scene();var member=member(first,"main",80);first.local(r.saved);first.selected.add(member);var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);var players=Set.of(r.h.id(),r.a.id());
        try(var listener=first.listen(ship->false,true)){var main=first.body(member,4800);first.report(main);rt.tick(first.engine,"first",true,r.h.id(),players,ship->null,id->null,1);rt.request(2);assertEquals(0,first.spawns);}
        var next=new Scene();next.roster.add(member);next.local(r.saved);try(var listener=next.listen(ship->false,true)){rt.tick(next.engine,"pursuit",true,r.h.id(),players,ship->null,id->null,1000);rt.handle(request(r.h,"first","stale","main"),1001);assertEquals(0,next.spawns);rt.request(1002);assertEquals(1,next.spawns);assertEquals(520,rt.pool.remaining());}
    }}
}

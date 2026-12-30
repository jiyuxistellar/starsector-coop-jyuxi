package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.HostedLoot52;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.testing.ApiProxies.proxy;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

class CoopExpiredHostPayout52Test {
    static class Inventory {
        long xp=157;
        int points=4,applied;
        final MutableValue credits=new MutableValue(125);
        final List<FleetMemberAPI> ships=new ArrayList<>();
        final Map<String,Float> goods=new LinkedHashMap<>(Map.of("fuel",9f,"supplies",21f));
        final Map<String,Object> saved=new LinkedHashMap<>();
        final CargoAPI cargo=proxy(CargoAPI.class,(m,a)->switch(m){
            case "getCredits"->credits;
            case "getFuel"->goods.get("fuel");
            case "getSupplies"->goods.get("supplies");
            case "addItems"->{goods.merge((String)a[1],(float)a[2],Float::sum);yield null;}
            case "getStacksCopy"->List.of();
            default->null;
        });
        final FleetDataAPI data=proxy(FleetDataAPI.class,(m,a)->switch(m){
            case "getMembersListCopy","getSnapshot"->new ArrayList<>(ships);
            case "getOfficersCopy"->List.of();
            case "addFleetMember"->{ships.add((FleetMemberAPI)a[0]);yield null;}
            default->null;
        });
        final MutableCharacterStatsAPI stats=proxy(MutableCharacterStatsAPI.class,(m,a)->switch(m){
            case "getXP"->xp;
            case "getStoryPoints"->points;
            case "getLevel"->1;
            case "addXP"->{xp+=((Number)a[0]).longValue();yield null;}
            case "addStoryPoints"->{points+=((Number)a[0]).intValue();yield null;}
            default->null;
        });
        LocationAPI location;
        final CampaignFleetAPI fleet=proxy(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getCargo"->cargo;
            case "getFleetData"->data;
            case "getContainingLocation"->location;
            default->null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->fleet;
            case "getPlayerStats"->stats;
            case "getPersistentData"->saved;
            default->null;
        });
        Inventory(String id){ships.add(member(id));}
        static FleetMemberAPI member(String id){return proxy(FleetMemberAPI.class,(m,a)->m.equals("getId")?id:null);}
        List<Object> read(){
            return List.of(stats.getXP(),stats.getStoryPoints(),credits.get(),Map.copyOf(goods),
                    ships.stream().map(FleetMemberAPI::getId).toList());
        }
        // Controlled native first-victory deltas, not inferred from the loss packet.
        void loot(){applied++;xp+=1122;points++;credits.add(532);goods.put("fuel",22f);ships.add(member("won"));}
    }

    @Test void g16e14_20and14_43HostWinAfterUnusedSeatExpiryRetainsOnlyThePilotsNativeRewards()throws Exception{
        try(var f=new CoopCombatDisconnectedReturnTest.FourPlayer(2)){
            var h=new Inventory("H1");var a=new Inventory("A1");
            var original=a.read();
            Global.setSector(h.sector);
            var player=f.room.h.id();var guest=f.room.a.id();
            var battle=proxy(BattleAPI.class,(m,v)->m.equals("getSourceFleet")&&v[0]==h.ships.get(0)?h.fleet:null);
            var pilot=proxy(ShipAPI.class,(m,v)->switch(m){
                case "getFleetMember"->h.ships.get(0);case "getFleetMemberId"->"H1";
                case "isAlive"->true;case "getHitpoints","getMaxHitpoints"->100f;default->null;
            });
            var engine=proxy(CombatEngineAPI.class,(m,v)->switch(m){
                case "getShips"->List.of(pilot);
                case "isInCampaign","isCombatOver"->true;
                case "getWinningSideId"->0;
                default->null;
            });
            var rewards=new CoopSharedRewardService(f.net,f.room.h.session);
            rewards.bindRecoveryEncounter(battle,f.battle,Set.of(player,guest),"");
            set(f.host,"rewards",rewards);set(f.host,"recoveryBattle",battle);set(f.host,"recoveryRound",f.battle);
            set(f.host,"fleetCommandEngine",engine);
            invoke(f.host,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,player);
            invoke(f.host,"observeNativePilot",new Class<?>[]{CombatEngineAPI.class,String.class},engine,f.battle);
            assertEquals("H1",get(f.host,"pilotMember"));
            String sid=f.room.h.session.sessionId();
            var peer=f.clients.get(guest);
            assertTrue(peer.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",101));
            var oldRequest=command(f.room.a);
            assertEquals(f.battle,CoopMessages.parseFleetCommandRequest(oldRequest).battleId());
            f.host.observeDelegatedDrop(sid,guest,f.room.a.session.peerSessionId(),60000);
            f.disconnect(f.room.a,true);f.net.linkUp=false;
            f.room.now.set(60000);
            f.host.beforeHostGraceExpires(sid,guest,60000);
            assertFalse(f.model(f.host).isParticipant(guest));
            assertEquals(Set.of(player),rewards.boundRecoveryPlayers(battle));
            assertTrue(f.room.h.session.onChannelDisconnected());
            invoke(f.host,"publishAuthorityCombatTerminal",new Class<?>[]{CombatEngineAPI.class,long.class},engine,60001L);
            assertEquals("WIN",get(f.host,"pendingOutcome"));
            f.host.tickCampaign(h.sector,false,f.room.now.incrementAndGet());
            assertFalse((boolean)get(f.host,"localBattleActive"));
            assertEquals(Set.of(player),rewards.boundRecoveryPlayers(battle));
            var outcome=rewards.finishRecoveryRound(battle);
            assertEquals(1,outcome.size());assertEquals(guest,outcome.get(0).ownerPlayerId());
            assertTrue(outcome.get(0).isEmpty());
            var oldDismissal=HostedLoot52.dismiss(f.host,battle,player,h::loot);
            assertEquals(1,h.applied);
            assertEquals(List.of(1279L,5,657f,Map.of("fuel",22f,"supplies",21f),List.of("H1","won")),h.read());
            assertTrue(f.room.a.session.onChannelDisconnected());
            Global.setSector(a.sector);
            peer.tickCampaign(a.sector,false,f.room.now.incrementAndGet());
            assertFalse((boolean)get(peer,"localBattleActive"));
            Global.setSector(h.sector);
            f.room.h.session.hostAcceptGuest(new coop.session.CoopPlayerInfo(guest,"A"));
            String renewed=f.room.h.session.hostAcceptHandshakeForPeer(guest);
            assertNotEquals(sid,renewed);
            f.room.a.session.guestAcceptLobby(f.room.h.session.provisionalLobbyId(),new coop.session.CoopPlayerInfo(player,"H"));
            f.room.a.session.guestAcceptHandshake(renewed,f.room.h.session.peerRegistry().find(guest).orElseThrow().peerSessionId());
            f.net.connected.add(guest);f.net.linkUp=true;
            f.room.h.session.recordSeedLock(123,"seed","fp");f.room.a.session.recordSeedLock(123,"seed","fp");
            f.net.wire.clear();f.room.a.net.wire.clear();
            rewards.tick();
            Global.setSector(a.sector);
            var recipient=new CoopSharedRewardService(f.room.a.net,f.room.a.session);
            for(int i=0;i<2;i++){
                recipient.tick();
                for(var w:f.room.a.net.wire)if(w.m().type()==CoopMessages.Type.REWARD_POOL)rewardsForHost(h,a,rewards,w.m());
                f.room.a.net.wire.clear();
                for(var w:f.net.wire)if(w.to().equals(guest)&&w.m().type()==CoopMessages.Type.REWARD_POOL)recipient.handle(w.m());
                assertTrue(recipient.pendingPools().isEmpty());
                assertEquals(original,a.read());
                recipient=new CoopSharedRewardService(f.room.a.net,f.room.a.session);
            }
            var previous=h.read();
            Global.setSector(h.sector);
            var next=new CoopCombatAuthorityExit281Test.Engine();
            next.target="next-npc";
            h.location=a.location=proxy(LocationAPI.class,(m,v)->m.equals("getName")?"Corvus":null);
            var world=new CoopFleetCommandScopeBridgeTest.World();
            f.host.setCombatEntityMapper(world::entityId);
            var hostEngine=CombatEngineAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(
                    CombatEngineAPI.class.getClassLoader(),new Class<?>[]{CombatEngineAPI.class},
                    (p,m,v)->switch(m.getName()){
                        case "getShips","getFleetManager","isEntityInPlay","getPlayerShip"->m.invoke(world.engine,v);
                        default->m.invoke(next.api,v);
                    }));
            f.net.wire.clear();
            f.host.tickCampaign(h.sector,false,f.room.now.addAndGet(1000));
            f.host.onCombatFrame(hostEngine,f.room.now.incrementAndGet());
            assertTrue((boolean)get(f.host,"localBattleActive"));
            var current=f.model(f.host);
            assertNotNull(current);
            assertNotEquals(f.battle,current.battleId());
            assertEquals(renewed,current.sessionId());
            assertEquals(CoopBattleTransition.Phase.OFFERED,current.phase());
            assertEquals(1,f.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_BEGIN).count());
            // Delayed old picker and expired session notices must not mutate the new round.
            oldDismissal.coreUIDismissed();
            f.host.handle(CoopMessages.battleTransition(sid,1001,f.room.now.incrementAndGet(),
                    f.transition,f.battle,CoopMessages.BattleTransitionAction.RETURN_READY,"late","enemy","Corvus","npc")
                    .withSenderId(guest));
            assertSame(current,f.model(f.host));
            assertEquals(CoopBattleTransition.Phase.OFFERED,current.phase());
            assertEquals(1,h.applied);
            assertEquals(previous,h.read());assertEquals(original,a.read());
            var offer=CoopUnusedSeat53Test.last(f.room.h,CoopMessages.BattleTransitionAction.OFFER);
            Global.setSector(a.sector);
            peer.handle(offer);
            assertFalse(peer.acceptBattleInvitation(f.transition));
            assertTrue(peer.acceptBattleInvitation(current.transitionId()));
            var accept=CoopUnusedSeat53Test.last(f.room.a,CoopMessages.BattleTransitionAction.ACCEPT);
            assertEquals(current.transitionId(),CoopMessages.parseBattleTransition(accept).transitionId());
            Global.setSector(h.sector);
            f.host.handle(accept);
            assertTrue(current.acceptedParticipantPlayerIds().contains(guest));
            assertEquals(0,next.ends);
            assertEquals(CoopBattleTransition.Phase.STARTING,current.phase());
            var start=CoopUnusedSeat53Test.last(f.room.h,CoopMessages.BattleTransitionAction.START);
            var second=new CoopCombatAuthorityExit281Test.Engine();second.target=next.target;
            Global.setSector(a.sector);
            peer.handle(start);
            assertEquals(CoopBattleTransition.Phase.STARTING,f.model(peer).phase());
            peer.prepareCombatScene(second.api);
            peer.onCombatFrame(second.api,f.room.now.incrementAndGet());
            assertEquals(CoopBattleTransition.Phase.SCENE_READY,f.model(peer).phase());
            assertFalse(peer.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",f.room.now.get()));
            var ready=CoopUnusedSeat53Test.last(f.room.a,CoopMessages.BattleTransitionAction.SCENE_READY);
            Global.setSector(h.sector);
            f.host.handle(ready);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,current.phase());
            var commit=CoopUnusedSeat53Test.last(f.room.h,CoopMessages.BattleTransitionAction.COMMIT);
            Global.setSector(a.sector);
            peer.handle(commit);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,f.model(peer).phase());
            peer.onCombatFrame(second.api,f.room.now.incrementAndGet());
            assertEquals(current.battleId(),f.model(peer).battleId());
            Global.setSector(h.sector);
            world.add(guest,"A1",false);
            f.host.onCombatFrame(hostEngine,f.room.now.incrementAndGet());
            f.host.handle(oldRequest);
            f.host.onCombatFrame(hostEngine,f.room.now.incrementAndGet());
            assertEquals(List.of(),world.calls);
            Global.setSector(a.sector);
            assertTrue(peer.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",f.room.now.incrementAndGet()));
            var fresh=command(f.room.a);
            assertEquals(current.battleId(),CoopMessages.parseFleetCommandRequest(fresh).battleId());
            Global.setSector(h.sector);
            f.host.handle(fresh);
            assertEquals(CoopFleetCommand.Code.QUEUED,CoopMessages.parseFleetCommandResult(result(f.room.h)).code());
            f.host.onCombatFrame(hostEngine,f.room.now.incrementAndGet());
            var done=result(f.room.h);
            assertEquals(CoopFleetCommand.Code.APPLIED,CoopMessages.parseFleetCommandResult(done).code());
            f.host.handle(fresh);
            f.host.handle(oldRequest);
            f.host.onCombatFrame(hostEngine,f.room.now.incrementAndGet());
            assertEquals(List.of("normal:orderRetreat:A1"),world.calls);
            Global.setSector(a.sector);
            peer.handle(done);
            assertNull(get(peer,"pendingFleetCommand"));
            assertEquals(previous,h.read());assertEquals(original,a.read());
            assertEquals(1,h.applied);
            assertEquals(0,second.ends);assertEquals(0,next.ends);
            System.out.println("14-13 next SCENE_READY COMMIT current command "+world.calls+" old request ignored");
            System.out.println("14-13 new BEGIN after rejoin old="+f.battle+" new="+current.battleId()
                    +" phase="+current.phase()+" old picker inert H="+h.read()+" A="+a.read());
            System.out.println("14-20 14-43 H native callback="+h.applied+" H="+h.read()+" A before="+original+" A after="+a.read());
        }
    }
    private static CoopMessages.Message command(End seat){
        return seat.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_REQUEST)
                .reduce((x,y)->y).orElseThrow();
    }
    private static CoopMessages.Message result(End seat){
        return seat.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_RESULT)
                .reduce((x,y)->y).orElseThrow();
    }
    private static void rewardsForHost(Inventory h,Inventory a,CoopSharedRewardService rewards,CoopMessages.Message packet){
        Global.setSector(h.sector);
        try{rewards.handle(packet);}finally{Global.setSector(a.sector);}
    }
}

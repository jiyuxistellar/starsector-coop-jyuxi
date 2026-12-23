package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.fleet.CoopGuestMirrorHandle;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import exerelin.campaign.intel.specialforces.PlayerSpecialForcesIntel;
import exerelin.campaign.intel.specialforces.SpecialForcesManager;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI.TaskType;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.UUID;

import static coop.career.NexSpecialForcesCompositionTest.asset;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexSpecialForcesNavigationTest {
    @Test void nativeOrdersAcrossTwoSystemsRejectOldCardsAndFollowOnlyTheReconnectedOwner() throws Exception {
        try (var world=new NexFleetDispatchFixture()) {
            var secondSystem=world.system("second-system");
            world.systems.add(secondSystem);
            var port=world.port("home",Factions.PLAYER,true);
            var relay=world.port("relay",Factions.PLAYER,4,true,secondSystem);
            var ships=new LinkedHashMap<String,NexOwnedSpecialForces>();
            world.save.put("coop.nex.personalSpecialForces.v1",ships);
            setupNatives(port);
            var a=launch(world,port,"A");
            var b=launch(world,port,"B");
            ships.put(a.group(),a);
            ships.put(b.group(),b);
            var aOwner=new NexSpecialForcesCompositionTest.Inventory(port.getPrimaryEntity());
            var bOwner=new NexSpecialForcesCompositionTest.Inventory(relay.getPrimaryEntity());
            CoopGuestMirrorHandle.publish("A",aOwner.fleet);
            CoopGuestMirrorHandle.publish("B",bOwner.fleet);
            var commands=controller(world);
            assertEquals("已打开本队目的地", commands.execute("A",card(commands,"A",a.group(),"NAVIGATION"),"NAVIGATION"));
            var oldPatrol=card(commands,"A",world.system.getId(),"PATROL_SYSTEM");
            assertEquals("已更新本人的特遣队航线或整编地点",commands.execute("A",oldPatrol,"PATROL_SYSTEM"));
            assertSame(world.system.getCenter(),a.getRouteAI().getCurrentTask().getEntity());
            var oldTeam=card(commands,"A",a.group(),"UNSTICK");
            assertEquals("本队正在跟随本人舰队",commands.execute("B",card(commands,"B",b.group(),"FOLLOW"),"FOLLOW"));
            assertSame(bOwner.fleet,b.getRouteAI().getCurrentTask().getEntity());
            var bTask=b.getRouteAI().getCurrentTask();
            var newPatrol=card(commands,"A",secondSystem.getId(),"PATROL_SYSTEM");
            assertEquals("已更新本人的特遣队航线或整编地点",commands.execute("A",newPatrol,"PATROL_SYSTEM"));
            assertSame(secondSystem.getCenter(),a.getRouteAI().getCurrentTask().getEntity());
            assertEquals("舰队、停靠或资产情况已变化",commands.execute("A",oldPatrol,"PATROL_SYSTEM"));
            assertEquals("舰队、停靠或资产情况已变化",commands.execute("A",oldTeam,"UNSTICK"));
            assertSame(secondSystem.getCenter(),a.getRouteAI().getCurrentTask().getEntity());
            assertSame(bTask,b.getRouteAI().getCurrentTask());
            assertEquals("已按本队原目标恢复航线",commands.execute("A",card(commands,"A",a.group(),"UNSTICK"),"UNSTICK"));
            assertSame(secondSystem,a.liveFleet().getContainingLocation());
            assertSame(secondSystem.getCenter(),a.getRouteAI().getCurrentTask().getEntity());
            var guard=card(commands,"A",relay.getId(),"ORBIT_PORT");
            assertEquals("仅本人可以操作",commands.execute("B",guard,"ORBIT_PORT"));
            assertEquals("已更新本人的特遣队航线或整编地点",commands.execute("A",guard,"ORBIT_PORT"));
            assertEquals(TaskType.WAIT_ORBIT,a.getRouteAI().getCurrentTaskType());
            assertSame(relay.getPrimaryEntity(),a.getRouteAI().getCurrentTask().getEntity());
            assertEquals("已更新本人的特遣队航线或整编地点",
                    commands.execute("A",card(commands,"A",relay.getId(),"SUPPORT_PORT"),"SUPPORT_PORT"));
            assertSame(relay,a.support());
            assertSame(port,b.support());

            CoopGuestMirrorHandle.clearIfSame("B",bOwner.fleet);
            var restored=controller(world);
            restored.advance();
            assertSame(bTask,b.getRouteAI().getCurrentTask());
            var bReturn=new NexSpecialForcesCompositionTest.Inventory(port.getPrimaryEntity());
            CoopGuestMirrorHandle.publish("B",bReturn.fleet);
            restored.advance();
            assertSame(bReturn.fleet,b.getRouteAI().getCurrentTask().getEntity());
            assertSame(relay.getPrimaryEntity(),a.getRouteAI().getCurrentTask().getEntity());
            assertEquals("已打开本队目的地",restored.execute("A",card(restored,"A",a.group(),"NAVIGATION"),"NAVIGATION"));
            assertEquals("舰队、停靠或资产情况已变化",restored.execute("A",guard,"ORBIT_PORT"));
        }
    }

    @Test void reorganizationOfOneOriginalShipDebitsOnlyItsOwnerAndResumesAfterRejoin() throws Exception {
        try (var world=new NexFleetDispatchFixture()) {
            var port=world.port("support",Factions.PLAYER,true);
            setupNatives(port);
            var a=launch(world,port,"A");
            var b=launch(world,port,"B");
            var ships=new LinkedHashMap<String,NexOwnedSpecialForces>();
            ships.put(a.group(),a);
            ships.put(b.group(),b);
            world.save.put("coop.nex.personalSpecialForces.v1",ships);
            var aOwner=new NexSpecialForcesCompositionTest.Inventory(port.getPrimaryEntity());
            var bOwner=new NexSpecialForcesCompositionTest.Inventory(port.getPrimaryEntity());
            CoopGuestMirrorHandle.publish("A",aOwner.fleet);
            CoopGuestMirrorHandle.publish("B",bOwner.fleet);
            publishProfile("A",100_000);
            publishProfile("B",100_000);
            try {
                var vessel=a.getFlagship();
                a.reportShipDeath(vessel);
                a.inventory().getFleetData().removeFleetMember(vessel);
                int price=PlayerSpecialForcesIntel.getReviveCost(vessel);
                assertTrue(price>0);
                var actions=controller(world);
                assertEquals("已登记本人特遣队操作", actions.execute("A",card(actions,"A",a.group(),"CONFIGURE"),"CONFIGURE"));
                var rebuild=card(actions,"A",a.originalId(vessel),"REVIVE");
                assertEquals("仅本人可以操作",actions.execute("B",rebuild,"REVIVE"));
                assertEquals("已登记本人特遣队操作",actions.execute("A",rebuild,"REVIVE"));
                actions.advance();
                var debit=world.book.pending("A").get(0);
                assertEquals(-price,debit.quantity());
                assertTrue(world.book.pending("B").isEmpty());
                var local=new CareerTransfers(new LinkedHashMap<>(),"A");
                assertEquals("APPLIED",local.apply("A",debit,aOwner.fleet));
                assertEquals("APPLIED",local.apply("A",debit,aOwner.fleet));
                assertEquals(100_000-price,aOwner.wallet.get());
                assertEquals(100_000,bOwner.wallet.get());
                world.book.acknowledge("B",debit.id(),"APPLIED");
                actions.advance();
                assertTrue(a.lost(vessel));
                world.book.acknowledge("A",debit.id(),"APPLIED");
                world.reload();
                controller(world).advance();
                assertFalse(a.lost(vessel));
                assertSame(vessel,a.getFlagship());
                assertEquals(1,a.inventory().getFleetData().getMembersListCopy().size());
                assertEquals(vessel.getRepairTracker().getMaxCR(),vessel.getRepairTracker().getCR());
                assertEquals(1,b.inventory().getFleetData().getMembersListCopy().size());
                assertTrue(world.book.pending("A").isEmpty());
                controller(world).advance();
                assertEquals(100_000-price,aOwner.wallet.get());
            } finally { CoopGuestSnapshotStore.clear(); }
        }
    }

    static void setupNatives(MarketAPI port) {
        Global.setFactory(proxy(FactoryAPI.class,(key,args) -> "createEmptyFleet".equals(key)
                ? new NexSpecialForcesCompositionTest.Inventory(port.getPrimaryEntity()).fleet : null));
        new SpecialForcesManager().init();
    }

    static NexOwnedSpecialForces launch(NexFleetDispatchFixture world,MarketAPI port,String owner) throws Exception {
        var group=new NexOwnedSpecialForces(port,owner,UUID.randomUUID().toString());
        assertTrue(group.launch(asset(owner,"beta_core",true,world.factions.get(Factions.PLAYER))));
        var inventory=group.inventory();
        setField(RouteManager.RouteData.class,group.getRoute(),"activeFleet",inventory);
        setField(PlayerSpecialForcesIntel.class,group,"fleet",inventory);
        setField(PlayerSpecialForcesIntel.class,group,"isAlive",true);
        setField(PlayerSpecialForcesIntel.class,group,"waitingForSpawn",false);
        return group;
    }

    private static void setField(Class<?> type,Object target,String field,Object value) throws Exception {
        var member=type.getDeclaredField(field);
        member.setAccessible(true);
        member.set(target,value);
    }

    static NexPersonalSpecialForces controller(NexFleetDispatchFixture world) {
        return new NexPersonalSpecialForces(world.sector,"H",world.book,(actor,market) -> true);
    }

    static CareerBoard.Card card(NexPersonalSpecialForces commands,String actor,String target,String action) {
        return commands.cards(actor).stream().filter(c -> target.equals(c.target())
                && c.choices().stream().anyMatch(choice -> action.equals(choice.id()))).findFirst().orElseThrow();
    }

    static void publishProfile(String player,float amount) {
        var snapshot=new CoopGuestSnapshot();
        snapshot.setPlayerId(player);
        snapshot.setSessionId("task-force-rebuild");
        snapshot.setCredits(amount);
        CoopGuestSnapshotStore.publish(player,snapshot);
    }
}

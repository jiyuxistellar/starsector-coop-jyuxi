package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.combat.CoopBattleBridge;
import coop.net.*;
import coop.session.CoopPlayerInfo;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native singleton hooks must remain available even without a shared combat transition. */
class CoopHostSoloRewardContext295Test {
    @BeforeAll static void initialize() throws Exception { CoopD11BDRecoveryTest.initialize(); }
    @TestFactory Collection<DynamicTest> everyRoomSizeKeepsHostNativeRecoveryLootAndRepairContext(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(boolean recover:List.of(false,true)){
            int players=count;tests.add(DynamicTest.dynamicTest(players+"p host native solo recover="+recover,()->nativeFlow(players,recover)));
        }
        return tests;
    }
    void nativeFlow(int count,boolean recover) throws Exception {
        try(var world=new CoopD11BDRecoveryTest.World()){
            for(int i=2;i<count;i++){
                String id="g"+i;world.session.hostAcceptGuest(new CoopPlayerInfo(id,"Guest "+i),3);
                world.session.hostAcceptHandshakeForPeer(id);
            }
            world.session.recordSeedLock(123,"seed","fp");
            var sent=new ArrayList<CoopMessages.Message>();
            var net=new CoopNetService(){
                public CoopConnectionRole role(){return CoopConnectionRole.HOST;}
                public boolean isConnected(){return true;}
                public boolean sendToPeerIfConnected(String player,CoopMessages.Message message){sent.add(message);return true;}
            };
            var picked=new AtomicReference<List<FleetMemberAPI>>();var picker=new AtomicReference<FleetMemberPickerListener>();
            var cargoClosed=new AtomicInteger();var cargoOpened=new AtomicInteger();var loot=new AtomicReference<CoreInteractionListener>();
            var shown=new AtomicBoolean(true);
            var visual=api(VisualPanelAPI.class,(m,a)->{if(m.equals("showLoot")){cargoOpened.incrementAndGet();loot.set((CoreInteractionListener)a[a.length-1]);}return null;});
            var real=api(InteractionDialogAPI.class,(m,a)->switch(m){
                case "getPlugin" -> world.menu;
                case "getVisualPanel" -> visual;
                case "showFleetMemberRecoveryDialog" -> { picker.set((FleetMemberPickerListener)a[a.length-1]);yield null; }
                case "dismiss" -> { shown.set(false);yield null; }
                default -> null;
            });
            var campaign=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")&&shown.get()?real:null);
            var sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPlayerFleet" -> world.player;
                case "getCampaignUI" -> campaign;
                case "getPersistentData" -> world.saved;
                default -> null;
            });
            Global.setSector(sector);
            try(var bridge=new CoopBattleBridge(net,world.session,()->1_000L,new CoopSharedPauseCoordinator())){
                assertEquals(Set.of(world.session.localPlayerId()),bridge.rewardPlayers(real),"a genuine native solo encounter belongs only to the host");
                var service=bridge.sharedRewards(real);
                assertNotNull(service,"a missing shared model must not bypass native repair/recovery interception");
                var wrapped=CoopNativeRewardHooks.bind(world.menu,real);var hull=world.ship("solo-hull",false,false);
                CoopNativeRewardHooks.run(world.menu,real,service,bridge.rewardPlayers(real),OptionId.RECOVERY_SELECT,"",()->
                        wrapped.showFleetMemberRecoveryDialog("Native recovery",new ArrayList<>(List.of(hull)),new FleetMemberPickerListener(){
                            public void pickedFleetMembers(List<FleetMemberAPI> ships){picked.set(ships);world.owned.addAll(ships);}
                            public void cancelledFleetMemberPicking(){picked.set(List.of());}
                        }));
                assertNotNull(picker.get());assertNull(picked.get());assertTrue(CoopRewardUiGuard.active(real));
                if(recover)picker.get().pickedFleetMembers(List.of(hull));else picker.get().cancelledFleetMemberPicking();
                assertEquals(recover?List.of(hull):List.of(),picked.get());assertEquals(recover?List.of(hull):List.of(),world.owned);
                assertFalse(CoopRewardUiGuard.active(real));
                CoopNativeRewardHooks.run(world.menu,real,service,bridge.rewardPlayers(real),OptionId.CONTINUE_LOOT,"",()->
                        wrapped.getVisualPanel().showLoot("Native loot",world.cargo,true,cargoClosed::incrementAndGet));
                assertEquals(1,cargoOpened.get());assertEquals(0,cargoClosed.get());assertTrue(CoopRewardUiGuard.active(real));
                loot.get().coreUIDismissed();assertEquals(1,cargoClosed.get());assertFalse(CoopRewardUiGuard.active(real));
                CoopNativeRewardHooks.run(world.menu,real,service,bridge.rewardPlayers(real),OptionId.LEAVE,"",wrapped::dismiss);
                assertFalse(shown.get());assertEquals(0,world.pools(),"single-player native cargo/recovery is not converted to a multiplayer pool");
                assertTrue(sent.stream().noneMatch(m->m.type()==CoopMessages.Type.REWARD_POOL),"absent guests cannot get a reward notice from the host's native choices");
            }
        }
    }
}

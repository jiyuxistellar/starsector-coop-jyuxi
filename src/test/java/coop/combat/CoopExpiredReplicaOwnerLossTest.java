package coop.combat;

import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import coop.net.CoopMessages;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** F30. Actual bridge transition, deployment entry and replica teardown, simulated native campaign. */
class CoopExpiredReplicaOwnerLossTest {
    @ParameterizedTest @CsvSource({"2,EARLY","3,EARLY","2,LATE","3,LATE","2,SWAPPED","3,DISPLACED","2,OTHER","3,DARK","3,UNPROVEN","2,FOREIGN","2,DETACHED"})
    void guestMissesLossDuringGraceThenOriginalEngineClosesWithoutWriting(int count,String path)throws Exception{
        var prior=Global.getCombatEngine();
        try(var f=new CoopCombatDisconnectedReturnTest.FourPlayer(count)){
            var a=f.room.a;String aid=a.id();var b=f.clients.get(aid);var h=f.room.h;
            var entry=new AtomicReference<BattleAPI>();
            var map=api(LocationAPI.class,(m,x)->m.equals("getName")?"Corvus":null);
            var fleet=api(CampaignFleetAPI.class,(m,x)->switch(m){case "getContainingLocation"->map;case "getBattle"->entry.get();default->null;});
            int[] effects={0,0,0};var enemy=CoopCombatAuthorityExit281Test.enemy("npc");
            var original=api(BattleAPI.class,(m,x)->switch(m){
                case "finish"->{assertEquals(BattleAPI.BattleSide.NO_JOIN,x[0]);assertEquals(false,x[1]);effects[1]++;yield null;}
                case "getPlayerCombined"->fleet;
                case "leave"->{assertSame(fleet,x[0]);entry.set(null);yield null;}
                case "isDone"->effects[1]==1;
                case "isInvolved"->!path.equals("DETACHED") && entry.get()!=null && x[0]==fleet;
                case "getPlayerSide"->List.of(fleet);
                case "getNonPlayerCombined"->path.equals("OTHER")?CoopCombatAuthorityExit281Test.enemy("npc"):enemy;default->null;
            });
            var engine=api(CombatEngineAPI.class,(m,x)->switch(m){
                case "isInCampaign"->true;
                case "getContext"->new BattleCreationContext(fleet,FleetGoal.ATTACK,enemy,FleetGoal.ESCAPE);
                case "endCombat"->{assertNull(x[1],"replica teardown cannot award a native winner");effects[0]++;yield null;}
                case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
                case "getCombatUI"->api(CombatUIAPI.class,(n,y)->null);default->null;
            });
            var context=api(FleetEncounterContextPlugin.class,(m,x)->m.equals("getBattle")?original:null);
            var plugin=api(InteractionDialogPlugin.class,(m,x)->m.equals("getContext")?context:null);
            var dialog=api(InteractionDialogAPI.class,(m,x)->switch(m){
                case "getPlugin"->plugin;case "dismiss"->{effects[2]++;yield null;}default->null;
            });
            var current=new AtomicReference<InteractionDialogAPI>(path.equals("DARK")?null:dialog);
            var ui=api(CampaignUIAPI.class,(m,x)->m.equals("getCurrentInteractionDialog")&&effects[2]==0?current.get():null);
            Global.setSector(api(SectorAPI.class,(m,x)->switch(m){
                case "getPlayerFleet"->fleet;case "getPersistentData"->f.room.saved;case "getCampaignUI"->ui;default->null;
            }));
            invoke(b,"ensureAuthorityEngineReplica",new Class<?>[]{CombatEngineAPI.class,String.class},engine,f.battle);
            invoke(b,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,aid);
            Global.setCombatEngine(engine);
            if(path.equals("EARLY"))entry.set(original);
            b.prepareCombatScene(engine);
            assertSame(engine,get(b,"deploymentEntryEngine"));
            var listener=get(b,"deploymentEntry");assertNotNull(listener);
            var foreign=api(BattleAPI.class,(m,x)->switch(m){
                case "getPlayerCombined"->fleet;
                case "leave"->throw new AssertionError("never leave a different battle");
                case "getNonPlayerCombined"->enemy;
                case "finish"->throw new AssertionError("never release a different battle");default->null;
            });
            if(!path.equals("UNPROVEN"))entry.set(path.equals("SWAPPED")?foreign:original);
            if(path.equals("DISPLACED"))current.set(api(InteractionDialogAPI.class,(m,x)->null));
            if(path.equals("DARK"))current.set(dialog);
            b.prepareCombatScene(engine);
            assertSame(listener,get(b,"deploymentEntry"));
            var journal=(CoopCombatParticipantJournal)get(f.host,"participantJournal");
            for(boolean lost:List.of(false,true)){
                var ship=api(ShipAPI.class,(m,x)->switch(m){
                    case "getHitpoints"->lost?0f:45f;case "getMaxHitpoints"->100f;
                    case "getCurrentCR"->.61f;case "isHulk"->lost;default->null;
                });
                journal.observe(List.of(ship),ignored->new CoopBattleEntityId(aid,lost?"lost":"damaged").wireKey());
            }
            for(var guest:f.guests)f.disconnect(guest,true);
            f.net.linkUp=false;a.net.online=false;f.room.now.addAndGet(12000);
            f.host.onCombatFrame(f.nativeHost.engine,f.room.now.get());
            f.host.onPlayerEngagement("LOSS");
            invoke(f.host,"endLocalBattle",new Class<?>[]{String.class},"LOSS");
            assertEquals(CoopBattleTransition.Phase.CLOSED,f.model(f.host).phase());
            var receipts=f.net.wire.stream().map(Wire::m).filter(msg->msg.type()==CoopMessages.Type.ALLY_BATTLE_RESULT)
                    .map(CoopMessages::parseAllyBattleResult).filter(row->row.outcome().ownerPlayerId().equals(aid)).toList();
            assertEquals(1,receipts.size());
            var row=receipts.get(0);assertEquals("shared:"+f.battle+":"+aid,row.ledgerId());assertEquals(h.id(),row.pilotPlayerId());
            assertEquals(List.of("lost"),row.outcome().destroyedMemberIds());
            assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("damaged",.45f,.61f)),row.outcome().survivors());
            b.onCombatFrame(engine,f.room.now.get());assertEquals(0,effects[0]);
            f.room.now.addAndGet(52000);a.net.wire.clear();a.session.onChannelDisconnected();
            if(path.equals("FOREIGN"))Global.setCombatEngine(f.nativeHost.engine);
            for(int i=0;i<4;i++)b.onCombatFrame(engine,f.room.now.addAndGet(1));
            if(!Set.of("EARLY","LATE").contains(path)){
                assertArrayEquals(new int[3],effects);
                assertTrue((boolean)get(b,"localBattleActive"));assertTrue(a.net.wire.isEmpty());return;
            }
            assertEquals(1,effects[0],"release only the expiring replica, never its host journal");
            for(int i=0;i<2;i++)assertTrue(b.onSharedGuestSettlement(dialog,null));
            assertArrayEquals(new int[]{1,0,0},effects);
            assertTrue(b.needsOriginalSceneForSave());
            var settings=Global.getSettings();
            try {
                Global.setCombatEngine(null);
                Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,x)->m.equals("getCurrentState")?com.fs.starfarer.api.GameState.CAMPAIGN:null));
                invoke(b,"observeCancelledReturn",new Class<?>[]{SectorAPI.class},Global.getSector());
            }finally{Global.setSettings(settings);}
            assertArrayEquals(new int[]{1,1,1},effects);assertFalse((Boolean)get(b,"localBattleActive"));
            assertTrue(a.net.wire.isEmpty());assertFalse(f.room.saved.containsKey("coop.sharedRewardPools.v1"));
            invoke(f.host,"endLocalBattle",new Class<?>[]{String.class},"LOSS");
            assertEquals(1,f.net.wire.stream().map(Wire::m).filter(msg->msg.type()==CoopMessages.Type.ALLY_BATTLE_RESULT)
                    .map(CoopMessages::parseAllyBattleResult).filter(item->item.ledgerId().equals(row.ledgerId())).count());
        }finally{Global.setCombatEngine(prior);}
    }
}

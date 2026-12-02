package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual continuation controller and native-option wrapper; no live multiplayer or renderer. */
class CoopInitiatorLootFlowTest {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    private SectorAPI previous;
    @BeforeEach void setup() { previous=Global.getSector();settings.setup(); }
    @AfterEach void reset() { settings.reset();Global.setSector(previous); }

    @TestFactory Collection<DynamicTest> eachInitiatorChoosesActualLootStageWithTwoToFourPlayers() {
        var cases=new ArrayList<DynamicTest>();
        for(int total=2;total<=4;total++)for(int owner=0;owner<total-1;owner++)
            for(var choice:List.of(OptionId.RECOVERY_CONTINUE,OptionId.CONTINUE_LOOT,OptionId.LOOT_THEN_LEAVE,OptionId.CONTINUE_LEAVE)) {
                int count=total,index=owner;
                cases.add(DynamicTest.dynamicTest("players="+count+" initiator="+owner+" option="+choice,()->{
                    try(var r=new Rig()) {
                        var peers=List.of(r.a,r.b,r.c);
                        for(int absent=count-1;absent<peers.size();absent++) {
                            r.h.session.removePeer(peers.get(absent).id());r.h.net.connected.remove(peers.get(absent).id());
                        }
                        assertEquals(count-1,r.h.session.peerRegistry().snapshot().size());
                        var initiator=List.of(r.a,r.b,r.c).get(index);var ui=new CoopD11BFContinuationTest.UI();
                        ui.options.clear();ui.options.add(choice);ui.wrapper.attachExisting(ui.dialog);
                        var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
                        assertTrue(controller.offerCopy(ui.dialog,initiator.id()),"actual postbattle loot option must reach initiator without host click");
                        assertTrue(controller.blocks(ui.dialog));assertEquals(Set.of("coop.awaitInitiator"),ui.options);
                        var offer=r.h.net.wire.get(0);assertEquals(initiator.id(),offer.to());
                        assertEquals(List.of(choice.name()),CoopCombatEngineReplica.unpack(CoopMessages.payload(offer.m()).requiredString("choices")));
                        var guest=new CoopEncounterContinuation(initiator.net,initiator.session);guest.handle(offer.m());
                        var popup=new AtomicReference<InteractionDialogPlugin>();var options=new LinkedHashSet<Object>();var dismissed=new AtomicInteger();
                        var panel=api(OptionPanelAPI.class,(m,a)->{if(m.equals("addOption"))options.add(a[1]);return null;});
                        var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->popup.get();case "getOptionPanel"->panel;case "getTextPanel"->api(TextPanelAPI.class,(method,args)->null);case "dismiss"->{dismissed.incrementAndGet();yield null;}default->null;});
                        var campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "showInteractionDialog"->{popup.set((InteractionDialogPlugin)a[0]);popup.get().init(dialog);yield true;}case "getCurrentInteractionDialog"->popup.get()==null?null:dialog;default->null;});
                        guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null));
                        assertNotNull(popup.get());assertEquals(Set.of(choice),options);assertEquals(0,ui.menu.calls,"offering never executes native loot");
                        popup.get().optionSelected("发起者明确选择",choice);assertEquals(1,dismissed.get());
                        var selection=initiator.net.wire.get(0).m();controller.handle(selection);controller.handle(selection);
                        assertEquals(1,ui.menu.calls,"reliable retries cannot grant/advance native reward twice");
                        assertFalse(controller.blocks(ui.dialog));assertFalse(controller.offerCopy(ui.dialog,initiator.id()),"unchanged native stage cannot mint another token");
                    }
                }));
            }
        return cases;
    }

    @Test void nextNativeLootMenuGetsFreshTokenButOldSelectionsNeverReplay() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
            controller.offerCopy(ui.dialog,r.a.id());String first=token(r);
            var leave=CoopD11BFContinuationTest.choice(r,r.a.id(),first,"LET_THEM_GO");controller.handle(leave);
            assertEquals(1,ui.menu.calls);
            ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()),"same native dialog must advance from pursuit to loot without a host click");
            String second=token(r);assertNotEquals(first,second);
            controller.handle(leave);assertEquals(1,ui.menu.calls);assertTrue(controller.blocks(ui.dialog));
            controller.handle(CoopD11BFContinuationTest.choice(r,r.b.id(),second,"CONTINUE_LOOT"));assertEquals(1,ui.menu.calls);
            var pick=CoopD11BFContinuationTest.choice(r,r.a.id(),second,"CONTINUE_LOOT");controller.handle(pick);controller.handle(pick);
            assertEquals(2,ui.menu.calls);assertFalse(controller.offerCopy(ui.dialog,r.a.id()));
            ui.options.clear();ui.options.add(OptionId.CONTINUE_LEAVE);
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()));String third=token(r);assertNotEquals(second,third);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),third,"CONTINUE_LEAVE"));assertEquals(3,ui.menu.calls);
        }
    }

    @Test void actualBridgeObservesLootOnlyReturnedMenuAndBlocksHostManualChoice() throws Exception {
        try(var r=new Rig()) {
            r.h.session.recordSeedLock(123,"seed","fp");var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
            var ui=new CoopD11DFNativePursuitTest.UI(r,false,true);ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            var player=ui.sector.getPlayerFleet();var enemy=ui.battle.getNonPlayerCombined();
            var validBattle=api(BattleAPI.class,(m,a)->switch(m){
                case "isPlayerInvolved","isInvolved"->true;
                case "getPlayerCombined"->player;case "getNonPlayerCombined"->enemy;
                case "getPlayerSide","getPlayerSideSnapshot"->List.of(player);
                case "getNonPlayerSide","getNonPlayerSideSnapshot"->List.of(enemy);
                default->null;
            });
            var nativeMenu=new CoopD11DERegressionTest.NativeMenu(validBattle);ui.plugin.set(nativeMenu);
            ((Map<InteractionDialogAPI,String>)get(bridge,"encounterDialogInitiators")).put(ui.dialog,r.a.id());
            bridge.observeReturnedPursuit(ui.sector);
            assertInstanceOf(CoopFleetInteractionDialogWrapper.class,ui.plugin.get());assertEquals(Set.of("coop.awaitInitiator"),ui.options);
            ui.plugin.get().optionSelected("房主不得代选",OptionId.CONTINUE_LOOT);assertEquals(0,nativeMenu.calls);
            var message=r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).findFirst().orElseThrow();
            assertEquals(r.a.id(),message.to());
            bridge.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),CoopMessages.payload(message.m()).requiredString("token"),"CONTINUE_LOOT"));
            assertEquals(1,nativeMenu.calls);
        }
    }

    @Test void nativeFreeLootOptionsRemainUsableButCustomConfirmationIsNeverBypassed() {
        try(var rig=new Rig()) {
        new CoopD11DFNativePursuitTest.UI(rig,false,true);
        var actual=new FleetInteractionDialogPluginImpl();var nativeWrapper=new CoopFleetInteractionDialogWrapper(actual,null);
        var panel=api(OptionPanelAPI.class,(m,a)->m.equals("optionHasConfirmDelegate")?true:null);
        var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getOptionPanel")?panel:null);nativeWrapper.attachExisting(dialog);
        var custom=new CoopFleetInteractionDialogWrapper(new CoopD11BFContinuationTest.Menu(null),null);custom.attachExisting(dialog);
        for(var option:List.of(OptionId.RECOVERY_CONTINUE,OptionId.CONTINUE_LOOT,OptionId.LOOT_THEN_LEAVE,OptionId.CONTINUE_LEAVE)) {
            assertTrue(nativeWrapper.canRelayContinuationOption(option),"stock option lookup is not a confirmation delegate");
            assertFalse(custom.canRelayContinuationOption(option),"mod-defined confirmation remains local and guarded");
        }
        assertFalse(nativeWrapper.canRelayContinuationOption(OptionId.RECOVERY_SELECT),"never remotely open a host fleet picker");
        }
    }

    @Test void hostInitiatorStaysNativeAndUnrelatedGuestShoppingIsNeverReplaced() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
            assertFalse(controller.offerCopy(ui.dialog,r.h.id()));assertTrue(r.h.net.wire.isEmpty());assertEquals(Set.of(OptionId.CONTINUE_LOOT),ui.options);
            controller.offerCopy(ui.dialog,r.a.id());var guest=new CoopEncounterContinuation(r.a.net,r.a.session);guest.handle(r.h.net.wire.get(0).m());
            var unrelated=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("setPlugin")||m.equals("dismiss"))fail("unrelated shopping UI must stay open");return null;});
            var campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->unrelated;case "isShowingDialog"->true;case "showInteractionDialog"->throw new AssertionError("do not replace shopping UI");default->null;});
            guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null));assertTrue(r.a.net.wire.isEmpty());
        }
    }

    @Test void lootSelectionRequiresCurrentInitiatorLeaseAndSession() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);controller.offerCopy(ui.dialog,r.a.id());String old=token(r);
            r.h.session.hostAcceptHandshakeForPeer(r.a.id());r.h.session.peerRegistry().recordSeedLock(r.a.id(),123,"seed","fp");controller.tick(null);String fresh=token(r);assertNotEquals(old,fresh);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),old,"CONTINUE_LOOT"));assertEquals(0,ui.menu.calls);
            var wrong=CoopD11BFContinuationTest.choice(r,r.a.id(),fresh,"CONTINUE_LOOT");controller.handle(new CoopMessages.Message(wrong.type(),"wrong-session",wrong.seq(),wrong.sentAtMillis(),wrong.payloadJson(),wrong.senderId()));assertEquals(0,ui.menu.calls);
            controller.handle(wrong);controller.handle(wrong);assertEquals(1,ui.menu.calls);
        }
    }

    @Test void malformedMixedOrEmptyOfferCannotSealTokenBeforeValidLootStage() throws Exception {
        try(var r=new Rig()) {
            for(var invalid:List.of(List.of("ENGAGE","CONTINUE_LOOT"),List.<String>of())) {
                var guest=new CoopEncounterContinuation(r.a.net,r.a.session);
                var bad=new org.json.JSONObject(Map.of("action","OFFER","token","one-stage","target","enemy","choices",CoopCombatEngineReplica.pack(invalid)));
                guest.handle(new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,r.h.session.sessionId(),1,1,bad.toString(),r.h.id()));
                bad.put("choices",CoopCombatEngineReplica.pack(List.of("CONTINUE_LOOT")));
                guest.handle(new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,r.h.session.sessionId(),2,2,bad.toString(),r.h.id()));
                var shown=new AtomicInteger();
                var campaign=api(CampaignUIAPI.class,(m,a)->{if(m.equals("showInteractionDialog")){shown.incrementAndGet();return true;}return null;});
                guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null));
                assertEquals(1,shown.get(),"invalid stage never consumes a valid retry token");
            }
        }
    }

    @Test void sameDialogAndSameMenuForNewBattleHaveFreshAuthorityTokenWithoutReturnCallback() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);assertTrue(controller.offerCopy(ui.dialog,r.a.id()));
            String first=token(r);var prior=CoopD11BFContinuationTest.choice(r,r.a.id(),first,"CONTINUE_LOOT");controller.handle(prior);
            assertEquals(1,ui.menu.calls);assertFalse(controller.offerCopy(ui.dialog,r.a.id()),"same native generation is sealed");
            ui.battle=api(BattleAPI.class,(m,a)->null);
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()),"new battle in reused native dialog is a new encounter stage");
            String next=token(r);assertNotEquals(first,next);
            controller.handle(prior);assertEquals(1,ui.menu.calls,"old battle token never drives the new native stage");
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),next,"CONTINUE_LOOT"));assertEquals(2,ui.menu.calls);
        }
    }

    @Test void realBattleReturnStartsFreshRoundEvenWhenNativeBattleAndMenuAreReused() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);controller.onBattleReturned(ui.dialog,"first-real-scene");controller.offerCopy(ui.dialog,r.a.id());String old=token(r);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),old,"CONTINUE_LOOT"));assertEquals(1,ui.menu.calls);
            assertFalse(controller.offerCopy(ui.dialog,r.a.id()));controller.onBattleReturned(ui.dialog,"next-real-scene");
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()),"real returned-engagement callback advances reused native encounter");
            String next=token(r);assertNotEquals(old,next);assertEquals(1,ui.menu.calls,"returning and offering never chooses loot automatically");
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),next,"CONTINUE_LOOT"));assertEquals(2,ui.menu.calls);
        }
    }

    @Test void replacedNativeBattleRejectsInFlightOldStageAndWaitsForFreshIntent() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);controller.offerCopy(ui.dialog,r.a.id());String old=token(r);
            ui.battle=api(BattleAPI.class,(m,a)->null);ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),old,"CONTINUE_LOOT"));
            assertEquals(0,ui.menu.calls);assertEquals(Set.of(OptionId.CONTINUE_LOOT),ui.options,"old stage must not overwrite replacement menu");
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()));String next=token(r);assertNotEquals(old,next);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),next,"CONTINUE_LOOT"));assertEquals(1,ui.menu.calls);
        }
    }

    @TestFactory Collection<DynamicTest> replacementNativeLootOnlyDialogRebindsKnownSharedEncounter() {
        var cases=new ArrayList<DynamicTest>();
        for(boolean station:List.of(false,true))for(int owner=0;owner<3;owner++) {
            int index=owner;
            cases.add(DynamicTest.dynamicTest("replaced loot station="+station+" initiator="+owner,()->{
                try(var r=new Rig()) {
                    r.h.session.recordSeedLock(123,"seed","fp");var bridge=CoopD11BQPursuitTest.fresh(r.h,r);var initiator=List.of(r.a,r.b,r.c).get(index);
                    String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
                    set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),initiator.id(),true));
                    set(bridge,"sharedEncounterInitiator",initiator.id());
                    ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add(station?"guard":"npc");
                    ((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(api(BattleAPI.class,(m,a)->null));
                    var ui=new CoopD11DFNativePursuitTest.UI(r,station,true);ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
                    set(bridge,"localBattleId",id);bridge.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));
                    bridge.observeReturnedPursuit(ui.sector);
                    assertInstanceOf(CoopFleetInteractionDialogWrapper.class,ui.plugin.get());assertEquals(Set.of("coop.awaitInitiator"),ui.options);
                    var offer=r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).findFirst().orElseThrow();
                    assertEquals(initiator.id(),offer.to());assertEquals(Set.of(r.h.id(),initiator.id()),bridge.rewardPlayers(ui.dialog));
                }
            }));
        }
        return cases;
    }

    @Test void changedContextWithSameBattleCannotAcceptOldInFlightSelection() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            var contextRef=new AtomicReference<Object>(ui.menu.getContext());
            var menu=new CoopD11BFContinuationTest.Menu(null){@Override public Object getContext(){return contextRef.get();}};
            var wrapper=new CoopFleetInteractionDialogWrapper(menu,null);
            var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->wrapper;case "getOptionPanel"->ui.panel;default->null;});wrapper.attachExisting(dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);controller.offerCopy(dialog,r.a.id());String old=token(r);
            contextRef.set(api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?ui.battle:null));
            ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),old,"CONTINUE_LOOT"));assertEquals(0,menu.calls);
            assertTrue(controller.offerCopy(dialog,r.a.id()));String next=token(r);assertNotEquals(old,next);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),next,"CONTINUE_LOOT"));assertEquals(1,menu.calls);
        }
    }

    @Test void duplicateAndLateReturnGenerationNeverReopensAnAlreadyDispatchedLootStage() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
            controller.onBattleReturned(ui.dialog,"first-scene");controller.offerCopy(ui.dialog,r.a.id());String first=token(r);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),first,"CONTINUE_LOOT"));assertEquals(1,ui.menu.calls);
            controller.onBattleReturned(ui.dialog,"first-scene");assertFalse(controller.offerCopy(ui.dialog,r.a.id()),"duplicate result callback cannot replay native loot");
            controller.onBattleReturned(ui.dialog,"next-pursuit-scene");assertTrue(controller.offerCopy(ui.dialog,r.a.id()));String next=token(r);
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),next,"CONTINUE_LOOT"));assertEquals(2,ui.menu.calls);
            controller.onBattleReturned(ui.dialog,"first-scene");controller.onBattleReturned(ui.dialog,"next-pursuit-scene");
            assertFalse(controller.offerCopy(ui.dialog,r.a.id()),"late older callback cannot clear a newer completed stage");
        }
    }

    @Test void duplicateOrUnscopedReturnCannotReleaseNextInitialParticipantBarrier() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
            controller.onBattleReturned(ui.dialog,"closed-first-scene");controller.waitForInitialParticipants(ui.dialog);assertTrue(controller.blocks(ui.dialog));
            controller.onBattleReturned(ui.dialog,"closed-first-scene");controller.onBattleReturned(ui.dialog,"");
            assertTrue(controller.blocks(ui.dialog),"a duplicate or unrelated solo return cannot clear a new scene's initial barrier");
            controller.onBattleReturned(ui.dialog,"next-real-scene");assertFalse(controller.blocks(ui.dialog));
        }
    }

    @Test void sameNpcWithNewUnprovenSoloBattleCannotInheritPreviousGuestInitiator() throws Exception {
        for(boolean invokeSoloCallback:List.of(false,true))try(var r=new Rig()) {
            r.h.session.recordSeedLock(123,"seed","fp");var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
            String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
            set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),true));set(bridge,"sharedEncounterInitiator",r.a.id());
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(api(BattleAPI.class,(m,a)->null));
            var ui=new CoopD11DFNativePursuitTest.UI(r,false,true);ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            if(invokeSoloCallback) {
                set(bridge,"localBattleId",CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),99));
                bridge.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));
            }
            bridge.observeReturnedPursuit(ui.sector);bridge.refreshEncounterContinuation(ui.dialog);
            assertEquals(Set.of(OptionId.CONTINUE_LOOT),ui.options);assertTrue(r.h.net.wire.isEmpty(),"old closed encounter plus matching NPC is insufficient proof");
            assertFalse(((Map<?,?>)get(bridge,"encounterDialogInitiators")).containsKey(ui.dialog));
        }
    }

    private static String token(Rig rig) {
        return rig.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(w.m()).requiredString("action").equals("OFFER"))
                .map(w->CoopMessages.payload(w.m()).requiredString("token")).reduce((old,fresh)->fresh).orElseThrow();
    }
}

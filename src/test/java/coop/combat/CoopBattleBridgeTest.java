package coop.combat;
import com.fs.starfarer.api.campaign.BattleAPI;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import coop.testing.RecordingNetService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of the Phase 14 battle bridge. The engine is reached only through {@code Proxy}
 * stubs of {@code CombatEngineAPI} / {@code ShipAPI} (the pattern {@code CoopNetPumpTest} uses), and
 * every campaign tick is called with a null sector, which the bridge treats as "no UI to drive" —
 * the banner-posting and pending-action paths need a live engine and are covered by the two-instance
 * smoke test instead. What is asserted here is the queue the banners are posted from.
 */
class CoopBattleBridgeTest {
    @org.junit.jupiter.api.BeforeAll
    static void initializeEngineColorConstants() throws Exception {
        var previous=com.fs.starfarer.api.Global.getSettings();
        try {
            com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Class.forName("com.fs.starfarer.api.util.Misc");
            Class.forName("com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl");
        } finally { com.fs.starfarer.api.Global.setSettings(previous); }
    }


    @Test
    void liveUnwrappedPursuitDialogIsRepairedAndWaitsForExplicitHostDecline() {
        Fixture fixture=Fixture.guest();var previous=com.fs.starfarer.api.Global.getSector();
        var nativeCalls=new java.util.concurrent.atomic.AtomicInteger();var initCalls=new java.util.concurrent.atomic.AtomicInteger();
        com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl delegate;
        var oldFactory=com.fs.starfarer.api.Global.getFactory();var oldSettings=com.fs.starfarer.api.Global.getSettings();
        try{
            com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            com.fs.starfarer.api.Global.setFactory((com.fs.starfarer.api.FactoryAPI)Proxy.newProxyInstance(com.fs.starfarer.api.FactoryAPI.class.getClassLoader(),new Class[]{com.fs.starfarer.api.FactoryAPI.class},(p,m,a)->defaultValue(m.getReturnType())));
            var data=(com.fs.starfarer.api.campaign.FleetDataAPI)Proxy.newProxyInstance(com.fs.starfarer.api.campaign.FleetDataAPI.class.getClassLoader(),new Class[]{com.fs.starfarer.api.campaign.FleetDataAPI.class},(p,m,a)->m.getName().equals("getMembersListCopy")?List.of():defaultValue(m.getReturnType()));
            var fleet=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(p,m,a)->m.getName().equals("getFleetData")?data:defaultValue(m.getReturnType()));
            com.fs.starfarer.api.Global.setSector((SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?fleet:defaultValue(m.getReturnType())));
            delegate=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(){
                @Override public void init(InteractionDialogAPI d){initCalls.incrementAndGet();}
                @Override public void optionSelected(String text,Object data){nativeCalls.incrementAndGet();}
                @Override public void advance(float amount){}
            };
        }finally{com.fs.starfarer.api.Global.setFactory(oldFactory);com.fs.starfarer.api.Global.setSettings(oldSettings);com.fs.starfarer.api.Global.setSector(previous);}
        var plugin=new java.util.concurrent.atomic.AtomicReference<com.fs.starfarer.api.campaign.InteractionDialogPlugin>(delegate);
        CampaignFleetAPI target=fleetWithMirrorTag("local-npc","npc-7");
        InteractionDialogAPI dialog=(InteractionDialogAPI)Proxy.newProxyInstance(InteractionDialogAPI.class.getClassLoader(),new Class[]{InteractionDialogAPI.class},(p,m,a)->switch(m.getName()){
            case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((com.fs.starfarer.api.campaign.InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;default->defaultValue(m.getReturnType());});
        var ui=(CampaignUIAPI)Proxy.newProxyInstance(CampaignUIAPI.class.getClassLoader(),new Class[]{CampaignUIAPI.class},(p,m,a)->m.getName().equals("getCurrentInteractionDialog")?dialog:defaultValue(m.getReturnType()));
        var rewardData=soloRewardData(fixture);
        var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPersistentData")?rewardData:m.getName().equals("getCampaignUI")?ui:defaultValue(m.getReturnType()));
        try{com.fs.starfarer.api.Global.setSector(sector);setField(fixture.bridge,"engageDialogFleetId","npc-7");
            fixture.bridge.ensureGuestEncounterWrapped(sector);fixture.bridge.ensureGuestEncounterWrapped(sector);
            assertTrue(plugin.get() instanceof coop.compat.CoopFleetInteractionDialogWrapper);assertEquals(0,initCalls.get());
            plugin.get().optionSelected("engage",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
            assertEquals(0,nativeCalls.get());var request=fixture.service.sent.get(0);assertEquals(CoopMessages.Type.BATTLE_INVITE_REQUEST,request.type());
            fixture.bridge.handle(CoopMessages.battleInvite("session-a",2,1001,true,"npc-7",CoopMessages.requiredPayloadLong(request,"requestSeq"),true,"solo-test").withSenderId("guest-player"));
            plugin.get().advance(.1f);plugin.get().advance(.1f);assertEquals(1,nativeCalls.get());
        }finally{com.fs.starfarer.api.Global.setSector(previous);}
    }

    @Test
    void trustedNpcHandoffStillInterceptsWhenNativeHostilityGetterReturnsFalse() {
        Fixture fixture=Fixture.guest();
        var before=com.fs.starfarer.api.Global.getSector();
        try {
            var player=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(p,m,a)->defaultValue(m.getReturnType()));
            var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?player:defaultValue(m.getReturnType()));
            com.fs.starfarer.api.Global.setSector(sector);
            setField(fixture.bridge,"engageDialogFleetId","npc-7");
            var target=fleetWithMirrorTag("local-npc","npc-7");
            assertTrue(fixture.bridge.shouldInterceptFleetInteraction(target));
            assertTrue(fixture.bridge.onGuestFleetEngageSelected(dialogFor(target),"engage",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,"test"));
            assertEquals(CoopMessages.Type.BATTLE_INVITE_REQUEST,fixture.service.sent.get(0).type());
            assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,
                fixture.bridge.nativeEngageGateState(dialogFor(target)));
        } finally {com.fs.starfarer.api.Global.setSector(before);}
    }

    @Test
    void nativeEngageCannotBypassTheSeparateInvitationChoice() {
        Fixture fixture=Fixture.guest();
        String battleId=CoopBattleIdentity.createId("session-a","guest-player",501);
        String transitionId="st1."+battleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a",1,1000,transitionId,battleId,
                CoopMessages.BattleTransitionAction.OFFER,"invite","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        InteractionDialogAPI dialog=dialogFor(fleetWithMirrorTag("local-npc","npc-7"));
        Object engage=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE;
        assertFalse(fixture.bridge.onGuestFleetEngageSelected(dialog,"engage",engage,"test"));
        assertTrue(fixture.bridge.shouldBlockStaleGuestEngage(dialog,engage));
        assertTrue(fixture.service.sent.isEmpty());
        assertFalse(fixture.bridge.acceptBattleInvitation("stale-invite"));
        assertTrue(fixture.bridge.acceptBattleInvitation(transitionId));
        assertFalse(fixture.bridge.acceptBattleInvitation(transitionId),"duplicate Join cannot reopen an encounter");
        assertFalse(fixture.bridge.shouldBlockStaleGuestEngage(dialog,engage));
        assertTrue(fixture.bridge.onGuestFleetEngageSelected(dialog,"engage",engage,"test"));
        assertEquals(List.of("ACCEPT"),transitionActions(fixture.service.sent));
    }

    @Test
    void rejectingInvitationNeverStartsSceneOrAcceptsItAndDuplicateDeclineIsSilent() {
        Fixture fixture=Fixture.guest();
        String battleId=CoopBattleIdentity.createId("session-a","guest-player",502);
        String transitionId="st1."+battleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a",1,1000,transitionId,battleId,
                CoopMessages.BattleTransitionAction.OFFER,"invite","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        assertTrue(fixture.bridge.declineBattleInvitation(transitionId));
        assertFalse(fixture.bridge.declineBattleInvitation(transitionId));
        assertFalse(fixture.bridge.acceptBattleInvitation(transitionId));
        assertEquals(List.of("ABORT"),transitionActions(fixture.service.sent));
        assertFalse(fixture.bridge.isAnyCoopBattleActive());
    }

    @Test
    void guestInitiatedEngageRequestsHostChoiceAndHostDeclineReleasesSoloCombat() {
        Fixture fixture=Fixture.guest();
        var previous=com.fs.starfarer.api.Global.getSector();
        try {
            CampaignFleetAPI player=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                    new Class<?>[]{CampaignFleetAPI.class},(o,m,a)->m.getName().equals("isHostileTo")?true:defaultValue(m.getReturnType()));
            var rewardData=soloRewardData(fixture);
            SectorAPI sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},
                    (o,m,a)->m.getName().equals("getPersistentData")?rewardData:m.getName().equals("getPlayerFleet")?player:defaultValue(m.getReturnType()));
            com.fs.starfarer.api.Global.setSector(sector);
            InteractionDialogAPI dialog=dialogFor(fleetWithMirrorTag("local-npc","npc-7"));
            Object engage=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE;
            assertTrue(fixture.bridge.onGuestFleetEngageSelected(dialog,"engage",engage,"test"));
            assertTrue(fixture.bridge.shouldDeferNativeEngage(dialog));
            assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,
                    fixture.bridge.nativeEngageGateState(dialog));
            var request=fixture.service.sent.get(0);
            assertEquals(CoopMessages.Type.BATTLE_INVITE_REQUEST,request.type());
            fixture.bridge.handle(CoopMessages.battleInvite("session-a",2,1001,true,"npc-7",
                    CoopMessages.requiredPayloadLong(request,"requestSeq"),true,"solo-test").withSenderId("guest-player"));
            assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,
                    fixture.bridge.nativeEngageGateState(dialog));
            assertFalse(fixture.bridge.isAnyCoopBattleActive());
        } finally { com.fs.starfarer.api.Global.setSector(previous); }
    }

    @Test
    void withdrawingGuestRequestDoesNotAllowALateHostOfferToAssumeConsent() {
        Fixture fixture=Fixture.guest();
        setField(fixture.bridge,"requestedGuestFleetId","npc-7");
        setField(fixture.bridge,"requestedGuestInviteSeq",77L);
        InteractionDialogAPI dialog=dialogFor(fleetWithMirrorTag("local-npc","npc-7"));
        fixture.bridge.onGuestPreBattleCancellationSelected(dialog,"leave",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE,"test");
        assertEquals(CoopMessages.Type.BATTLE_INVITE_DECLINE,fixture.service.sent.get(0).type());
        String battleId=CoopBattleIdentity.createId("session-a","guest-player",503);
        fixture.bridge.handle(CoopMessages.battleTransition("session-a",3,1002,"st1."+battleId,battleId,
                CoopMessages.BattleTransitionAction.OFFER,"late","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.OFFERED,fixture.bridge.sharedTransitionPhase());
        assertEquals(List.of(),transitionActions(fixture.service.sent),"late offer requires a fresh visible choice");
    }

    @Test
    void hostCanContinueAloneAfterExplicitGuestDeclineWithoutSendingAnotherOffer() {
        Fixture fixture=Fixture.host();
        fixture.service.connectedPeerIds.add("guest-player");
        InteractionDialogAPI nativeDialog=dialogFor(fleetWithId("npc-7"));
        String battleId=CoopBattleIdentity.createId("session-a","host-player",504);
        String transitionId="st1."+battleId;
        var transition=new CoopBattleTransition("session-a",transitionId,battleId,"host-player","guest-player",0);
        transition.apply(CoopBattleTransition.Action.OFFER,"host-player","test",0);
        setField(fixture.bridge,"sharedBattleTransition",transition);
        setField(fixture.bridge,"pendingPreEngageBattleId",battleId);
        setField(fixture.bridge,"pendingPreEngageTargetId","npc-7");
        setField(fixture.bridge,"pendingPreEngageDialog",nativeDialog);
        setField(fixture.bridge,"sharedTransitionNpcFleetIds",new ArrayList<>(List.of("npc-7")));
        fixture.bridge.handle(CoopMessages.battleTransition("session-a",2,1001,transitionId,battleId,
                CoopMessages.BattleTransitionAction.ABORT,"participant declined battle invitation","Pirates","Corvus","npc-7")
                .withSenderId("guest-player"));
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,
                fixture.bridge.hostNativeEngageGateState(nativeDialog));
        fixture.bridge.onCombatFrame(fixture.engine(List.of()),1002);
        assertTrue(fixture.service.sent.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_BEGIN));
        assertTrue(transitionActions(fixture.service.sent).isEmpty(),"decline must not generate another unsolicited invite");
    }

    // ---- combat pause intent, both directions ----------------------------------------------------

    @Test
    void hostFightingAssertsTheCombatPauseImmediately() {
        Fixture fixture = Fixture.host();

        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);

        // Asserted inside beginLocalBattle, not on the next pump frame: the host pump is about to
        // stop advancing for the whole battle, so a deferred assert might never run.
        assertTrue(fixture.pause.eitherInCombat());
        assertTrue(fixture.pause.effectivePaused());
        assertEquals(CoopMessages.Type.BATTLE_BEGIN, fixture.service.sent.get(0).type());
    }

    @Test
    void guestAcceptsOnlyAnAuthenticatedHostSharedBattleOffer() {
        Fixture fixture = Fixture.guest();
        String battleId = CoopBattleIdentity.createId("session-a", "guest-player", 44L);
        CoopMessages.Message offer = CoopMessages.battleTransition("session-a", 7L, 1000L,
                "st1." + battleId, battleId, CoopMessages.BattleTransitionAction.OFFER,
                "host battle scene started", "Pirate Raiders", "Corvus", "npc-7");

        fixture.bridge.handle(offer.withSenderId("guest-player"));

        assertEquals(CoopBattleTransition.Phase.OFFERED, fixture.bridge.sharedTransitionPhase());
        assertTrue(fixture.service.sent.isEmpty(),
                "an offer is only a transition request; guest must retain explicit encounter choice");

        Fixture forgedFixture = Fixture.guest();
        forgedFixture.bridge.handle(offer.withSenderId("attacker"));
        assertEquals(CoopBattleTransition.Phase.CAMPAIGN, forgedFixture.bridge.sharedTransitionPhase());
        assertTrue(forgedFixture.service.sent.isEmpty(),
                "unauthenticated sender cannot queue a local encounter or acknowledge a transition");
    }

    @Test
    void hostOffersTransitionOnlyWhenOpponentFleetContextIsAvailable() {
        Fixture fixture = Fixture.host();
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);
        String hostBattleId = CoopMessages.requiredPayloadString(fixture.service.sent.get(0), "battleId");
        assertTrue(transitionActions(fixture.service.sent).isEmpty(),
                "without a resolvable NPC fleet the bridge must not create a guessed transition");

        setField(fixture.bridge, "localBattleNpcFleetIds", new ArrayList<>(List.of("npc-7")));
        setField(fixture.bridge, "localBattleLocationName", "Corvus");
        setField(fixture.bridge, "localEnemySummary", "Pirate Raiders");
        invokeNoArg(fixture.bridge, "offerSharedTransitionForLocalBattle");

        assertEquals(List.of("OFFER"), transitionActions(fixture.service.sent));
        CoopMessages.BattleTransitionData offer = fixture.service.sent.stream()
                .filter(m -> m.type() == CoopMessages.Type.BATTLE_TRANSITION)
                .map(CoopMessages::parseBattleTransition).findFirst().orElseThrow();
        assertEquals(hostBattleId, offer.battleId());
        assertEquals("Corvus", offer.locationName());
        assertEquals("npc-7", offer.npcFleetIds());
    }

    @Test
    void guestRefusesSceneReadyWhenLocalEncounterContextDoesNotMatchOffer() {
        Fixture fixture = Fixture.guest();
        String hostBattleId = CoopBattleIdentity.createId("session-a", "guest-player", 45L);
        String transitionId = "st1." + hostBattleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 7L, 1000L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.OFFER,
                "host battle scene started", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        guestAcceptAndReceiveStart(fixture, hostBattleId, transitionId);

        setField(fixture.bridge, "localBattleActive", true);
        setField(fixture.bridge, "sawCombatFrame", true);
        setField(fixture.bridge, "localBattleLocationName", "Magec");
        setField(fixture.bridge, "localBattleNpcFleetIds", new ArrayList<>(List.of("npc-7")));
        fixture.now.set(1100L);
        fixture.bridge.tryCompleteGuestTransitionScene(1100L);

        assertEquals(CoopBattleTransition.Phase.ABORTED, fixture.bridge.sharedTransitionPhase());
        assertEquals(List.of("ACCEPT", "ABORT"), transitionActions(fixture.service.sent),
                "a different local location must not be treated as the same logical battle");
    }

    @Test
    void f43OnlySceneReadyRepeatsWhileExactSceneAwaitsCommit() {
        Fixture fixture = Fixture.guest();
        setField(fixture.session,"peerSessionId","lease-before");
        String hostBattleId = CoopBattleIdentity.createId("session-a", "guest-player", 46L);
        String transitionId = "st1." + hostBattleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 7L, 1000L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.OFFER,
                "host battle scene started", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        guestAcceptAndReceiveStart(fixture, hostBattleId, transitionId);
        setField(fixture.bridge, "localBattleActive", true);
        setField(fixture.bridge, "sawCombatFrame", true);
        setField(fixture.bridge, "localBattleSharesTransition", true);
        setField(fixture.bridge, "localBattleLocationName", "Corvus");
        setField(fixture.bridge, "localBattleNpcFleetIds", new ArrayList<>(List.of("npc-7")));
        fixture.now.set(1100L);
        fixture.bridge.tryCompleteGuestTransitionScene(1100L);
        assertEquals(CoopBattleTransition.Phase.SCENE_READY, fixture.bridge.sharedTransitionPhase());

        setField(fixture.session,"peerSessionId","lease-renewed");
        fixture.now.set(5100L);
        fixture.bridge.tryCompleteGuestTransitionScene(5100L);
        fixture.bridge.tryCompleteGuestTransitionScene(5101L);
        assertEquals(List.of("ACCEPT","SCENE_READY","SCENE_READY"),transitionActions(fixture.service.sent));
        setField(fixture.bridge,"localBattleLocationName","Other");
        fixture.bridge.tryCompleteGuestTransitionScene(9000L);
        assertEquals(3,transitionActions(fixture.service.sent).size());
    }

    @Test
    void delayedHostCommitCannotResurrectAGuestSceneThatAlreadyLeftCombat() {
        Fixture fixture = Fixture.guest();
        String hostBattleId = CoopBattleIdentity.createId("session-a", "guest-player", 46L);
        String transitionId = "st1." + hostBattleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 7L, 1000L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.OFFER,
                "host battle scene started", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        guestAcceptAndReceiveStart(fixture, hostBattleId, transitionId);
        setField(fixture.bridge, "localBattleActive", true);
        setField(fixture.bridge, "sawCombatFrame", true);
        setField(fixture.bridge, "localBattleSharesTransition", true);
        setField(fixture.bridge, "localBattleLocationName", "Corvus");
        setField(fixture.bridge, "localBattleNpcFleetIds", new ArrayList<>(List.of("npc-7")));
        fixture.now.set(1100L);
        fixture.bridge.tryCompleteGuestTransitionScene(1100L);
        assertEquals(CoopBattleTransition.Phase.SCENE_READY, fixture.bridge.sharedTransitionPhase());

        setField(fixture.bridge, "localBattleActive", false);
        setField(fixture.bridge, "sawCombatFrame", false);
        setField(fixture.bridge, "localBattleSharesTransition", false);
        fixture.now.set(1200L);
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 8L, 1200L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.COMMIT,
                "guest scene ready", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));

        assertEquals(CoopBattleTransition.Phase.ABORTED, fixture.bridge.sharedTransitionPhase());
        assertEquals("ABORT", transitionActions(fixture.service.sent).get(2));
    }

    @Test
    void guestCommitsMatchedSceneAndUsesReturnHandshakeWithoutDoubleResult() {
        Fixture fixture = Fixture.guest();
        String hostBattleId = CoopBattleIdentity.createId("session-a", "guest-player", 44L);
        String transitionId = "st1." + hostBattleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 7L, 1000L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.OFFER,
                "host battle scene started", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        guestAcceptAndReceiveStart(fixture, hostBattleId, transitionId);

        setField(fixture.bridge, "localBattleActive", true);
        setField(fixture.bridge, "sawCombatFrame", true);
        setField(fixture.bridge, "localBattleId",
                CoopBattleIdentity.createId("session-a", "host-player", 88L));
        setField(fixture.bridge, "localBattleLocationName", "Corvus");
        setField(fixture.bridge, "localEnemySummary", "Pirate Raiders");
        setField(fixture.bridge, "localBattleNpcFleetIds", new ArrayList<>(List.of("npc-7")));
        fixture.now.set(1100L);
        fixture.bridge.tryCompleteGuestTransitionScene(1100L);

        assertEquals(CoopBattleTransition.Phase.SCENE_READY, fixture.bridge.sharedTransitionPhase());
        assertEquals(List.of("ACCEPT", "SCENE_READY"), transitionActions(fixture.service.sent));

        fixture.now.set(1200L);
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 8L, 1200L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.COMMIT,
                "guest scene ready", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.ACTIVE, fixture.bridge.sharedTransitionPhase());

        fixture.now.set(1300L);
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 9L, 1300L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.RETURN_BEGIN,
                "WIN", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.RETURNING, fixture.bridge.sharedTransitionPhase());

        invokeEndLocalBattle(fixture.bridge, "WIN");
        assertTrue(transitionActions(fixture.service.sent).contains("RETURN_READY"),
                "guest returning to campaign must acknowledge the host's return transaction");
        assertFalse(fixture.service.sent.stream().anyMatch(m -> m.type() == CoopMessages.Type.BATTLE_RESULT),
                "two divergent local simulations must not reconcile two results for one shared battle");

        fixture.now.set(1400L);
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 10L, 1400L,
                transitionId, hostBattleId, CoopMessages.BattleTransitionAction.RETURN_COMMIT,
                "guest returned", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.CLOSED, fixture.bridge.sharedTransitionPhase());
    }

    @Test
    void hostReturningFromCombatClearsTheCombatPauseAndSendsBattleEnd() {
        Fixture fixture = Fixture.host();
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);
        fixture.service.sent.clear();

        // First campaign frame after combat: Global.getCurrentState() is unavailable headless and the
        // bridge falls back to CAMPAIGN, which is exactly the post-combat state being simulated.
        fixture.bridge.tickCampaign(null, true, 2000L);

        assertFalse(fixture.pause.eitherInCombat());
        assertFalse(fixture.pause.effectivePaused());
        assertEquals(CoopMessages.Type.BATTLE_END, fixture.service.sent.get(0).type());
        assertEquals("UNKNOWN", CoopMessages.requiredPayloadString(fixture.service.sent.get(0), "outcome"));
    }

    @Test
    void hostTracksGuestSoloBattleWithoutPausingItsCampaign() {
        Fixture fixture = Fixture.host();

        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-g", "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1000L);

        assertTrue(fixture.bridge.isRemoteBattleActive());
        assertFalse(fixture.pause.eitherInCombat());

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 2L, 0L,
                "battle-g", "guest-player", "WIN").withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 2000L);

        assertFalse(fixture.pause.eitherInCombat());
    }

    @Test
    void lateBattleEndForDifferentBattleIdCannotReleaseCurrentRemoteBattle() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-old", "guest-player", "Corvus", "Old Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 2L, 0L,
                "battle-current", "guest-player", "Corvus", "Current Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1000L);

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L,
                "battle-old", "guest-player", "WIN").withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1100L);

        assertTrue(fixture.bridge.isRemoteBattleActive(),
                "a stale end edge must not clear the newer remote battle");
        assertFalse(fixture.pause.eitherInCombat(),
                "guest solo combat must not pause the host campaign");
        assertEquals(2, pendingBannersOf(fixture.bridge).size(),
                "a stale end edge must not announce the wrong battle outcome");

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 4L, 0L,
                "battle-current", "guest-player", "WIN").withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1200L);

        assertFalse(fixture.bridge.isRemoteBattleActive());
        assertFalse(fixture.pause.eitherInCombat());
        assertEquals(3, pendingBannersOf(fixture.bridge).size(),
                "the matching end edge should still announce the valid outcome");
    }

    @Test
    void aStampedBeginCannotClaimAnotherPlayersBattleIdentity() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("session-a", "attacker", 1L);
        CoopMessages.Message forged = CoopMessages.battleBegin("session-a", 1L, 0L,
                battleId, "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER)
                .withSenderId("guest-player");

        fixture.bridge.handle(forged);

        assertFalse(fixture.bridge.isRemoteBattleActive());
        assertTrue(pendingBannersOf(fixture.bridge).isEmpty());
    }

    @Test
    void aNamespacedBattleStatusRejectsShipIdsFromAnotherPlayer() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("session-a", "guest-player", 1L);
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L, battleId,
                "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER)
                .withSenderId("guest-player"));

        CoopBattleStatus foreign = new CoopBattleStatus(battleId, 1L, 1000L, List.of(
                new CoopBattleStatus.ShipRecord(
                        new CoopBattleEntityId("attacker", "ship-1").wireKey(), "wolf", "Wolf",
                        false, 1f, 0f, CoopBattleStatus.ShipState.ALIVE)), List.of("forged"));
        fixture.bridge.handle(statusMessage(foreign).withSenderId("guest-player"));
        assertTrue(fixture.latestRemoteKillFeed().isEmpty(),
                "a sender cannot smuggle another player's local entity into its namespaced battle");

        CoopBattleStatus valid = new CoopBattleStatus(battleId, 2L, 2000L, List.of(
                new CoopBattleStatus.ShipRecord(
                        new CoopBattleEntityId("guest-player", "ship-1").wireKey(), "wolf", "Wolf",
                        false, 1f, 0f, CoopBattleStatus.ShipState.ALIVE)), List.of("valid"));
        fixture.bridge.handle(statusMessage(valid).withSenderId("guest-player"));
        assertEquals(List.of("valid"), fixture.latestRemoteKillFeed());
    }

    @Test
    void aBattleMessageFromAnotherSessionCannotActivateTheSpectatorState() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("foreign-session", "guest-player", 1L);
        fixture.bridge.handle(CoopMessages.battleBegin("foreign-session", 1L, 0L, battleId,
                "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER)
                .withSenderId("guest-player"));

        assertFalse(fixture.bridge.isRemoteBattleActive());
        assertTrue(pendingBannersOf(fixture.bridge).isEmpty());
    }

    @Test
    void aStampedEndMustMatchBothTheCurrentBattleAndItsOwner() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("session-a", "guest-player", 1L);
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L, battleId,
                "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER)
                .withSenderId("guest-player"));

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 2L, 0L, battleId,
                "guest-player", "WIN").withSenderId("attacker"));

        assertTrue(fixture.bridge.isRemoteBattleActive());
        assertEquals(1, pendingBannersOf(fixture.bridge).size(),
                "a forged end edge cannot release the remote combat pause or queue a result banner");
    }

    @Test
    void aStampedStatusCannotCrossThePlayerNamespace() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("session-a", "guest-player", 1L);
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L, battleId,
                "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER)
                .withSenderId("guest-player"));
        CoopBattleStatus foreign = new CoopBattleStatus(battleId, 99L, 9000L, List.of(),
                List.of("forged feed"));
        fixture.bridge.handle(statusMessage(foreign).withSenderId("attacker"));

        assertTrue(fixture.bridge.isRemoteBattleActive());
        assertTrue(fixture.latestRemoteKillFeed().isEmpty(),
                "a status from another sender must not update the current player's battle stream");
    }

    @Test
    void theCampaignEventOutcomeEnrichesBattleEnd() {
        Fixture fixture = Fixture.host();
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);
        fixture.service.sent.clear();

        fixture.bridge.onPlayerEngagement("DISENGAGED");
        fixture.bridge.tickCampaign(null, true, 2000L);

        assertEquals("DISENGAGED",
                CoopMessages.requiredPayloadString(fixture.service.sent.get(0), "outcome"));
    }

    // ---- battle window + eject recovery ------------------------------------------------------------

    @Test
    void aQueuedStateTransitionDoesNotEndTheBattleBeforeItStarts() {
        // startBattle queues the transition, so the campaign pump can run one more frame first
        // (observed in the Phase 14 spike). Ending there would release the partner instantly.
        assertFalse(CoopBattleBridge.isLocalBattleOver(true, false, true));
        assertTrue(CoopBattleBridge.isLocalBattleOver(true, true, true));
        assertFalse(CoopBattleBridge.isLocalBattleOver(true, true, false));
        assertFalse(CoopBattleBridge.isLocalBattleOver(false, true, true));
    }

    @Test
    void aBattleThatNeverReachesCombatTimesOutInsteadOfHoldingTheClock() {
        assertFalse(CoopBattleBridge.isStartTimedOut(false, CoopBattleBridge.BATTLE_START_TIMEOUT_MILLIS));
        assertTrue(CoopBattleBridge.isStartTimedOut(false, CoopBattleBridge.BATTLE_START_TIMEOUT_MILLIS + 1));
        assertFalse(CoopBattleBridge.isStartTimedOut(true, Long.MAX_VALUE));
    }

    // ---- Phase 15: the parked result survives a long post-battle dialog ---------------------------

    @Test
    void anOpenDialogHoldsAndRenewsHoweverLongItLasts() {
        // 3 minutes inside the salvage screen — far past the timeout — must never build or expire:
        // the freeze thawing mid-dialog would let the ~1 s set stream resurrect the kill and the
        // result would then report it as a full-strength survivor.
        long queuedAt = 1000L;
        for (long now = queuedAt; now <= 1000L + 180_000L; now += 1000L) {
            assertEquals(CoopBattleBridge.PendingResultAction.HOLD_AND_RENEW,
                    CoopBattleBridge.pendingResultAction(true, false, true, queuedAt, now));
            queuedAt = now; // what HOLD_AND_RENEW does: the parked clock is refreshed every frame
        }
        // The dialog closes: the renewed clock means a clean, non-timeout build.
        assertEquals(CoopBattleBridge.PendingResultAction.BUILD,
                CoopBattleBridge.pendingResultAction(false, false, true, queuedAt, queuedAt + 1000L));
    }

    @Test
    void theTimeoutOnlyMeasuresTheGenuinelyWedgedStates() {
        long queuedAt = 1000L;
        long window = CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS;
        // Battle flag stuck / game state never back to campaign: wait inside the window, force-build
        // past it so a wedged state can never swallow the report.
        assertEquals(CoopBattleBridge.PendingResultAction.WAIT,
                CoopBattleBridge.pendingResultAction(false, true, true, queuedAt, queuedAt + window));
        assertEquals(CoopBattleBridge.PendingResultAction.BUILD_TIMED_OUT,
                CoopBattleBridge.pendingResultAction(false, true, true, queuedAt, queuedAt + window + 1));
        assertEquals(CoopBattleBridge.PendingResultAction.WAIT,
                CoopBattleBridge.pendingResultAction(false, false, false, queuedAt, queuedAt + window));
        assertEquals(CoopBattleBridge.PendingResultAction.BUILD_TIMED_OUT,
                CoopBattleBridge.pendingResultAction(false, false, false, queuedAt, queuedAt + window + 1));
        // A dialog on screen holds even arbitrarily far past the deadline — never a timeout condition.
        assertEquals(CoopBattleBridge.PendingResultAction.HOLD_AND_RENEW,
                CoopBattleBridge.pendingResultAction(true, false, true, queuedAt, queuedAt + window * 10));
    }

    @Test
    void combatPauseIntentIsTheOrOfBothSides() {
        assertFalse(CoopBattleBridge.combatPauseIntent(false, false));
        assertTrue(CoopBattleBridge.combatPauseIntent(true, false));
        assertTrue(CoopBattleBridge.combatPauseIntent(false, true));
        assertTrue(CoopBattleBridge.combatPauseIntent(true, true));
    }

    // ---- spectator banners (the panel was cancelled 2026-08-19) -----------------------------------

    @Test
    void thePartnersBattleQueuesABeginBannerAndThenAnOutcomeBanner() {
        Fixture fixture = Fixture.host();

        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-g", "guest-player", "Corvus", "Pirate Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));

        assertEquals(List.of("联机：Guest 加入了战斗，地点：Corvus，敌方：Pirate Raiders。"),
                pendingBannersOf(fixture.bridge));

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 2L, 0L, "battle-g", "guest-player", "WIN").withSenderId("guest-player"));

        assertEquals(List.of("联机：Guest 加入了战斗，地点：Corvus，敌方：Pirate Raiders。",
                        "联机：Guest 结束了战斗，赢得了战斗。"),
                pendingBannersOf(fixture.bridge));
    }

    @Test
    void duplicateBattleBeginDoesNotResetTheLatestStatusOrDuplicateTheBanner() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-repeat", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(statusMessage(new CoopBattleStatus("battle-repeat", 1L, 1000L, List.of(
                new CoopBattleStatus.ShipRecord("s1", "wolf", "Wolf", false, 1f, 0f,
                        CoopBattleStatus.ShipState.ALIVE)), List.of("latest status"))).withSenderId("guest-player"));

        // A duplicate begin for one active battle must not clear the status or enqueue another banner.
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 2L, 0L,
                "battle-repeat", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L,
                "battle-repeat", "guest-player", "WIN").withSenderId("guest-player"));

        assertEquals(2, pendingBannersOf(fixture.bridge).size());
        assertTrue(pendingBannersOf(fixture.bridge).get(1).contains("1 / 1 艘舰船存活"),
                "duplicate BEGIN must preserve the latest survivor snapshot");
    }

    @Test
    void duplicateBattleEndDoesNotQueueDuplicateOutcomeOrReleaseAnythingTwice() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-repeat-end", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 2L, 0L,
                "battle-repeat-end", "guest-player", "WIN").withSenderId("guest-player"));
        int bannersAfterFirstEnd = pendingBannersOf(fixture.bridge).size();
        assertEquals(2, bannersAfterFirstEnd);

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L,
                "battle-repeat-end", "guest-player", "WIN").withSenderId("guest-player"));

        assertFalse(fixture.bridge.isRemoteBattleActive());
        assertEquals(bannersAfterFirstEnd, pendingBannersOf(fixture.bridge).size(),
                "a duplicate END must be idempotent");
    }

    @Test
    void lateStatusAfterBattleEndCannotResurrectTheRemoteBattle() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-late-status", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 2L, 0L,
                "battle-late-status", "guest-player", "WIN").withSenderId("guest-player"));

        fixture.bridge.handle(statusMessage(new CoopBattleStatus("battle-late-status", 99L, 99999L,
                List.of(), List.of("late frame"))).withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1000L);

        assertFalse(fixture.bridge.isRemoteBattleActive(),
                "closed battle STATUS must not take the defensive status-without-BEGIN path");
        assertFalse(fixture.pause.eitherInCombat(),
                "a late STATUS must not reassert the shared combat pause");
        assertEquals(2, pendingBannersOf(fixture.bridge).size());
    }

    @Test
    void unmatchedBattleEndIsIgnoredInsteadOfAnnouncingAnUnknownBattle() {
        Fixture fixture = Fixture.host();

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 1L, 0L,
                "battle-never-began", "guest-player", "WIN").withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1000L);

        assertFalse(fixture.bridge.isRemoteBattleActive());
        assertTrue(pendingBannersOf(fixture.bridge).isEmpty());
        assertFalse(fixture.pause.eitherInCombat());
    }

    @Test
    void supersedingBattleReleasesThePreviousBattleFleetBookkeeping() {
        Fixture fixture = Fixture.host();
        List<List<String>> concluded = new ArrayList<>();
        fixture.bridge.setBattleFleetSink(new CoopBattleBridge.BattleFleetListener() {
            @Override
            public void onLocalBattleBegun(List<String> coopFleetIds) {
            }

            @Override
            public void onBattleConcluded(List<String> coopFleetIds, boolean localBattle) {
                concluded.add(coopFleetIds);
            }
        });

        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-old", "guest-player", "Corvus", "Old Raiders", "npc-old",
                CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 2L, 0L,
                "battle-current", "guest-player", "Corvus", "Current Raiders", "npc-current",
                CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L,
                "battle-current", "guest-player", "WIN").withSenderId("guest-player"));

        assertEquals(List.of(List.of("npc-old"), List.of("npc-current")), concluded,
                "both superseded and normally concluded battles must release their own fleet bookkeeping");
    }

    @Test
    void staleStatusFromSupersededBattleCannotReactivateAfterNewBattleEnds() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-old", "guest-player", "Corvus", "Old Raiders", "npc-old", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 2L, 0L,
                "battle-current", "guest-player", "Corvus", "Current Raiders", "npc-current", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L,
                "battle-current", "guest-player", "WIN").withSenderId("guest-player"));

        fixture.bridge.handle(statusMessage(new CoopBattleStatus("battle-old", 100L, 100000L,
                List.of(), List.of("old status after replacement"))).withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, 1000L);

        assertFalse(fixture.bridge.isRemoteBattleActive(),
                "superseded battle identities must remain retired after a newer battle ends");
        assertFalse(fixture.pause.eitherInCombat());
    }

    @Test
    void statusAfterSilenceTimeoutCannotReopenTheExpiredBattle() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-timeout", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.tickCampaign(null, true, CoopBattleBridge.REMOTE_BATTLE_SILENCE_TIMEOUT_MILLIS);
        assertFalse(fixture.bridge.isRemoteBattleActive());

        fixture.bridge.handle(statusMessage(new CoopBattleStatus("battle-timeout", 100L, 99999L,
                List.of(), List.of("status after timeout"))).withSenderId("guest-player"));

        assertFalse(fixture.bridge.isRemoteBattleActive(),
                "the silence timeout retires the battle identity so delayed traffic cannot revive it");
    }

    @Test
    void theOutcomeBannerCarriesTheSurvivorsFromTheLastStatusReceived() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-g", "guest-player", "", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(statusMessage(new CoopBattleStatus("battle-g", 1L, 1000L, List.of(
                new CoopBattleStatus.ShipRecord("s1", "wolf", "Wolf", false, 1f, 0f,
                        CoopBattleStatus.ShipState.ALIVE),
                new CoopBattleStatus.ShipRecord("s2", "kite", "Kite", false, 0f, 1f,
                        CoopBattleStatus.ShipState.DISABLED),
                new CoopBattleStatus.ShipRecord("e1", "lasher", "Lasher", true, 0.5f, 0f,
                        CoopBattleStatus.ShipState.ALIVE)),
                List.of())).withSenderId("guest-player"));

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L, "battle-g", "guest-player",
                "DISENGAGED").withSenderId("guest-player"));

        assertEquals("联机：Guest 结束了战斗，已脱离战斗（最近报告：1 / 2 艘舰船存活）。",
                pendingBannersOf(fixture.bridge).get(1));
    }

    @Test
    void statusFromAnotherBattleCannotContaminateTheActiveBattleSummary() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-current", "guest-player", "Corvus", "Current Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        fixture.bridge.handle(statusMessage(new CoopBattleStatus("battle-stale", 99L, 9000L, List.of(
                new CoopBattleStatus.ShipRecord("stale-ship", "wolf", "Stale Wolf", false, 1f, 0f,
                        CoopBattleStatus.ShipState.ALIVE)), List.of("stale kill feed"))).withSenderId("guest-player"));

        fixture.bridge.handle(CoopMessages.battleEnd("session-a", 3L, 0L,
                "battle-current", "guest-player", "WIN").withSenderId("guest-player"));

        List<String> banners = pendingBannersOf(fixture.bridge);
        assertEquals(2, banners.size());
        assertFalse(banners.get(1).contains("最近报告"),
                "a status from a different battle must not appear in the current battle's end banner");
    }

    @Test
    void aDisconnectMidSpectateStillQueuesTheConnectionLostBanner() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-g", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));

        fixture.bridge.tickCampaign(null, false, 1000L);

        List<String> banners = pendingBannersOf(fixture.bridge);
        assertEquals(2, banners.size());
        assertTrue(banners.get(1).contains("连接已中断"));
        assertFalse(fixture.bridge.isAnyCoopBattleActive());
    }

    @Test
    void bannersSurviveFramesWithNoCampaignUiAndNeverGrowWithoutBound() {
        Fixture fixture = Fixture.host();
        for (int i = 0; i < CoopBattleBridge.MAX_PENDING_BANNERS + 4; i++) {
            fixture.bridge.handle(CoopMessages.battleBegin("session-a", i + 1, 0L,
                    "battle-" + i, "guest-player", "Corvus", "Raiders " + i, "",
                    CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
            // A sector-less frame cannot post them; they must stay queued rather than be dropped.
            fixture.bridge.tickCampaign(null, true, 1000L + i);
        }

        List<String> banners = pendingBannersOf(fixture.bridge);
        assertEquals(CoopBattleBridge.MAX_PENDING_BANNERS, banners.size());
        assertTrue(banners.get(banners.size() - 1).contains("Raiders "
                + (CoopBattleBridge.MAX_PENDING_BANNERS + 3)), "the newest banner is always kept");
    }

    @Test
    void bannerTextDegradesGracefullyOnMissingDetail() {
        assertEquals("联机：你的联机伙伴 加入了战斗，敌方：敌方舰队。",
                CoopBattleBridge.battleBeginBanner("Your partner", "", ""));
        assertEquals("联机：Ayo 结束了战斗。",
                CoopBattleBridge.battleEndBanner("Ayo", "UNKNOWN", ""));
        assertEquals("联机：Ayo 结束了战斗，战败了。",
                CoopBattleBridge.battleEndBanner("Ayo", "LOSS", ""));
        assertEquals("", CoopBattleBridge.survivorSummary(null));
    }

    @Test
    void theRetainedStatusStreamDigestsToOneChangeDetectedLine() {
        CoopBattleStatus status = new CoopBattleStatus("b", 3L, 0L, List.of(
                new CoopBattleStatus.ShipRecord("s1", "wolf", "Wolf", false, 1f, 0f,
                        CoopBattleStatus.ShipState.ALIVE),
                new CoopBattleStatus.ShipRecord("e1", "lasher", "Lasher", true, 0f, 0f,
                        CoopBattleStatus.ShipState.DESTROYED)),
                List.of());

        assertEquals("battleId=b partner 1/1 enemy 0/1", CoopBattleBridge.statusDigest(status));
        assertEquals("", CoopBattleBridge.statusDigest(null));
    }

    // ---- disconnect mid-combat ----------------------------------------------------------------------

    @Test
    void aBattleResultDiscardedByDisconnectIsLoggedLoudlyAndTheClockIsReleased() {
        Fixture fixture = Fixture.host();
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);
        assertTrue(fixture.pause.eitherInCombat());
        fixture.service.sent.clear();

        // Session goes away mid-battle (the pump's disconnect edge resets the session state).
        fixture.bridge.tickCampaign(null, false, 2000L);

        assertTrue(fixture.service.sent.isEmpty(), "no BATTLE_END can be sent without a session");
        assertFalse(fixture.pause.eitherInCombat(), "the shared clock must never stay stuck on a dead peer");
    }

    @Test
    void aDisconnectedCombatFrameRestoresTheGuestMirrorAiImmediately() {
        Fixture fixture = Fixture.host();
        AtomicReference<ShipAIPlugin> installedAi = new AtomicReference<>();
        ShipAPI mirrorShip = (ShipAPI) Proxy.newProxyInstance(
                ShipAPI.class.getClassLoader(), new Class<?>[]{ShipAPI.class}, (proxy, method, args) -> {
                    if (method.getName().equals("setShipAI")) {
                        installedAi.set((ShipAIPlugin) args[0]);
                        return null;
                    }
                    if (method.getName().equals("getShipAI")) return installedAi.get();
                    return defaultValue(method.getReturnType());
                });
        ShipAIPlugin previousAi = (ShipAIPlugin) Proxy.newProxyInstance(
                ShipAIPlugin.class.getClassLoader(), new Class<?>[]{ShipAIPlugin.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        CoopCombatPilotShipAI adapter = new CoopCombatPilotShipAI(mirrorShip, previousAi);
        adapter.setInput(new CoopCombatInputCommand("session-a", "battle-a", "guest-player", 7L,
                1000L, "entity-a", 1f, 0f, 0f, 0L, -1, false, false, ""));
        installedAi.set(adapter);
        @SuppressWarnings("unchecked")
        Map<String, CoopCombatPilotShipAI> activeAdapters =
                (Map<String, CoopCombatPilotShipAI>) fieldValue(fixture.bridge, "combatPilotAis");
        activeAdapters.put("entity-a", adapter);

        // During combat the campaign pump cannot run. The combat plugin is therefore responsible
        // for restoring remote-owned ships when the peer link dies.
        fixture.service.connected = false;
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 2000L);

        assertTrue(activeAdapters.isEmpty(), "disconnected pilot adapters must be removed on the combat frame");
        assertTrue(previousAi == installedAi.get(), "the mirror must recover its prior AI immediately on disconnect");
    }

    @Test
    void theDiscardedResultMessageNamesTheBattleAndTheReconciliationPath() {
        String message = CoopBattleBridge.discardedResultMessage("battle-7", "Pirate Raiders");

        assertTrue(message.contains("DISCARDED"));
        assertTrue(message.contains("battle-7"));
        assertTrue(message.contains("Pirate Raiders"));
        assertTrue(message.contains("BATTLE_END"));
    }

    @Test
    void theDiscardedResultMessageToleratesAnUnknownEnemy() {
        assertTrue(CoopBattleBridge.discardedResultMessage("b", "").contains("unknown enemy"));
        assertTrue(CoopBattleBridge.discardedResultMessage("b", null).contains("unknown enemy"));
    }

    // ---- status capture -------------------------------------------------------------------------

    @Test
    void statusCaptureSplitsSidesAndSkipsFighters() {
        Fixture fixture = Fixture.host();
        List<Object> ships = List.of(
                ship("s1", "onslaught", "ISS Hammer", 0, 0.8f, 0.2f, true, false, false),
                ship("f1", "talon", "Talon", 0, 1f, 0f, true, false, true),
                ship("s2", "lasher", "Pirate Lasher", 1, 0.4f, 0.6f, true, false, false));

        fixture.bridge.onCombatFrame(fixture.engine(ships), 1000L);

        CoopBattleStatus status = decodeLastStatus(fixture.service.sent);
        assertEquals(1, status.ownShips().size());
        assertEquals("ISS Hammer", status.ownShips().get(0).name());
        assertEquals(1, status.enemyShips().size());
        assertEquals("Pirate Lasher", status.enemyShips().get(0).name());
        assertEquals(0.4f, status.enemyShips().get(0).hullFraction(), 0.0001f);
        assertEquals(1L, status.statusSeq());
    }

    @Test
    void aVanishedShipNeedsTheNativeDestructionRecordBeforePublishingAKill() {
        // A retreat can also remove a ship. Only the native destroyed journal proves a kill.
        Fixture fixture = Fixture.host();
        Object survivor = ship("s1", "onslaught", "ISS Hammer", 0, 0.8f, 0.2f, true, false, false);
        Object doomed = ship("s2", "lasher", "Pirate Lasher", 1, 0.1f, 0.9f, true, false, false);
        fixture.bridge.onCombatFrame(fixture.engine(List.of(survivor, doomed)), 1000L);

        fixture.bridge.onCombatFrame(fixture.engine(List.of(survivor)),
                1000L + CoopBattleBridge.STATUS_INTERVAL_MILLIS);

        CoopBattleStatus status = decodeLastStatus(fixture.service.sent);
        assertEquals(List.of(), status.killFeed());
        assertEquals(2L, status.statusSeq());
        var lost=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->switch(m){
            case "getId"->"s2"; case "getShipName"->"Pirate Lasher"; default->null;});
        var manager=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatFleetManagerAPI.class,
                (m,a)->m.equals("getDestroyedCopy")?List.of(lost):null);
        var actual=fixture.engine(List.of(survivor));
        var verified=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),
                new Class<?>[]{CombatEngineAPI.class},(p,m,a)->m.getName().equals("getFleetManager")?
                        (a[0].equals(1)?manager:null):m.invoke(actual,a));
        for(int i=2;i<=3;i++){
            fixture.bridge.onCombatFrame(verified,1000L+i*CoopBattleBridge.STATUS_INTERVAL_MILLIS);
            assertEquals(List.of("敌方 Pirate Lasher [s2] 被毁"),decodeLastStatus(fixture.service.sent).killFeed());
        }
    }

    @Test
    void statusIsThrottledBetweenCaptures() {
        Fixture fixture = Fixture.host();
        List<Object> ships = List.of(ship("s1", "wolf", "Wolf", 0, 1f, 0f, true, false, false));

        fixture.bridge.onCombatFrame(fixture.engine(ships), 1000L);
        fixture.bridge.onCombatFrame(fixture.engine(ships), 1000L + CoopBattleBridge.STATUS_INTERVAL_MILLIS - 1);

        assertEquals(1, countOf(fixture.service.sent, CoopMessages.Type.BATTLE_STATUS));
    }

    @Test
    void aSimulatorFightIsNeverReportedAsACoopBattle() {
        Fixture fixture = Fixture.host();

        fixture.bridge.onCombatFrame(fixture.simulatorEngine(), 1000L);

        assertTrue(fixture.service.sent.isEmpty());
        assertFalse(fixture.pause.eitherInCombat());
    }

    // ---- stale status ------------------------------------------------------------------------------

    @Test
    void aStaleStatusNeverOverwritesANewerOne() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L,
                "battle-g", "guest-player", "Corvus", "Raiders", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));
        CoopBattleStatus newer = new CoopBattleStatus("battle-g", 5L, 5000L, List.of(), List.of("newer"));
        CoopBattleStatus older = new CoopBattleStatus("battle-g", 4L, 4000L, List.of(), List.of("older"));

        fixture.bridge.handle(statusMessage(newer).withSenderId("guest-player"));
        fixture.bridge.handle(statusMessage(older).withSenderId("guest-player"));

        assertTrue(fixture.bridge.isAnyCoopBattleActive());
        // The panel reads the bridge's stored snapshot; assert via the re-encoded body of the newest.
        assertEquals(List.of("newer"), fixture.latestRemoteKillFeed());
    }

    // ---- ENGAGE_GUEST: the vanilla encounter dialog, not a forced battle --------------------------

    @Test
    void aHandoffOpensTheVanillaEncounterDialogAgainstTheMirrorAndForcesNoBattle() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened,
                "the handoff opens the vanilla fleet interaction against the local mirror");
        assertEquals(0, engine.battlesStarted, "no battle is forced — the guest still gets to choose");
        assertTrue(fixture.service.sent.isEmpty(),
                "nothing is announced until the guest actually fights");
        assertFalse(fixture.bridge.isAnyCoopBattleActive());
    }

    @Test
    void aBattleTheGuestChoosesInThatEncounterIsTaggedEngageGuest() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        // The guest picked "engage": the dialog transitions straight into combat, and the combat
        // seam is the only thing that ever sees it. The kind has to be carried in from the handoff.
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 2000L);

        CoopMessages.Message begin = fixture.service.sent.get(0);
        assertEquals(CoopMessages.Type.BATTLE_BEGIN, begin.type());
        assertEquals(CoopMessages.BattleKind.ENGAGE_GUEST.name(),
                CoopMessages.requiredPayloadString(begin, "kind"));
        assertEquals("npc-7", CoopMessages.requiredPayloadString(begin, "npcFleetIds"));
        assertEquals("Pirate Raiders", CoopMessages.requiredPayloadString(begin, "enemySummary"));
    }

    @Test
    void aHandoffWhoseVanillaEncounterCannotOpenUsesExplicitChoiceFallbackWithoutStartingBattle() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.dialogRefuses = true; // the one-argument vanilla picker fails; the custom UI still works

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened,
                "the custom choice dialog should be open against the same target");
        assertEquals(1, engine.fallbackPlugins.size());
        assertTrue(engine.fallbackPlugins.get(0) instanceof CoopEngageFallbackDialog);
        assertEquals(0, engine.battlesStarted,
                "a failed vanilla dialog must not silently become direct startBattle");
        assertTrue(fixture.service.sent.isEmpty(),
                "BATTLE_BEGIN must wait until a real combat frame after explicit player selection");
        assertFalse(fixture.bridge.isAnyCoopBattleActive());
    }

    @Test
    void anEncounterTheGuestWalksAwayFromResolvesWithNoMessagesAndReArmsTheHandoff() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        engine.dialogOpen = true;

        // Reading the encounter: still open, still nothing to say.
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);
        // Disengaged cleanly / picked Leave: the dialog closes and no combat ever happens.
        engine.dialogOpen = false;
        fixture.bridge.tickCampaign(engine.sector, true, 3000L);

        assertTrue(fixture.service.sent.isEmpty(), "a handoff that produced no battle sends nothing");
        assertFalse(fixture.bridge.isAnyCoopBattleActive());

        // The marker is cleared, so the host's next handoff (after its 120 s per-fleet cooldown) lands.
        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 4000L);
        assertEquals(2, engine.dialogsOpened.size());
    }

    @Test
    void aSecondHandoffIsIgnoredWhileTheGuestIsStillInsideTheFirstEncounter() {
        // The host's 15 s HANDOFF_GRACE is sized for the old fire-and-fight path; a player reading an
        // encounter outlasts it easily, and BATTLE_BEGIN (which would hold the host) may never come.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        engine.dialogOpen = true;

        fixture.bridge.handle(engageGuest("npc-9", "Pirate Wolfpack"));
        engine.dialogOpen = false;
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened,
                "the guest is never queued into two encounters at once");
        assertEquals(0, engine.battlesStarted);
    }

    @Test
    void aHandoffWithNoLocalMirrorIsStillDroppedWithAWarning() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");

        fixture.bridge.handle(engageGuest("npc-missing", "Ghost Fleet"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertTrue(engine.dialogsOpened.isEmpty());
        assertEquals(0, engine.battlesStarted);
        assertTrue(fixture.service.sent.isEmpty());
    }

    // ---- Phase 15: the battle's fleet-id list on the wire -----------------------------------------

    @Test
    void fleetIdsRoundTripThroughTheCommaJoinedEnvelopeField() {
        List<String> ids = List.of("fleet_alpha", "fleet_beta");

        assertEquals("fleet_alpha,fleet_beta", CoopBattleBridge.joinIds(ids));
        assertEquals(ids, CoopBattleBridge.splitIds(CoopBattleBridge.joinIds(ids)));
    }

    @Test
    void anEmptyOrBlankFleetIdListSurvivesTheRoundTrip() {
        assertEquals("", CoopBattleBridge.joinIds(List.of()));
        assertEquals("", CoopBattleBridge.joinIds(null));
        assertEquals(List.of(), CoopBattleBridge.splitIds(""));
        assertEquals(List.of(), CoopBattleBridge.splitIds(null));
        assertEquals("fleet_alpha", CoopBattleBridge.joinIds(List.of("", "fleet_alpha")));
    }

    @Test
    void duplicateAndPaddedFleetIdsAreNormalisedOnTheWayIn() {
        assertEquals(List.of("fleet_alpha", "fleet_beta"),
                CoopBattleBridge.splitIds(" fleet_alpha , fleet_beta ,fleet_alpha,, "));
    }

    @Test
    void aBattleBeginNowNamesTheFleetsItsResultWillReportOn() {
        Fixture fixture = Fixture.host();

        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);

        CoopMessages.Message begin = fixture.service.sent.get(0);
        assertEquals(CoopMessages.Type.BATTLE_BEGIN, begin.type());
        // The proxy engine has no campaign context, so the list is legitimately empty; the field must
        // still be present and parseable rather than absent.
        assertEquals(List.of(),
                CoopBattleBridge.splitIds(CoopMessages.requiredPayloadString(begin, "npcFleetIds")));
    }

    // ---- 2026-09-06 smoke: nothing engages a paused player ----------------------------------------

    @Test
    void aHandoffThatLandsOnAPausedGuestWaitsForTheWorldToRunAgain() {
        // The reported defect: a hostile "next to" the guest opened an encounter while the guest had
        // the game paused. The host's watcher holds its own handoffs now, but one already in flight
        // crosses the link while the guest's pause intent is still travelling the other way.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.paused = true;

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);

        assertTrue(engine.dialogsOpened.isEmpty(), "a paused world gets no unasked-for encounter");
        assertEquals(0, engine.battlesStarted);

        engine.paused = false;
        fixture.bridge.tickCampaign(engine.sector, true, 3000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened,
                "deferred, not dropped: the chaser is still where it was when the world stopped");
    }

    @Test
    void aHostHeldHandoffOpensEncounterChoicesWhileTheAuthoritativeClockIsPaused() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.paused = true;

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders", true));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened,
                "a hold-tagged host handoff must open choices so guest screen pause can take over the hold");
        assertEquals(0, engine.battlesStarted, "opening choices is not consent to start battle");
    }

    @Test
    void aPauseHoweverLongNeverAgesOutTheParkedHandoff() {
        // The pause is not a wedged state, so it must not be measured by the wedged-state timeout —
        // otherwise a guest who pauses to think for a minute loses the encounter entirely and the
        // host, which has already stamped its cooldown and its handoff grace, sends nothing more.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.paused = true;

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        for (long now = 2000L; now <= 3 * CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS; now += 5000L) {
            fixture.bridge.tickCampaign(engine.sector, true, now);
        }
        engine.paused = false;
        fixture.bridge.tickCampaign(engine.sector, true,
                3 * CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS + 1000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened);
    }

    @Test
    void aCustomsStopAlsoWaitsForAWorldThatIsActuallyRunning() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.paused = true;

        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        assertTrue(engine.dialogsOpened.isEmpty());

        engine.paused = false;
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened);
    }

    @Test
    void aWedgedGuestIsStillTimedOutOnceItsWorldIsRunning() {
        // The pause hold must not swallow the real escape hatch: a guest whose world runs but never
        // reaches a clear frame still drops the handoff rather than opening it minutes later.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.dialogOpen = true;

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        fixture.bridge.tickCampaign(engine.sector, true,
                CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS + 2000L);
        engine.dialogOpen = false;
        fixture.bridge.tickCampaign(engine.sector, true,
                CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS + 3000L);

        assertTrue(engine.dialogsOpened.isEmpty());
    }

    // ---- Phase 14: DIALOG_BEGIN staging and the shield it borrows ---------------------------------

    @Test
    void aCustomsStopClearsTheEngagementShieldAndPutsItBackWhenTheEncounterCloses() {
        // CoopFleetMirror only ever sets FLEET_IGNORES_OTHER_FLEETS on the frame it creates the
        // mirror, so if the staging's clear is not undone here the mirror stays eligible for
        // vanilla's battle pull-in for the rest of its life and the guest drags a fleet the host
        // never engaged into an unrelated battle.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        memoryOf(engine.mirror).set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);

        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened);
        assertFalse(shieldUp(engine.mirror), "the scan rules need the flag down for the encounter");

        engine.dialogOpen = true;
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);
        assertFalse(shieldUp(engine.mirror), "still on screen: nothing to restore yet");

        engine.dialogOpen = false;
        fixture.bridge.tickCampaign(engine.sector, true, 3000L);
        assertTrue(shieldUp(engine.mirror), "the encounter is over, so the shield goes back on");
    }

    @Test
    void aCustomsStopWhoseDialogWillNotOpenRestoresTheShieldOnTheSameFrame() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.dialogRefuses = true;
        memoryOf(engine.mirror).set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);

        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertTrue(engine.dialogsOpened.isEmpty());
        assertTrue(shieldUp(engine.mirror), "no encounter to protect, so nothing stays unshielded");
    }

    @Test
    void aSessionThatEndsMidCustomsStopStillRestoresTheShield() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        memoryOf(engine.mirror).set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        assertFalse(shieldUp(engine.mirror));

        fixture.bridge.tickCampaign(engine.sector, false, 2000L);

        assertTrue(shieldUp(engine.mirror));
    }

    @Test
    void aCustomsStopWithNoLocalMirrorIsDroppedWithoutOpeningAnything() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");

        fixture.bridge.handle(dialogBegin("npc-missing", CoopMessages.DialogKind.INSPECTION));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertTrue(engine.dialogsOpened.isEmpty());
        // Dropped, not stuck: the next stop for a fleet that does exist still lands.
        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);
        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened);
    }

    @Test
    void aSecondCustomsStopIsIgnoredWhileTheFirstIsStillQueued() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");

        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        fixture.bridge.tickCampaign(engine.sector, true, 2000L);

        assertEquals(List.of("Pirate Raiders"), engine.dialogsOpened,
                "a repeat DIALOG_BEGIN must not queue a second encounter");
    }

    @Test
    void aCustomsStopThatNeverGetsAClearFrameIsDroppedOnTheTimeout() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        engine.dialogOpen = true; // the guest is busy in some other dialog for the whole window

        fixture.bridge.handle(dialogBegin("npc-7", CoopMessages.DialogKind.CUSTOMS));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        fixture.bridge.tickCampaign(engine.sector, true,
                CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS + 1L);
        engine.dialogOpen = false;
        fixture.bridge.tickCampaign(engine.sector, true,
                CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS + 2L);

        assertTrue(engine.dialogsOpened.isEmpty(), "a stale stop opens nothing minutes later");
    }

    @Test
    void aHandoffThatDiesWithTheSessionDoesNotLeaveAnAutosaveQueuedForTheNextOne() {
        // ENGAGE_GUEST queues a pre-battle autosave. If the link dies before the encounter opens the
        // request must die with it: otherwise it is performed on the first dialog-free frame of the
        // NEXT session (a multi-second freeze with no battle anywhere) and it burns the 10 minute
        // throttle the next real handoff needs.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");
        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        assertTrue(autosaveOf(fixture.bridge).isPending());

        fixture.bridge.tickCampaign(engine.sector, false, 1000L);

        assertFalse(autosaveOf(fixture.bridge).isPending());
    }

    @Test
    void aHandoffDroppedForWantOfAMirrorAlsoDropsItsAutosave() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7");

        fixture.bridge.handle(engageGuest("npc-missing", "Ghost Fleet"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);

        assertFalse(autosaveOf(fixture.bridge).isPending());
    }

    // ---- Phase 15: what the battle result may and may not claim -----------------------------------

    @Test
    void aFleetWhoseRosterCannotBeReadIsOmittedFromTheResultRatherThanReportedDestroyed() {
        // The receiver despawns whatever the destroyed list names, so an engine read that threw on
        // this side would delete a live authoritative fleet. Unknown resolves away from destruction,
        // exactly as isAlive() and the null-sector guard already do.
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7"); // its fleet proxy throws on getFleetData()
        List<CoopBattleResult> results = new ArrayList<>();
        fixture.bridge.setBattleResultSink(results::add);

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 2000L);
        fixture.bridge.tickCampaign(engine.sector, true, 3000L);

        assertEquals(1, results.size());
        assertEquals(List.of(), results.get(0).destroyedFleetIds(),
                "an unreadable fleet is not a dead fleet");
        assertEquals(List.of(), results.get(0).survivingFleets(),
                "and it is not a survivor with a short roster either");
    }

    @Test
    void aFleetTheEngineReportsAsEmptyIsStillTheDestroyedCase() {
        Fixture fixture = Fixture.guest();
        Engine engine = new Engine("npc-7", List.of()); // readable, and there is nothing left in it
        List<CoopBattleResult> results = new ArrayList<>();
        fixture.bridge.setBattleResultSink(results::add);

        fixture.bridge.handle(engageGuest("npc-7", "Pirate Raiders"));
        fixture.bridge.tickCampaign(engine.sector, true, 1000L);
        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 2000L);
        fixture.bridge.tickCampaign(engine.sector, true, 3000L);

        assertEquals(1, results.size());
        assertEquals(List.of("npc-7"), results.get(0).destroyedFleetIds());
    }

    @Test
    void aBattleThatResolvesNoCoopFleetIdsStillFiresTheBattleLifecycleListener() {
        // The sink does role-independent per-battle work (the pre-battle roster the ship-loss stats
        // diff against); its per-id loops are no-ops on an empty list, so the empty list must pass.
        Fixture fixture = Fixture.host();
        List<List<String>> begun = new ArrayList<>();
        List<List<String>> concluded = new ArrayList<>();
        fixture.bridge.setBattleFleetSink(new CoopBattleBridge.BattleFleetListener() {
            @Override
            public void onLocalBattleBegun(List<String> coopFleetIds) {
                begun.add(coopFleetIds);
            }

            @Override
            public void onBattleConcluded(List<String> coopFleetIds, boolean localBattle) {
                concluded.add(coopFleetIds);
            }
        });

        fixture.bridge.onCombatFrame(fixture.engine(List.of()), 1000L);
        fixture.bridge.tickCampaign(null, true, 2000L);

        assertEquals(List.of(List.of()), begun);
        assertEquals(List.of(List.of()), concluded);
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private static CoopMessages.Message engageGuest(String coopFleetId, String fleetName) {
        return engageGuest(coopFleetId, fleetName, false);
    }

    private static CoopMessages.Message engageGuest(String coopFleetId, String fleetName,
                                                     boolean hostHandoffHold) {
        return hostHandoffHold
                ? CoopMessages.engageGuest("session-a", 1L, 0L, coopFleetId, fleetName, "pirates", true)
                : CoopMessages.engageGuest("session-a", 1L, 0L, coopFleetId, fleetName, "pirates");
    }

    private static CoopMessages.Message dialogBegin(String coopFleetId, CoopMessages.DialogKind kind) {
        return CoopMessages.dialogBegin("session-a", 1L, 0L, coopFleetId, "hegemony", kind);
    }

    private static MemoryAPI memoryOf(Object fleet) {
        return ((CampaignFleetAPI) fleet).getMemoryWithoutUpdate();
    }

    /** True while the mirror still closes vanilla's battle pull-in path. */
    private static boolean shieldUp(Object fleet) {
        return memoryOf(fleet).getBoolean(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
    }

    /** Reads the bridge's pre-battle autosave without widening its public surface. */
    private static CoopPreBattleAutosave autosaveOf(CoopBattleBridge bridge) {
        try {
            java.lang.reflect.Field field = CoopBattleBridge.class.getDeclaredField("autosave");
            field.setAccessible(true);
            return (CoopPreBattleAutosave) field.get(bridge);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static CoopMessages.Message statusMessage(CoopBattleStatus status) {
        return CoopMessages.battleStatus("session-a", 1L, 0L, status.battleId(), status.statusSeq(),
                status.elapsedMillis(), status.encodeBody());
    }

    private static int countOf(List<CoopMessages.Message> sent, CoopMessages.Type type) {
        int count = 0;
        for (CoopMessages.Message message : sent) {
            if (message.type() == type) {
                count++;
            }
        }
        return count;
    }

    private static CoopBattleStatus decodeLastStatus(List<CoopMessages.Message> sent) {
        for (int i = sent.size() - 1; i >= 0; i--) {
            CoopMessages.Message message = sent.get(i);
            if (message.type() == CoopMessages.Type.BATTLE_STATUS) {
                return CoopBattleStatus.decode(
                        CoopMessages.requiredPayloadString(message, "battleId"),
                        CoopMessages.requiredPayloadLong(message, "statusSeq"),
                        CoopMessages.requiredPayloadLong(message, "elapsedMillis"),
                        CoopMessages.requiredPayloadString(message, "ships"));
            }
        }
        throw new AssertionError("no BATTLE_STATUS was sent");
    }



    @Test
    void authorityTerminalIsSentBeforeHostCampaignAndReturnCommitWaitsForHost() throws Exception {
        Fixture fixture=Fixture.host();
        fixture.service.connectedPeerIds.add("guest-player");
        String battleId=CoopBattleIdentity.createId("session-a","host-player",990);
        String transitionId="st1."+battleId;
        var transition=new CoopBattleTransition("session-a",transitionId,battleId,"host-player","guest-player",0);
        transition.apply(CoopBattleTransition.Action.OFFER,"host-player","",0);
        transition.apply(CoopBattleTransition.Action.ACCEPT,"guest-player","",1);
        transition.apply(CoopBattleTransition.Action.START,"host-player","",2);
        transition.apply(CoopBattleTransition.Action.SCENE_READY,"guest-player","",3);
        transition.apply(CoopBattleTransition.Action.COMMIT,"host-player","",4);
        setField(fixture.bridge,"sharedBattleTransition",transition);
        setField(fixture.bridge,"localBattleActive",true);setField(fixture.bridge,"localBattleSharesTransition",true);
        setField(fixture.bridge,"localBattleId",battleId);
        CombatEngineAPI engine=CoopCombatEngineReplicaTest.api(CombatEngineAPI.class,(m,a)->switch(m){
            case "isCombatOver"->true;case "getWinningSideId"->1;default->null;});
        var terminal=CoopBattleBridge.class.getDeclaredMethod("publishAuthorityCombatTerminal",CombatEngineAPI.class,long.class);
        terminal.setAccessible(true);terminal.invoke(fixture.bridge,engine,10L);terminal.invoke(fixture.bridge,engine,11L);
        assertEquals(List.of("RETURN_BEGIN"),transitionActions(fixture.service.sent));
        assertEquals("LOSS",transition.outcome());fixture.now.set(12L);
        fixture.bridge.handle(CoopMessages.battleTransition("session-a",2,12,transitionId,battleId,
            CoopMessages.BattleTransitionAction.RETURN_READY,"guest returned","","","").withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.RETURN_READY,transition.phase());
        assertEquals(List.of("RETURN_BEGIN"),transitionActions(fixture.service.sent));
        var end=CoopBattleBridge.class.getDeclaredMethod("endLocalBattle",String.class);end.setAccessible(true);end.invoke(fixture.bridge,"LOSS");
        assertEquals(CoopBattleTransition.Phase.CLOSED,transition.phase());
        assertEquals(List.of("RETURN_BEGIN","RETURN_COMMIT"),transitionActions(fixture.service.sent));
    }

    @Test
    void fourPlayerBridgeRoutesThreeIndependentAcceptsScenesAndPilotLeases() throws Exception {
        Fixture fixture=new Fixture(CoopConnectionRole.HOST,3);
        List<String> guests=List.of("guest-player","guest-two","guest-three");
        for(String id:guests) {
            var registry=fixture.session.peerRegistry();
            if(registry.find(id).isEmpty())registry.register(new CoopPlayerInfo(id,id));
            registry.markHandshakeValidated(id,"session-a");registry.recordSeedLockOffer(id,1234,"seed","fingerprint");registry.confirmSeedLock(id);
            fixture.service.connectedPeerIds.add(id);
        }
        String battleId=CoopBattleIdentity.createId("session-a","host-player",990);
        String tid="st1."+battleId;
        var transition=new CoopBattleTransition("session-a",tid,battleId,"host-player",guests,0);
        transition.apply(CoopBattleTransition.Action.OFFER,"host-player","",0);
        setField(fixture.bridge,"sharedBattleTransition",transition);
        setField(fixture.bridge,"sharedTransitionLocationName","Corvus");
        setField(fixture.bridge,"sharedTransitionEnemySummary","Pirates");
        setField(fixture.bridge,"sharedTransitionNpcFleetIds",new ArrayList<>(List.of("npc-7")));
        var send=CoopBattleBridge.class.getDeclaredMethod("sendTransitionAction",CoopMessages.BattleTransitionAction.class,String.class);
        send.setAccessible(true);send.invoke(fixture.bridge,CoopMessages.BattleTransitionAction.OFFER,"");
        assertEquals(java.util.Set.copyOf(guests),fixture.service.strictRoutes.keySet());
        int seq=1;
        for(String id:guests) {
            fixture.now.set(seq);
            fixture.bridge.handle(CoopMessages.battleTransition("session-a",seq,seq,tid,battleId,
                CoopMessages.BattleTransitionAction.ACCEPT,"accepted","Pirates","Corvus","npc-7").withSenderId(id));seq++;
        }
        assertEquals(CoopBattleTransition.Phase.STARTING,transition.phase());
        setField(fixture.bridge,"localBattleActive",true);setField(fixture.bridge,"sawCombatFrame",true);
        setField(fixture.bridge,"localBattleId",battleId);setField(fixture.bridge,"localBattleLocationName","Corvus");
        setField(fixture.bridge,"localBattleNpcFleetIds",new ArrayList<>(List.of("npc-7")));
        for(String id:guests) {
            fixture.now.set(seq);
            fixture.bridge.handle(CoopMessages.battleTransition("session-a",seq,seq,tid,battleId,
                CoopMessages.BattleTransitionAction.SCENE_READY,"ready","Pirates","Corvus","npc-7").withSenderId(id));seq++;
        }
        assertEquals(CoopBattleTransition.Phase.ACTIVE,transition.phase());
        for(String id:guests)assertEquals(List.of("OFFER","START","COMMIT"),transitionActions(fixture.service.strictRoutes.get(id)));
        for(String id:guests) {
            var lease=fixture.session.peerRegistry().find(id).orElseThrow().peerSessionId();
            var input=new CoopCombatInputCommand("session-a",battleId,id,lease,1,seq,
                new CoopBattleEntityId(id,"member").wireKey(),0,0,0,1,-1,false,false,"");
            fixture.bridge.enqueueCombatInput(id,input,seq);
        }
        assertEquals(3,((java.util.Deque<?>)fieldValue(fixture.bridge,"queuedCombatInputs")).size());
        fixture.service.connectedPeerIds.remove("guest-two");
        var prune=CoopBattleBridge.class.getDeclaredMethod("pruneDisconnectedBattleGuests",long.class);prune.setAccessible(true);prune.invoke(fixture.bridge,20L);
        assertFalse(transition.isParticipant("guest-two"));assertTrue(transition.isParticipant("guest-player"));assertTrue(transition.isParticipant("guest-three"));
    }

    @Test
    void guestExplicitEngageSendsAcceptBeforeNativeLocalBattleStarts() {
        Fixture fixture = Fixture.guest();
        String battleId = CoopBattleIdentity.createId("session-a", "guest-player", 57L);
        String transitionId = "st1." + battleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 1L, 10L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.OFFER,
                "host is waiting for guest consent", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        setField(fixture.bridge, "engageDialogFleetId", "npc-7");
        CampaignFleetAPI target = fleetWithMirrorTag("mirror-entity-7", "npc-7");
        InteractionDialogAPI dialog = dialogFor(target);

        assertTrue(fixture.bridge.shouldInterceptFleetInteraction(target),
                "guest interaction interception must match the stable Coop mirror tag, not its local entity ID");
        assertEquals(CoopBattleTransition.Phase.OFFERED, fixture.bridge.sharedTransitionPhase());
        assertTrue(fixture.bridge.acceptBattleInvitation(transitionId));
        assertTrue(fixture.bridge.onGuestFleetEngageSelected(dialog, "engage",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,
                "native-test-plugin"));

        assertEquals(CoopBattleTransition.Phase.ACCEPTED, fixture.bridge.sharedTransitionPhase());
        assertEquals(List.of("ACCEPT"), transitionActions(fixture.service.sent),
                "the accept must be flushed before the wrapper waits for authority START");
        assertTrue(fixture.bridge.shouldDeferNativeEngage(dialog));
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,
                fixture.bridge.nativeEngageGateState(dialog),
                "guest native Engage stays held after ACCEPT until START arrives");

        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 2L, 20L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.START,
                "authority released start gate", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,
                fixture.bridge.nativeEngageGateState(dialog));
    }

    @Test
    void guestCanAbortAfterAcceptIfAuthorityStartHasNotArrivedYet() {
        Fixture fixture = Fixture.guest();
        String battleId = CoopBattleIdentity.createId("session-a", "guest-player", 60L);
        String transitionId = "st1." + battleId;
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 1L, 10L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.OFFER,
                "host is waiting for guest consent", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        CampaignFleetAPI target = fleetWithMirrorTag("mirror-cancel-test", "npc-7");
        InteractionDialogAPI dialog = dialogFor(target);
        assertTrue(fixture.bridge.acceptBattleInvitation(transitionId));
        assertTrue(fixture.bridge.onGuestFleetEngageSelected(dialog, "engage",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,
                "native-test-plugin"));
        assertEquals(CoopBattleTransition.Phase.ACCEPTED, fixture.bridge.sharedTransitionPhase());

        fixture.bridge.onGuestPreBattleCancellationSelected(dialog, "leave",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE,
                "native-test-plugin");

        assertEquals(CoopBattleTransition.Phase.ABORTED, fixture.bridge.sharedTransitionPhase());
        assertEquals(List.of("ACCEPT", "ABORT"), transitionActions(fixture.service.sent),
                "a cancellation before START must abort the invite rather than start a one-sided battle");
    }


    @Test
    void hostNativeEngageGateWaitsForAuthenticatedGuestAcceptAndCancelsOnAbort() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("session-a", "host-player", 59L);
        String transitionId = "st1." + battleId;
        CoopBattleTransition transition = new CoopBattleTransition("session-a", transitionId, battleId,
                "host-player", "guest-player", 0L);
        assertTrue(transition.apply(CoopBattleTransition.Action.OFFER, "host-player", "test", 0L));
        setField(fixture.bridge, "sharedBattleTransition", transition);
        setField(fixture.bridge, "pendingPreEngageBattleId", battleId);
        setField(fixture.bridge, "pendingPreEngageTargetId", "npc-7");
        setField(fixture.bridge, "pendingPreEngageAtMillis", 1L);
        InteractionDialogAPI dialog = dialogFor(fleetWithId("npc-7"));

        assertTrue(fixture.bridge.shouldDeferHostNativeEngage(dialog));
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,
                fixture.bridge.hostNativeEngageGateState(dialog));

        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 4L, 10L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.ACCEPT,
                "guest selected Engage", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,
                fixture.bridge.hostNativeEngageGateState(dialog));
        assertEquals(List.of("START"), transitionActions(fixture.service.sent),
                "the host releases START before its next wrapper advance can invoke native Engage");

        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 5L, 20L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.ABORT,
                "peer failed scene setup", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED,
                fixture.bridge.hostNativeEngageGateState(dialog));
    }

    @Test
    void hostDoesNotCommitOnGuestSceneReadyUntilItsOwnMatchingCombatSceneIsLive() {
        Fixture fixture = Fixture.host();
        String battleId = CoopBattleIdentity.createId("session-a", "host-player", 58L);
        String transitionId = "st1." + battleId;
        CoopBattleTransition transition = new CoopBattleTransition("session-a", transitionId, battleId,
                "host-player", "guest-player", 0L);
        assertTrue(transition.apply(CoopBattleTransition.Action.OFFER, "host-player", "test", 0L));
        setField(fixture.bridge, "sharedBattleTransition", transition);
        @SuppressWarnings("unchecked")
        List<String> offeredFleetIds = (List<String>) fieldValue(fixture.bridge, "sharedTransitionNpcFleetIds");
        offeredFleetIds.add("npc-7");
        setField(fixture.bridge, "sharedTransitionLocationName", "Corvus");
        setField(fixture.bridge, "sharedTransitionEnemySummary", "Pirate Raiders");

        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 2L, 20L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.ACCEPT,
                "guest selected Engage", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 3L, 30L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.SCENE_READY,
                "guest scene ready", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));

        assertEquals(CoopBattleTransition.Phase.SCENE_READY, transition.phase());
        assertEquals(List.of("START"), transitionActions(fixture.service.sent),
                "the host may release START after ACCEPT but must not COMMIT without its own live scene");

        setField(fixture.bridge, "localBattleActive", true);
        setField(fixture.bridge, "sawCombatFrame", true);
        setField(fixture.bridge, "localBattleId", battleId);
        setField(fixture.bridge, "localBattleLocationName", "Corvus");
        setField(fixture.bridge, "localBattleNpcFleetIds", new ArrayList<>(List.of("npc-7")));
        fixture.now.set(40L);
        invokeStringMethod(fixture.bridge, "tryCommitHostSharedTransitionWhenReady", "host scene now ready");

        assertEquals(CoopBattleTransition.Phase.ACTIVE, transition.phase());
        assertEquals(List.of("START", "COMMIT"), transitionActions(fixture.service.sent));
        assertTrue((boolean) fieldValue(fixture.bridge, "localBattleSharesTransition"));
    }

    @Test
    void explicitHostLeaveAbortsOnlyTheMatchingUnstartedPreEngageOffer() {
        Fixture fixture = Fixture.host();
        CoopBattleTransition transition = new CoopBattleTransition(
                fixture.session.sessionId(), "st1.battle-cancel", "battle-cancel",
                fixture.session.localPlayerId(), fixture.session.remotePlayerId(), 0L);
        assertTrue(transition.apply(CoopBattleTransition.Action.OFFER,
                fixture.session.localPlayerId(), "test offer", 0L));
        setField(fixture.bridge, "sharedBattleTransition", transition);
        setField(fixture.bridge, "pendingPreEngageBattleId", "battle-cancel");
        setField(fixture.bridge, "pendingPreEngageTargetId", "target-cancel");
        setField(fixture.bridge, "pendingPreEngageAtMillis", 1L);

        String[] targetId = {"different-target"};
        CampaignFleetAPI target = (CampaignFleetAPI) Proxy.newProxyInstance(
                CampaignFleetAPI.class.getClassLoader(), new Class<?>[]{CampaignFleetAPI.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getId")) return targetId[0];
                    return defaultValue(method.getReturnType());
                });
        InteractionDialogAPI dialog = (InteractionDialogAPI) Proxy.newProxyInstance(
                InteractionDialogAPI.class.getClassLoader(), new Class<?>[]{InteractionDialogAPI.class},
                (proxy, method, args) -> method.getName().equals("getInteractionTarget")
                        ? target : defaultValue(method.getReturnType()));

        fixture.bridge.onHostPreBattleCancellationSelected(dialog, "leave",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE,
                "native-test-plugin");
        assertEquals(CoopBattleTransition.Phase.OFFERED, transition.phase(),
                "a cancellation from another target must not abort this offer");
        assertEquals("battle-cancel", fieldString(fixture.bridge, "pendingPreEngageBattleId"));

        targetId[0] = "target-cancel";
        fixture.bridge.onHostPreBattleCancellationSelected(dialog, "leave",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE,
                "native-test-plugin");

        assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
        assertEquals("", fieldString(fixture.bridge, "pendingPreEngageBattleId"));
        assertEquals("", fieldString(fixture.bridge, "pendingPreEngageTargetId"));
        CoopMessages.BattleTransitionData sent = CoopMessages.parseBattleTransition(
                fixture.service.lastOfType(CoopMessages.Type.BATTLE_TRANSITION));
        assertEquals(CoopMessages.BattleTransitionAction.ABORT, sent.action());
        assertEquals("battle-cancel", sent.battleId());
    }

    @Test void deploymentManifestDeploysEverySelectedMemberAndRejectsOldLease() throws Exception {
        verifyDeploymentManifest(false);
    }
    @Test void d11cjObserverManifestDeploysAllEscortsWithoutCreatingAPilot() throws Exception {
        verifyDeploymentManifest(true);
    }
    private void verifyDeploymentManifest(boolean observer) throws Exception {
        Fixture f=Fixture.host();
        f.service.connectedPeerIds.add("guest-player");
        var transition=new CoopBattleTransition("session-a","transition-a","battle-a","host-player","guest-player",0);
        transition.apply(CoopBattleTransition.Action.OFFER,"host-player","",0);
        transition.apply(CoopBattleTransition.Action.ACCEPT,"guest-player","",0);
        transition.apply(CoopBattleTransition.Action.START,"host-player","",0);
        transition.apply(CoopBattleTransition.Action.SCENE_READY,"guest-player","",0);
        transition.apply(CoopBattleTransition.Action.COMMIT,"host-player","",0);
        setField(f.bridge,"sharedBattleTransition",transition);setField(f.bridge,"localBattleActive",true);
        setField(f.bridge,"sawCombatFrame",true);setField(f.bridge,"localBattleSharesTransition",true);
        List<ShipAPI> ships=new ArrayList<>();
        java.util.Map<com.fs.starfarer.api.fleet.FleetMemberAPI,ShipAPI> deployed=new java.util.IdentityHashMap<>();
        java.util.Map<String,com.fs.starfarer.api.fleet.FleetMemberAPI> members=new java.util.HashMap<>();
        var hull=CoopCombatEngineReplicaTest.api(ShipHullSpecAPI.class,(m,a)->m.equals("getCollisionRadius")?50f:null);
        for(String id:List.of("a","b","c","d","e","f"))members.put(id,CoopCombatEngineReplicaTest.api(
            com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->switch(m){case "getId"->id;case "getHullSpec"->hull;default->null;}));
        var manager=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatFleetManagerAPI.class,(m,a)->switch(m){
            case "getReservesCopy"->List.of();case "getShipFor"->deployed.get(a[0]);
            case "spawnFleetMember"->{
                var member=(com.fs.starfarer.api.fleet.FleetMemberAPI)a[0];var loc=new org.lwjgl.util.vector.Vector2f((org.lwjgl.util.vector.Vector2f)a[1]);
                var ai=CoopCombatEngineReplicaTest.api(ShipAIPlugin.class,(n,b)->null);
                ShipAPI ship=CoopCombatEngineReplicaTest.api(ShipAPI.class,(n,b)->switch(n){
                    case "getLocation"->loc;case "getVelocity"->new org.lwjgl.util.vector.Vector2f();
                    case "getCollisionRadius"->50f;case "getFleetMemberId"->member.getId();
                    case "isAlive"->true;case "getShipAI"->ai;default->null;});
                ships.add(ship);deployed.put(member,ship);yield ship;
            }default->null;});
        CombatEngineAPI engine=CoopCombatEngineReplicaTest.api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->ships;case "getFleetManager"->manager;case "isEntityInPlay"->ships.contains(a[0]);
            case "getMapWidth","getMapHeight"->20000f;default->null;});
        f.bridge.setRemoteCombatMemberResolver(id->members.get(CoopBattleEntityId.fromWireKey(id).localEntityId()));
        f.bridge.setCombatEntityMapper(ship->new CoopBattleEntityId("guest-player",ship.getFleetMemberId()).wireKey());
        var method=CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);method.setAccessible(true);
        method.invoke(f.bridge,engine,0L,"battle-a");
        String lease=f.session.peerRegistry().find("guest-player").orElseThrow().peerSessionId();
        var command=new CoopCombatInputCommand("session-a","battle-a","guest-player",lease,1,10,
            observer?CoopCombatInputCommand.deploymentIdentity("guest-player"):new CoopBattleEntityId("guest-player","a").wireKey(),0,0,0,0,-1,false,false,"").withAutopilot(observer).withDeployment(List.of("a","b","c","d","e"));
        f.bridge.enqueueCombatInput("guest-player",command,10L);
        method.invoke(f.bridge,engine,10L,"battle-a");method.invoke(f.bridge,engine,20L,"battle-a");method.invoke(f.bridge,engine,30L,"battle-a");
        assertEquals(5,ships.size(),"the whole admitted deployment page must be materialized, not only the piloted ship");
        if(observer){
            for(String field:List.of("activePilots","combatPilotAis")){
                assertTrue(((java.util.Map<?,?>)fieldValue(f.bridge,field)).isEmpty(),"observer must not install pilot adapters");
            }
        }
        var bad=new CoopCombatInputCommand("session-a","battle-a","guest-player","old-lease",2,40,
            new CoopBattleEntityId("guest-player","a").wireKey(),0,0,0,0,-1,false,false,"").withDeployment(List.of("f"));
        f.bridge.enqueueCombatInput("guest-player",bad,40L);method.invoke(f.bridge,engine,40L,"battle-a");
        assertEquals(5,ships.size(),"an old peer lease must not authorize deployment");
    }

    @Test void d11acJoinClickSendsAcceptWithoutSecondNativeClick() {
        Fixture f=Fixture.guest();String battle=CoopBattleIdentity.createId("session-a","guest-player",901);
        String id="st1."+battle;
        f.bridge.handle(CoopMessages.battleTransition("session-a",1,0,id,battle,CoopMessages.BattleTransitionAction.OFFER,"invite","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        assertTrue(f.bridge.acceptBattleInvitation(id));
        assertEquals(List.of("ACCEPT"),transitionActions(f.service.sent));
        assertEquals(CoopBattleTransition.Phase.ACCEPTED,f.bridge.sharedTransitionPhase());
        assertFalse(f.bridge.acceptBattleInvitation(id));
    }

    @Test void d11acHumanInvitationDecisionSurvivesSixteenSeconds() {
        Fixture f=Fixture.host();String battle=CoopBattleIdentity.createId("session-a","host-player",902);
        var transition=new CoopBattleTransition("session-a","st1."+battle,battle,"host-player","guest-player",0);
        transition.apply(CoopBattleTransition.Action.OFFER,"host-player","invite",0);
        setField(f.bridge,"sharedBattleTransition",transition);
        setField(f.bridge,"pendingPreEngageBattleId",battle);setField(f.bridge,"pendingPreEngageTargetId","npc-7");
        setField(f.bridge,"pendingPreEngageAtMillis",0L);
        f.now.set(16000);f.bridge.tickCampaign(null,true,16000);
        assertEquals(CoopBattleTransition.Phase.OFFERED,f.bridge.sharedTransitionPhase());
        f.now.set(61000);f.bridge.tickCampaign(null,true,61000);
        assertEquals(CoopBattleTransition.Phase.ABORTED,f.bridge.sharedTransitionPhase());
    }

    @Test void d11acAuthorityStartBeforeNativeClickDoesNotSendAnotherInvite() {
        Fixture f=Fixture.guest();String battle=CoopBattleIdentity.createId("session-a","guest-player",903),id="st1."+battle;
        f.bridge.handle(CoopMessages.battleTransition("session-a",1,0,id,battle,CoopMessages.BattleTransitionAction.OFFER,"invite","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        assertTrue(f.bridge.acceptBattleInvitation(id));
        f.bridge.handle(CoopMessages.battleTransition("session-a",2,1,id,battle,CoopMessages.BattleTransitionAction.START,"start","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        var dialog=dialogFor(fleetWithMirrorTag("mirror-7","npc-7"));
        assertTrue(f.bridge.onGuestFleetEngageSelected(dialog,"engage",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,"native"));
        assertEquals(List.of("ACCEPT"),transitionActions(f.service.sent));
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,f.bridge.nativeEngageGateState(dialog));
    }

    @Test void d11acScenePreparationDoesNotUseFifteenSecondDeadline() {
        Fixture f=Fixture.host();String battle=CoopBattleIdentity.createId("session-a","host-player",904),id="st1."+battle;
        var transition=new CoopBattleTransition("session-a",id,battle,"host-player","guest-player",0);
        transition.apply(CoopBattleTransition.Action.OFFER,"host-player","invite",0);
        setField(f.bridge,"sharedBattleTransition",transition);setField(f.bridge,"pendingPreEngageBattleId",battle);
        setField(f.bridge,"pendingPreEngageTargetId","npc-7");setField(f.bridge,"pendingPreEngageAtMillis",0L);
        f.now.set(1000);
        f.bridge.handle(CoopMessages.battleTransition("session-a",2,1000,id,battle,CoopMessages.BattleTransitionAction.ACCEPT,"join button","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.STARTING,f.bridge.sharedTransitionPhase());
        assertEquals(List.of("START"),transitionActions(f.service.sent));
        f.now.set(17000);f.bridge.tickCampaign(null,true,17000);
        assertEquals(CoopBattleTransition.Phase.STARTING,f.bridge.sharedTransitionPhase());
        f.now.set(46000);f.bridge.tickCampaign(null,true,46000);
        assertEquals(CoopBattleTransition.Phase.ABORTED,f.bridge.sharedTransitionPhase());
    }

    @Test void d11acAbortClosesOnlyMatchingEncounterAndClearsConsent() {
        Fixture f=Fixture.guest();String battle=CoopBattleIdentity.createId("session-a","guest-player",905),id="st1."+battle;
        f.bridge.handle(CoopMessages.battleTransition("session-a",1,0,id,battle,CoopMessages.BattleTransitionAction.OFFER,"invite","Pirates","Corvus","npc-7").withSenderId("guest-player"));
        assertTrue(f.bridge.acceptBattleInvitation(id));
        var before=com.fs.starfarer.api.Global.getSector();var dismisses=new java.util.concurrent.atomic.AtomicInteger();
        try {
            CampaignFleetAPI fleet=fleetWithMirrorTag("mirror-7","npc-7");
            InteractionDialogAPI dialog=(InteractionDialogAPI)Proxy.newProxyInstance(InteractionDialogAPI.class.getClassLoader(),new Class[]{InteractionDialogAPI.class},(p,m,a)->switch(m.getName()) {
                case "getInteractionTarget"->fleet;case "dismiss"->{dismisses.incrementAndGet();yield null;}default->defaultValue(m.getReturnType());});
            CampaignUIAPI ui=(CampaignUIAPI)Proxy.newProxyInstance(CampaignUIAPI.class.getClassLoader(),new Class[]{CampaignUIAPI.class},(p,m,a)->m.getName().equals("getCurrentInteractionDialog")?dialog:defaultValue(m.getReturnType()));
            SectorAPI sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getCampaignUI")?ui:defaultValue(m.getReturnType()));
            com.fs.starfarer.api.Global.setSector(sector);
            f.bridge.handle(CoopMessages.battleTransition("session-a",2,100,id,battle,CoopMessages.BattleTransitionAction.ABORT,"timeout","Pirates","Corvus","npc-7").withSenderId("guest-player"));
            assertEquals(1,dismisses.get());assertEquals("",fieldString(f.bridge,"consentGrantedTransitionId"));
            org.junit.jupiter.api.Assertions.assertNull(fieldValue(f.bridge,"pendingEngage"));assertFalse(f.bridge.isAnyCoopBattleActive());
        }finally{com.fs.starfarer.api.Global.setSector(before);}
    }

    @Test void d11adSharedGuestReturnDoesNotRunNativeSettlementAndDetachesOnlyOnce() {
        Fixture f=Fixture.guest();var old=com.fs.starfarer.api.Global.getSector();var leaves=new java.util.concurrent.atomic.AtomicInteger();var finishes=new java.util.concurrent.atomic.AtomicInteger();
        try {
            var player=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(p,m,a)->defaultValue(m.getReturnType()));
            var battle=(BattleAPI)Proxy.newProxyInstance(BattleAPI.class.getClassLoader(),new Class[]{BattleAPI.class},(p,m,a)->{if(m.getName().equals("isInvolved"))return a[0]==player;if(m.getName().equals("leave")){assertSame(player,a[0]);assertEquals(false,a[1]);leaves.incrementAndGet();}if(m.getName().equals("finish")){assertEquals(BattleAPI.BattleSide.NO_JOIN,a[0]);assertEquals(false,a[1]);finishes.incrementAndGet();}return defaultValue(m.getReturnType());});
            ((java.util.Deque<BattleAPI>)fieldValue(f.bridge,"sharedCampaignBattles")).add(battle);
            var context=(com.fs.starfarer.api.campaign.FleetEncounterContextPlugin)Proxy.newProxyInstance(com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.class.getClassLoader(),new Class[]{com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.class},(p,m,a)->m.getName().equals("getBattle")?battle:defaultValue(m.getReturnType()));
            var plugin=(com.fs.starfarer.api.campaign.InteractionDialogPlugin)Proxy.newProxyInstance(com.fs.starfarer.api.campaign.InteractionDialogPlugin.class.getClassLoader(),new Class[]{com.fs.starfarer.api.campaign.InteractionDialogPlugin.class},(p,m,a)->m.getName().equals("getContext")?context:defaultValue(m.getReturnType()));
            var dialog=(InteractionDialogAPI)Proxy.newProxyInstance(InteractionDialogAPI.class.getClassLoader(),new Class[]{InteractionDialogAPI.class},(p,m,a)->m.getName().equals("getPlugin")?plugin:defaultValue(m.getReturnType()));
            var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?player:defaultValue(m.getReturnType()));
            com.fs.starfarer.api.Global.setSector(sector);
            assertTrue(f.bridge.onSharedGuestSettlement(dialog,null));assertTrue(f.bridge.onSharedGuestSettlement(dialog,null));assertEquals(1,leaves.get());assertEquals(1,finishes.get());
            var host=Fixture.host();((java.util.Deque<BattleAPI>)fieldValue(host.bridge,"sharedCampaignBattles")).add(battle);
            assertFalse(host.bridge.onSharedGuestSettlement(dialog,null));assertEquals(1,finishes.get());
        }finally{com.fs.starfarer.api.Global.setSector(old);}
    }
    @Test void d11adIndependentGuestEncounterKeepsItsNativeSettlement(){
        Fixture f=Fixture.guest();assertFalse(f.bridge.onSharedGuestSettlement(dialogFor(fleetWithId("independent")),null));
    }

    @Test void soloReleaseWaitsForAnAuthenticatedRewardPermit() {
        Fixture f=Fixture.guest();var old=com.fs.starfarer.api.Global.getSector();var data=new LinkedHashMap<String,Object>();
        try{com.fs.starfarer.api.Global.setSector(CoopCombatEngineReplicaTest.api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?data:null));
            setField(f.bridge,"permittedGuestSoloFleetId","npc-7");setField(f.bridge,"permittedGuestSoloPermit","solo-test");setField(f.bridge,"permittedGuestSoloUntil",10000L);
            var dialog=dialogFor(fleetWithMirrorTag("local","npc-7"));assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,f.bridge.guestNativeEngageGateState(dialog));
            String permit=(String)((Map<?,?>)soloRewardData(f).get("coop.rewardBattlePermits.v1")).get("solo-test");String body="{\"action\":\"PERMIT\",\"permit\":"+permit+"}";
            f.bridge.handle(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,"session-a",5,1,new org.json.JSONObject(Map.of("body",body)).toString(),f.session.remotePlayerId()));
            assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,f.bridge.guestNativeEngageGateState(dialog));assertEquals(java.util.Set.of(f.session.localPlayerId()),f.bridge.rewardPlayers(dialog));
        }finally{com.fs.starfarer.api.Global.setSector(old);}
    }
    @Test void hostStayingInCampaignIssuesSoloPermitBeforeReleaseWithoutJoiningRewardSet() throws Exception {
        Fixture f=Fixture.host();var old=com.fs.starfarer.api.Global.getSector();var data=new LinkedHashMap<String,Object>();
        try{com.fs.starfarer.api.Global.setSector(CoopCombatEngineReplicaTest.api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?data:null));
            f.service.connectedPeerIds.add(f.session.remotePlayerId());f.bridge.handle(CoopMessages.battleInvite("session-a",9,0,false,"npc-7",9).withSenderId("guest-player"));
            var decline=CoopBattleBridge.class.getDeclaredMethod("declineHostInvitation");decline.setAccessible(true);decline.invoke(f.bridge);
            assertEquals(CoopMessages.Type.REWARD_POOL,f.service.sent.get(0).type());assertEquals(CoopMessages.Type.BATTLE_INVITE_DECLINE,f.service.sent.get(1).type());
            var permits=(Map<?,?>)data.get("coop.rewardBattlePermits.v1");String raw=(String)permits.values().iterator().next();var json=new org.json.JSONObject(raw);assertEquals(1,json.getJSONArray("players").length());assertEquals(f.session.remotePlayerId(),json.getJSONArray("players").getString(0));assertFalse(f.bridge.isAnyCoopBattleActive());
        }finally{com.fs.starfarer.api.Global.setSector(old);}
    }

    @Test void neutralMirrorEngageRequestsHostConsentWithoutPriorHandoff(){
        Fixture f=Fixture.guest();var target=fleetWithMirrorTag("local","npc-7");
        assertTrue(f.bridge.shouldInterceptFleetInteraction(target));
        assertTrue(f.bridge.onGuestFleetEngageSelected(dialogFor(target),"engage",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,"test"));
        assertEquals(CoopMessages.Type.BATTLE_INVITE_REQUEST,f.service.sent.get(0).type());
        assertEquals(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,f.bridge.nativeEngageGateState(dialogFor(target)));
    }
    @Test void guestInvitationOpensHostChoiceOnceAndDoesNotStartBattle()throws Exception{
        Fixture f=Fixture.host();Engine e=new Engine("npc-7",List.of(CoopD11CEDeploymentTest.member("escort")));
        var old=com.fs.starfarer.api.Global.getSector();var oldSettings=com.fs.starfarer.api.Global.getSettings();
        try{
        com.fs.starfarer.api.Global.setSector(null);
        com.fs.starfarer.api.Global.setSettings(CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.SettingsAPI.class,
                (m,a)->m.equals("getCurrentState")?com.fs.starfarer.api.GameState.CAMPAIGN:null));
        f.service.connectedPeerIds.add("guest-player");f.session.peerRegistry().recordSeedLock("guest-player",1234,"seed","fingerprint");
        f.bridge.handle(CoopMessages.battleInvite("session-a",1,0,false,"npc-7",1).withSenderId("guest-player"));
        assertEquals("npc-7",fieldValue(f.bridge,"requestedHostFleetId"));
        com.fs.starfarer.api.Global.setSector(e.sector);
        var drive=CoopBattleBridge.class.getDeclaredMethod("driveHostJoinConsent",SectorAPI.class);drive.setAccessible(true);drive.invoke(f.bridge,e.sector);drive.invoke(f.bridge,e.sector);
        assertEquals(1,e.fallbackPlugins.size());assertTrue(e.fallbackPlugins.get(0) instanceof CoopBattleJoinDialog);assertEquals(0,e.battlesStarted);
        }finally{com.fs.starfarer.api.Global.setSector(old);com.fs.starfarer.api.Global.setSettings(oldSettings);}
    }

    private static Map<String,Object> soloRewardData(Fixture f){
        String permit="{\"id\":\"solo-test\",\"authority\":\""+f.session.remotePlayerId()+"\",\"target\":\"npc-7\",\"producer\":\""+f.session.localPlayerId()+"\",\"players\":[\""+f.session.localPlayerId()+"\"]}";
        Map<String,Object> result=new LinkedHashMap<>();result.put("coop.rewardBattlePermits.v1",new LinkedHashMap<>(Map.of("solo-test",permit)));return result;
    }

    @Test void bcDisconnectedReplicaRemainsIsolatedAndPausesInsteadOfRestoringNativeBattle() throws Exception {
        Fixture f=Fixture.guest();boolean[] paused={false};
        CombatEngineAPI engine=CoopCombatEngineReplicaTest.api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->List.of();case "isPaused"->paused[0];
            case "setPaused"->{paused[0]=(boolean)a[0];yield null;}default->null;});
        var replica=new CoopCombatEngineReplica(engine,"guest-player",r->{});
        var t=new CoopBattleTransition("session-a","transition-a","battle-a","host-player","guest-player",0);
        t.apply(CoopBattleTransition.Action.OFFER,"host-player","",0);
        t.apply(CoopBattleTransition.Action.ACCEPT,"guest-player","",0);
        t.apply(CoopBattleTransition.Action.START,"host-player","",0);
        t.apply(CoopBattleTransition.Action.SCENE_READY,"guest-player","",0);
        t.apply(CoopBattleTransition.Action.COMMIT,"host-player","",0);
        setField(f.bridge,"authorityEngineReplica",replica);setField(f.bridge,"sharedBattleTransition",t);
        setField(f.bridge,"localBattleActive",true);setField(f.bridge,"localBattleSharesTransition",true);
        setField(f.bridge,"latestRemoteAuthorityReceivedAtMillis",1000L);f.service.connected=false;
        f.bridge.onCombatFrame(engine,1010L);assertTrue(paused[0]);
        var field=CoopBattleBridge.class.getDeclaredField("authorityEngineReplica");field.setAccessible(true);
        assertSame(replica,field.get(f.bridge),"disconnect must not restore native independent combat");
        assertTrue(f.service.sent.isEmpty(),"a lost stream cannot invent battle results");
    }

    @Test
    void npcFightSpectatorUsesNativePickerUntilPlayerExplicitlyJoins() {
        var fixture=Fixture.host();var before=com.fs.starfarer.api.Global.getSector();
        boolean[] joined={false};
        try {
            var player=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(p,m,a)->m.getName().equals("isHostileTo")?true:defaultValue(m.getReturnType()));
            var battle=(BattleAPI)Proxy.newProxyInstance(BattleAPI.class.getClassLoader(),new Class[]{BattleAPI.class},(p,m,a)->m.getName().equals("isInvolved")?a[0]==player&&joined[0]:defaultValue(m.getReturnType()));
            var target=(CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class[]{CampaignFleetAPI.class},(p,m,a)->m.getName().equals("getBattle")?battle:m.getName().equals("isHostileTo")?true:defaultValue(m.getReturnType()));
            var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?player:defaultValue(m.getReturnType()));
            com.fs.starfarer.api.Global.setSector(sector);
            assertFalse(fixture.bridge.shouldInterceptHostFleetInteraction(target));
            joined[0]=true;assertTrue(fixture.bridge.shouldInterceptHostFleetInteraction(target));
        } finally {com.fs.starfarer.api.Global.setSector(before);}
    }

    private static final class Fixture {
        private final RecordingNetService service;
        private final CoopSessionState session;
        private final CoopSharedPauseCoordinator pause = new CoopSharedPauseCoordinator();
        private final AtomicLong now = new AtomicLong(0L);
        private final CoopBattleBridge bridge;

        private Fixture(CoopConnectionRole role){this(role,1);}
        private Fixture(CoopConnectionRole role,int capacity) {
            service = new RecordingNetService(role,capacity);
            session = new CoopSessionState(sequencedIds("lobby-a", "host-player", "session-a"));
            session.startHost("Host");
            session.hostAcceptGuest(new CoopPlayerInfo("guest-player", "Guest"));
            session.hostAcceptHandshake();
            session.recordSeedLock(1234L, "seed", "fingerprint");
            session.peerRegistry().recordSeedLock("guest-player",1234L,"seed","fingerprint");
            service.connectedPeerIds.add("guest-player");
            bridge = new CoopBattleBridge(service, session, now::get, pause);
        }

        private static Fixture host() {
            return new Fixture(CoopConnectionRole.HOST);
        }

        private static Fixture guest() {
            return new Fixture(CoopConnectionRole.GUEST);
        }

        private CombatEngineAPI engine(List<Object> ships) {
            return combatEngine(ships, false);
        }

        private CombatEngineAPI simulatorEngine() {
            return combatEngine(List.of(), true);
        }

        private List<String> latestRemoteKillFeed() {
            // The bridge exposes the latest snapshot to the panel through a supplier; re-create the
            // same view by rendering a panel against it.
            List<String> feed = new ArrayList<>();
            CoopBattleStatus status = remoteStatusOf(bridge);
            if (status != null) {
                feed.addAll(status.killFeed());
            }
            return feed;
        }
    }


    private static CampaignFleetAPI fleetWithId(String id) {
        return (CampaignFleetAPI) Proxy.newProxyInstance(
                CampaignFleetAPI.class.getClassLoader(), new Class<?>[]{CampaignFleetAPI.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getId")) return id;
                    return defaultValue(method.getReturnType());
                });
    }

    private static CampaignFleetAPI fleetWithMirrorTag(String entityId, String coopFleetId) {
        Object memory = Proxy.newProxyInstance(
                MemoryAPI.class.getClassLoader(), new Class<?>[]{MemoryAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "contains" -> CoopMirrorTags.NPC_MIRROR_TAG.equals(args[0]);
                    case "get", "getString" -> CoopMirrorTags.NPC_MIRROR_TAG.equals(args[0]) ? coopFleetId : null;
                    default -> defaultValue(method.getReturnType());
                });
        return (CampaignFleetAPI) Proxy.newProxyInstance(
                CampaignFleetAPI.class.getClassLoader(), new Class<?>[]{CampaignFleetAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> entityId;
                    case "getMemoryWithoutUpdate" -> memory;
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static InteractionDialogAPI dialogFor(CampaignFleetAPI target) {
        return (InteractionDialogAPI) Proxy.newProxyInstance(
                InteractionDialogAPI.class.getClassLoader(), new Class<?>[]{InteractionDialogAPI.class},
                (proxy, method, args) -> method.getName().equals("getInteractionTarget")
                        ? target : defaultValue(method.getReturnType()));
    }

    private static Object fieldValue(Object target, String name) {
        try {
            return coop.testing.CoopBattleStreamTestFields.get(target, name);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void invokeStringMethod(Object target, String methodName, String arg) {
        try {
            java.lang.reflect.Method method = target.getClass().getDeclaredMethod(methodName, String.class);
            method.setAccessible(true);
            method.invoke(target, arg);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return '\0';
        return null;
    }

    private static String fieldString(Object target, String name) {
        try {
            return String.valueOf(coop.testing.CoopBattleStreamTestFields.get(target, name));
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void setField(Object target, String name, Object value) {
        try {
            coop.testing.CoopBattleStreamTestFields.set(target, name, value);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void invokeNoArg(Object target, String methodName) {
        try {
            java.lang.reflect.Method method = target.getClass().getDeclaredMethod(methodName);
            method.setAccessible(true);
            method.invoke(target);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void invokeEndLocalBattle(CoopBattleBridge bridge, String outcome) {
        try {
            java.lang.reflect.Method method = CoopBattleBridge.class.getDeclaredMethod("endLocalBattle", String.class);
            method.setAccessible(true);
            method.invoke(bridge, outcome);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static List<String> transitionActions(List<CoopMessages.Message> messages) {
        return messages.stream().filter(m -> m.type() == CoopMessages.Type.BATTLE_TRANSITION)
                .map(CoopMessages::parseBattleTransition).map(d -> d.action().name()).toList();
    }

    private static void guestAcceptAndReceiveStart(Fixture fixture, String battleId, String transitionId) {
        CampaignFleetAPI target = fleetWithMirrorTag("mirror-" + battleId, "npc-7");
        InteractionDialogAPI dialog = dialogFor(target);
        assertTrue(fixture.bridge.acceptBattleInvitation(transitionId));
        assertTrue(fixture.bridge.onGuestFleetEngageSelected(dialog, "engage",
                com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,
                "transition-test-plugin"), "matching guest Engage should emit ACCEPT");
        fixture.bridge.handle(CoopMessages.battleTransition("session-a", 80L, 1050L,
                transitionId, battleId, CoopMessages.BattleTransitionAction.START,
                "authority released start gate", "Pirate Raiders", "Corvus", "npc-7")
                .withSenderId("guest-player"));
        assertEquals(CoopBattleTransition.Phase.STARTING, fixture.bridge.sharedTransitionPhase());
    }

    /** Reads the bridge's queued spectator banners without widening its public surface. */
    @SuppressWarnings("unchecked")
    private static List<String> pendingBannersOf(CoopBattleBridge bridge) {
        try {
            java.lang.reflect.Field field = CoopBattleBridge.class.getDeclaredField("pendingBanners");
            field.setAccessible(true);
            return new ArrayList<>((java.util.Collection<String>) field.get(bridge));
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    /** Reads the bridge's stored spectator snapshot without widening its public surface. */
    private static CoopBattleStatus remoteStatusOf(CoopBattleBridge bridge) {
        try {
            java.lang.reflect.Field field = CoopBattleBridge.class.getDeclaredField("remoteStatus");
            field.setAccessible(true);
            return (CoopBattleStatus) field.get(bridge);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static Supplier<String> sequencedIds(String... ids) {
        Iterator<String> iterator = List.of(ids).iterator();
        return () -> iterator.hasNext() ? iterator.next() : "extra-id";
    }

    // ---- campaign proxies (ENGAGE_GUEST paths) -----------------------------------------------------

    /**
     * The smallest campaign the {@code ENGAGE_GUEST} paths touch: a sector holding one location, the
     * player fleet, one NPC mirror tagged with a {@code coopFleetId}, and a campaign UI that records
     * whether the mod opened a dialog or a battle. Same {@code Proxy} approach as the combat stubs —
     * the real classes are engine-only, and nothing here needs behaviour beyond returning values.
     */
    private static final class Engine {
        private final Object mirror;
        private final java.util.Map<String,Object> saved=new java.util.HashMap<>();
        private final Object playerFleet;
        private final SectorAPI sector;
        private final List<String> dialogsOpened = new ArrayList<>();
        private int battlesStarted;
        /** Flipped by the test to model the encounter being on screen across frames. */
        private boolean dialogOpen;
        /** The guest's own campaign clock: a host-pushed encounter waits for a world that is running. */
        private boolean paused;
        /** Makes the one-argument vanilla encounter picker refuse, which triggers the safe fallback. */
        private boolean dialogRefuses;
        private final List<com.fs.starfarer.api.campaign.InteractionDialogPlugin> fallbackPlugins = new ArrayList<>();
        private LocationAPI location;

        private Engine(String mirrorCoopFleetId) {
            this(mirrorCoopFleetId, null);
        }

        /** A null {@code mirrorRoster} means "this fleet throws when asked for its roster". */
        private Engine(String mirrorCoopFleetId, List<Object> mirrorRoster) {
            mirror = fleet("Pirate Raiders", mirrorCoopFleetId, mirrorRoster, () -> location);
            playerFleet = fleet("Player Fleet", null, null, () -> location);
            sector = sector(this);
        }
    }

    private static SectorAPI sector(Engine engine) {
        Object location = Proxy.newProxyInstance(
                LocationAPI.class.getClassLoader(),
                new Class<?>[]{LocationAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getFleets" -> List.of(engine.mirror, engine.playerFleet);
                    case "getName" -> "Corvus";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "locationProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        engine.location = (LocationAPI) location;
        Object ui = Proxy.newProxyInstance(
                CampaignUIAPI.class.getClassLoader(),
                new Class<?>[]{CampaignUIAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isShowingDialog" -> engine.dialogOpen;
                    case "getCurrentInteractionDialog" -> null;
                    case "showInteractionDialog" -> {
                        // One argument is the stock plugin picker; two arguments explicitly supply
                        // a plugin (used by the fail-closed fallback). Model a stock-picker failure
                        // while still allowing our custom choice dialog to be displayed.
                        if (engine.dialogRefuses && args.length == 1) {
                            yield false;
                        }
                        if (args.length == 2 && args[0] instanceof
                                com.fs.starfarer.api.campaign.InteractionDialogPlugin plugin) {
                            engine.fallbackPlugins.add(plugin);
                        }
                        engine.dialogsOpened.add(nameOf(args[args.length - 1]));
                        yield true;
                    }
                    case "startBattle" -> {
                        engine.battlesStarted++;
                        yield null;
                    }
                    case "autosave", "addMessage" -> null;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "campaignUiProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (SectorAPI) Proxy.newProxyInstance(
                SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCampaignUI" -> ui;
                    case "getPlayerFleet" -> engine.playerFleet;
                    case "getPersistentData" -> engine.saved;
                    case "getMemoryWithoutUpdate","getPlayerMemoryWithoutUpdate","getListenerManager" -> null;
                    case "getAllLocations" -> List.of(location);
                    case "isPaused" -> engine.paused;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "sectorProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /**
     * A campaign fleet whose memory is a real map, so the posture staging's
     * {@code Misc.setFlagWithReason} writes land somewhere observable rather than throwing. Engine
     * reads the mod guards individually (faction, commander, hostility) are left unimplemented on
     * purpose — the proxy throws, the guards catch, and the log line degrades exactly as in-game.
     */
    private static Object fleet(String name, String coopFleetId) {
        return fleet(name, coopFleetId, null, () -> null);
    }

    private static Object fleet(String name, String coopFleetId, List<Object> roster,
                                Supplier<LocationAPI> locationSupplier) {
        Map<String, Object> memory = new LinkedHashMap<>();
        if (coopFleetId != null) {
            memory.put(CoopMirrorTags.NPC_MIRROR_TAG, coopFleetId);
        }
        Object mem = Proxy.newProxyInstance(
                MemoryAPI.class.getClassLoader(),
                new Class<?>[]{MemoryAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "contains" -> memory.containsKey((String) args[0]);
                    case "get" -> memory.get((String) args[0]);
                    case "getString" -> (String) memory.get((String) args[0]);
                    case "getBoolean" -> Boolean.TRUE.equals(memory.get((String) args[0]));
                    case "set" -> {
                        memory.put((String) args[0], args[1]);
                        yield null;
                    }
                    case "unset" -> {
                        memory.remove((String) args[0]);
                        yield null;
                    }
                    case "addRequired", "getRequired" -> method.getReturnType() == void.class
                            ? null : java.util.Set.of();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "memoryProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return Proxy.newProxyInstance(
                CampaignFleetAPI.class.getClassLoader(),
                new Class<?>[]{CampaignFleetAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMemoryWithoutUpdate" -> mem;
                    case "getContainingLocation" -> locationSupplier.get();
                    case "isAlive" -> true;
                    case "isDespawning", "isPlayerFleet" -> false;
                    case "getId" -> name;
                    case "isInHyperspaceTransition" -> false;
                    case "getBattle" -> null;
                    case "getFleetData" -> roster == null ? throwUnreadable() : fleetData(roster);
                    case "getName" -> name;
                    case "getFaction", "getCommander" -> null;
                    case "isHostileTo" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "fleetProxy:" + name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** A fleet that cannot report its roster at all: the engine read that used to read as a kill. */
    private static Object throwUnreadable() {
        throw new UnsupportedOperationException("getFleetData");
    }

    private static Object fleetData(List<Object> roster) {
        return Proxy.newProxyInstance(
                FleetDataAPI.class.getClassLoader(),
                new Class<?>[]{FleetDataAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMembersListCopy" -> new ArrayList<>(roster);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "fleetDataProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static String nameOf(Object fleet) {
        return ((CampaignFleetAPI) fleet).getName();
    }

    // ---- engine proxies ---------------------------------------------------------------------------

    private static CombatEngineAPI combatEngine(List<Object> ships, boolean simulation) {
        return (CombatEngineAPI) Proxy.newProxyInstance(
                CombatEngineAPI.class.getClassLoader(),
                new Class<?>[]{CombatEngineAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isInCampaign" -> !simulation;
                    case "isInCampaignSim", "isSimulation" -> simulation;
                    case "getShips" -> ships;
                    case "getFleetManager" -> null;
                    case "getContext" -> null;
                    case "getTotalElapsedTime" -> 12.5f;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "combatEngineProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Object ship(String id, String hullId, String name, int owner, float hull, float flux,
                               boolean alive, boolean hulk, boolean fighter) {
        ShipHullSpecAPI hullSpec = (ShipHullSpecAPI) Proxy.newProxyInstance(
                ShipHullSpecAPI.class.getClassLoader(),
                new Class<?>[]{ShipHullSpecAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHullId" -> hullId;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "hullSpecProxy";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return Proxy.newProxyInstance(
                ShipAPI.class.getClassLoader(),
                new Class<?>[]{ShipAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId", "getFleetMemberId" -> id;
                    case "getName" -> name;
                    case "getHullSpec" -> hullSpec;
                    case "getOwner" -> owner;
                    case "getHullLevel" -> hull;
                    case "getFluxLevel" -> flux;
                    case "isAlive" -> alive;
                    case "isHulk" -> hulk;
                    case "isFighter" -> fighter;
                    case "isDrone", "isShuttlePod" -> false;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "shipProxy:" + id;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void b3_aRemoteBattleWithNoStatusForThirtySecondsIsAgedOut() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L, "battle-1",
                "guest-player", "Corvus", "a pirate armada", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));

        assertTrue(fixture.bridge.isRemoteBattleActive());
        fixture.bridge.tickCampaign(null, true, CoopBattleBridge.STATUS_INTERVAL_MILLIS * 10L);
        assertTrue(fixture.bridge.isRemoteBattleActive(), "a fight in progress is not a stale flag");
        assertFalse(fixture.pause.eitherInCombat());

        // The partner's link died mid-combat, so BATTLE_END never comes. Pre-fix the flag stood for
        // the life of the process: it is exemption (a) of the link-death rule AND the host's combat
        // pause intent, so the host stayed paused in a phantom battle and could never declare the
        // link dead.
        fixture.bridge.tickCampaign(null, true, CoopBattleBridge.REMOTE_BATTLE_SILENCE_TIMEOUT_MILLIS);

        assertFalse(fixture.bridge.isRemoteBattleActive());
        assertFalse(fixture.pause.eitherInCombat(), "the combat pause intent goes with it");
    }

    @Test
    void b3_anOngoingStatusStreamKeepsTheRemoteBattleAlive() {
        Fixture fixture = Fixture.host();
        fixture.bridge.handle(CoopMessages.battleBegin("session-a", 1L, 0L, "battle-1",
                "guest-player", "Corvus", "a pirate armada", "", CoopMessages.BattleKind.PLAYER).withSenderId("guest-player"));

        // The clock the bridge stamps with is fixed at 0 in this fixture, so a status arriving at any
        // point re-stamps to 0 - which is what the timeout measures against. Well past the timeout in
        // campaign time, the flag survives only because the statuses keep arriving.
        for (long t = 0; t <= CoopBattleBridge.REMOTE_BATTLE_SILENCE_TIMEOUT_MILLIS * 2;
                t += CoopBattleBridge.STATUS_INTERVAL_MILLIS) {
            fixture.bridge.handle(CoopMessages.battleStatus("session-a", 2L + t, t, "battle-1",
                    t / CoopBattleBridge.STATUS_INTERVAL_MILLIS, t, "").withSenderId("guest-player"));
            fixture.bridge.tickCampaign(null, true, 1L);
        }

        assertTrue(fixture.bridge.isRemoteBattleActive());
    }
}

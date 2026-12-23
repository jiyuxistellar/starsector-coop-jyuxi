package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.JailbreakMission;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.AdjustRep;
import com.fs.starfarer.api.impl.campaign.rulecmd.AdjustRepPerson;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyVipHeldElsewhere;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static coop.career.CoopGuestGateTransitTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeKantaRetaliationTest {
    private FactoryAPI oldFactory;
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private Fixture f;

    @BeforeEach void enter() {
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setFactory(proxy(FactoryAPI.class, (name, args) ->
                name.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getBaseTravelSpeed", "getSpeedPerBurnLevel" -> 10f;
            case "getFloat" -> 1000f;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
        f = new Fixture();
        Global.setSector(f.sector);
    }

    @AfterEach void leave() {
        CoopGuestMirrorHandle.clear();
        Global.setFactory(oldFactory);
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void exactStockRecipeIsInstalledOnceAndOnlySurrenderReadbackCanArmIt() {
        var retaliation = f.schedule();
        assertTrue(NativeKantaRetaliation.ensureScheduled(f.sector, "vip", "A", new Random(12L)));
        assertFalse(NativeKantaRetaliation.ensureScheduled(f.sector, "vip", "B", new Random(12L)));
        assertEquals(List.of(retaliation), f.scripts);
        assertEquals(List.of(retaliation), f.listeners);
        assertEquals(DelayedFleetEncounter.Stage.WAITING, retaliation.getCurrentStage());
        var recipe = retaliation.getTriggers().get(0).getActions().stream()
                .filter(HubMissionWithTriggers.CreateFleetAction.class::isInstance).map(HubMissionWithTriggers.CreateFleetAction.class::cast)
                .findFirst().orElseThrow();
        assertEquals(Factions.MERCENARY, recipe.params.factionId);
        assertEquals(HubMissionWithTriggers.FleetSize.LARGE, recipe.fSize);
        assertEquals(HubMissionWithTriggers.FleetQuality.SMOD_3, recipe.fQuality);
        CoopGuestMirrorHandle.publish("A", f.guest);
        f.hyperNow = true;
        f.position.set(2000f, 0f);
        f.velocity.set(500f, 0f);
        f.openSpawnWindow(retaliation);
        assertFalse(f.checker(retaliation).conditionsMet());
        assertFalse(NativeKantaRetaliation.arm(f.sector, "vip", "B"));
        assertTrue(NativeKantaRetaliation.arm(f.sector, "vip", "A"));
        assertTrue(f.checker(retaliation).conditionsMet());
    }

    private enum Placement { IN_TRANSIT, LEAVING_SYSTEM, JUMP_IN }

    @TestFactory Stream<DynamicTest> stockRaidPursuitKeepsItsInitiatorAcrossMirrors() {
        return List.of("A","B","C").stream().flatMap(actor -> List.of("dcom","tabo").stream().map(mission ->
                DynamicTest.dynamicTest(actor+" "+mission,()->{
            var world=new Fixture();Global.setSector(world.sector);
            world.coreNear="tabo".equals(mission);
            var pending=new DelayedFleetEncounter(new Random(12L),mission);
            pending.setDelayMedium();
            if(world.coreNear)pending.setLocationCoreOnly(true,Factions.INDEPENDENT);
            else pending.setLocationInnerSector(false,Factions.INDEPENDENT);
            pending.beginCreate();pending.triggerSetStandardAggroInterceptFlags();
            CoopDelayedMissionPursuit.run(world.sector,mission,actor,Factions.INDEPENDENT,pending::endCreate);
            assertEquals(List.of(pending),world.scripts);
            world.openSpawnWindow(pending);
            var condition=world.checker(pending);
            var wrong=actor.equals("A")?"B":"A";
            CoopGuestMirrorHandle.clear();CoopGuestMirrorHandle.publish(wrong,world.observer);
            world.hyperNow=true;world.position.set(1700,0);world.velocity.set(500,0);
            assertFalse(condition.conditionsMet());
            CoopGuestMirrorHandle.publish(actor,world.guest);assertTrue(condition.conditionsMet());
            var context=new MissionTrigger.TriggerActionContext(pending);context.fleet=world.patrol;
            pending.getTriggers().get(0).getActions().stream()
                    .filter(a->a.getClass().getName().equals(CoopDelayedMissionPursuit.class.getName()+"$Placement"))
                    .findFirst().orElseThrow().doAction(context);
            assertSame(world.guest,world.interceptTarget);
            assertFalse(CoopKallichorePatrol.canFollow(world.patrol,world.host));
            assertFalse(CoopKallichorePatrol.canFollow(world.patrol,world.observer));
            var script=world.patrolScripts.stream().filter(CoopMissionPursuit.class::isInstance).findFirst().orElseThrow();
            CoopGuestMirrorHandle.clearIfSame(actor,world.guest);script.advance(0.2f);
            assertFalse(CoopKallichorePatrol.canFollow(world.patrol,world.guest));
            CoopGuestMirrorHandle.clearIfSame(wrong,world.observer);
            CoopGuestMirrorHandle.publish(actor,world.observer);script.advance(0.2f);
            assertSame(world.observer,world.interceptTarget);
            assertTrue(CoopKallichorePatrol.canFollow(world.patrol,world.observer));
        })));
    }

    @TestFactory Stream<DynamicTest> jailbreakApproachMatchesTheCarrierAndNotTheHost() {
        return List.of("A","B","C").stream().map(actor->DynamicTest.dynamicTest(actor+" jailbreak",()->{
            var world=new Fixture();Global.setSector(world.sector);
            var original=new JailbreakMission();original.setMissionId("jabr");original.setGenRandom(new Random(9L));
            FourPlayerFieldReviewTest.field(original,"currentStage",JailbreakMission.Stage.RETURN);
            original.beginEnteredLocationTrigger(world.system,JailbreakMission.Stage.RETURN);
            var anchor=proxy(SectorEntityToken.class,(n,a)->switch(n){
                case "getLocation" -> new Vector2f(500,0);case "getContainingLocation" -> world.system;default -> null;
            });
            original.triggerPickLocationTowardsPlayer(anchor,90f,2000f);
            original.triggerOrderFleetInterceptPlayer();original.triggerFleetStopPursuingPlayerUnlessInStage(JailbreakMission.Stage.RETURN);
            original.endTrigger();
            world.saved.put(NativeCareerMissions.REFERENCES,Map.of("jailbreak",original));
            world.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"H");
            var owners=CareerBoard.table(world.saved,"owners");
            owners.put("jailbreak",actor);
            NexMissionTravel.bindJailbreakReturn(original,actor);
            var trigger=original.getTriggers().get(0);
            String successor=actor.equals("B")?"A":"B";
            CoopGuestMirrorHandle.clear();CoopGuestMirrorHandle.publish(successor,world.observer);
            assertFalse(trigger.getCondition().conditionsMet());
            NexMissionTravel.bindJailbreakReturn(original,successor);assertTrue(trigger.getCondition().conditionsMet());
            NexMissionTravel.bindJailbreakReturn(original,actor);assertFalse(trigger.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish(actor,world.guest);assertTrue(trigger.getCondition().conditionsMet());
            world.position.set(900,0);
            var context=new MissionTrigger.TriggerActionContext(original);context.fleet=world.patrol;
            for(var action:trigger.getActions())action.doAction(context);
            assertNotNull(context.coordinates);assertTrue(context.coordinates.x>500);assertSame(world.system,context.containingLocation);
            assertSame(world.guest,world.interceptTarget);
            assertFalse(CoopKallichorePatrol.canFollow(world.patrol,world.host));
            assertFalse(CoopKallichorePatrol.canFollow(world.patrol,world.observer));
            var pursuit=world.patrolScripts.stream().filter(CoopMissionPursuit.class::isInstance).findFirst().orElseThrow();
            owners.put("jailbreak",successor);pursuit.advance(0.2f);
            assertSame(world.observer,world.interceptTarget);assertEquals(successor,world.patrolMemory.get(CoopMissionPursuit.OWNER));
            owners.put("jailbreak","H");pursuit.advance(0.2f);
            assertSame(world.host,world.interceptTarget);assertEquals("H",world.patrolMemory.get(CoopMissionPursuit.OWNER));
        }));
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void stockPlacementAndInterceptFollowTheRightGuest(Placement placement) {
        var retaliation = f.schedule();
        assertTrue(NativeKantaRetaliation.arm(f.sector, "vip", "A"));
        f.openSpawnWindow(retaliation);
        var checker = f.checker(retaliation);
        CoopGuestMirrorHandle.publish("B", f.guest);
        checker.advance(40f);
        assertFalse(checker.conditionsMet());
        CoopGuestMirrorHandle.clearIfSame("B", f.guest);
        CoopGuestMirrorHandle.publish("A", f.guest);
        CoopGuestMirrorHandle.publish("C", f.observer);
        f.position.set(900f, 0f);
        checker.advance(40f);
        if (placement != Placement.JUMP_IN) f.hyperNow = true;
        if (placement == Placement.IN_TRANSIT) f.velocity.set(500f, 0f);
        assertTrue(checker.conditionsMet());
        var context = new MissionTrigger.TriggerActionContext(retaliation);
        context.fleet = f.patrol;
        var actions = retaliation.getTriggers().get(0).getActions();
        actions.stream().filter(CoopKallichorePatrol.GuestIntercept.class::isInstance).findFirst().orElseThrow().doAction(context);
        actions.stream().filter(action -> action.getClass().getName().endsWith("$GuestPlacement")).findFirst().orElseThrow().doAction(context);
        assertSame(f.guest, f.interceptTarget);
        assertFalse(CoopKallichorePatrol.canFollow(f.patrol, f.host));
        assertFalse(CoopKallichorePatrol.canFollow(f.patrol, f.observer));
        assertEquals(List.of(f.host, f.observer), f.protectedFleets);
        assertSame(f.hyper, f.patrolLocation);
        assertEquals(placement == Placement.JUMP_IN ? 1 : 0, f.transitions);
        assertEquals(placement == Placement.JUMP_IN ? 1 : 0, f.gateOpened);
        if (placement == Placement.LEAVING_SYSTEM) {
            assertEquals(1000f, new Vector2f(f.patrolPoint.x - f.position.x, f.patrolPoint.y - f.position.y).length(), 0.01f);
        }
    }

    @Test void onlyTheCarriersLateNativeGateTripDefersTheStockAttack() {
        var retaliation = f.schedule();
        assertTrue(NativeKantaRetaliation.arm(f.sector, "vip", "A"));
        f.openSpawnWindow(retaliation);
        CoopGuestMirrorHandle.publish("A", f.guest);
        f.hyperNow = true;
        f.position.set(10_000f, 0f);
        f.velocity.set(500f, 0f);
        var from = f.gate("from", f.system, 0f);
        var to = f.gate("to", f.hyper, 10_000f);
        retaliation.reportFleetTransitingGate(f.host, from, to);
        f.transit("A", from, to, 10L, 1L);
        f.transit("B", from, to, 1200L, 2L);
        assertTrue(f.checker(retaliation).conditionsMet(), "early or other player's trip does not grant escape");

        assertTrue(NativeKantaRetaliation.ensureScheduled(f.sector, "vip2", "A", new Random(12L)));
        var next = (NativeKantaRetaliation) f.scripts.get(1);
        assertTrue(NativeKantaRetaliation.arm(f.sector, "vip2", "A"));
        f.openSpawnWindow(next);
        f.transit("A", from, to, 3100L, 3L);
        assertFalse(f.checker(next).conditionsMet(), "the same carrier can avoid the late patrol through a confirmed gate trip");
        f.position.set(100f, 0f);
        assertTrue(f.checker(next).conditionsMet(), "returning to the original area removes the native escape condition");
    }

    @Test void onlyTheVipCarrierCanSurrenderAndTheirInterruptedLocalPenaltiesSettleOnceOnReconnect() {
        var escort = f.exactMercenary();
        var vip = new Vip(f.memory, f.destination, f.kanta);
        f.memory.set(CoopAcademyVipDelivery.REFERENCE, vip);
        f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
        vip.makeImportant(escort, null, GADeliverVIP.Stage.DELIVER_VIP);
        var custody = new ResearchCustody(f.saved);
        custody.observe("vip", "DELIVER_VIP", true, true, "A");
        var transfers = new CareerTransfers(f.saved, "room");

        vip.kantaRoll = false;
        assertNull(CoopAcademyVipMercSurrender.offer(f.sector, vip, "vip", "A", f.guest, custody.get("vip")));
        vip.kantaRoll = true;
        assertNull(CoopAcademyVipMercSurrender.offer(f.sector, vip, "vip", "A", f.host, custody.get("vip")));
        var offer = CoopAcademyVipMercSurrender.offer(f.sector, vip, "vip", "A", f.guest, custody.get("vip"));
        assertNotNull(offer);
        assertEquals(25_000, offer.payment());
        assertFalse(CoopAcademyVipMercSurrender.begin(f.sector, vip, "vip", "B", offer.choice(true), f.observer, custody, transfers));
        assertTrue(f.scripts.isEmpty());
        f.interruptPersonRep = true;
        assertTrue(CoopAcademyVipMercSurrender.begin(f.sector, vip, "vip", "A", offer.choice(true), f.guest, custody, transfers));
        assertEquals(1, f.scripts.size());
        assertEquals(GADeliverVIP.Stage.FAILED, vip.getCurrentStage());
        assertEquals("FAILED", custody.get("vip").state());
        assertEquals(1, f.departures);
        assertEquals(0, f.personAdjustments);
        assertEquals(0, f.factionAdjustments);
        assertEquals(1, transfers.pending("A").size());
        var penalty = transfers.pending("A").get(0);
        assertEquals(CoopAcademyVipMercSurrender.REPUTATION, penalty.kind());
        assertTrue(transfers.pending("host").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new CareerTransfers.Effect(
                penalty.id(), "A", penalty.kind(), "unrelated", Factions.PIRATES, 1));

        var actor = new Fixture();
        Global.setSector(actor.sector);
        var guestTransfers = new CareerTransfers(actor.saved, "room");
        assertEquals("REFUSED", guestTransfers.apply("B", penalty, actor.host));
        assertEquals("WAIT", guestTransfers.apply("A", penalty, actor.guest));
        var sent = new ArrayList<CoopMessages.Message>();
        var session = newGuestChannel(actor, "lease-one", sent);
        sendPenalty(session, "host", "mismatch", penalty);
        sendPenalty(session, "B", "lease-one", penalty);
        assertEquals(0, actor.personAdjustments);
        actor.interruptPersonRep = true;
        sendPenalty(session, "host", "lease-one", penalty);
        assertEquals(1, actor.personAdjustments);
        assertEquals(0, actor.factionAdjustments);
        assertTrue(sent.isEmpty());

        Global.setSector(f.sector);
        var reopened = new CareerTransfers(f.saved, "room");
        var restored = new ResearchCustody(f.saved);
        reopened.acknowledge("B", penalty.id(), "APPLIED");
        CoopAcademyVipMercSurrender.advance(f.sector, vip, "vip", restored, reopened);
        assertEquals(List.of(penalty), reopened.pending("A"));
        assertEquals(0, f.personAdjustments);
        assertEquals(0, f.factionAdjustments);
        assertEquals(0.1f, f.personRep, 0.001f);
        assertEquals(-0.95f, f.factionRep, 0.001f);

        Global.setSector(actor.sector);
        actor.interruptPersonRep = false;
        var reconnected = newGuestChannel(actor, "lease-two", sent);
        sendPenalty(reconnected, "host", "lease-one", penalty);
        assertTrue(sent.isEmpty());
        sendPenalty(reconnected, "host", "lease-two", penalty);
        sendPenalty(reconnected, "host", "lease-two", penalty);
        assertEquals(2, sent.size());
        for (var message : sent) {
            var reply = CoopJson.parseObject(message.payloadJson());
            assertEquals("EFFECT_ACK", reply.get("kind"));
            assertEquals("room|lease-two", reply.get("lease"));
            assertEquals(penalty.id(), reply.get("id"));
            assertEquals("APPLIED", reply.get("status"));
        }
        assertEquals(1, actor.personAdjustments);
        assertEquals(1, actor.factionAdjustments);
        assertEquals(-0.15f, actor.personRep, 0.001f);
        assertEquals(-1f, actor.factionRep, 0.001f);

        Global.setSector(f.sector);
        reopened.acknowledge("A", penalty.id(), "APPLIED");
        for (int i = 0; i < 2; i++) CoopAcademyVipMercSurrender.advance(f.sector, vip, "vip", restored, reopened);
        assertEquals(1, f.scripts.size());
        assertEquals(1, f.departures);
        assertEquals(0, f.personAdjustments);
        assertEquals(0, f.factionAdjustments);
        assertEquals(0.1f, f.personRep, 0.001f);
        assertEquals(-0.95f, f.factionRep, 0.001f);
        assertEquals(List.of(25_000), reopened.pending("A").stream().map(CareerTransfers.Effect::quantity).toList());
        for (String other : List.of("host", "B", "C")) assertTrue(reopened.pending(other).isEmpty());
    }

    @Test void hostOwnedStockMercenaryChoiceStillUsesTheOriginalReputationCommands() {
        var escort = f.exactMercenary();
        var vip = new Vip(f.memory, f.destination, f.kanta);
        vip.makeImportant(escort, null, GADeliverVIP.Stage.DELIVER_VIP);
        f.memory.set(CoopAcademyVipDelivery.REFERENCE, vip);
        f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
        f.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "host");
        var custody = new ResearchCustody(f.saved);
        custody.observe("vip", "DELIVER_VIP", true, true, "host");
        var text = proxy(TextPanelAPI.class, (name, args) -> null);
        var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> escort;
            case "getTextPanel" -> text;
            default -> null;
        });
        f.currentDialog = dialog;
        var local = ApiProxies.memory(new HashMap<>());
        local.set("$gaVIP_VIP", f.kanta);
        local.set("$gaVIP_VIP_faction", Factions.PIRATES);
        Map<String, MemoryAPI> scope = new HashMap<>();
        scope.put(MemKeys.LOCAL, local);
        assertFalse(new CoopAcademyVipHeldElsewhere().execute("coopVipMercSurrenderGuard", dialog, Misc.tokenize("merc"), scope));
        assertTrue(new AdjustRepPerson().execute("gaVIPMercTransferVIP1", dialog,
                Misc.tokenize("$gaVIP_VIP VENGEFUL -25"), scope));
        assertTrue(new AdjustRep().execute("gaVIPMercTransferVIP1", dialog,
                Misc.tokenize("$gaVIP_VIP_faction VENGEFUL -10"), scope));
        assertEquals(-0.15f, f.personRep, 0.001f);
        assertEquals(-1f, f.factionRep, 0.001f);
        assertEquals(1, f.personAdjustments);
        assertEquals(1, f.factionAdjustments);
        assertTrue(CareerBoard.table(f.saved, "vipMercSurrenders").isEmpty());
    }

    private static CareerChannel newGuestChannel(Fixture actor, String lease, List<CoopMessages.Message> sent) {
        actor.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "test-campaign");
        var session = new CoopSessionState();
        session.startGuest("A");
        session.adoptLocalPlayerId("A");
        session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
        session.guestAcceptHandshake("room", lease);
        session.recordSeedLock(1L, "seed", "world");
        session.releaseLobby();
        var transport = proxy(CoopMessageTransport.class, (name, args) -> switch (name) {
            case "role" -> CoopConnectionRole.GUEST;
            case "isPeerConnected" -> true;
            case "nextSeq" -> (long) sent.size() + 1;
            case "sendToPeerIfConnected" -> { sent.add((CoopMessages.Message) args[1]); yield true; }
            default -> null;
        });
        return new CareerChannel(transport, session, () -> 1000L, () -> true, () -> actor.sector);
    }

    private static void sendPenalty(CareerChannel channel, String sender, String lease, CareerTransfers.Effect penalty) {
        var payload = new HashMap<>(penalty.wire());
        payload.put("kind", "EFFECT");
        payload.put("lease", "room|" + lease);
        channel.handle(CoopMessages.career("room", 1, 1000L, CoopNexCommandLedger.json(payload)).withSenderId(sender));
    }

    private static final class Vip extends GADeliverVIP {
        private final MemoryAPI global;
        boolean kantaRoll = true;

        Vip(MemoryAPI global, MarketAPI market, PersonAPI person) {
            this.global = global;
            this.target = person;
            currentStage = Stage.DELIVER_VIP;
            var row = new ImportanceData();
            row.flag = "$gaVIP_target";
            row.market = market;
            getData(Stage.DELIVER_VIP).important.add(row);
        }

        @Override public int getCreditsReward() { return 50_000; }

        @Override public void updateInteractionData(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog, Map<String, MemoryAPI> data) {
            var room = data.get(MemKeys.LOCAL);
            room.set("$gaVIP_variation", kantaRoll ? "KANTA" : "BASIC");
            room.set("$gaVIP_VIP", target);
            room.set("$gaVIP_mercFactionId", Factions.HEGEMONY);
            room.set("$gaVIP_mercPayment", Misc.getWithDGS(25_000));
        }

        @Override public void checkStageChangesAndTriggers(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog, Map<String, MemoryAPI> data) {
            if (!global.getBoolean("$gaVIP_failed")) return;
            currentStage = Stage.FAILED;
            result = new HubMissionResult();
            result.success = false;
            ending = true;
        }
    }

    private static final class Fixture {
        long now;
        boolean hyperNow, coreNear;
        int transitions, gateOpened;
        int departures, personAdjustments, factionAdjustments;
        boolean interruptPersonRep;
        InteractionDialogAPI currentDialog;
        float personRep = 0.1f, factionRep = -0.95f;
        CampaignFleetAPI interceptTarget;
        LocationAPI patrolLocation;
        final Vector2f position = new Vector2f();
        final Vector2f velocity = new Vector2f();
        final Vector2f patrolPoint = new Vector2f();
        final Map<String, Object> saved = new HashMap<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<EveryFrameScript> patrolScripts = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final List<Object> protectedFleets = new ArrayList<>();
        final List<CampaignFleetAPI> localFleets = new ArrayList<>();
        final Map<String, SectorEntityToken> gates = new HashMap<>();
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI patrolMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI jumpMemory = ApiProxies.memory(new HashMap<>());
        final JumpPointAPI jump = proxy(JumpPointAPI.class, (name, args) -> switch (name) {
            case "getLocation" -> new Vector2f(500f, 0f);
            case "getMemoryWithoutUpdate" -> jumpMemory;
            case "open" -> { gateOpened++; yield null; }
            default -> null;
        });
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getLocation" -> new Vector2f();
            case "getJumpPoints", "getEntities" -> List.of(jump);
            case "getEntityById" -> gates.get(args[0]);
            case "getFleets" -> localFleets;
            case "hasTag" -> coreNear;
            case "addEntity" -> { patrolLocation = (LocationAPI) systemIdentity(); yield null; }
            default -> null;
        });
        final LocationAPI hyper = proxy(LocationAPI.class, (name, args) -> switch (name) {
            case "getEntityById" -> gates.get(args[0]);
            case "addEntity" -> { patrolLocation = hyperIdentity(); yield null; }
            case "createToken" -> proxy(SectorEntityToken.class, (method, values) -> null);
            default -> null;
        });
        final CampaignFleetAPI guest = actor();
        final CampaignFleetAPI host = actor();
        final CampaignFleetAPI observer = actor();
        final CampaignFleetAIAPI ai = proxy(CampaignFleetAIAPI.class, (name, args) -> {
            if (name.equals("doNotAttack")) protectedFleets.add(args[0]);
            return null;
        });
        final CampaignFleetAPI patrol = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getAI" -> ai;
            case "getLocation" -> patrolPoint;
            case "getContainingLocation" -> patrolLocation;
            case "getMemoryWithoutUpdate" -> patrolMemory;
            case "getScripts" -> patrolScripts;
            case "addScript" -> { patrolScripts.add((EveryFrameScript) args[0]); yield null; }
            case "removeScript" -> { patrolScripts.remove(args[0]); yield null; }
            case "setLocation" -> { patrolPoint.set((Float) args[0], (Float) args[1]); yield null; }
            case "addAssignmentAtStart" -> { if (args[0] == FleetAssignment.INTERCEPT) interceptTarget = (CampaignFleetAPI) args[1]; yield null; }
            default -> null;
        });
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
            case "getTimestamp" -> now;
            case "getElapsedDaysSince" -> (float) (now - (Long) args[0]);
            case "convertToDays" -> args[0];
            default -> null;
        });
        final ListenerManagerAPI listenerManager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { listeners.add(args[0]); yield null; }
            case "removeListener" -> { listeners.remove(args[0]); yield null; }
            default -> null;
        });
        final IntelManagerAPI intel = proxy(IntelManagerAPI.class, (name, args) -> null);
        final EconomyAPI economy = proxy(EconomyAPI.class, (name, args) -> name.equals("getMarketsCopy") ? nearCoreMarkets() : null);
        final FactionAPI faction = faction(Factions.INDEPENDENT);
        final FactionAPI pirateFaction = faction(Factions.PIRATES);
        final FactionAPI playerFaction = faction(Factions.PLAYER);
        final RelationshipAPI personRelationship = proxy(RelationshipAPI.class, (name, args) -> name.equals("getRel") ? personRep : null);
        final PersonAPI kanta = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> "kanta";
            case "getFaction" -> pirateFaction;
            case "getRelToPlayer" -> personRelationship;
            default -> null;
        });
        final ImportantPeopleAPI people = proxy(ImportantPeopleAPI.class, (name, args) ->
                name.equals("getPerson") && "kanta".equals(args[0]) ? kanta : null);
        final MemoryAPI marketMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_target", true)));
        final MarketAPI destination = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId" -> "kantas_den";
            case "isInEconomy" -> true;
            case "getMemoryWithoutUpdate" -> marketMemory;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getClock" -> clock;
            case "getMemoryWithoutUpdate" -> memory;
            case "getPersistentData" -> saved;
            case "getListenerManager" -> listenerManager;
            case "getIntelManager" -> intel;
            case "getEconomy" -> economy;
            case "getPlayerFleet" -> host;
            case "getPlayerFaction" -> playerFaction;
            case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, values) ->
                    "getCurrentInteractionDialog".equals(method) ? currentDialog : null);
            case "getFaction" -> faction;
            case "getImportantPeople" -> people;
            case "getHyperspace" -> hyper;
            case "getEntityById" -> gates.get(args[0]);
            case "getScripts" -> scripts;
            case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
            case "removeScript" -> { scripts.remove(args[0]); yield null; }
            case "doHyperspaceTransition" -> { transitions++; yield null; }
            case "adjustPlayerReputation" -> {
                float delta = ((CustomRepImpact) ((RepActionEnvelope) args[0]).param).delta;
                if (args[1] == kanta) {
                    personRep += delta;
                    personAdjustments++;
                    if (interruptPersonRep) throw new IllegalStateException("interrupted after native Kanta penalty");
                } else {
                    factionRep = Math.max(-1f, factionRep + delta);
                    factionAdjustments++;
                }
                yield new ReputationAdjustmentResult(delta);
            }
            default -> null;
        });

        private LocationAPI systemIdentity() { return system; }
        private LocationAPI hyperIdentity() { return hyper; }

        FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getRelationship" -> factionRep;
                case "getApproximateMaxFPPerFleet" -> 200f;
                default -> null;
            });
        }

        CampaignFleetAPI exactMercenary() {
            var flags = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_merc", true, CoopAcademyVipAmbush.OWNER, "A")));
            var escort = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "kanta-merc";
                case "isAlive" -> true;
                case "getFaction" -> faction;
                case "getContainingLocation" -> system;
                case "getLocation" -> position;
                case "getMemoryWithoutUpdate" -> flags;
                case "clearAssignments" -> { departures++; yield null; }
                default -> null;
            });
            localFleets.add(escort);
            return escort;
        }

        CampaignFleetAPI actor() {
            var data = proxy(FleetDataAPI.class, (name, args) -> name.equals("getBurnLevel") ? 9f : null);
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "isInHyperspace" -> hyperNow;
                case "getStarSystem" -> hyperNow ? null : system;
                case "getContainingLocation" -> hyperNow ? hyper : system;
                case "getLocation", "getLocationInHyperspace" -> position;
                case "getVelocity" -> velocity;
                case "getFleetData" -> data;
                default -> null;
            });
        }

        NativeKantaRetaliation schedule() {
            assertTrue(NativeKantaRetaliation.ensureScheduled(sector, "vip", "A", new Random(42L)));
            return (NativeKantaRetaliation) scripts.get(0);
        }

        private List<MarketAPI> nearCoreMarkets() {
            if(!coreNear)return List.of();
            return List.of(proxy(MarketAPI.class,(n,a)->switch(n){
                case "getContainingLocation","getStarSystem" -> system;
                case "getLocation","getLocationInHyperspace" -> new Vector2f();case "getFaction" -> faction;
                default -> null;
            }));
        }

        void openSpawnWindow(DelayedFleetEncounter retaliation) {
            retaliation.setCurrentStage(DelayedFleetEncounter.Stage.SPAWN_FLEET, null, null);
            retaliation.getData(DelayedFleetEncounter.Stage.SPAWN_FLEET).elapsed = 50f;
        }

        DelayedFleetEncounter.CanSpawnFleetConditionChecker checker(DelayedFleetEncounter retaliation) {
            return assertInstanceOf(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class, retaliation.getTriggers().get(0).getCondition());
        }

        SectorEntityToken gate(String id, LocationAPI enclosing, float x) {
            var scanned = ApiProxies.memory(new HashMap<>(Map.of(GateEntityPlugin.GATE_SCANNED, true)));
            var plugin = new GateEntityPlugin();
            var gate = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> enclosing;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(x, 0f);
                case "getCustomPlugin" -> plugin;
                case "getMemoryWithoutUpdate" -> scanned;
                default -> null;
            });
            gates.put(id, gate);
            return gate;
        }

        void transit(String player, SectorEntityToken origin, SectorEntityToken destination, long stamp, long number) {
            now = stamp;
            String id = new java.util.UUID(0L, number).toString();
            CareerBoard.table(saved, "kantaGuestGateTransits." + player).put(id,
                    coop.compat.CoopNexCommandLedger.json(Map.of("id", id, "from", origin.getId(), "to", destination.getId(), "time", stamp)));
        }
    }
}

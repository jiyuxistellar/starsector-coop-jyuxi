package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FactionDoctrineAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import com.fs.starfarer.api.util.Misc;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeZigguratPostPatrolTest {
    private FactoryAPI oldFactory;
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private Fixture f;

    @Test void patrolUsesTheOwnersShipIdAcrossMirrorRebuildsAndRejectsLocalIdCollisions() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.DIKTAT);
        var ids = new HashMap<String, String>();
        CoopGuestMirrorHandle.publish("A", f.guest, ids);
        assertFalse(CoopZigguratRecovery.owns(f.guest, "recovered-zig"));
        ids.put("recovered-zig", "guest-original");
        f.nativeFleetMemory.set(NativeZigguratPostPatrol.MEMBER, "guest-original");
        f.nativeFleetMemory.set(NativeZigguratPostPatrol.SCHEDULE, "guest-original.DIKTAT");
        assertTrue(CoopZigguratRecovery.owns(f.guest, "guest-original"));
        assertTrue(f.cards("A", f.guest).get(0).choices().stream().anyMatch(c -> c.id().equals("HAIL")));
        ids.clear();
        assertEquals(List.of("LEAVE"), f.cards("A", f.guest).get(0).choices().stream().map(CareerBoard.Choice::id).toList());
    }

    @BeforeEach
    void setup() {
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        var levelup = proxy(LevelupPlugin.class, (m, a) -> "getMaxLevel".equals(m) ? 15 : null);
        Global.setSettings(proxy(SettingsAPI.class, (m, a) -> switch (m) {
            case "getColor" -> Color.WHITE;
            case "getLevelupPlugin" -> levelup;
            case "getBonusXP" -> "gaPZ_hegHubVanish".equals(a[0]) ? 1f : 0f;
            case "getFloat" -> switch ((String) a[0]) {
                case "factionCommissionResignPenaltyInPerson" -> .10f;
                case "factionCommissionResignPenalty" -> .20f;
                case "factionCommissionStipendBase" -> 10_000f;
                case "factionCommissionStipendPerLevel" -> 500f;
                default -> 0f;
            };
            default -> null;
        }));
        f = new Fixture();
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> "createPerson".equals(name) ? f.createActorOfficer() : null));
        Global.setSector(f.sector);
    }

    @AfterEach
    void restore() {
        Global.setFactory(oldFactory);
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        CoopGuestMirrorHandle.clear();
    }

    @Test
    void verifiedHullCreatesEachNativeMissionOnceAndPreservesStockFleetRecipes() {
        CoopGuestMirrorHandle.publish("B", f.guest);
        NativeZigguratPostPatrol.schedule(f.sector, "A", "recovered-zig");
        assertTrue(f.scripts.isEmpty());
        CoopGuestMirrorHandle.publish("A", f.guest);
        NativeZigguratPostPatrol.schedule(f.sector, "A", "wrong-member");
        assertTrue(f.scripts.isEmpty());
        NativeZigguratPostPatrol.schedule(f.sector, "A", "recovered-zig");
        NativeZigguratPostPatrol.schedule(f.sector, "A", "recovered-zig");
        assertEquals(2, f.scripts.size());
        assertEquals(2, f.intel.size());
        assertEquals(2, f.listeners.size());
        var heg = f.patrol(0);
        var diktat = f.patrol(1);
        assertEquals(DelayedFleetEncounter.Stage.WAITING, heg.getCurrentStage());
        assertEquals(DelayedFleetEncounter.Stage.WAITING, diktat.getCurrentStage());
        var hegRecipe = nativeRecipe(heg);
        var diktatRecipe = nativeRecipe(diktat);
        assertEquals(HubMissionWithTriggers.FleetSize.HUGE, hegRecipe.fSize);
        assertEquals(HubMissionWithTriggers.FleetSize.HUGE, diktatRecipe.fSize);
        assertEquals(Factions.HEGEMONY, hegRecipe.params.factionId);
        assertEquals(FleetTypes.TASK_FORCE, hegRecipe.params.fleetType);
        assertEquals(Factions.LIONS_GUARD, diktatRecipe.params.factionId);
        assertEquals(FleetTypes.PATROL_LARGE, diktatRecipe.params.fleetType);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"first","offCore","changedOwner","missingHull","again","wrongBranch","wrongContext","beforeOrder","changedMember","changedSchedule","collision","lostCore","lostHull","wrongFaction","wrongTarget","lostOrder"})
    void pzFirstDiktatUsesItsOwnReleasedHullAndCoreAtPlacement(String reason){
        CoopGuestMirrorHandle.publish("A",f.guest);
        NativeZigguratPostPatrol.schedule(f.sector,"A","recovered-zig");
        var patrol=f.patrol(1);var recipe=nativeRecipe(patrol);
        assertEquals(Factions.LIONS_GUARD,recipe.params.factionId);assertEquals(FleetTypes.PATROL_LARGE,recipe.params.fleetType);
        var trigger=patrol.getTriggers().get(0);
        var check=assertInstanceOf(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class,trigger.getCondition());
        f.recoveredHullPresent=false;check.advance(30f);assertFalse(check.conditionsMet());
        f.recoveredHullPresent=true;check.advance(30f);assertTrue(check.conditionsMet());
        var context=new MissionTrigger.TriggerActionContext(patrol);
        f.patrolFaction=f.diktat;context.fleet=f.generated;
        f.nativeFleetMemory.set("$gaPZ_diktat",true);
        var assign=trigger.getActions().stream().filter(CoopKallichorePatrol.GuestIntercept.class::isInstance).findFirst().orElseThrow();
        var place=trigger.getActions().stream().filter(a->a.getClass().getName().endsWith("$GuestPlace")).findFirst().orElseThrow();
        if(reason.equals("lostCore")||reason.equals("lostHull")){
            f.nearCore=!reason.equals("lostCore");f.recoveredHullPresent=!reason.equals("lostHull");
            assertFalse(check.conditionsMet());
            f.nearCore=true;f.recoveredHullPresent=true;assertTrue(check.conditionsMet());return;
        }
        if(reason.equals("beforeOrder")){
            f.nativeFleetMemory.set(NativeZigguratPostPatrol.OWNER,"B");
            assign.doAction(context);
            assertEquals("B",f.nativeFleetMemory.get(NativeZigguratPostPatrol.OWNER));
            assertNull(f.interceptTarget);return;
        }
        assign.doAction(context);assertSame(f.guest,f.interceptTarget);
        switch(reason){
            case "offCore"->f.nearCore=false;
            case "changedMember"->f.nativeFleetMemory.set(NativeZigguratPostPatrol.MEMBER,"another-zig");
            case "changedSchedule"->f.nativeFleetMemory.set(NativeZigguratPostPatrol.SCHEDULE,"another-zig.DIKTAT");
            case "collision"->f.hostFleets.add(proxy(CampaignFleetAPI.class,(m,a)->"getId".equals(m)?"stock-patrol":null));
            case "wrongFaction"->f.patrolFaction=f.hegemony;
            case "wrongTarget"->f.interceptTarget=f.host;
            case "lostOrder"->f.interceptTarget=null;
            case "changedOwner"->f.nativeFleetMemory.set(NativeZigguratPostPatrol.OWNER,"B");
            case "missingHull"->f.recoveredHullPresent=false;
            case "wrongBranch"->{f.nativeFleetMemory.unset("$gaPZ_diktat");f.nativeFleetMemory.set("$gaPZ_diktatSecond",true);}
            case "wrongContext"->{
                var other=new MissionTrigger.TriggerActionContext(f.patrol(0));other.fleet=f.generated;
                assertThrows(IllegalStateException.class,()->place.doAction(other));assertTrue(f.spawned.isEmpty());return;
            }
        }
        if(!reason.equals("first")&&!reason.equals("again")){
            assertThrows(IllegalStateException.class,()->place.doAction(context));assertTrue(f.spawned.isEmpty());
            if(reason.equals("changedSchedule"))assertEquals("another-zig.DIKTAT",f.nativeFleetMemory.get(NativeZigguratPostPatrol.SCHEDULE));
            else assertNull(f.nativeFleetMemory.get(NativeZigguratPostPatrol.SCHEDULE));
            if(reason.equals("changedOwner"))assertEquals("B",f.nativeFleetMemory.get(NativeZigguratPostPatrol.OWNER));
            return;
        }
        place.doAction(context);
        if(reason.equals("again")){f.hostFleets.add(f.generated);place.doAction(context);}
        assertEquals(List.of(f.generated),f.spawned);
        assertEquals(NativeZigguratPostPatrol.Branch.DIKTAT,NativeZigguratPostPatrol.branch(f.generated));
        assertEquals("recovered-zig.DIKTAT",f.nativeFleetMemory.get(NativeZigguratPostPatrol.SCHEDULE));
        assertEquals("A",f.nativeFleetMemory.get(NativeZigguratPostPatrol.OWNER));
        assertTrue(CoopKallichorePatrol.canFollow(f.generated,f.guest));
        assertFalse(CoopKallichorePatrol.canFollow(f.generated,f.host));
    }

    @Test
    void pzNativeTriggerKeepsAnInterruptedFirstDiktatAndConsumesItOnlyAfterPlacement(){
        CoopGuestMirrorHandle.publish("A",f.guest);
        NativeZigguratPostPatrol.schedule(f.sector,"A","recovered-zig");
        var mission=f.patrol(1);
        var trigger=mission.getTriggers().get(0);
        var actions=trigger.getActions();
        var order=actions.stream().filter(CoopKallichorePatrol.GuestIntercept.class::isInstance).findFirst().orElseThrow();
        var place=actions.stream().filter(a->a.getClass().getName().endsWith("$GuestPlace")).findFirst().orElseThrow();
        var committed=new ArrayList<CampaignFleetAPI>();
        // Stand in only for fleet construction and the terminal notification. Run RC8's iterator.
        actions.clear();
        actions.add(c->{c.fleet=f.generated;f.nativeFleetMemory.set("$gaPZ_diktat",true);});
        actions.add(order);
        actions.add(place);
        actions.add(c->committed.add(c.fleet));
        f.patrolFaction=f.diktat;
        mission.setCurrentStage(DelayedFleetEncounter.Stage.SPAWN_FLEET,null,null);
        var check=assertInstanceOf(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class,trigger.getCondition());
        check.advance(30f);
        f.commanderPresent=false;
        mission.runTriggers();
        assertTrue(mission.getTriggers().contains(trigger));
        assertTrue(committed.isEmpty());assertTrue(f.spawned.isEmpty());
        assertNull(f.nativeFleetMemory.get(NativeZigguratPostPatrol.SCHEDULE));
        f.commanderPresent=true;
        mission.runTriggers();mission.runTriggers();
        assertFalse(mission.getTriggers().contains(trigger));
        assertEquals(List.of(f.generated),committed);assertEquals(committed,f.spawned);
        assertEquals(NativeZigguratPostPatrol.Branch.DIKTAT,NativeZigguratPostPatrol.branch(f.generated));
        f.nativeFleetMemory.set("$gaPZ_diktatSecond",true);
        assertNull(NativeZigguratPostPatrol.branch(f.generated));
        assertTrue(f.cards("A",f.guest).isEmpty());
    }

    @Test
    void onlyRecoveredGuestAccumulatesRequiredDwellAndTakesTheNativeIntercept() {
        CoopGuestMirrorHandle.publish("A", f.guest);
        NativeZigguratPostPatrol.schedule(f.sector, "A", "recovered-zig");
        var patrol = f.patrol(0);
        var trigger = patrol.getTriggers().get(0);
        var checker = assertInstanceOf(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class, trigger.getCondition());
        CoopGuestMirrorHandle.clearIfSame("A", f.guest);
        CoopGuestMirrorHandle.publish("B", f.guest);
        checker.advance(30f);
        assertFalse(checker.conditionsMet());
        CoopGuestMirrorHandle.publish("A", f.guest);
        f.nearCore = false;
        checker.advance(30f);
        assertFalse(checker.conditionsMet());
        f.nearCore = true;
        assertTrue(checker.conditionsMet());
        var context = new MissionTrigger.TriggerActionContext(patrol);
        context.fleet = f.generated;
        var intercept = trigger.getActions().stream().filter(CoopKallichorePatrol.GuestIntercept.class::isInstance).findFirst().orElseThrow();
        intercept.doAction(context);
        assertSame(f.guest, f.interceptTarget);
        assertFalse(CoopKallichorePatrol.canFollow(f.generated, f.host));
        assertTrue(CoopKallichorePatrol.canFollow(f.generated, f.guest));
        var placement = trigger.getActions().stream().filter(a -> a.getClass().getName().endsWith("$GuestPlace")).findFirst().orElseThrow();
        f.commanderPresent = false;
        assertThrows(IllegalStateException.class, () -> placement.doAction(context));
        assertTrue(f.spawned.isEmpty());
        f.commanderPresent = true;
        CoopGuestMirrorHandle.publish("C", f.bystander);
        placement.doAction(context);
        assertEquals(List.of(f.generated), f.spawned);
        assertEquals(List.of(f.host, f.bystander), f.protectedFleets);
        assertEquals(List.of(1000f, 1000f), f.protectionDays);
        assertEquals("A", f.nativeFleetMemory.get(NativeZigguratPostPatrol.OWNER));
        assertEquals("recovered-zig", f.nativeFleetMemory.get(NativeZigguratPostPatrol.MEMBER));
        assertEquals("recovered-zig.HEGEMONY", f.nativeFleetMemory.get(NativeZigguratPostPatrol.SCHEDULE));
        assertFalse(NativeZigguratPostPatrol.bound(f.generated));
        f.nativeFleetMemory.set("$gaPZ_hegemony", true);
        assertTrue(NativeZigguratPostPatrol.bound(f.generated));
    }

    @Test
    void paidHegemonyChoiceSpendsOnceForOwnerAndRetiresTheActualCommandersFleet() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.HEGEMONY);
        assertTrue(f.cards("B", f.guest).isEmpty());
        assertTrue(f.cards("C", f.guest).isEmpty());
        assertTrue(f.cards("host", f.host).isEmpty());
        assertTrue(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.guest));
        assertFalse(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.bystander));
        assertFalse(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.host));
        var hail = f.cards("A", f.guest).get(0);
        assertEquals(List.of(new CareerBoard.Choice("HAIL", "回应巡逻指挥官")), hail.choices());
        assertEquals("已收到原巡逻指挥官的交涉", f.act(hail, "HAIL"));
        var paid = f.cards("A", f.guest).get(0);
        assertEquals("实际生成的指挥官", paid.detail());
        assertEquals("gaPZ_hegHubVanish", paid.choices().get(0).id());
        assertEquals("该巡逻队交涉条件已变化", f.act(hail, "HAIL"));
        assertEquals("已向舰主请求原版剧情点", f.act(paid, paid.choices().get(0).id()));
        assertTrue(NativeZigguratPatrolChoice.holds(f.sector, "stock-patrol"));
        assertEquals("该巡逻队交涉条件已变化", f.act(paid, paid.choices().get(0).id()));
        var fee = f.transfers.pending("A").get(0);
        for (String other : List.of("host", "B", "C")) {
            f.transfers.acknowledge(other, fee.id(), "APPLIED");
            assertTrue(f.transfers.pending(other).isEmpty());
        }
        f.advance();
        assertTrue(f.adjusted.isEmpty());
        assertTrue(f.assignments.isEmpty());
        f.apply(fee);
        assertEquals(4, f.points);
        assertEquals(10L, f.bonus);
        f.advance();
        var standing = f.transfers.pending("A").get(0);
        assertEquals(NativeZigguratPatrolChoice.PATROL_REPUTATION, standing.kind());
        assertTrue(f.assignments.isEmpty());
        f.mirrorMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "wrong-patrol");
        assertEquals("WAIT", f.receive(standing, "first"));
        assertEquals(0, f.actorOfficers.size());
        f.mirrorMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "stock-patrol");
        assertEquals("APPLIED", f.receive(standing, "first"));
        f.advance();
        assertTrue(f.assignments.isEmpty(), "native retreat waits for the actual recipient acknowledgement");
        f.guestFleets.clear();
        assertEquals("APPLIED", f.receive(standing, "reconnected"));
        f.transfers.acknowledge("A", standing.id(), "APPLIED");
        f.advance();
        assertTrue(f.adjusted.isEmpty());
        assertEquals(List.of(f.mirrorCommander), f.actorAdjusted);
        assertEquals(List.of(-.20f), f.actorDeltas);
        assertEquals(List.of(RepLevel.VENGEFUL), f.actorLimits);
        assertEquals("stock-commander", f.mirrorCommander.getId());
        assertEquals("Real", f.mirrorCommander.getName().getFirst());
        assertNotSame(f.commander, f.mirrorCommander);
        assertEquals(.05f, f.mirrorCommander.getRelToPlayer().getRel(), .0001f);
        assertTrue(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertTrue(Misc.flagHasReason(f.nativeFleetMemory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaPZ"));
        assertFalse(Misc.flagHasReason(f.nativeFleetMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, "gaPZ"));
        assertEquals(List.of(FleetAssignment.GO_TO_LOCATION, FleetAssignment.ORBIT_PASSIVE,
                FleetAssignment.GO_TO_LOCATION_AND_DESPAWN), f.assignments);
        assertFalse(NativeZigguratPatrolChoice.holds(f.sector, "stock-patrol"));
        assertEquals(1, f.transfers.pending("A").size());
        f.apply(f.transfers.pending("A").get(0));
        f.advance();
        f.advance();
        assertEquals(4, f.points);
        assertEquals(110L, f.bonus);
        assertEquals(420L, f.deferred);
        assertTrue(f.adjusted.isEmpty());
        assertEquals(1, f.actorAdjusted.size());
        assertEquals(3, f.assignments.size());
        var outcome = f.cards("A", null).get(0);
        assertEquals("原版巡逻队已离开", outcome.state());
        assertTrue(outcome.detail().contains("原版交涉声望已由本人确认"));
        assertTrue(outcome.choices().isEmpty());
        assertTrue(f.cards("B", f.bystander).isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void paidDiktatContactSchedulesOneActualInspectionAndAppliesBothStockPenaltiesWithoutBonus() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.DIKTAT);
        var hail = f.cards("A", f.guest).get(0);
        assertEquals("已收到原巡逻指挥官的交涉", f.act(hail, "HAIL"));
        assertEquals("该巡逻队交涉条件已变化", f.act(hail, "HAIL"));
        assertEquals(1, f.scripts.size());
        var followup = nativeRecipe(f.patrol(0));
        assertEquals(HubMissionWithTriggers.FleetSize.MEDIUM, followup.fSize);
        assertEquals(FleetTypes.INSPECTION_FLEET, followup.params.fleetType);
        assertEquals(Factions.DIKTAT, followup.params.factionId);
        var paid = f.cards("A", f.guest).get(0);
        assertEquals("gaPZ_diktatVanish", paid.choices().get(0).id());
        assertEquals("已向舰主请求原版剧情点", f.act(paid, paid.choices().get(0).id()));
        f.apply(f.transfers.pending("A").get(0));
        f.advance();
        f.apply(f.transfers.pending("A").get(0));
        f.advance();
        assertFalse(Misc.isFleetReturningToDespawn(f.generated));
        f.apply(f.transfers.pending("A").get(0));
        f.advance();
        assertTrue(f.adjusted.isEmpty());
        assertEquals(List.of(f.mirrorCommander, Factions.DIKTAT), f.actorAdjusted);
        assertEquals(List.of(-.50f, -.10f), f.actorDeltas);
        assertEquals(List.of(RepLevel.VENGEFUL, RepLevel.SUSPICIOUS), f.actorLimits);
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertTrue(Misc.isFleetReturningToDespawn(f.generated));
        assertEquals(1, f.scripts.size());
        assertEquals(4, f.points);
        assertEquals(10L, f.bonus);
        assertEquals(20L, f.deferred);
        var outcome = f.cards("A", null).get(0);
        assertTrue(outcome.detail().contains("原版交涉声望已由本人确认"));
        assertTrue(f.cards("C", f.bystander).isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void anInvalidatedExactCommanderRefundsTheOriginalPayerAndNeverAppliesBonusOrStanding() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.HEGEMONY);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        var paid = f.cards("A", f.guest).get(0);
        f.act(paid, paid.choices().get(0).id());
        f.apply(f.transfers.pending("A").get(0));
        f.commanderPresent = false;
        f.advance();
        assertFalse(NativeZigguratPatrolChoice.holds(f.sector, "stock-patrol"));
        var refund = f.transfers.pending("A").get(0);
        assertEquals("STORY", refund.kind());
        f.apply(refund);
        f.advance();
        assertEquals(5, f.points);
        assertEquals(10L, f.bonus);
        assertEquals(20L, f.deferred);
        assertTrue(f.adjusted.isEmpty());
        assertTrue(f.assignments.isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void endingThePatrolContactReleasesTheGuestToTheOrdinaryEncounterWithoutCharging() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.DIKTAT);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        assertTrue(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.guest));
        assertEquals("已结束巡逻队交涉", f.act(f.cards("A", f.guest).get(0), "DECLINE"));
        assertFalse(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.guest));
        assertTrue(f.cards("A", f.guest).isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertTrue(f.assignments.isEmpty());
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertEquals(5, f.points);
    }

    @Test
    void allowingTheRealHegemonyScanRetiresThePatrolWithoutPaymentOrReputation() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.HEGEMONY);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        var options = f.cards("A", f.guest).get(0);
        assertTrue(options.choices().stream().noneMatch(choice -> "gaPZ_hegHub1b".equals(choice.id())));
        assertEquals("已提交巡逻队交涉", f.act(options, "gaPZ_hegHub2a"));
        f.advance();
        assertEquals("原版巡逻队已离开", f.cards("A", null).get(0).state());
        assertTrue(f.adjusted.isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertTrue(Misc.isFleetReturningToDespawn(f.generated));
        assertEquals(5, f.points);
        assertEquals(10L, f.bonus);
    }

    @Test
    void refusingTheHegemonyScanUsesOnlyItsOriginalFactionStandingAdjustment() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.HEGEMONY);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        assertEquals("已提交巡逻队交涉", f.act(f.cards("A", f.guest).get(0), "gaPZ_hegHub3"));
        f.advance();
        f.apply(f.transfers.pending("A").get(0));
        f.advance();
        assertTrue(f.adjusted.isEmpty());
        assertEquals(List.of(Factions.HEGEMONY), f.actorAdjusted);
        assertEquals(List.of(-.10f), f.actorDeltas);
        assertEquals(List.of(RepLevel.SUSPICIOUS), f.actorLimits);
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void onlyTheActualCommissionHolderCanAcceptTheFakeScanAndGainTheCommandersStanding() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.HEGEMONY);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        var contracts = CareerBoard.table(f.save, "commissions");
        contracts.put("B", "{\"faction\":\"hegemony\"}");
        assertTrue(f.cards("A", f.guest).get(0).choices().stream().noneMatch(choice -> "gaPZ_hegHub1b".equals(choice.id())));
        contracts.put("A", "{\"faction\":\"hegemony\"}");
        var dialogue = f.cards("A", f.guest).get(0);
        assertTrue(dialogue.choices().stream().anyMatch(choice -> "gaPZ_hegHub1b".equals(choice.id())));
        contracts.remove("A");
        assertEquals("该巡逻队交涉条件已变化", f.act(dialogue, "gaPZ_hegHub1b"));
        contracts.put("A", "{\"faction\":\"hegemony\"}");
        assertEquals("已提交巡逻队交涉", f.act(f.cards("A", f.guest).get(0), "gaPZ_hegHub1b"));
        f.advance();
        f.apply(f.transfers.pending("A").get(0));
        f.advance();
        assertTrue(f.adjusted.isEmpty());
        assertEquals(List.of(f.mirrorCommander), f.actorAdjusted);
        assertEquals(List.of(.10f), f.actorDeltas);
        assertEquals(List.of(RepLevel.COOPERATIVE), f.actorLimits);
        assertTrue(f.cards("A", null).get(0).detail().contains("原版交涉声望已由本人确认"));
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertTrue(f.transfers.pending("A").isEmpty());
        assertEquals(5, f.points);
    }

    @Test
    void resigningAndRefusingEndsOnlyTheActualContractAndAppliesTheInPersonPenaltyOnce() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.DIKTAT);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        String choice = NativeZigguratPatrolChoice.DIKTAT_RESIGN_REFUSE;
        f.commission("B", "commission-b");
        f.commission("host", "commission-host");
        assertTrue(f.cards("A", f.guest).get(0).choices().stream().noneMatch(option -> choice.equals(option.id())));
        f.commission("A", "commission-stale");
        var staleCard = f.cards("A", f.guest).get(0);
        assertTrue(staleCard.choices().stream().anyMatch(option -> choice.equals(option.id())));
        f.commission("A", "commission-current");
        var activeContracts = CareerBoard.table(f.save, "commissions");
        var legacyContract = coop.net.CoopJson.parseObject(activeContracts.get("A"));
        legacyContract.remove("player");
        activeContracts.put("A", coop.compat.CoopNexCommandLedger.json(legacyContract));
        assertEquals("该巡逻队交涉条件已变化", f.act(staleCard, choice));

        var current = f.cards("A", f.guest).get(0);
        assertEquals("已辞去委任并拒绝交舰，等待本人声望回执", f.act(current, choice));
        assertEquals("该巡逻队交涉条件已变化", f.act(current, choice));
        f.advance();

        assertEquals("", PersonalCommissions.forPlayer(f.sector, "A"));
        assertEquals(Factions.DIKTAT, PersonalCommissions.forPlayer(f.sector, "B"));
        assertEquals(Factions.DIKTAT, PersonalCommissions.forPlayer(f.sector, "host"));
        var history = CareerBoard.table(f.save, "commissionHistory");
        assertEquals(List.of("commission-current"), List.copyOf(history.keySet()));
        var archived = coop.net.CoopJson.parseObject(history.get("commission-current"));
        assertEquals("stock-patrol", archived.get("patrol"));
        assertEquals("A", archived.get("player"));
        assertEquals(60L, archived.get("ended"));
        var pending = f.transfers.pending("A");
        assertEquals(2, pending.size());
        assertEquals(5_250, pending.stream().filter(effect -> "CREDITS".equals(effect.kind())).findFirst().orElseThrow().quantity());
        var penalty = pending.stream().filter(effect -> NativeZigguratPatrolChoice.RESIGNATION_REPUTATION.equals(effect.kind()))
                .findFirst().orElseThrow();
        assertTrue(f.transfers.pending("B").isEmpty());
        assertTrue(f.transfers.pending("host").isEmpty());
        f.transfers.acknowledge("B", penalty.id(), "APPLIED");
        f.advance();
        assertEquals("PENDING", f.transfers.status(penalty.id()));
        assertEquals("已辞去委任，等待本人声望回执", f.cards("A", null).get(0).state());

        Global.setSector(f.localSector);
        try {
            var disconnected = new CareerTransfers(f.localSave, "first-lease");
            assertEquals("REFUSED", disconnected.apply("B", penalty, f.localActor));
            assertEquals("APPLIED", disconnected.apply("A", penalty, f.localActor));
            assertEquals(.35f, f.localDiktatStanding, .0001f);
            assertEquals("APPLIED", new CareerTransfers(f.localSave, "next-lease").apply("A", penalty, f.localActor));
        } finally {
            Global.setSector(f.sector);
        }
        assertEquals(List.of(-.10f), f.localDiktatPenalties);
        f.transfers.acknowledge("A", penalty.id(), "APPLIED");
        f.advance();

        assertTrue(f.adjusted.isEmpty());
        assertEquals(5, f.points);
        assertTrue(CoopZigguratRecovery.owns(f.guest, "recovered-zig"));
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertFalse(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.guest));
        assertFalse(Misc.isFleetReturningToDespawn(f.generated));
        assertTrue(f.assignments.isEmpty());
        assertEquals(1, f.scripts.size());

        var receipt = f.cards("A", null).get(0);
        assertEquals("已辞去委任并拒绝交舰", receipt.state());
        assertTrue(receipt.detail().contains("原版当面辞任声望已由本人确认"));
        assertTrue(f.cards("B", f.bystander).isEmpty());
    }

    @Test
    void askingAboutRefusalUsesTheRealPatrolsOneTimeStateAndLeavesItsDecisionsAvailable() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.DIKTAT);
        f.act(f.cards("A", f.guest).get(0), "HAIL");
        var hub = f.cards("A", f.guest).get(0);
        assertEquals("狮卫坚持接收舰体", f.act(hub, "gaPZ_diktatIfRefuse"));
        assertEquals("该巡逻队交涉条件已变化", f.act(hub, "gaPZ_diktatIfRefuse"));
        assertTrue(f.nativeFleetMemory.getBoolean("$gaPZ_diktatIfRefuse"));
        var refreshed = f.cards("A", f.guest).get(0);
        assertTrue(refreshed.detail().contains("狮卫坚持接收舰体"));
        assertTrue(refreshed.choices().stream().anyMatch(option -> "gaPZ_diktatVanish".equals(option.id())));
        assertTrue(refreshed.choices().stream().noneMatch(option -> "gaPZ_diktatIfRefuse".equals(option.id())));
        assertTrue(f.adjusted.isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void followupInspectionRemainsFreeAndRetiresItsOwnFleet() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.DIKTAT_SECOND);
        f.recoveredHullPresent = false;
        assertTrue(NativeZigguratPatrolChoice.awaitingHail(f.generated, f.guest));
        var contact = f.cards("A", f.guest).get(0);
        assertEquals(List.of(new CareerBoard.Choice("LEAVE", "回应巡逻队并继续航行")), contact.choices());
        assertEquals("原巡逻队已离开", f.act(contact, "LEAVE"));
        assertFalse(Misc.isImportantForReason(f.nativeFleetMemory, "gaPZ"));
        assertTrue(Misc.isFleetReturningToDespawn(f.generated));
        assertTrue(f.scripts.isEmpty());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertEquals(5, f.points);
    }

    @Test
    void nativePatrolCleanupFollowsTheOwnerAndLeavesOrdinaryScriptsAlone() {
        f.enablePaidPatrol(NativeZigguratPostPatrol.Branch.HEGEMONY);
        var stock = new MissionFleetAutoDespawn(null, f.generated);
        f.fleetScripts.add(stock);
        f.cards("C", f.guest);
        assertEquals(List.of(stock), f.fleetScripts);
        f.cards("A", f.guest);
        assertEquals(1, f.fleetScripts.size());
        var ownerCleanup = f.fleetScripts.get(0);
        assertNotSame(stock, ownerCleanup);
        f.cards("A", f.guest);
        assertEquals(List.of(ownerCleanup), f.fleetScripts);
        ownerCleanup.advance(90f);
        assertFalse(f.despawned);
        CoopGuestMirrorHandle.clearIfSame("A", f.guest);
        ownerCleanup.advance(29f);
        assertFalse(f.despawned);
        ownerCleanup.advance(2f);
        assertTrue(f.despawned);
    }

    private static HubMissionWithTriggers.CreateFleetAction nativeRecipe(DelayedFleetEncounter encounter) {
        return (HubMissionWithTriggers.CreateFleetAction) encounter.getTriggers().get(0).getActions().stream()
                .filter(HubMissionWithTriggers.CreateFleetAction.class::isInstance).findFirst().orElseThrow();
    }

    private static final class Fixture {
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final Map<String, Object> nativeFleetFields = new HashMap<>();
        final MemoryAPI nativeFleetMemory = proxy(MemoryAPI.class, (m, a) -> switch (m) {
            case "set" -> { nativeFleetFields.put((String) a[0], a[1]); yield null; }
            case "unset" -> { nativeFleetFields.remove(a[0]); yield null; }
            case "get", "getString" -> nativeFleetFields.get(a[0]);
            case "getBoolean" -> Boolean.TRUE.equals(nativeFleetFields.get(a[0]));
            case "contains" -> nativeFleetFields.containsKey(a[0]);
            default -> null;
        });
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final List<Object> intel = new ArrayList<>();
        final List<CampaignFleetAPI> spawned = new ArrayList<>();
        final List<SectorEntityToken> protectedFleets = new ArrayList<>();
        final List<Float> protectionDays = new ArrayList<>();
        final List<CampaignFleetAPI> hostFleets = new ArrayList<>();
        final List<CampaignFleetAPI> guestFleets = new ArrayList<>();
        final List<FleetAssignment> assignments = new ArrayList<>();
        final List<EveryFrameScript> fleetScripts = new ArrayList<>();
        boolean despawned;
        final List<Object> adjusted = new ArrayList<>();
        final List<Float> deltas = new ArrayList<>();
        final List<RepLevel> limits = new ArrayList<>();
        final List<Object> actorAdjusted = new ArrayList<>();
        final List<Float> actorDeltas = new ArrayList<>();
        final List<RepLevel> actorLimits = new ArrayList<>();
        final List<PersonAPI> actorOfficers = new ArrayList<>();
        int points = 5;
        long bonus = 10L;
        long deferred = 20L;
        boolean xpOnly;
        boolean nearCore = true;
        boolean commanderPresent = true;
        CampaignFleetAPI interceptTarget;
        final StarSystemAPI system = proxy(StarSystemAPI.class, (m, a) -> switch (m) {
            case "hasTag" -> Tags.THEME_CORE_POPULATED.equals(a[0]);
            case "getPlanets" -> List.of();
            case "getLocation" -> nearCore ? new Vector2f() : new Vector2f(20_000f, 0f);
            case "addEntity" -> { spawned.add((CampaignFleetAPI) a[0]); yield null; }
            case "getFleets" -> hostFleets;
            default -> null;
        });
        final FactionDoctrineAPI doctrine = proxy(FactionDoctrineAPI.class, (m, a) -> null);
        final DynamicStatsAPI marketModifiers = proxy(DynamicStatsAPI.class,
                (m, a) -> "getMod".equals(m) ? new StatBonus() : null);
        final MutableMarketStatsAPI marketStats = proxy(MutableMarketStatsAPI.class,
                (m, a) -> "getDynamic".equals(m) ? marketModifiers : null);
        final FactionAPI hegemony = faction(Factions.HEGEMONY);
        final FactionAPI diktat = faction(Factions.DIKTAT);
        final SectorEntityToken primary = proxy(SectorEntityToken.class, (m, a) -> "getLocation".equals(m) ? new Vector2f(100f, 0f) : null);
        final MarketAPI hegemonyMarket = market("coatl", hegemony, Factions.HEGEMONY);
        final MarketAPI diktatMarket = market("sindria", diktat, Factions.DIKTAT);
        final EconomyAPI economy = proxy(EconomyAPI.class, (m, a) -> switch (m) {
            case "getMarkets", "getMarketsCopy" -> List.of(hegemonyMarket, diktatMarket);
            case "getMarket" -> "sindria".equals(a[0]) ? diktatMarket : hegemonyMarket;
            default -> null;
        });
        final ShipHullSpecAPI hull = proxy(ShipHullSpecAPI.class, (m, a) -> "getBaseHullId".equals(m) ? "ziggurat" : null);
        final FleetMemberAPI ship = proxy(FleetMemberAPI.class, (m, a) -> switch (m) {
            case "getId" -> "recovered-zig";
            case "getHullSpec" -> hull;
            default -> null;
        });
        final ShipHullSpecAPI escortHull = proxy(ShipHullSpecAPI.class, (m, a) -> "getBaseHullId".equals(m) ? "kite" : null);
        final FleetMemberAPI escort = proxy(FleetMemberAPI.class, (m, a) -> "getHullSpec".equals(m) ? escortHull : null);
        boolean recoveredHullPresent = true;
        final FleetDataAPI data = proxy(FleetDataAPI.class, (m, a) ->
                "getMembersListCopy".equals(m) ? recoveredHullPresent ? List.of(ship, escort) : List.of(escort) : null);
        final CampaignFleetAPI guest = actor(data, system);
        final CampaignFleetAPI host = actor(null, system);
        final CampaignFleetAPI bystander = actor(null, system);
        FactionAPI patrolFaction = hegemony;
        final RelationshipAPI relationship = proxy(RelationshipAPI.class, (m, a) -> "getRel".equals(m) ? .25f : null);
        final PersonAPI commander = proxy(PersonAPI.class, (m, a) -> switch (m) {
            case "getId" -> "stock-commander";
            case "getNameString" -> "实际生成的指挥官";
            case "getName" -> new FullName("Real", "Commander", FullName.Gender.FEMALE);
            case "getGender" -> FullName.Gender.FEMALE;
            case "getRankId" -> "fleetCaptain";
            case "getFaction" -> patrolFaction;
            case "getRelToPlayer" -> relationship;
            default -> null;
        });
        final FleetAssignmentDataAPI assignment = proxy(FleetAssignmentDataAPI.class, (m, a) -> switch (m) {
            case "getAssignment" -> FleetAssignment.INTERCEPT;
            case "getTarget" -> interceptTarget;
            default -> null;
        });
        final CampaignFleetAIAPI ai = proxy(CampaignFleetAIAPI.class, (m, a) -> {
            if ("doNotAttack".equals(m)) {
                protectedFleets.add((SectorEntityToken) a[0]);
                protectionDays.add((Float) a[1]);
            }
            return null;
        });
        final CampaignFleetAPI generated = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
            case "getCommander" -> commanderPresent ? commander : null;
            case "getFaction" -> patrolFaction;
            case "getAI" -> ai;
            case "getMemoryWithoutUpdate" -> nativeFleetMemory;
            case "getFactionId" -> patrolFaction.getId();
            case "getId" -> "stock-patrol";
            case "isAlive" -> !despawned;
            case "getScripts" -> fleetScripts;
            case "addScript" -> { fleetScripts.add((EveryFrameScript) a[0]); yield null; }
            case "removeScript" -> { fleetScripts.remove(a[0]); yield null; }
            case "despawn" -> { despawned = true; yield null; }
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> system;
            case "getCurrentAssignment" -> assignments.isEmpty() && interceptTarget != null ? assignment : null;
            case "clearAssignments" -> { assignments.clear(); yield null; }
            case "addAssignment" -> { assignments.add((FleetAssignment) a[0]); yield null; }
            case "addAssignmentAtStart" -> {
                if (a[0] == FleetAssignment.INTERCEPT) interceptTarget = (CampaignFleetAPI) a[1];
                yield null;
            }
            default -> null;
        });
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class, (m, a) -> switch (m) {
            case "convertToDays" -> a[0];
            case "getTimestamp" -> 60L;
            case "getCycle", "getMonth" -> 1;
            case "getElapsedDaysSince" -> 15f;
            default -> null;
        });
        final IntelManagerAPI manager = proxy(IntelManagerAPI.class, (m, a) -> switch (m) {
            case "addIntel" -> { intel.add(a[0]); yield null; }
            case "removeIntel" -> { intel.remove(a[0]); yield null; }
            default -> null;
        });
        final ListenerManagerAPI listenerManager = proxy(ListenerManagerAPI.class, (m, a) -> switch (m) {
            case "addListener" -> { listeners.add(a[0]); yield null; }
            case "removeListener" -> { listeners.remove(a[0]); yield null; }
            default -> null;
        });
        final Map<String, Object> save = new HashMap<>();
        final CareerTransfers transfers = new CareerTransfers(save, "room");
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (m, a) -> switch (m) {
            case "isPlayerStats" -> true;
            case "getStoryPoints" -> points;
            case "getBonusXp" -> bonus;
            case "getDeferredBonusXp" -> deferred;
            case "getLevel" -> 2;
            case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 100L;
            case "getTotalBonusAndDeferredXPForStoryPoint" -> 500L;
            case "setOnlyAddBonusXPDoNotSpendStoryPoints" -> { xpOnly = (boolean) a[0]; yield null; }
            case "addStoryPoints" -> { points += (int) a[0]; yield null; }
            case "spendStoryPoints" -> {
                if (!xpOnly) points -= (int) a[0];
                bonus += Math.round(100f * (float) a[4]);
                deferred += Math.round(400f * (float) a[4]);
                yield null;
            }
            default -> null;
        });
        final LocationAPI localLocation = proxy(LocationAPI.class, (m, a) -> "getFleets".equals(m) ? guestFleets : null);
        final CampaignFleetAPI localActor = actor(data, localLocation);
        final Map<String, Object> localSave = new HashMap<>();
        float localDiktatStanding = .45f;
        float localHegemonyStanding = .45f;
        final List<Float> localDiktatPenalties = new ArrayList<>();
        final FactionAPI localPlayerFaction = proxy(FactionAPI.class, (m, a) -> switch (m) {
            case "getId" -> Factions.PLAYER;
            case "getRelationship" -> Factions.DIKTAT.equals(a[0]) ? localDiktatStanding : localHegemonyStanding;
            default -> null;
        });
        final MemoryAPI mirrorMemory = ApiProxies.memory(new HashMap<>());
        PersonAPI mirrorCommander;
        final CampaignFleetAPI mirror = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
            case "isAlive", "isVisibleToPlayerFleet" -> true;
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> localLocation;
            case "getMemoryWithoutUpdate" -> mirrorMemory;
            case "getFaction" -> patrolFaction;
            case "getCommander" -> mirrorCommander;
            case "setCommander" -> { mirrorCommander = (PersonAPI) a[0]; yield null; }
            default -> null;
        });
        final SectorAPI localSector = proxy(SectorAPI.class, (m, a) -> switch (m) {
            case "getPlayerFleet" -> localActor;
            case "getPlayerStats" -> stats;
            case "getPlayerFaction" -> localPlayerFaction;
            case "getFaction" -> Factions.DIKTAT.equals(a[0]) ? diktat : Factions.HEGEMONY.equals(a[0]) ? hegemony : null;
            case "getPersistentData" -> localSave;
            case "adjustPlayerReputation" -> {
                var effect = (CustomRepImpact) ((RepActionEnvelope) a[0]).param;
                actorAdjusted.add(a[1]);
                actorDeltas.add(effect.delta);
                actorLimits.add(effect.limit);
                if (a[1] instanceof PersonAPI officer) {
                    assertSame(mirrorCommander, officer);
                    officer.getRelToPlayer().setRel(officer.getRelToPlayer().getRel() + effect.delta);
                } else if (Factions.DIKTAT.equals(a[1])) {
                    localDiktatPenalties.add(effect.delta);
                    localDiktatStanding += effect.delta;
                } else {
                    assertEquals(Factions.HEGEMONY, a[1]);
                    localHegemonyStanding += effect.delta;
                }
                yield new ReputationAdjustmentResult(effect.delta);
            }
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
            case "getFaction" -> Factions.DIKTAT.equals(a[0]) ? diktat : hegemony;
            case "getEconomy" -> economy;
            case "getListenerManager" -> listenerManager;
            case "getIntelManager" -> manager;
            case "getPlayerFleet" -> host;
            case "getScripts" -> scripts;
            case "getEntityById" -> "stock-patrol".equals(a[0]) ? generated : null;
            case "adjustPlayerReputation" -> {
                adjusted.add(a[1]);
                var effect = (CustomRepImpact) ((RepActionEnvelope) a[0]).param;
                deltas.add(effect.delta);
                limits.add(effect.limit);
                yield new ReputationAdjustmentResult(effect.delta);
            }
            case "getClock" -> clock;
            case "getMemoryWithoutUpdate" -> global;
            case "getPersistentData" -> save;
            case "addScript" -> { scripts.add((EveryFrameScript) a[0]); yield null; }
            case "removeScript" -> { scripts.remove(a[0]); yield null; }
            default -> null;
        });
        NativeZigguratPostPatrol patrol(int i) { return (NativeZigguratPostPatrol) scripts.get(i); }

        void enablePaidPatrol(NativeZigguratPostPatrol.Branch branch) {
            CoopGuestMirrorHandle.publish("A", guest);
            patrolFaction = branch == NativeZigguratPostPatrol.Branch.HEGEMONY ? hegemony : diktat;
            interceptTarget = guest;
            hostFleets.add(generated);
            guestFleets.add(mirror);
            mirrorMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "stock-patrol");
            nativeFleetMemory.set(branch.flag, true);
            nativeFleetMemory.set(NativeZigguratPostPatrol.OWNER, "A");
            nativeFleetMemory.set(NativeZigguratPostPatrol.MEMBER, "recovered-zig");
            nativeFleetMemory.set(NativeZigguratPostPatrol.SCHEDULE, "recovered-zig." + branch.name());
            nativeFleetMemory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, "coatl");
            Misc.setFlagWithReason(nativeFleetMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, "gaPZ", true, -1f);
            Misc.makeImportant(nativeFleetMemory, "gaPZ");
        }

        List<CareerBoard.Card> cards(String owner, CampaignFleetAPI actor) {
            return NativeZigguratPatrolChoice.cards(sector, owner, actor);
        }

        String act(CareerBoard.Card card, String action) {
            return NativeZigguratPatrolChoice.execute(sector, card, "A", guest, action, transfers,
                    new PersonalCommissions(sector, "host", transfers));
        }

        void commission(String player, String id) {
            var contract = Map.of("id", id, "player", player, "faction", Factions.DIKTAT,
                    "started", 0L, "since", 0L, "period", 12, "level", 1);
            CareerBoard.table(save, "commissions").put(player, coop.compat.CoopNexCommandLedger.json(contract));
        }

        void advance() {
            var restored = new CareerTransfers(save, "room");
            NativeZigguratPatrolChoice.advance(sector, restored, new PersonalCommissions(sector, "host", restored));
        }

        void apply(CareerTransfers.Effect effect) {
            assertEquals("APPLIED", receive(effect, "room"));
            assertEquals("APPLIED", receive(effect, "room"));
            transfers.acknowledge("A", effect.id(), "APPLIED");
        }

        String receive(CareerTransfers.Effect effect, String lease) {
            Global.setSector(localSector);
            try {
                var local = new CareerTransfers(localSave, lease);
                assertEquals("REFUSED", local.apply("B", effect, localActor));
                return local.apply("A", effect, localActor);
            } finally {
                Global.setSector(sector);
            }
        }

        private PersonAPI createActorOfficer() {
            var stock = new HashMap<String, Object>();
            var reputation = proxy(RelationshipAPI.class, (m, a) -> switch (m) {
                case "getRel" -> stock.getOrDefault("Rel", 0f);
                case "setRel" -> { stock.put("Rel", a[0]); yield null; }
                default -> null;
            });
            var officer = proxy(PersonAPI.class, (m, a) -> {
                if (m.startsWith("set")) {
                    stock.put(m.substring(3), a[0]);
                    return null;
                }
                if ("getFaction".equals(m)) return Factions.DIKTAT.equals(stock.get("Faction")) ? diktat : hegemony;
                if ("getRelToPlayer".equals(m)) return reputation;
                return m.startsWith("get") ? stock.get(m.substring(3)) : null;
            });
            actorOfficers.add(officer);
            return officer;
        }

        private FactionAPI faction(String id) {
            var relation = proxy(RelationshipAPI.class, (m, a) -> null);
            return proxy(FactionAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "getApproximateMaxFPPerFleet" -> 300f;
                case "getRelToPlayer" -> relation;
                case "getDoctrine" -> doctrine;
                default -> null;
            });
        }

        private MarketAPI market(String id, FactionAPI faction, String factionId) {
            return proxy(MarketAPI.class, (m, a) -> switch (m) {
                case "getId", "getName" -> id;
                case "getFaction" -> faction;
                case "getFactionId" -> factionId;
                case "getContainingLocation" -> system;
                case "getLocation" -> nearCore ? new Vector2f() : new Vector2f(20_000f, 0f);
                case "getPrimaryEntity" -> primary;
                case "getSize" -> 5;
                case "getStats" -> marketStats;
                default -> null;
            });
        }

        private CampaignFleetAPI actor(FleetDataAPI data, LocationAPI location) {
            var memory = ApiProxies.memory(new HashMap<>());
            var cargo = proxy(CargoAPI.class, (m, a) -> null);
            return proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "isAlive" -> true;
                case "getFleetData" -> data;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCargo" -> cargo;
                case "getStarSystem", "getContainingLocation" -> location;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getName().equals("equals")) return proxy == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            var result = values.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}

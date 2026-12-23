package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotsAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlanetSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class NativeTransverseJumpTest {
    @Test
    void actualResearchOfferMakesOneRescuerAndTheOriginalPatrolRetargetsAfterReconnect() {
        withCampaign(true, f -> {
            f.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "original-rescue-campaign");
            f.atAcademy = true;
            CoopGuestMirrorHandle.publish("A", f.actor);
            CoopGuestMirrorHandle.publish("B", f.player(true));
            CoopGuestMirrorHandle.publish("C", f.player(true));
            var authority = f.authority(f.transfers);
            authority.scan();
            var offer = f.choice(authority, "A", AcademyResearchOffers.ACCEPT);
            var competingOffer = f.choice(authority, "B", AcademyResearchOffers.ACCEPT);
            assertNull(f.mission.getCurrentStage());
            assertTrue(authority.execute("A", offer, AcademyResearchOffers.ACCEPT).contains("已接取"));
            assertTrue(authority.execute("B", competingOffer, AcademyResearchOffers.ACCEPT).contains("变化"));
            String id = NativeCareerMissions.savedIdentity(f.sector, f.mission);
            assertNotNull(id);
            assertEquals("A", CareerBoard.table(f.saved, "owners").get(id));
            assertTrue(NativeTransverseJump.bound(f.sector, id));
            assertEquals(1, f.visible.stream().filter(GATransverseJump.class::isInstance).count());
            assertNotSame(f.actor.getContainingLocation(), f.host.getContainingLocation());

            f.atAcademy = false;
            f.capture(0, f.one.fleet);
            assertFalse(NativeTransverseJump.canExtract(f.sector, f.mission, id, "A"));
            f.capture(1, f.two.fleet);
            authority.scan();
            var extraction = f.choice(authority, "A", NativeTransverseJump.CHOICE);
            for (String other : List.of("H", "B", "C")) authority.execute(other, extraction, NativeTransverseJump.CHOICE);
            assertFalse(f.global.getBoolean("$gaTJ_needToReturn"));
            assertTrue(authority.execute("A", extraction, NativeTransverseJump.CHOICE).contains("补丁"));
            assertEquals(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertEquals(List.of(f.actor), f.one.assignments);
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty());
            f.one.elapsed = 40f;
            f.two.memory.unset(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE);
            assertEquals(List.of(Abilities.TRANSVERSE_JUMP), RoomStoryUnlocks.earned(f.saved));

            var returning = f.player(true);
            CoopGuestMirrorHandle.publish("A", returning);
            f.atAcademy = true;
            var ledger = new CareerTransfers(f.saved, "H");
            var cold = f.authority(ledger);
            cold.scan();
            assertEquals(List.of(f.actor, returning), f.one.assignments);
            assertEquals(960f, f.one.duration);
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty());
            var handIn = f.choice(cold, "A", NativeTransverseJump.HAND_IN);
            for (String other : List.of("H", "B", "C")) cold.execute(other, handIn, NativeTransverseJump.HAND_IN);
            assertFalse(f.global.getBoolean("$asebSayBairdWantsToTalk"));
            assertTrue(cold.execute("A", handIn, NativeTransverseJump.HAND_IN).contains("交接"));
            assertEquals(GATransverseJump.Stage.COMPLETED, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$asebSayBairdWantsToTalk"));
            assertEquals(0, f.hostCredits.get());
            assertEquals(3, ledger.pending("A").size());
            assertTrue(ledger.pending("B").isEmpty());
            assertTrue(ledger.pending("C").isEmpty());
            Global.setSector(f.local(returning));
            var local = new HashMap<String, Object>();
            for (var reward : ledger.pending("A")) {
                assertEquals("APPLIED", new CareerTransfers(local, "A").apply("A", reward, returning));
                assertEquals("APPLIED", new CareerTransfers(local, "A").apply("A", reward, returning));
                ledger.acknowledge("A", reward.id(), "APPLIED");
            }
            Global.setSector(f.sector);
            cold.scan();
            assertEquals(63_000, f.actorCredits.get());
            assertEquals(2, f.reputation.size());
            assertTrue(ledger.pending("A").isEmpty());

            var snapshot = RoomStoryUnlocks.acceptFindingsAndSnapshot(f.sector, "A", Map.of());
            var abilitiesBySeat = new HashMap<String, HashSet<String>>();
            for (String seat : List.of("H", "A", "B", "C")) {
                var seatAbilities = new HashSet<String>();
                boolean host = "H".equals(seat);
                var save = host ? f.saved : new HashMap<String, Object>(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "original-rescue-campaign"));
                var client = f.local(host ? f.host : f.player(true), save, seatAbilities);
                Global.setSector(client);
                if (host) {
                    RoomStoryUnlocks.advanceHost(client, seat);
                    RoomStoryUnlocks.advanceHost(client, seat);
                } else {
                    RoomStoryUnlocks.applyRemoteSnapshot(client, snapshot);
                    RoomStoryUnlocks.applyRemoteSnapshot(client, snapshot);
                }
                abilitiesBySeat.put(seat, seatAbilities);
            }
            assertTrue(abilitiesBySeat.values().stream().allMatch(abilities -> abilities.equals(java.util.Set.of(Abilities.TRANSVERSE_JUMP))));
        });
    }

    @Test
    void aSavedAcceptedRescueBindsTheOriginalPatrolsWhenTheOwnersFleetReturns() {
        withCampaign(f -> {
            CareerBoard.table(f.saved, "owners").put("tj", "A");
            var authority = f.authority(f.transfers);
            authority.scan();
            assertFalse(NativeTransverseJump.bound(f.sector, "tj"));
            CoopGuestMirrorHandle.publish("B", f.player(true));
            authority.scan();
            assertFalse(NativeTransverseJump.bound(f.sector, "tj"));
            CoopGuestMirrorHandle.publish("A", f.actor);
            f.authority(new CareerTransfers(f.saved, "H")).scan();
            assertTrue(NativeTransverseJump.bound(f.sector, "tj"));
            f.capture(0, f.one.fleet);
            f.capture(1, f.two.fleet);
            assertTrue(NativeTransverseJump.canExtract(f.sector, f.mission, "tj", "A"));
            assertFalse(NativeTransverseJump.canExtract(f.sector, f.mission, "tj", "B"));
        });
    }

    @Test void oldActiveRescueRebindsTheCanonicalPlanetAndBothPatrolRanges() {
        withCampaign(f -> {
            var stage=GATransverseJump.Stage.GO_TO_OUTPOST;
            LegacyRuinsRelay.field(GATransverseJump.class,"planet",PlanetAPI.class).set(f.mission,f.planet);
            var restored=f.planet(ApiProxies.memory(new HashMap<>()));
            f.canonicalPlanet=restored;
            assertFalse(NativeTransverseJump.canBind(f.sector,f.mission),"an extra lookup object is insufficient while the original still exists");
            f.nativePlanets.clear();f.nativePlanets.add(restored);
            assertTrue(NativeTransverseJump.canBind(f.sector,f.mission));
            assertSame(restored,f.mission.getData(stage).important.get(0).entity);
            for (var trigger:f.mission.getTriggers()) {
                if (trigger.getStages().contains(stage)) assertSame(restored,
                        ((com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.InHyperRangeOfEntityChecker)trigger.getCondition()).entity);
            }
            CoopGuestMirrorHandle.publish("B",f.actor);
            assertTrue(NativeTransverseJump.bind(f.sector,f.mission,"tj","B"));
            assertFalse(NativeTransverseJump.canExtract(f.sector,f.mission,"tj","A"));
        });
    }

    @Test
    void realNativePatrolTriggersAndExtractionReserveOnePermanentPatchForTheRescuer() {
        withCampaign(f -> {
            assertTrue(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.bind(f.sector, f.mission, "tj", "H"));
            CoopGuestMirrorHandle.publish("A", f.actor);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertFalse(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            f.capture(0, f.one.fleet);
            assertFalse(NativeTransverseJump.canExtract(f.sector, f.mission, "tj", "A"));
            f.capture(1, f.two.fleet);
            assertFalse(NativeTransverseJump.extract(f.sector, f.mission, "tj", "B", f.entitlements));
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertSame(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaTJ_needToReturn"));
            assertEquals(List.of(f.actor), f.one.assignments);
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty(), "another gaTJ-tagged fleet is not a recorded native spawn");
            assertTrue(f.one.memory.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
            assertFalse(CoopKallichorePatrol.canFollow(f.one.fleet, f.host));
            NativeTransverseJump.advance(f.sector, f.mission, "tj", f.entitlements);
            assertEquals(List.of(f.actor), f.one.assignments);
            assertTrue(f.entitlements.cards("H").isEmpty());
            assertTrue(f.entitlements.cards("B").isEmpty());
            var card = f.entitlements.cards("A").get(0);
            f.entitlements.execute("A", card, "CLAIM");
            var grant = f.transfers.pending("A").get(0);
            assertTrue(f.actor.hasAbility(Abilities.TRANSVERSE_JUMP), "the guest initially has the skill-based version");
            assertTrue(f.characterAbilities.isEmpty());
            assertEquals("WAIT", f.transfers.apply("A", grant, f.actor), "the room host cannot grant it in their own save");
            Global.setSector(f.local(f.actor));
            assertEquals("REFUSED", f.transfers.apply("B", grant, f.actor));
            assertEquals("APPLIED", f.transfers.apply("A", grant, f.actor));
            assertEquals("APPLIED", new CareerTransfers(f.saved, "room").apply("A", grant, f.actor));
            assertEquals(1, f.grants);
            assertEquals(java.util.Set.of(Abilities.TRANSVERSE_JUMP), f.characterAbilities);
        });
    }

    @Test
    void presentSameIdReplacementBlocksStageChangeWhileTheDespawnedStockPatrolDoesNot() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            f.capture(0, f.one.fleet);
            f.capture(1, f.two.fleet);
            var replacement = new Merc("stock1");
            f.fleets.removeIf(fleet -> fleet == f.one.fleet);
            f.fleets.add(replacement.fleet);

            assertFalse(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertSame(GATransverseJump.Stage.GO_TO_OUTPOST, f.mission.getCurrentStage());
            assertFalse(f.global.getBoolean("$gaTJ_needToReturn"));
            assertTrue(f.two.assignments.isEmpty());
            assertTrue(replacement.assignments.isEmpty());
            assertTrue(f.entitlements.cards("A").isEmpty());

            f.fleets.removeIf(fleet -> fleet == replacement.fleet);
            NativeTransverseJump.advance(f.sector, f.mission, "tj", f.entitlements);
            assertSame(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaTJ_needToReturn"));
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.one.assignments.isEmpty());
            assertEquals(1, f.entitlements.cards("A").size());
        });
    }

    @Test
    void anOldSaveAuthenticatesItsAlreadySpawnedGuardAndWaitsForTheRemainingStockTrigger() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            f.spawnInOldSave(f.one.fleet);
            f.decoy.memory.set(MemFlags.MEMORY_KEY_LOW_REP_IMPACT + "_gaTJ", true);
            f.decoy.memory.set(MemFlags.MEMORY_KEY_NO_REP_IMPACT + "_gaTJ", true);
            assertTrue(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.bind(f.sector, f.mission, "wrong-id", "A"));
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertFalse(NativeTransverseJump.canExtract(f.sector, f.mission, "tj", "A"));
            f.capture(0, f.two.fleet);
            var recovered = new CareerEntitlements(f.saved, f.transfers, new NativeJanusConclusion(f.sector));
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", recovered));
            assertEquals(List.of(f.actor), f.one.assignments);
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty(), "copied stock flags do not match the actual old mission's change");
            assertEquals(1, recovered.cards("A").size());
            assertTrue(recovered.cards("H").isEmpty());
        });
    }

    @Test
    void stockReceiptsAccountForDespawnedGuardsAndAMissingReceiptKeepsTheStockRoute() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            f.spawnInOldSave(f.one.fleet);
            f.spawnInOldSave(f.two.fleet);
            var lastStockReceipt = f.mission.getChanges().remove(f.mission.getChanges().size() - 1);
            f.fleets.removeIf(fleet -> fleet == f.two.fleet);
            assertFalse(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertSame(GATransverseJump.Stage.GO_TO_OUTPOST, f.mission.getCurrentStage());
            f.mission.getChanges().add(lastStockReceipt);
            f.fleets.removeIf(fleet -> fleet == f.one.fleet || fleet == f.two.fleet);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertSame(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertTrue(f.decoy.assignments.isEmpty());
            assertEquals(1, f.entitlements.cards("A").size());
        });
    }

    @Test
    void guestCanRecoverAnOldOutpostWhenTheMissingReceiptStillHasTheOriginalPatrol() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("C", f.actor);
            f.spawnInOldSave(f.one.fleet);
            f.spawnInOldSave(f.two.fleet);
            f.mission.getChanges().remove(f.mission.getChanges().size()-1);
            LegacyRuinsRelay.field(GATransverseJump.class,"planet",PlanetAPI.class).set(f.mission,f.planet);
            f.mission.getData(GATransverseJump.Stage.GO_TO_OUTPOST).important.clear();
            var authority = f.authority(f.transfers);
            authority.scan();
            var takeover = f.choice(authority, "C", "TAKE");
            assertEquals("已处理", authority.execute("C", takeover, "TAKE"));
            assertTrue(NativeTransverseJump.bound(f.sector, "tj"));
            assertFalse(NativeTransverseJump.confirmOriginalRescue(f.sector,f.mission,"tj"));
            assertTrue(f.planetMemory.getBoolean("$gaTJ_targetPlanet"));
            authority = f.authority(new CareerTransfers(f.saved, "H"));
            authority.scan();
            var extract = f.choice(authority, "C", NativeTransverseJump.CHOICE);
            assertTrue(authority.execute("C", extract, NativeTransverseJump.CHOICE).contains("登舰"));
            assertEquals(List.of(f.actor),f.one.assignments);
            assertEquals(List.of(f.actor),f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty());
            assertEquals(1,f.entitlements.cards("C").size());
        });
    }

    @Test
    void onlyTheDockedGuestCanReopenAnUnassignedRescueWithNoOriginalTarget() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            CoopGuestMirrorHandle.publish("B", f.player(true));
            var authority = f.authority(f.transfers);
            f.atAcademy = true;
            authority.scan();
            assertTrue(authority.cards("A").stream().noneMatch(card -> card.choices().stream()
                    .anyMatch(choice -> LegacyAcademyRecovery.REISSUE.equals(choice.id()))));
            f.canonicalPlanet = null;
            f.nativePlanets.clear();
            f.fleets.clear();
            f.mission.getData(GATransverseJump.Stage.GO_TO_OUTPOST).important.clear();
            authority.scan();
            var reissue = f.choice(authority, "A", LegacyAcademyRecovery.REISSUE);
            assertTrue(authority.execute("B", reissue, LegacyAcademyRecovery.REISSUE).contains("需保留"));
            assertSame(f.mission, f.global.get("$gaTJ_ref"));
            var cold = f.authority(new CareerTransfers(f.saved, "H"));
            cold.scan();
            assertTrue(cold.execute("A", f.choice(cold, "A", LegacyAcademyRecovery.REISSUE),
                    LegacyAcademyRecovery.REISSUE).contains("重新联系塞贝斯蒂安"));
            assertNull(f.global.get("$gaTJ_ref"));
            assertTrue(f.mission.isEnding());
            assertTrue(f.transfers.pending("A").isEmpty());
            assertTrue(f.transfers.pending("B").isEmpty());

            f.hostOutside = true;
            var anotherPlanet = f.planet("new-outpost", ApiProxies.memory(new HashMap<>()));
            f.canonicalPlanet = anotherPlanet;
            f.nativePlanets.add(anotherPlanet);
            var replacement = new GATransverseJump();
            replacement.setMissionId("gaTJ");
            assertTrue(replacement.setGlobalReference("$gaTJ_ref"));
            replacement.setPersonOverride(f.officer);
            replacement.setCreditReward(63_000);
            replacement.makeImportant(anotherPlanet, "$gaTJ_targetPlanet", GATransverseJump.Stage.GO_TO_OUTPOST);
            f.offer(replacement, anotherPlanet);
            cold.scan();
            assertTrue(cold.execute("A", f.choice(cold, "A", AcademyResearchOffers.ACCEPT), AcademyResearchOffers.ACCEPT).contains("已接取"));
            assertSame(replacement, f.global.get("$gaTJ_ref"));
            String replacementId = NativeCareerMissions.savedIdentity(f.sector, replacement);
            assertNotEquals("tj", replacementId);
            assertTrue(NativeTransverseJump.bound(f.sector, replacementId));
            assertEquals("A", CareerBoard.table(f.saved, "owners").get(replacementId));
        });
    }

    @Test
    void originalRescuerHandsInThePassengerAndReconcilesNativePaymentExactlyOnce() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            CoopGuestMirrorHandle.publish("B", f.host);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            f.capture(0, f.one.fleet);
            f.capture(1, f.two.fleet);
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertFalse(f.deliver("A", "ga_market"), "must actually arrive at the Academy");
            f.atAcademy = true;
            assertFalse(f.deliver("A", "port_tse"));
            assertFalse(f.deliver("B", "ga_market"));
            f.interruptSuccessTrigger = true;
            assertThrows(IllegalStateException.class, () -> f.deliver("A", "ga_market"));
            assertSame(GATransverseJump.Stage.COMPLETED, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$asebSayBairdWantsToTalk"));
            assertNull(f.global.get("$gaTJ_ref"), "the actual native completion cleaned up its global reference");
            assertTrue(NativeTransverseJump.deliveryPending(f.sector, "tj"));
            assertEquals(0f, f.hostCredits.get());
            assertTrue(f.reputation.isEmpty());
            var resumed = new CareerTransfers(f.saved, "room");
            NativeTransverseJump.advanceDelivery(f.sector, f.mission, "tj", resumed);
            NativeTransverseJump.advanceDelivery(f.sector, f.mission, "tj", resumed);
            assertFalse(NativeTransverseJump.deliveryPending(f.sector, "tj"));
            assertTrue(resumed.pending("B").isEmpty());
            assertEquals(3, resumed.pending("A").size());

            var guestSave = new HashMap<String, Object>();
            Global.setSector(f.local(f.actor));
            for (var effect : resumed.pending("A")) {
                var guest = new CareerTransfers(guestSave, "guest-A");
                assertEquals("REFUSED", guest.apply("B", effect, f.actor));
                assertEquals("APPLIED", guest.apply("A", effect, f.actor));
                assertEquals("APPLIED", new CareerTransfers(guestSave, "guest-A").apply("A", effect, f.actor));
            }
            assertEquals(63_000f, f.actorCredits.get());
            assertEquals(List.of(new RepGrant(f.officer, RepRewards.HIGH),
                    new RepGrant(Factions.INDEPENDENT, RepRewards.MEDIUM)), f.reputation);
        });
    }

    private static void withCampaign(java.util.function.Consumer<Fixture> body) {
        withCampaign(false, body);
    }

    private static void withCampaign(boolean offered, java.util.function.Consumer<Fixture> body) {
        var priorFactory = Global.getFactory();
        var priorSector = Global.getSector();
        var priorSettings = Global.getSettings();
        try {
            Global.setFactory(proxy(FactoryAPI.class, (name, args) ->
                    "createMemory".equals(name) ? ApiProxies.memory(new HashMap<>()) : null));
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getFloat" -> 10_000f;
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            body.accept(new Fixture(offered));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setFactory(priorFactory);
            Global.setSector(priorSector);
            Global.setSettings(priorSettings);
        }
    }

    private record RepGrant(Object target, float reward) { }

    private static final class Fixture {
        final Map<String, Object> saved = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI planetMemory = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI officerMemory = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI characterMemory = ApiProxies.memory(new HashMap<>());
        final MutableValue hostCredits = new MutableValue();
        final MutableValue actorCredits = new MutableValue();
        final List<RepGrant> reputation = new ArrayList<>();
        final FactionAPI independent = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.INDEPENDENT : null);
        final LocationAPI academyLocation = proxy(LocationAPI.class, (name, args) -> null);
        final LocationAPI hostLocation = proxy(LocationAPI.class, (name, args) -> null);
        final SectorEntityToken academy;
        final PersonAPI officer;
        final HashSet<String> characterAbilities = new HashSet<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final List<PlanetAPI> nativePlanets=new ArrayList<>();
        final List<IntelInfoPlugin> visible = new ArrayList<>();
        final SectorEntityToken first = proxy(SectorEntityToken.class, (name, args) -> null);
        final SectorEntityToken second = proxy(SectorEntityToken.class, (name, args) -> null);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getJumpPoints" -> List.of(first, second);
            case "getFleets" -> fleets;
            case "getPlanets" -> nativePlanets;
            default -> null;
        });
        final MarketAPI planetMarket=proxy(MarketAPI.class,(name,args)->"getId".equals(name)?"stock-market":null);
        final PlanetSpecAPI planetSpec=proxy(PlanetSpecAPI.class,(name,args)->null);
        final PlanetAPI planet=planet(planetMemory);
        PlanetAPI canonicalPlanet=planet;
        final CampaignFleetAPI actor = player(true);
        final CampaignFleetAPI host = player(false);
        final GATransverseJump mission = new GATransverseJump();
        final Merc one = new Merc("stock1");
        final Merc two = new Merc("stock2");
        final Merc decoy = new Merc("other");
        final SectorAPI sector = local(host);
        final CareerTransfers transfers = new CareerTransfers(saved, "room");
        final CareerEntitlements entitlements = new CareerEntitlements(saved, transfers, new NativeJanusConclusion(sector));
        int grants;
        boolean atAcademy;
        boolean hostOutside;
        boolean interruptSuccessTrigger;

        Fixture(boolean offered) {
            hostOutside = offered;
            nativePlanets.add(planet);
            var contact = proxy(CommDirectoryEntryAPI.class, (name, args) -> null);
            var directory = proxy(CommDirectoryAPI.class, (name, args) -> name.equals("getEntryForPerson") ? contact : null);
            var academyFields = new HashMap<String, Object>();
            academyFields.put("getId", "ga_market");
            academyFields.put("getCommDirectory", directory);
            var market = proxy(MarketAPI.class, (name, args) -> academyFields.get(name));
            academy = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getMarket" -> market;
                case "getContainingLocation" -> academyLocation;
                case "getLocation" -> new Vector2f(10, 0);
                default -> null;
            });
            academyFields.put("getPrimaryEntity", academy);
            officer = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> People.SEBESTYEN;
                case "getMarket" -> market;
                case "getFaction" -> independent;
                case "getMemoryWithoutUpdate" -> officerMemory;
                default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId("gaTJ");
            mission.setGlobalReference("$gaTJ_ref");
            mission.setPersonOverride(officer);
            mission.setCreditReward(63_000);
            mission.makeImportant(planet, "$gaTJ_targetPlanet", GATransverseJump.Stage.GO_TO_OUTPOST);
            mission.makeImportant(officer, "$gaTJ_needToReturn", GATransverseJump.Stage.RETURN_TO_ACADEMY);
            mission.connectWithGlobalFlag(GATransverseJump.Stage.GO_TO_OUTPOST, GATransverseJump.Stage.RETURN_TO_ACADEMY, "$gaTJ_needToReturn");
            mission.setStageOnGlobalFlag(GATransverseJump.Stage.COMPLETED, "$gaTJ_completed");
            mission.addSuccessStages(GATransverseJump.Stage.COMPLETED);
            mission.beginStageTrigger(GATransverseJump.Stage.COMPLETED);
            mission.triggerSetGlobalMemoryValuePermanent("$asebSayBairdWantsToTalk", true);
            mission.triggerCustomAction(context -> {
                if (interruptSuccessTrigger) throw new IllegalStateException("interrupted after the native follow-up was written");
            });
            mission.endTrigger();
            if (offered) {
                offer(mission, planet);
            } else {
                mission.setCurrentStage(GATransverseJump.Stage.GO_TO_OUTPOST, null, null);
                for (var jump : List.of(first, second)) {
                    mission.beginWithinHyperspaceRangeTrigger(planet, 3f, false, GATransverseJump.Stage.GO_TO_OUTPOST);
                    mission.triggerMakeNoRepImpact();
                    mission.triggerSpawnFleetAtPickedLocation("$gaTJ_merc", null);
                    mission.triggerOrderFleetPatrol(true, jump);
                    mission.endTrigger();
                }
                saved.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("tj", mission)));
                visible.add(mission);
            }
            fleets.addAll(List.of(one.fleet, two.fleet, decoy.fleet));
        }

        void offer(GATransverseJump research, PlanetAPI objective) {
            characterMemory.set("$metBaird", true);
            LegacyRuinsRelay.field(GATransverseJump.class, "planet", PlanetAPI.class).set(research, objective);
            LegacyRuinsRelay.field(GATransverseJump.class, "system", StarSystemAPI.class).set(research, system);
            var hub = new BaseMissionHub(officer);
            officerMemory.set(BaseMissionHub.KEY, hub);
            research.setHub(hub);
            var spec = assertDoesNotThrow(() -> new PersonMissionSpec(new JSONObject().put("mission id", "gaTJ")
                    .put("plugin", GATransverseJump.class.getName())));
            research.setCreator(new BaseHubMissionCreator(spec));
            research.setStartingStage(GATransverseJump.Stage.GO_TO_OUTPOST);
            hub.getOfferedMissions().add(research);
            var addPatrol = assertDoesNotThrow(() -> GATransverseJump.class.getDeclaredMethod("addMercFleet", SectorEntityToken.class));
            addPatrol.setAccessible(true);
            for (var jump : List.of(first, second)) assertDoesNotThrow(() -> addPatrol.invoke(research, jump));
        }

        PlanetAPI planet(com.fs.starfarer.api.campaign.rules.MemoryAPI flags) {
            return planet("stock-planet", flags);
        }

        PlanetAPI planet(String id, com.fs.starfarer.api.campaign.rules.MemoryAPI flags) {
            return proxy(PlanetAPI.class,(name,args)->switch(name) {
                case "getId" -> id;
                case "getStarSystem", "getContainingLocation" -> system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(10,0);
                case "getMemoryWithoutUpdate" -> flags;
                case "getTypeId" -> "barren";
                case "getSpec" -> planetSpec;
                case "getMarket" -> planetMarket;
                case "getRadius" -> 300f;
                case "isAlive" -> true;
                default -> null;
            });
        }

        void capture(int i, CampaignFleetAPI fleet) {
            var nativeTrigger = mission.getTriggers().stream()
                    .filter(trigger -> trigger.getStages().contains(GATransverseJump.Stage.GO_TO_OUTPOST)).toList().get(i);
            assertTrue(nativeTrigger.getCondition().conditionsMet());
            var context = new MissionTrigger.TriggerActionContext(mission);
            context.fleet = fleet;
            nativeTrigger.getActions().get(nativeTrigger.getActions().size() - 1).doAction(context);
        }

        void spawnInOldSave(CampaignFleetAPI fleet) {
            var trigger = mission.getTriggers().stream()
                    .filter(row -> row.getStages().contains(GATransverseJump.Stage.GO_TO_OUTPOST)).findFirst().orElseThrow();
            var context = new MissionTrigger.TriggerActionContext(mission);
            context.fleet = fleet;
            for (var action : trigger.getActions()) {
                if (action instanceof HubMissionWithTriggers.SetFleetFlagsWithReasonAction
                        || action instanceof HubMissionWithTriggers.SetFleetFlagAction) action.doAction(context);
            }
            mission.getTriggers().remove(trigger);
        }

        SectorAPI local(CampaignFleetAPI fleet) {
            return local(fleet, saved, characterAbilities);
        }

        SectorAPI local(CampaignFleetAPI fleet, Map<String, Object> data, HashSet<String> abilities) {
            var manager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "getIntel" -> args == null ? List.copyOf(visible) : visible.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "addIntel" -> { visible.add((IntelInfoPlugin) args[0]); yield null; }
                default -> null;
            });
            var people = proxy(ImportantPeopleAPI.class, (name, args) -> name.equals("getPerson") ? officer : null);
            var character = proxy(CharacterDataAPI.class, (name, args) -> switch (name) {
                case "getAbilities" -> abilities;
                case "getMemoryWithoutUpdate" -> characterMemory;
                case "addAbility" -> { grants++; abilities.add((String) args[0]); yield null; }
                default -> null;
            });
            var toolbar = new ArrayList<AbilitySlotAPI>(10);
            for (int position = 0; position < 10; position++) {
                var ability = new java.util.concurrent.atomic.AtomicReference<String>();
                if (position == 0 && fleet.hasAbility(Abilities.TRANSVERSE_JUMP)) ability.set(Abilities.TRANSVERSE_JUMP);
                toolbar.add(proxy(AbilitySlotAPI.class, (name, args) -> switch (name) {
                    case "getAbilityId" -> ability.get();
                    case "setAbilityId" -> { ability.set((String) args[0]); yield null; }
                    default -> null;
                }));
            }
            var slots = proxy(AbilitySlotsAPI.class, (name, args) -> name.equals("getCurrSlotsCopy") ? List.copyOf(toolbar) : null);
            var ui = proxy(PersistentUIDataAPI.class, (name, args) -> name.equals("getAbilitySlotsAPI") ? slots : null);
            return proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> data;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> canonicalPlanet != null && canonicalPlanet.getId().equals(args[0]) ? canonicalPlanet
                        : CoopKallichoreAction.ACADEMY.equals(args[0]) ? academy : null;
                case "getStarSystems" -> List.of(system);
                case "getAllLocations" -> List.of(system, academyLocation, hostLocation);
                case "getPlayerFleet" -> fleet;
                case "getIntelManager" -> manager;
                case "getCharacterData" -> character;
                case "getUIData" -> ui;
                case "getImportantPeople" -> people;
                case "getFaction" -> independent;
                case "adjustPlayerReputation" -> {
                    float amount = ((MissionCompletionRep) ((RepActionEnvelope) args[0]).param).successDelta;
                    reputation.add(new RepGrant(args[1], amount));
                    yield new ReputationAdjustmentResult(amount);
                }
                default -> null;
            });
        }

        CampaignFleetAPI player(boolean ability) {
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? ability ? actorCredits : hostCredits : null);
            var data = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of() : null);
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> !ability && hostOutside ? hostLocation : atAcademy ? academyLocation : system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(!ability && hostOutside ? 90000 : 10, 0);
                case "hasAbility" -> ability;
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
        }

        boolean deliver(String owner, String dock) {
            return NativeTransverseJump.deliver(sector, mission, "tj", owner, dock::equals, transfers);
        }

        NativeCareerMissions authority(CareerTransfers ledger) {
            return new NativeCareerMissions(sector, "H", List.of("A", "B", "C")::contains, () -> 10L, () -> 5L,
                    ledger, entitlements, (actor, dock) -> atAcademy && "A".equals(actor) && "ga_market".equals(dock));
        }

        CareerBoard.Card choice(NativeCareerMissions authority, String actor, String choice) {
            return authority.cards(actor).stream().filter(row -> row.choices().stream().anyMatch(option -> choice.equals(option.id())))
                    .findFirst().orElseThrow(() -> new AssertionError(actor + " missing " + choice + " " + authority.cards(actor)));
        }
    }

    private static final class Merc {
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>(Map.of("$gaTJ_merc", true)));
        final ArrayList<CampaignFleetAPI> assignments = new ArrayList<>();
        final CampaignFleetAPI fleet;
        CampaignFleetAPI target;
        float duration;
        float elapsed;

        Merc(String id) {
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId" -> id;
                case "getMemoryWithoutUpdate" -> memory;
                case "getAI" -> ai;
                case "getFaction" -> proxy(com.fs.starfarer.api.campaign.FactionAPI.class, (key, unused) -> null);
                case "getCurrentAssignment" -> target == null ? null : proxy(FleetAssignmentDataAPI.class, (method, values) -> switch (method) {
                    case "getAssignment" -> FleetAssignment.INTERCEPT;
                    case "getTarget" -> target;
                    case "getMaxDurationInDays" -> duration;
                    case "getElapsedDays" -> elapsed;
                    default -> null;
                });
                case "removeFirstAssignment" -> { target = null; yield null; }
                case "addAssignmentAtStart" -> {
                    assertEquals(FleetAssignment.INTERCEPT, args[0]);
                    target = (CampaignFleetAPI) args[1];
                    duration = (Float) args[2];
                    elapsed = 0f;
                    assignments.add(target);
                    yield null;
                }
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            var value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}

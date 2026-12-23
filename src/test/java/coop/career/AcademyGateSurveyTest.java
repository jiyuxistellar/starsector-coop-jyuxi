package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.util.Misc;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyGateSurveyTest {
    @ParameterizedTest
    @CsvSource({
            "TT,HOLD_VS_STRONGER,gaATG_ttScanFleet3,true",
            "TT,ENGAGE,gaATG_ttScanFleet3attack,false",
            "HEG,HOLD,gaATG_hegFleetMove2,false",
            "PIRATE,ENGAGE,gaATG_pirateScanThreaten1,true"
    })
    void originalPatrolScansUseNativeFleetResponseAndRoomBattleReturn(AcademyGateParleys.Patrol patrol,
            CampaignFleetAIAPI.EncounterOption response, String action, boolean clearsImmediately) throws Exception {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var originalFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var room = new NativeBlockadeFixture(patrol, response);
            var a = new Pilot(room.sector, room.sites, false);
            var b = new Pilot(room.sector, room.sites, false);
            a.site = room.site;
            b.site = room.site;
            var ledger = new CareerTransfers(room.save, "room");
            var survey = new AcademyGateSurvey(room.sector, ledger);
            var challenge = survey.cards("A", a.fleet).get(0);
            assertTrue(challenge.choices().stream().anyMatch(choice -> action.equals(choice.id())));
            assertTrue(survey.choose("B", b.fleet, challenge, action).contains("变化"));
            assertTrue(survey.choose("A", a.fleet, challenge, action).contains("原"));
            assertTrue(AcademyGateBlockadeCombat.challenged(room.fleet));
            assertTrue(survey.choose("A", a.fleet, challenge, action).contains("变化"));
            assertEquals(!(patrol == AcademyGateParleys.Patrol.TT && clearsImmediately), survey.cards("A", a.fleet)
                    .stream().anyMatch(card -> card.id().startsWith(AcademyGateBlockadeCombat.CARD)));
            assertFalse(survey.cards("B", b.fleet).stream().anyMatch(card -> card.id().startsWith(AcademyGateBlockadeCombat.CARD)));
            assertTrue(ledger.pending("B").isEmpty());
            if (patrol == AcademyGateParleys.Patrol.TT) assertSame(a.fleet, room.comparedPilot);
            if (patrol == AcademyGateParleys.Patrol.TT && clearsImmediately) {
                assertTrue(Misc.isFleetReturningToDespawn(room.fleet));
                assertEquals(2, ledger.pending("A").stream().filter(e -> PersonalStoryStanding.KIND.equals(e.kind())).count());
            }
            if (patrol == AcademyGateParleys.Patrol.PIRATE || patrol == AcademyGateParleys.Patrol.TT && !clearsImmediately) {
                assertTrue(room.site.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
                assertTrue(room.site.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE));
            }
            assertEquals(!clearsImmediately, AcademyGateSurvey.blocksReplicatedScan(room.sector, room.site.gate));
            if (!clearsImmediately) {
                CoopEncounterRounds.seal(room.save, "foreign", "", "A", "A", Set.of("A", "B"), List.of("another-patrol"));
                CoopEncounterRounds.confirmDefeat(room.save, "foreign", "A", "another-patrol", 100);
                CoopEncounterRounds.settleDefeatReturn(room.save, "foreign", "A", "another-patrol");
                survey.advance();
                assertTrue(room.site.flags.getBoolean(patrol.gateFlag));
                CoopEncounterRounds.seal(room.save, "original", "", "B", "B", Set.of("A", "B"), List.of(room.fleet.getId()));
                assertNull(CoopEncounterRounds.confirmDefeat(room.save, "original", "A", room.fleet.getId(), 100));
                assertNotNull(CoopEncounterRounds.confirmDefeat(room.save, "original", "B", room.fleet.getId(), 100));
                survey = new AcademyGateSurvey(room.sector, new CareerTransfers(room.save, "room"));
                survey.advance();
                assertTrue(room.site.flags.getBoolean(patrol.gateFlag));
                assertNull(CoopEncounterRounds.settleDefeatReturn(room.save, "original", "A", room.fleet.getId()));
                assertNotNull(CoopEncounterRounds.settleDefeatReturn(room.save, "original", "B", room.fleet.getId()));
                survey.advance();
            }
            assertFalse(room.site.flags.getBoolean(patrol.gateFlag));
            assertFalse(room.site.fleetMemory.getBoolean(patrol.fleetFlag));
            var scan = survey.cards("A", a.fleet).get(0);
            assertTrue(survey.choose("A", a.fleet, scan, "SCAN").contains("1／6"));
            survey.advance();
            assertEquals(1, GateEntityPlugin.getNumGatesScanned());
        } finally {
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
            Global.setFactory(originalFactory);
        }
    }

    @Test void challengeOpensTheActorsExactNativeMirrorAndReleasesItsOwnHostilityReason() {
        var site = new Site("original-mirror-system");
        var targetMemory = memory(new HashMap<>());
        var otherMemory = memory(new HashMap<>());
        targetMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "authoritative-gate-fleet");
        otherMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "another-gate-fleet");
        Misc.setFlagWithReason(otherMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "originalFactionResponse", true, -1f);
        var target = site.fleet("local-mirror-new-id", targetMemory);
        var other = site.fleet("local-other-mirror", otherMemory);
        var location = proxy(StarSystemAPI.class, (method, args) -> method.equals("getFleets") ? List.of(target, other) : null);
        var actor = proxy(CampaignFleetAPI.class, (method, args) -> method.equals("getContainingLocation") ? location : null);
        var local = proxy(SectorAPI.class, (method, args) -> method.equals("getPlayerFleet") ? actor : null);
        var ready = CareerBoard.Card.of(AcademyGateBlockadeCombat.CARD + "gate", 1, "接战", "调查舰队", "A",
                "authoritative-gate-fleet", "可接战", "active", List.of());
        AcademyGateBlockadeCombat.project(local, "B", List.of(ready));
        assertFalse(targetMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
        AcademyGateBlockadeCombat.project(local, "A", List.of(ready));
        assertTrue(Misc.flagHasReason(targetMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "coopAcademyGateChallenge"));
        assertTrue(otherMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
        AcademyGateBlockadeCombat.project(local, "A", List.of());
        assertFalse(Misc.flagHasReason(targetMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "coopAcademyGateChallenge"));
        assertTrue(Misc.flagHasReason(otherMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "originalFactionResponse"));
    }

    @ParameterizedTest
    @ValueSource(strings = {AcademyGateSurvey.SCAVENGER_LEAVE, AcademyGateSurvey.SCAVENGER_CACHE})
    void nativeScavengerConversationAndPatherPresenceDoNotConsumeOrBlockTheOriginalScan(String resolution) throws Exception {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var originalFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var room = new NativeBlockadeFixture(AcademyGateParleys.Patrol.HEG, CampaignFleetAIAPI.EncounterOption.HOLD);
            room.site.flags.unset(AcademyGateParleys.Patrol.HEG.gateFlag);
            var mission = room.sector.getMemoryWithoutUpdate().get("$gaATG_ref");
            var stock = room.site.npc("native-suspect-scavenger", Factions.INDEPENDENT, "$gaATG_scavScanFleet", mission);
            var impostor = room.site.npc("earlier-scavenger", Factions.INDEPENDENT, "$gaATG_scavScanFleet", new GAAtTheGates());
            var pather = room.site.npc("native-pather-ambush", Factions.LUDDIC_PATH, "$gaATG_patherScanFleet", mission);
            var a = new Pilot(room.sector, room.sites, false);
            var b = new Pilot(room.sector, room.sites, false);
            a.site = room.site;
            b.site = room.site;
            var ledger = new CareerTransfers(room.save, "room");
            var survey = new AcademyGateSurvey(room.sector, ledger);
            var contact = survey.cards("A", a.fleet).stream().filter(card -> card.id().startsWith(AcademyGateSurvey.SCAVENGER_CARD))
                    .findFirst().orElseThrow();
            assertEquals(stock.getId(), contact.target());
            assertEquals(2, survey.cards("A", a.fleet).size());
            assertFalse(AcademyGateSurvey.blocksReplicatedScan(room.sector, room.site.gate));
            var scan = survey.cards("B", b.fleet).stream().filter(card -> card.target().equals(room.site.gate.getId())).findFirst().orElseThrow();
            assertTrue(survey.choose("B", b.fleet, scan, "SCAN").contains("1／6"));
            survey = new AcademyGateSurvey(room.sector, new CareerTransfers(room.save, "room"));
            assertTrue(survey.choose("B", b.fleet, contact, resolution).contains("变化"));
            assertTrue(survey.choose("A", a.fleet, contact, resolution).contains("已离开"));
            assertTrue(Misc.isFleetReturningToDespawn(stock));
            assertFalse(Misc.isFleetReturningToDespawn(impostor));
            assertFalse(Misc.isFleetReturningToDespawn(pather));
            assertEquals(1, GateEntityPlugin.getNumGatesScanned());
            assertTrue(survey.choose("A", a.fleet, contact, resolution).contains("变化"));
            assertTrue(ledger.pending("A").isEmpty());
        } finally {
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
            Global.setFactory(originalFactory);
        }
    }

    private static final class NativeBlockadeFixture {
        final Map<String, Object> save = new HashMap<>();
        final Site site = new Site("native-blockade-gate");
        final Map<String, Site> sites = Map.of(site.gate.getId(), site);
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        CampaignFleetAPI comparedPilot;

        NativeBlockadeFixture(AcademyGateParleys.Patrol patrol, CampaignFleetAIAPI.EncounterOption response) throws Exception {
            var global = CareerEngineFixture.sector(save, new java.util.ArrayList<>()).getMemoryWithoutUpdate();
            var economy = proxy(EconomyAPI.class, (method, args) -> null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> site.gate.getId().equals(args[0]) ? site.gate
                        : site.nearby.stream().filter(fleet -> fleet.getId().equals(args[0])).findFirst().orElse(null);
                case "getStarSystem" -> site.system;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
            var mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.DO_SCANS);
            global.set("$gaATG_ref", mission);
            global.set(GateEntityPlugin.CAN_SCAN_GATES, true);
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? patrol.faction : null);
            var commander = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "blockade-commander";
                case "getFaction" -> faction;
                case "getName" -> new FullName("Survey", "Commander", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                default -> null;
            });
            var ai = proxy(CampaignFleetAIAPI.class, (method, args) -> {
                if (!method.equals("pickEncounterOption")) return null;
                comparedPilot = (CampaignFleetAPI) args[1];
                assertEquals(true, args[2]);
                return response;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-blockade-fleet";
                case "getFaction" -> faction;
                case "getCommander" -> commander;
                case "getAI" -> ai;
                case "getLocation" -> site.position;
                case "getContainingLocation", "getStarSystem" -> site.system;
                case "getMemoryWithoutUpdate" -> site.fleetMemory;
                case "isAlive" -> true;
                default -> null;
            });
            patrol.gate.set(mission, site.gate);
            patrol.fleet.set(mission, fleet);
            site.flags.set(patrol.gateFlag, true);
            site.fleetMemory.set(patrol.fleetFlag, true);
            site.fleetMemory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, site.gate.getId());
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "ttScanCost", 25000);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "pirateScanCost", 14000);
        }
    }

    @ParameterizedTest
    @CsvSource({"HEG_COMMISSION", "HEG_STORY", "PIRATE_CREDITS", "PIRATE_STORY"})
    void originalGateParleyUsesTheActingPilotsCredentialsAndKeepsTheTransmissionOwner(AcademyGateParleys.Decision decision)
            throws Exception {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var originalFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            boolean hegemony = decision == AcademyGateParleys.Decision.HEG_COMMISSION || decision == AcademyGateParleys.Decision.HEG_STORY;
            String factionId = hegemony ? Factions.HEGEMONY : Factions.PIRATES;
            String nativeGateFlag = hegemony ? "$GAATGhegemonyScanFleet" : "$GAATGpirateScanGate";
            String nativeFleetFlag = hegemony ? "$gaATG_hegScanFleet" : "$gaATG_pirateScanFleet";
            var save = new HashMap<String, Object>();
            var global = CareerEngineFixture.sector(save, new java.util.ArrayList<>()).getMemoryWithoutUpdate();
            var site = new Site("native-parley-gate");
            var sites = Map.of(site.gate.getId(), site);
            var economy = proxy(EconomyAPI.class, (method, args) -> null);
            var host = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> sites.get(args[0]).gate;
                case "getStarSystem" -> site.system;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(host);
            var mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.DO_SCANS);
            global.set("$gaATG_ref", mission);
            global.set(GateEntityPlugin.CAN_SCAN_GATES, true);
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? factionId : null);
            var commander = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-gate-commander";
                case "getFaction" -> faction;
                case "getName" -> new FullName("Survey", "Commander", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                default -> null;
            });
            var stock = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "native-blockade-fleet";
                case "getFaction" -> faction;
                case "getCommander" -> commander;
                case "getLocation" -> site.position;
                case "getContainingLocation", "getStarSystem" -> site.system;
                case "getMemoryWithoutUpdate" -> site.fleetMemory;
                case "isAlive" -> true;
                default -> null;
            });
            site.flags.set(nativeGateFlag, true);
            site.fleetMemory.set(nativeFleetFlag, true);
            site.fleetMemory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, site.gate.getId());
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission,
                    hegemony ? "encounterGateHegemony" : "encounterGatePirate", site.gate);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission,
                    hegemony ? "encounterHegemonyFleet" : "encounterPirateFleet", stock);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "pirateScanCost", 14000);
            var a = new Pilot(host, sites, false);
            var b = new Pilot(host, sites, false);
            a.site = site;
            b.site = site;
            var ledger = new CareerTransfers(save, "room");
            var survey = new AcademyGateSurvey(host, ledger);
            assertEquals(stock.getId(), survey.cards("A", a.fleet).get(0).target());
            var before = survey.cards("B", b.fleet).get(0);
            if (decision == AcademyGateParleys.Decision.HEG_COMMISSION) {
                b.personal.set(MemFlags.FCM_FACTION, Factions.HEGEMONY);
                survey.choose("A", a.fleet, survey.cards("A", a.fleet).get(0), decision.id);
                var invalid = ledger.pending("A").get(0);
                assertEquals("REFUSED", a.apply("A", invalid));
                ledger.acknowledge("A", invalid.id(), "REFUSED");
                survey.advance();
                assertTrue(site.flags.getBoolean(nativeGateFlag));
                a.personal.set(MemFlags.FCM_FACTION, Factions.HEGEMONY);
            }
            var card = survey.cards("A", a.fleet).get(0);
            assertTrue(survey.choose("A", a.fleet, card, decision.id).contains("已登记"));
            assertTrue(survey.choose("B", b.fleet, before, decision.id).contains("变化"));
            ledger = new CareerTransfers(save, "room");
            survey = new AcademyGateSurvey(host, ledger);
            var payment = ledger.pending("A").get(0);
            if (decision == AcademyGateParleys.Decision.PIRATE_CREDITS) {
                var assets = new CareerAssetCheckpointTest.Assets("A", 20000);
                assertEquals(-14000, payment.quantity());
                settleCredit(ledger, assets, payment);
                assertEquals(6000, assets.cargo.getCredits().get());
            } else {
                assertEquals("REFUSED", b.apply("B", payment));
                assertEquals("APPLIED", a.apply("A", payment));
                assertEquals("APPLIED", a.apply("A", payment));
                ledger.acknowledge("A", payment.id(), "APPLIED");
                assertEquals(decision == AcademyGateParleys.Decision.HEG_COMMISSION ? 3 : 2, a.story);
            }
            survey.advance();
            assertFalse(site.flags.getBoolean(nativeGateFlag));
            assertTrue(Misc.isFleetReturningToDespawn(stock));
            assertFalse(GateEntityPlugin.isScanned(site.gate));
            assertEquals(PersonalStoryStanding.KIND, ledger.pending("A").get(0).kind());
            assertTrue(ledger.pending("B").isEmpty());
            assertEquals(3, b.story);
            assertTrue(survey.choose("B", b.fleet, survey.cards("B", b.fleet).get(0), "SCAN").contains("1／6"));
            if (hegemony) {
                assertTrue(site.flags.getBoolean("$GAATGhegSendScan"));
                assertTrue(site.fleetMemory.getBoolean("$youDidTheScan"));
                survey = new AcademyGateSurvey(host, new CareerTransfers(save, "room"));
                var send = survey.cards("A", a.fleet).get(0);
                assertTrue(survey.cards("B", b.fleet).isEmpty());
                assertTrue(survey.choose("B", b.fleet, send, AcademyGateParleys.SEND).contains("变化"));
                assertTrue(survey.choose("A", a.fleet, send, AcademyGateParleys.SEND).contains("发给原霸主"));
                assertTrue(survey.choose("A", a.fleet, send, AcademyGateParleys.SEND).contains("变化"));
                assertFalse(site.flags.getBoolean("$GAATGhegSendScan"));
                assertTrue(site.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS));
            } else {
                assertFalse(site.fleetMemory.getBoolean(nativeFleetFlag));
                assertEquals(decision == AcademyGateParleys.Decision.PIRATE_STORY,
                        site.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
            }
            assertEquals(1, GateEntityPlugin.getNumGatesScanned());
        } finally {
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
            Global.setFactory(originalFactory);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sameTriTachyonSurveyUsesTheNativePriceAndOnlyOneBuyersWallet(boolean withdrew) throws Exception {
        var originalSector = Global.getSector();
        var originalSettings = Global.getSettings();
        var originalFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var save = new HashMap<String, Object>();
            var global = CareerEngineFixture.sector(save, new java.util.ArrayList<>()).getMemoryWithoutUpdate();
            var site = new Site("surveyed-gate");
            var sites = Map.of(site.gate.getId(), site);
            var economy = proxy(EconomyAPI.class, (method, args) -> null);
            var host = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> sites.get(args[0]).gate;
                case "getStarSystem" -> site.system;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(host);
            var mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.DO_SCANS);
            global.set("$gaATG_ref", mission);
            global.set(GateEntityPlugin.CAN_SCAN_GATES, true);
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.TRITACHYON : null);
            var commander = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-tt-scanner";
                case "getFaction" -> faction;
                case "getName" -> new FullName("Survey", "Commander", FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                default -> null;
            });
            var assignments = new java.util.ArrayList<FleetAssignment>();
            var stock = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "tt-original-fleet";
                case "getFaction" -> faction;
                case "getCommander" -> commander;
                case "getLocation" -> site.position;
                case "getContainingLocation", "getStarSystem" -> site.system;
                case "getMemoryWithoutUpdate" -> site.fleetMemory;
                case "isAlive" -> true;
                case "addAssignment" -> { assignments.add((FleetAssignment) args[0]); yield null; }
                case "clearAssignments" -> { assignments.clear(); yield null; }
                default -> null;
            });
            site.flags.set("$GAATGttScanGate", true);
            site.fleetMemory.set("$gaATG_ttScanFleet", true);
            site.fleetMemory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, site.gate.getId());
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "encounterGateTT", site.gate);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "encounterTTFleet", stock);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "ttScanCost", 25000);
            var a = new Pilot(host, sites, false);
            var b = new Pilot(host, sites, false);
            a.site = site;
            b.site = site;
            var buyingAssets = new CareerAssetCheckpointTest.Assets("A", 100000);
            var rivalAssets = new CareerAssetCheckpointTest.Assets("B", 100000);
            var ledger = new CareerTransfers(save, "room");
            var survey = new AcademyGateSurvey(host, ledger);
            var offerA = survey.cards("A", a.fleet).get(0);
            var offerB = survey.cards("B", b.fleet).get(0);
            assertEquals(stock.getId(), offerA.target());
            assertEquals("25000 信用点", offerA.detail());
            assertEquals(AcademyGateMarketScan.BUY, offerA.choices().get(0).id());
            assertTrue(AcademyGateSurvey.blocksReplicatedScan(host, site.gate));
            assertTrue(survey.choose("B", b.fleet, offerA, AcademyGateMarketScan.BUY).contains("变化"));
            assertTrue(survey.choose("A", a.fleet, offerA, AcademyGateMarketScan.BUY).contains("保留"));
            assertTrue(survey.choose("B", b.fleet, offerB, AcademyGateMarketScan.BUY).contains("变化"));
            assertTrue(ledger.pending("B").isEmpty());

            ledger = new CareerTransfers(save, "room");
            survey = new AcademyGateSurvey(host, ledger);
            var debit = ledger.pending("A").get(0);
            assertEquals(-25000, debit.quantity());
            settleCredit(ledger, buyingAssets, debit);
            if (withdrew) site.flags.unset("$GAATGttScanGate");
            survey.advance();
            if (withdrew) {
                assertFalse(GateEntityPlugin.isScanned(site.gate));
                assertTrue(assignments.isEmpty());
                var refund = ledger.pending("A").get(0);
                assertEquals(25000, refund.quantity());
                settleCredit(ledger, buyingAssets, refund);
                survey.advance();
                assertEquals(100000, buyingAssets.cargo.getCredits().get());
                assertTrue(ledger.pending("A").isEmpty());
            } else {
                assertTrue(GateEntityPlugin.isScanned(site.gate));
                assertEquals(1, GateEntityPlugin.getNumGatesScanned());
                assertFalse(site.flags.getBoolean("$GAATGttScanGate"));
                assertFalse(site.fleetMemory.getBoolean("$gaATG_ttScanFleet"));
                assertTrue(site.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS));
                assertTrue(Misc.isFleetReturningToDespawn(stock));
                assertTrue(assignments.contains(FleetAssignment.GO_TO_LOCATION_AND_DESPAWN));
                assertEquals(75000, buyingAssets.cargo.getCredits().get());
                assertEquals(PersonalStoryStanding.KIND, ledger.pending("A").get(0).kind());
                assertTrue(survey.choose("A", a.fleet, offerA, AcademyGateMarketScan.BUY).contains("变化"));
                survey.advance();
                assertEquals(1, GateEntityPlugin.getNumGatesScanned());
            }
            assertEquals(100000, rivalAssets.cargo.getCredits().get());
            assertTrue(ledger.pending("B").isEmpty());
        } finally {
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
            Global.setFactory(originalFactory);
        }
    }

    private static void settleCredit(CareerTransfers ledger, CareerAssetCheckpointTest.Assets seat, CareerTransfers.Effect effect) {
        var authority = (String) ledger.transport(effect).get("assetAuthority");
        assertEquals("APPLIED", seat.transfers.applyHosted(seat.owner, effect, authority, seat.fleet));
        var proof = CareerAssetCheckpoint.portableLedger(seat.sector, seat.owner);
        assertEquals(0, ledger.acceptCheckpoint("other", proof));
        assertEquals(1, ledger.acceptCheckpoint(seat.owner, proof));
        assertEquals(0, ledger.acceptCheckpoint(seat.owner, proof));
    }

    @ParameterizedTest
    @CsvSource({
            "JAMMER,$GAATGscanJammer,gaATG_scanJammerDestroy2",
            "JAMMER,$GAATGscanJammer,gaATG_scanJammerRecover3",
            "ALARM,$GAATGscanAlarm,coopGateSurveyAlarm"
    })
    void guestClearsOnlyTheOriginalNearbyRandomEncounterThenScansExactlyOnce(
            GAAtTheGates.ScanEncounterVariation original, String flag, String action) throws Exception {
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var save = new HashMap<String, Object>();
            var world = CareerEngineFixture.sector(save, new java.util.ArrayList<>());
            var global = world.getMemoryWithoutUpdate();
            var source = new Site("native-encounter");
            var distant = new Site("other-system");
            var sites = Map.of(source.gate.getId(), source, distant.gate.getId(), distant);
            var economy = proxy(EconomyAPI.class, (method, args) -> "getMarkets".equals(method) ? List.of() : null);
            var host = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> sites.get(args[0]).gate;
                case "getStarSystem" -> source.system.getId().equals(args[0]) ? source.system : distant.system;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(host);
            var mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            mission.setGenRandom(new Random(0));
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.DO_SCANS);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "scanEncounterVariations",
                    new java.util.ArrayList<>(List.of(original)));
            global.set("$gaATG_ref", mission);
            global.set(GateEntityPlugin.CAN_SCAN_GATES, true);
            var a = new Pilot(host, sites, false);
            var b = new Pilot(host, sites, false);
            a.site = source;
            b.site = distant;
            CoopGuestMirrorHandle.publish("A", a.fleet);
            var transfers = new CareerTransfers(save, "room");
            var survey = new AcademyGateSurvey(host, transfers);
            survey.advance();
            assertTrue(source.system.getMemoryWithoutUpdate().getBoolean(GAAtTheGates.CHECKED_FOR_ENCOUNTER));
            assertTrue(source.flags.getBoolean(flag), "the native system arrival creates the obstruction");
            assertFalse(distant.flags.getBoolean(flag));
            var blocked = survey.cards("A", a.fleet).get(0);
            assertTrue(AcademyGateSurvey.blocksReplicatedScan(host, source.gate));
            assertTrue(blocked.choices().stream().anyMatch(option -> action.equals(option.id())));
            assertTrue(survey.choose("A", a.fleet, blocked, "SCAN").contains("变化"));
            assertTrue(survey.choose("B", b.fleet, blocked, action).contains("变化"));

            survey = new AcademyGateSurvey(host, new CareerTransfers(save, "room"));
            assertEquals(blocked, survey.cards("A", a.fleet).get(0));
            assertTrue(survey.choose("A", a.fleet, blocked, action).contains("扫描"));
            assertFalse(source.flags.getBoolean(flag));
            assertFalse(AcademyGateSurvey.blocksReplicatedScan(host, source.gate));
            assertEquals(0, GateEntityPlugin.getNumGatesScanned());
            assertTrue(transfers.pending("A").isEmpty());
            assertTrue(survey.choose("A", a.fleet, blocked, action).contains("变化"));
            var clear = survey.cards("A", a.fleet).get(0);
            assertTrue(survey.choose("A", a.fleet, clear, "SCAN").contains("1／6"));
            assertTrue(survey.choose("A", a.fleet, clear, "SCAN").contains("变化"));
            assertTrue(GateEntityPlugin.isScanned(source.gate));
            assertFalse(GateEntityPlugin.isScanned(distant.gate));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void twoGuestsScanSixDifferentGatesAndTheOriginalLuddicFleetReturns(boolean faithful) throws Exception {
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            var save = new HashMap<String, Object>();
            var world = CareerEngineFixture.sector(save, new java.util.ArrayList<>());
            var global = world.getMemoryWithoutUpdate();
            Map<String, Site> gates = new java.util.LinkedHashMap<>();
            for (int i = 1; i <= 6; i++) {
                var site = new Site("test-gate-" + i);
                gates.put(site.gate.getId(), site);
            }
            var host = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> gates.get(args[0]).gate;
                default -> null;
            });
            Global.setSector(host);
            var mission = new GAAtTheGates();
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.DO_SCANS);
            mission.connectWithGlobalFlag(GAAtTheGates.Stage.DO_SCANS, GAAtTheGates.Stage.RETURN_WITH_DEAL_AND_SCANS,
                    "$gaATG_scannedSixGates");
            global.set("$gaATG_ref", mission);
            global.set(GateEntityPlugin.CAN_SCAN_GATES, true);
            var a = new Pilot(host, gates, faithful);
            var b = new Pilot(host, gates, false);
            var transfers = new CareerTransfers(save, "room");
            var survey = new AcademyGateSurvey(host, transfers);
            var first = gates.get("test-gate-1");
            var second = gates.get("test-gate-2");
            var vigil = gates.get("test-gate-3");
            var fleet = vigil.fleet("original-vigil", vigil.fleetMemory);
            vigil.flags.set("$GAATGluddicScanGate", true);
            vigil.fleetMemory.set("$gaATG_luddicScanFleet", true);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "encounterGateLuddic", vigil.gate);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "encounterLuddicFleet", fleet);

            a.site = first;
            b.site = second;
            var firstPrompt = survey.cards("A", a.fleet).get(0);
            var secondPrompt = survey.cards("B", b.fleet).get(0);
            assertTrue(survey.choose("B", b.fleet, firstPrompt, "SCAN").contains("变化"));
            assertTrue(survey.choose("A", a.fleet, firstPrompt, "SCAN").contains("1／6"));
            assertTrue(survey.choose("B", b.fleet, secondPrompt, "SCAN").contains("2／6"));
            assertTrue(survey.choose("A", a.fleet, firstPrompt, "SCAN").contains("变化"));
            assertEquals(2, GateEntityPlugin.getNumGatesScanned());

            a.site = vigil;
            b.site = vigil;
            var vigilPrompt = survey.cards("A", a.fleet).get(0);
            assertTrue(AcademyGateSurvey.blocksReplicatedScan(host, vigil.gate));
            assertTrue(survey.choose("A", a.fleet, vigilPrompt, "SCAN").contains("变化"));
            assertTrue(survey.choose("A", a.fleet, vigilPrompt, "DONATE.original-vigil").contains("补给"));
            assertTrue(survey.choose("B", b.fleet, vigilPrompt, "DONATE.wrong-vigil").contains("变化"));
            var order = transfers.pending("A").get(0);
            assertEquals("REFUSED", a.apply("B", order));
            assertEquals("APPLIED", a.apply("A", order));
            assertEquals("APPLIED", a.apply("A", order));
            assertEquals(40f, a.supplies);
            assertEquals(faithful ? 3 : 2, a.story);
            assertEquals(.05f, a.rep);
            assertEquals(90f, b.supplies);
            assertEquals(0f, b.rep);
            transfers = new CareerTransfers(save, "room");
            survey = new AcademyGateSurvey(host, transfers);
            transfers.acknowledge("A", order.id(), "APPLIED");
            survey.advance();
            assertFalse(AcademyGateSurvey.blocksReplicatedScan(host, vigil.gate));
            assertTrue(vigil.flags.getBoolean("$GAATGluddicPostScan"));
            assertTrue(vigil.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY));
            assertTrue(vigil.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS));
            assertTrue(survey.choose("B", b.fleet, survey.cards("B", b.fleet).get(0), "SCAN").contains("3／6"));
            assertTrue(vigil.fleetMemory.getBoolean("$resumedVigil"));
            assertFalse(vigil.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY));
            assertFalse(vigil.fleetMemory.getBoolean(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS));
            assertFalse(vigil.flags.getBoolean("$GAATGluddicPostScan"));
            AcademyGateSurvey.afterSharedScan(host, vigil.gate);
            assertEquals(3, GateEntityPlugin.getNumGatesScanned());

            for (int i = 4; i <= 6; i++) {
                String actor = i == 5 ? "B" : "A";
                var pilot = i == 5 ? b : a;
                pilot.site = gates.get("test-gate-" + i);
                var card = survey.cards(actor, pilot.fleet).get(0);
                assertTrue(survey.choose(actor, pilot.fleet, card, "SCAN").contains(i + "／6"));
            }
            survey = new AcademyGateSurvey(host, new CareerTransfers(save, "room"));
            survey.advance();
            assertEquals(6, GateEntityPlugin.getNumGatesScanned());
            assertEquals(6, GateEntityPlugin.getGateData().scanned.size());
            assertEquals(GAAtTheGates.Stage.RETURN_WITH_DEAL_AND_SCANS, mission.getCurrentStage());
            assertTrue(survey.cards("A", a.fleet).isEmpty());
        } finally {
            Global.setSector(previous);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    private static final class Site {
        final StarSystemAPI system;
        final SectorEntityToken gate;
        final Vector2f position = new Vector2f();
        final MemoryAPI flags = memory(new HashMap<>());
        final MemoryAPI fleetMemory = memory(new HashMap<>());
        final MemoryAPI systemMemory = memory(new HashMap<>());
        final List<CampaignFleetAPI> nearby = new java.util.ArrayList<>();

        Site(String id) {
            var elements = new java.util.ArrayList<SectorEntityToken>();
            system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getId" -> id + "-system";
                case "getCustomEntitiesWithTag" -> elements;
                case "getMemoryWithoutUpdate" -> systemMemory;
                case "getFleets" -> nearby;
                default -> null;
            });
            var plugin = new GateEntityPlugin() { @Override public void advance(float amount) { } };
            gate = proxy(com.fs.starfarer.api.campaign.CustomCampaignEntityAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getCustomPlugin" -> plugin;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getMemoryWithoutUpdate" -> flags;
                case "getLocation" -> position;
                case "isAlive" -> true;
                default -> null;
            });
            elements.add(gate);
        }

        CampaignFleetAPI fleet(String id, MemoryAPI mem) {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getMemoryWithoutUpdate" -> mem;
                case "isAlive" -> true;
                case "getLocation" -> position;
                case "getContainingLocation", "getStarSystem" -> system;
                default -> null;
            });
        }

        CampaignFleetAPI npc(String id, String factionId, String nativeFlag, Object mission) {
            var mem = memory(new HashMap<>());
            mem.set(nativeFlag, true);
            mem.set("$gaATG_ref", mission);
            mem.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, gate.getId());
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? factionId : null);
            var npc = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getFaction" -> faction;
                case "getMemoryWithoutUpdate" -> mem;
                case "isAlive" -> true;
                case "getLocation" -> position;
                case "getContainingLocation", "getStarSystem" -> system;
                default -> null;
            });
            nearby.add(npc);
            return npc;
        }
    }

    private static final class Pilot {
        final SectorAPI host, sector;
        final CampaignFleetAPI fleet;
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI personal = memory(new HashMap<>());
        Site site;
        float supplies = 90f;
        int story = 3;
        float rep;

        Pilot(SectorAPI host, Map<String, Site> gates, boolean faithful) {
            this.host = host;
            if (faithful) personal.set("$luddicAttitudeFaithful", 5);
            var character = proxy(CharacterDataAPI.class, (method, args) -> method.startsWith("getMemory") ? personal : null);
            var stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
                case "getStoryPoints" -> story;
                case "spendStoryPoints" -> { story -= (int) args[0]; yield null; }
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                case "getSupplies", "getCommodityQuantity" -> supplies;
                case "removeCommodity" -> { supplies -= ((Number) args[1]).floatValue(); yield null; }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getFleetData" -> proxy(FleetDataAPI.class, (name, values) -> null);
                case "isAlive" -> true;
                case "getLocation" -> site.position;
                case "getContainingLocation", "getStarSystem" -> site.system;
                default -> null;
            });
            var faction = proxy(FactionAPI.class, (method, args) -> "getRelationship".equals(method) ? rep : null);
            var luddic = proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? Factions.LUDDIC_CHURCH : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getEntityById" -> gates.get(args[0]).gate;
                case "getCharacterData" -> character;
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> fleet;
                case "getPlayerFaction" -> faction;
                case "getFaction" -> luddic;
                case "adjustPlayerReputation" -> {
                    var impact = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                    rep += impact.delta;
                    yield new ReputationAdjustmentResult(impact.delta);
                }
                default -> null;
            });
        }

        String apply(String actor, CareerTransfers.Effect effect) {
            Global.setSector(sector);
            try { return new CareerTransfers(save, "room").apply(actor, effect, fleet); }
            finally { Global.setSector(host); }
        }
    }
}

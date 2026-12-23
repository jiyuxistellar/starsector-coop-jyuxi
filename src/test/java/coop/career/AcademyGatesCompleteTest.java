package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.impl.items.JanusDevicePlugin;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates.Stage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.CreateFleetAction;
import com.fs.starfarer.api.campaign.SpecialItemSpecAPI;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyGatesCompleteTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theAcceptedStockChapterRunsThroughToOneInstalledJanus(boolean raid) throws Exception {
        var previousSector = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        var previousSound = Global.getSoundPlayer();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            f.enableNativeChapterStarts();
            f.sites.system("askonia", new Vector2f(), Set.of());
            for (String gate : List.of("magec-stock-gate", "galatia-stock-gate")) {
                f.sites.entityPlugins.put(gate, silentGate());
            }
            f.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "chapter");
            var people = f.sector.getImportantPeople();
            var station = f.sector.getEntityById(AcademyMainStory.STATION);
            var daud = people.getPerson(People.DAUD);
            for (var person : List.of(people.getPerson(People.BAIRD), people.getPerson(People.COUREUSE),
                    people.getPerson(People.HORUS_YARIBAY), daud)) {
                f.sites.postholders.put(person.getMarket().getId(), List.of(person));
            }
            f.global.set("$gaKA_missionCompleted", true);
            f.global.set("$gaFC_missionCompleted", true);
            f.global.set("$gaPZ_missionCompleted", true);
            f.global.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
            f.position("A", station, station.getMarket().getId());
            var authority = f.authority(f.transfers);
            f.perform(authority, "A", f.choice(authority, "A", "GATES"), "GATES", "已接取");
            var mission = assertInstanceOf(GAAtTheGates.class, f.global.get("$gaATG_ref"));
            assertEquals(GAAtTheGates.class, mission.getClass());
            assertEquals(Stage.TALK_TO_COUREUSE, mission.getCurrentStage());
            // This fixture runs the stock mission stages. The offline campaign has no tactical fleet factory.
            mission.getTriggers().removeIf(trigger -> trigger.getActions().stream().anyMatch(CreateFleetAction.class::isInstance));

            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            visit(f, authority, id, people.getPerson(People.COUREUSE).getMarket().getPrimaryEntity(), "SCANNER");
            visit(f, authority, id, people.getPerson(People.HORUS_YARIBAY).getMarket().getPrimaryEntity(), "YARIBAY");
            var diplomatic = new AcademyDaudAudienceTest.Seat(f.sector, daud.getMarket(), false, .2f);
            AcademyDaudAudienceTest.accept(f.transfers, diplomatic, "A", AcademyGateJourney.CREDENTIALS);
            visit(f, authority, id, daud.getMarket().getPrimaryEntity(), "REQUEST_DAUD");
            AcademyDaudAudienceTest.accept(f.transfers, diplomatic, "A", AcademyDaudAudience.KIND);
            authority.scan();
            assertEquals(Stage.MEET_DAUD, mission.getCurrentStage());
            visit(f, authority, id, daud.getMarket().getPrimaryEntity(), "MEET_DAUD");
            AcademyDaudAudienceTest.accept(f.transfers, diplomatic, "A", AcademyDaudAudience.KIND);
            authority = f.authority(new CareerTransfers(f.save, "room"));
            authority.scan();
            assertEquals(Stage.DO_SCANS, mission.getCurrentStage());

            var candidates = new ArrayList<SectorEntityToken>();
            for (int i = 0; i < 6; i++) {
                var system = f.sites.system("empty-survey-" + i, new Vector2f(90_000 + i * 1000, 0), Set.of());
                system.getMemoryWithoutUpdate().set(GAAtTheGates.CHECKED_FOR_ENCOUNTER, true);
                var gate = system.addCustomEntity(null, "Ordinary survey gate", "gate", Factions.NEUTRAL);
                gate.addTag(Tags.GATE);
                f.sites.entityPlugins.put(gate.getId(), silentGate());
                candidates.add(gate);
                String actor = i % 2 == 0 ? "A" : "B";
                f.position(actor, gate, "");
                authority.scan();
                f.perform(authority, actor, f.card(authority, actor, AcademyGateSurvey.CARD + gate.getId()), "SCAN", "扫描完成");
                assertEquals(i + 1, f.global.getInt(GateEntityPlugin.NUM_GATES_SCANNED));
            }
            assertEquals(Stage.RETURN_WITH_DEAL_AND_SCANS, mission.getCurrentStage());
            visit(f, authority, id, station, "PROTOTYPE");
            var prototypeGate = candidates.get(0);
            f.position("A", prototypeGate, "");
            authority.scan();
            choose(f, authority, id, "ACADEMY_GATE.TEST." + CareerBoard.hash(prototypeGate.getId()), "已登记");
            assertTrue(prototypeGate.getMemoryWithoutUpdate().getBoolean("$gateExploded"));
            visit(f, authority, id, station, "REPORT_EXPERIMENT");
            visit(f, authority, id, people.getPerson(People.COUREUSE).getMarket().getPrimaryEntity(), "KANTA_TOKEN");
            var den = f.sites.port("kantas_den").getPrimaryEntity();
            var epiphany = f.sites.port("epiphany").getPrimaryEntity();
            f.position("A", den, "kantas_den");
            authority.scan();
            choose(f, authority, id, AcademyKantaJourney.PREFIX + "PACT", "已登记");
            settle(f, f.transfers.pending("A"), PersonalStoryStanding.KIND);
            f.position("A", epiphany, "epiphany");
            authority.scan();
            if (raid) {
                choose(f, authority, id, AcademyGateRaids.AT_EPIPHANY, "已授权");
                settle(f, f.transfers.pending("A"), AcademyContactRaid.KIND);
                authority.scan();
            } else {
                choose(f, authority, id, AcademyKantaJourney.PREFIX + "ARRANGE", "已登记");
                authority.scan();
                choose(f, authority, id, AcademyKantaJourney.PREFIX + "MEET", "已登记");
            }
            assertEquals(Stage.RETURN_TO_KANTA, mission.getCurrentStage());
            f.position("A", den, "kantas_den");
            authority.scan();
            if (raid) {
                choose(f, authority, id, AcademyGateRaids.AT_KANTA, "已授权");
                settle(f, f.transfers.pending("A"), AcademyContactRaid.KIND);
                authority.scan();
                choose(f, authority, id, AcademyGateRaids.RELEASE_LOKE, "已带扎尔");
            } else {
                choose(f, authority, id, AcademyKantaJourney.PREFIX + "DEPART", "已登记");
            }
            assertEquals(Stage.GO_TO_MAGEC_GATE, mission.getCurrentStage());
            assertEquals(raid, f.global.getBoolean("$gaATG_gotLokeViaRaid"));
            assertEquals(raid, f.global.getBoolean("$gaATG_gotZalViaRaid"));
            settle(f, f.transfers.pending("A"), PersonalStoryStanding.KIND);
            var magec = f.sites.entity("magec-stock-gate");
            var galatia = f.sites.entity("galatia-stock-gate");
            f.position("A", magec, "");
            var passage = new AcademyMagecPassage(f.sector, "H", "chapter");
            var route = passage.offer("A", CoopGuestMirrorHandle.current("A"));
            assertNotNull(route);
            assertFalse(GateEntityPlugin.isScanned(magec));
            assertTrue(passage.acceptScan("A", route, CoopGuestMirrorHandle.current("A")));
            assertEquals(7, f.global.getInt(GateEntityPlugin.NUM_GATES_SCANNED));
            f.position("A", galatia, "");
            assertTrue(new AcademyMagecPassage(f.sector, "H", "chapter").acceptArrival("A", route, CoopGuestMirrorHandle.current("A")));
            assertEquals(Stage.ZAL_TO_GALATIA, mission.getCurrentStage());

            f.position("A", station, station.getMarket().getId());
            authority = f.authority(new CareerTransfers(f.save, "room"));
            authority.scan();
            assertTrue(authority.cards("A").stream().anyMatch(card -> id.equals(card.id())));
            var journal = new CareerEntitlements(f.save, f.transfers, new NativeJanusConclusion(f.sector));
            var conclusion = journal.cards("A").stream().filter(card -> card.choices().stream()
                    .anyMatch(choice -> NativeJanusConclusion.CONCLUDE.equals(choice.id()))).findFirst().orElseThrow();
            assertEquals("该剧情选项已失效", journal.execute("B", conclusion, NativeJanusConclusion.CONCLUDE));
            if (raid) {
                mission.beginStageTrigger(Stage.COMPLETED);
                mission.triggerCustomAction(context -> { throw new IllegalStateException("stop after the stock completion trigger"); });
                mission.endTrigger();
                assertThrows(IllegalStateException.class, () -> journal.execute("A", conclusion, NativeJanusConclusion.CONCLUDE));
                assertTrue(NativeJanusConclusion.awaitingOutcome(journal, id));
                new CareerEntitlements(f.save, new CareerTransfers(f.save, "room"), new NativeJanusConclusion(f.sector)).advance();
            } else assertEquals("剧情已推进", journal.execute("A", conclusion, NativeJanusConclusion.CONCLUDE));
            assertEquals(Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaATG_missionCompleted"));
            assertNull(f.global.get("$gaATG_ref"));
            assertFalse(f.global.getBoolean("$gaATG_completed"));
            assertFalse(NativeJanusConclusion.awaitingOutcome(journal, id));
            for (var reward : journal.cards("A")) if (reward.choices().stream().anyMatch(choice -> "CLAIM".equals(choice.id()))) {
                assertEquals("已确认领取，正在核对到账", journal.execute("A", reward, "CLAIM"));
            }
            installAndConfirm(f, journal);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
            Global.setSoundPlayer(previousSound);
        }
    }

    private static GateEntityPlugin silentGate() {
        return new GateEntityPlugin() { @Override public void advance(float amount) { } };
    }

    private static void visit(AcademyMainStoryTest.Fixture f, NativeCareerMissions authority, String id,
                              SectorEntityToken target, String visit) {
        f.position("A", target, target.getMarket().getId());
        authority.scan();
        choose(f, authority, id, AcademyGateJourney.PREFIX + visit, "已登记");
    }

    private static void choose(AcademyMainStoryTest.Fixture f, NativeCareerMissions authority, String id, String action, String reply) {
        f.perform(authority, "A", f.card(authority, "A", id), action, reply);
    }

    private static void settle(AcademyMainStoryTest.Fixture f, List<CareerTransfers.Effect> effects, String kind) {
        assertFalse(effects.isEmpty());
        for (var effect : effects) {
            assertEquals(kind, effect.kind());
            f.transfers.acknowledge("A", effect.id(), "APPLIED");
        }
    }

    private static void installAndConfirm(AcademyMainStoryTest.Fixture f, CareerEntitlements journal) {
        var pilot = new CareerEntitlementsTest.Fixture(false);
        pilot.data.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "chapter");
        Global.setSector(pilot.sector);
        assertEquals(2, f.transfers.pending("A").size());
        for (var reward : f.transfers.pending("A")) {
            assertEquals("APPLIED", pilot.transfers.apply("A", reward, pilot.fleet));
            assertEquals("APPLIED", pilot.transfers.apply("A", reward, pilot.fleet));
            f.transfers.acknowledge("A", reward.id(), "APPLIED");
        }
        assertEquals(1, pilot.storyPoints);
        assertEquals(1, pilot.janusCount);
        journal.advance();
        var localAccess = new JanusGateAccess(pilot.sector);
        var roomAccess = new JanusGateAccess(f.sector);
        var before = new LinkedHashMap<String, Object>();
        roomAccess.snapshot("A", Map.of(), before, journal, true);
        localAccess.receive("A", CoopJson.parseObject(CoopNexCommandLedger.json(before)));
        var feedback = new LinkedHashMap<String, Object>();
        localAccess.writeGuest("A", pilot.transfers, feedback);
        assertFalse(feedback.containsKey("janusInstallation"));

        var device = new JanusDevicePlugin() {
            @Override public SpecialItemSpecAPI getSpec() { return proxy(SpecialItemSpecAPI.class,
                    (method, args) -> method.equals("getSoundId") ? "integration" : null); }
            @Override public String getName() { return "Janus"; }
        };
        Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (name, args) -> null));
        device.performRightClickAction();
        assertTrue(device.shouldRemoveOnRightClickAction());
        pilot.cargo.removeItems(CargoAPI.CargoItemType.SPECIAL, new SpecialItemData(Items.JANUS, null), 1);
        assertEquals(0, pilot.janusCount);
        localAccess.writeGuest("A", pilot.transfers, feedback);
        assertNotNull(feedback.get("janusInstallation"));
        Global.setSector(f.sector);
        var applied = new LinkedHashMap<String, Object>();
        roomAccess.snapshot("A", CoopJson.parseObject(CoopNexCommandLedger.json(feedback)), applied, journal, true);
        assertEquals("true", applied.get("janusIntegrated"));
        assertTrue(f.global.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));

        var teammate = new CareerEntitlementsTest.Fixture(false);
        teammate.data.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "chapter");
        var snapshot = new LinkedHashMap<String, Object>();
        new JanusGateAccess(f.sector).snapshot("B", Map.of(), snapshot, journal, true);
        Global.setSector(teammate.sector);
        new JanusGateAccess(teammate.sector).receive("B", CoopJson.parseObject(CoopNexCommandLedger.json(snapshot)));
        assertTrue(teammate.memoryApi.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));
        assertEquals(0, teammate.janusCount);
        assertEquals(0, teammate.storyPoints);
    }
}

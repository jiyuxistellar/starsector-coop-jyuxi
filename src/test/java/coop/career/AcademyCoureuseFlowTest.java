package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopCoureuseHeldElsewhere;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyCoureuseFlowTest {
    @ParameterizedTest
    @ValueSource(strings = {"siyavong", "switch", "zal"})
    void fikenhildTheIsirahRelayAndTheOriginalEvacuationNeedNoHostConversation(String route) throws Exception {
        boolean switchFromProbes = "switch".equals(route);
        boolean useZal = "zal".equals(route);
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            var academy = f.sector.getEntityById(AcademyMainStory.STATION);
            var port = f.sites.port("fikenhild").getPrimaryEntity();
            f.hostView = proxy(InteractionDialogAPI.class,
                    (name, args) -> "getInteractionTarget".equals(name) ? f.sites.entity("coatl") : null);
            f.position("B", port, "fikenhild");
            f.position("C", port, "fikenhild");
            String branch = switchFromProbes ? AcademyBairdFlow.PROBES : AcademyBairdFlow.FIKENHILD;
            var authority = start(f, branch);
            var mission = assertInstanceOf(GAFindingCoureuse.class, f.global.get("$gaFC_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            authority.scan();
            if (switchFromProbes) {
                assertEquals(GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS, mission.getCurrentStage());
                var occupied = proxy(SectorEntityToken.class, (name, args) -> "getActivePerson".equals(name)
                        ? f.sector.getImportantPeople().getPerson(People.BAIRD) : null);
                f.hostView = proxy(InteractionDialogAPI.class,
                        (name, args) -> "getInteractionTarget".equals(name) ? occupied : null);
                authority.scan();
                f.perform(authority, "A", f.card(authority, "A", id), "FIELD_SWITCH_FIKENHILD", "已确认");
                authority.scan();
                f.withoutChoice(authority, "A", id, "FIELD_SWITCH_PROBES");
            }
            assertEquals(GAFindingCoureuse.Stage.INVESTIGATE_FIKENHILD, mission.getCurrentStage());
            f.position("A", port, "fikenhild");
            f.withoutChoice(authority, "B", id, "COUREUSE.FINLAY");
            f.withoutChoice(authority, "C", id, "COUREUSE.FINLAY");
            f.perform(authority, "A", f.card(authority, "A", id), useZal ? "COUREUSE.CAVIN" : "COUREUSE.FINLAY", "已登记");
            authority.scan();
            f.perform(authority, "A", f.card(authority, "A", id), useZal ? "COUREUSE.ZAL" : "COUREUSE.SIYAVONG", "已登记");
            assertEquals(GAFindingCoureuse.Stage.SEARCH_ISIRAH, mission.getCurrentStage());
            assertEquals(useZal ? 0 : 1, f.global.getInt("$gaFC_isirahClues"));
            var safehouse = f.sites.port("laicaille_habitat").getPrimaryEntity();
            f.position("A", safehouse, "laicaille_habitat");
            f.withoutChoice(authority, "A", id, "COUREUSE.ARCHON");
            if (useZal) {
                assertTrue(f.global.getBoolean("$gaFC_gotAlamangForScylla"));
                assertEquals("kantas_den", f.sector.getImportantPeople().getPerson(People.ZAL).getMarket().getId());
                performAt(f, authority, id, safehouse, "laicaille_habitat", "COUREUSE.TECHNICIANS");
                performAt(f, authority, id, f.sites.entity("groombridge_habitat"), "", "COUREUSE.GROOMBRIDGE");
            }
            var relay = f.sites.entity("isirah_fixture_relay");
            relay.addTag(Tags.COMM_RELAY);
            var otherRelay = f.sites.entity("foreign_fixture_relay");
            otherRelay.addTag(Tags.COMM_RELAY);
            f.position("A", otherRelay, "");
            f.withoutChoice(authority, "A", id, "COUREUSE.ISIRAH_RELAY." + otherRelay.getId());
            f.position("A", relay, "");
            var restored = f.authority(new CareerTransfers(f.save, "room"));
            restored.scan();
            String action = "COUREUSE.ISIRAH_RELAY." + relay.getId();
            f.perform(restored, "A", f.card(restored, "A", id), action, "已登记");
            assertTrue(f.global.getBoolean("$gaFC_hackedIsirahRelay"));
            assertEquals(2, f.global.getInt("$gaFC_isirahClues"));
            restored.scan();
            f.withoutChoice(restored, "A", id, action);
            f.position("A", safehouse, "laicaille_habitat");
            f.position("B", safehouse, "laicaille_habitat");
            f.withoutChoice(restored, "B", id, "COUREUSE.ARCHON");
            f.perform(restored, "A", f.card(restored, "A", id), "COUREUSE.ARCHON", "已登记");
            restored.scan();
            assertEquals(GAFindingCoureuse.Stage.VISIT_COUREUSE, mission.getCurrentStage());
            assertSame(academy.getMarket(), f.sector.getImportantPeople().getPerson(People.COUREUSE).getMarket());
            f.withoutChoice(restored, "B", id, "COUREUSE.EMBARK");
            f.perform(restored, "A", f.card(restored, "A", id), "COUREUSE.EMBARK", "已登记");
            assertEquals(GAFindingCoureuse.Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
            var afterReconnect = f.authority(new CareerTransfers(f.save, "room"));
            afterReconnect.scan();
            f.position("A", academy, "ga_market");
            f.position("B", academy, "ga_market");
            f.withoutChoice(afterReconnect, "A", id, "RELEASE");
            f.withoutChoice(afterReconnect, "B", id, "COUREUSE.REPORT");
            assertTrue(new CoopCoureuseHeldElsewhere().execute("academy", null, List.of(), Map.of()));
            var hostSelections = new AtomicInteger();
            if (switchFromProbes) {
                f.global.set("$foundGargoyle", true);
                f.global.set("$gaKA_missionCompleted", true);
                var options = proxy(OptionPanelAPI.class, (name, args) -> "hasOption".equals(name) ? true : null);
                var foreign = proxy(InteractionDialogPlugin.class, (name, args) -> {
                    if ("optionSelected".equals(name)) hostSelections.incrementAndGet();
                    return null;
                });
                f.hostView = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                    case "getInteractionTarget" -> academy;
                    case "getOptionPanel" -> options;
                    case "getPlugin" -> foreign;
                    default -> null;
                });
                afterReconnect.scan();
                f.withoutChoice(afterReconnect, "A", id, "gaFC_return14b");
                mission.beginStageTrigger(GAFindingCoureuse.Stage.COMPLETED);
                mission.triggerCustomAction(context -> { throw new IllegalStateException("interrupted after the native settlement"); });
                mission.endTrigger();
                assertThrows(IllegalStateException.class, () -> f.perform(afterReconnect, "A", f.card(afterReconnect, "A", id), "COUREUSE.REPORT", "已登记"));
                assertTrue(f.transfers.pending("A").stream().noneMatch(effect -> effect.id().startsWith(id + ".coureuse.return")));
            } else {
                f.perform(afterReconnect, "A", f.card(afterReconnect, "A", id), "COUREUSE.REPORT", "已登记");
            }
            assertEquals(0, hostSelections.get());
            assertTrue(mission.getResult().success);
            assertEquals(GAFindingCoureuse.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaFC_missionCompleted"));
            assertTrue(f.global.getBoolean("$foundCoureuse"));
            f.visible.remove(mission);
            var recovered = f.authority(new CareerTransfers(f.save, "room"));
            recovered.scan();
            recovered.scan();
            var awards = f.transfers.pending("A").stream().filter(effect -> effect.id().startsWith(id + ".coureuse.return")).toList();
            assertEquals(3, awards.size());
            var local = new AcademyMainStoryTest.ArchiveSeat(f);
            for (var award : awards) {
                for (var other : List.of("H", "B", "C")) assertEquals("REFUSED", local.apply(other, award));
                assertEquals("APPLIED", local.apply("A", award));
                assertEquals("APPLIED", local.apply("A", award));
            }
            assertEquals(switchFromProbes ? 65_000f : 100_000f, local.credits.get());
            assertEquals(Map.of(People.BAIRD, RepRewards.HIGH, Factions.INDEPENDENT, RepRewards.MEDIUM), local.reputation);
            assertTrue(f.transfers.pending("H").isEmpty());
            assertTrue(f.transfers.pending("B").isEmpty());
            assertTrue(f.transfers.pending("C").isEmpty());
            if (switchFromProbes) assertNotNull(f.choice(recovered, "A", "ZIGGURAT"));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"THREATEN", "BRIBE", "SWITCH"})
    void theOriginalProbeRouteKeepsAUniqueRecordForEveryProbeAndTheScavengersComponent(String demand) throws Exception {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        try {
            var f = new AcademyMainStoryTest.Fixture(true);
            boolean switchFromFikenhild = "SWITCH".equals(demand);
            var authority = start(f, switchFromFikenhild ? AcademyBairdFlow.FIKENHILD : AcademyBairdFlow.PROBES);
            var mission = assertInstanceOf(GAFindingCoureuse.class, f.global.get("$gaFC_ref"));
            String id = NativeCareerMissions.savedIdentity(f.sector, mission);
            if (switchFromFikenhild) {
                authority.scan();
                f.perform(authority, "A", f.card(authority, "A", id), "FIELD_SWITCH_PROBES", "已确认");
                authority.scan();
                f.withoutChoice(authority, "A", id, "FIELD_SWITCH_FIKENHILD");
            }
            var sites = mission.getData(GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS).important.stream()
                    .filter(marker -> "$gaFC_probe".equals(marker.flag)).map(marker -> marker.entity).toList();
            assertEquals(3, sites.size());
            for (int i = 0; i < sites.size(); i++) sites.get(i).setLocation(i * 5000f, 10f);
            var empty = sites.stream().filter(site -> site.hasTag("empty")).findFirst().orElseThrow();
            var scavenger = new AcademyMainStoryTest.ArchivePatrol("original-coureuse-scavenger");
            scavenger.flags.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, "station_kapteyn");
            var spawn = mission.getTriggers().stream().filter(trigger -> CoopKallichorePatrol.uniqueAction(trigger,
                    HubMissionWithTriggers.PickLocationAtInSystemJumpPointAction.class) >= 0).findFirst().orElseThrow();
            int create = CoopKallichorePatrol.uniqueAction(spawn, HubMissionWithTriggers.CreateFleetAction.class);
            assertTrue(create >= 0);
            spawn.getActions().set(create, context -> { context.fleet = scavenger.api; context.allFleets.add(scavenger.api); });
            f.position("B", empty, "");
            f.position("C", empty, "");
            authority.scan();
            mission.checkStageChangesAndTriggers(null, null);
            assertFalse(f.global.contains("$gaFC_probeScavenger"));
            f.position("A", empty, "");
            mission.checkStageChangesAndTriggers(null, null);
            assertSame(scavenger.api, f.global.get("$gaFC_probeScavenger"));
            var fake = f.sites.entity("counterfeit-coureuse-probe");
            fake.getMemoryWithoutUpdate().set("$gaProbeGeneric", true);
            f.withoutChoice(authority, "A", id, "COUREUSE.PROBE." + fake.getId());
            for (var site : sites) {
                f.position("A", site, "");
                f.position("B", site, "");
                authority.scan();
                String read = "COUREUSE.PROBE." + site.getId();
                f.withoutChoice(authority, "B", id, read);
                var offered = f.card(authority, "A", id);
                assertEquals("可用操作已变化，请刷新", f.board(authority).apply("B", "probe-" + site.getId(), id, offered.revision(), read));
                f.perform(authority, "A", offered, read, "已登记");
                authority.scan();
                f.withoutChoice(authority, "A", id, read);
                assertEquals("可用操作已变化，请刷新", f.board(authority).apply("A", "probe-repeat-" + site.getId(), id, offered.revision(), read));
            }
            assertEquals(2, f.global.getInt("$gaFC_probesDone"));
            var local = new AcademyMainStoryTest.ArchiveSeat(f);
            f.position("A", scavenger.api, "");
            f.perform(authority, "A", f.card(authority, "A", id), "COUREUSE." + (switchFromFikenhild ? "THREATEN" : demand), "已登记");
            var restored = f.authority(new CareerTransfers(f.save, "room"));
            if ("BRIBE".equals(demand)) {
                var costs = f.transfers.pending("A").stream().filter(effect -> effect.quantity() < 0).toList();
                assertEquals(1, costs.size());
                var debit = costs.get(0);
                assertTrue(debit.quantity() <= -15_000 && debit.quantity() >= -25_000);
                local.credits.add(50_000f);
                assertEquals("APPLIED", local.apply("A", debit));
                assertEquals("APPLIED", local.apply("A", debit));
                assertEquals(50_000f + debit.quantity(), local.credits.get());
                f.transfers.acknowledge("A", debit.id(), "APPLIED");
            }
            restored.scan();
            restored.scan();
            assertTrue(f.global.getBoolean("$gaFC_scavengerDroppedProbe"));
            var containers = empty.getStarSystem().getEntitiesWithTag("gaFC_lootedProbe");
            assertEquals(1, containers.size());
            var component = containers.get(0);
            f.position("A", component, "");
            f.perform(restored, "A", f.card(restored, "A", id), "COUREUSE.PROBE." + component.getId(), "已登记");
            assertEquals(GAFindingCoureuse.Stage.SEARCH_ISIRAH, mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaFC_gotIsirahLeadFromProbes"));
            var relay = f.sites.entity("isirah_fixture_relay");
            relay.addTag(Tags.COMM_RELAY);
            performAt(f, restored, id, f.sites.entity("groombridge_habitat"), "", "COUREUSE.GROOMBRIDGE");
            performAt(f, restored, id, relay, "", "COUREUSE.ISIRAH_RELAY." + relay.getId());
            assertEquals(2, f.global.getInt("$gaFC_isirahClues"));
            var laicaille = f.sites.port("laicaille_habitat").getPrimaryEntity();
            performAt(f, restored, id, laicaille, "laicaille_habitat", "COUREUSE.ARCHON");
            performAt(f, restored, id, laicaille, "laicaille_habitat", "COUREUSE.EMBARK");
            var recovered = f.authority(new CareerTransfers(f.save, "room"));
            performAt(f, recovered, id, f.sector.getEntityById(AcademyMainStory.STATION), "ga_market", "COUREUSE.REPORT");
            assertTrue(mission.getResult().success);
            assertEquals(GAFindingCoureuse.Stage.COMPLETED, mission.getCurrentStage());
            assertEquals(1, f.transfers.pending("A").stream().filter(effect -> effect.quantity() == 100_000
                    && effect.id().startsWith(id + ".coureuse.return")).count());
            for (var other : List.of("H", "B", "C")) assertTrue(f.transfers.pending(other).isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    private static NativeCareerMissions start(AcademyMainStoryTest.Fixture f, String branch) {
        f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
        f.characterMemory.set("$metBaird", true);
        f.characterMemory.set("$metSebestyen", true);
        f.global.set("$asebSayBairdWantsToTalk", true);
        f.position("A", f.sector.getEntityById(AcademyMainStory.STATION), "ga_market");
        var authority = f.authority(f.transfers);
        authority.scan();
        f.perform(authority, "A", f.choice(authority, "A", "BAIRD"), "BAIRD", "已接取");
        authority.scan();
        f.perform(authority, "A", f.choice(authority, "A", AcademyBairdFlow.MEET), AcademyBairdFlow.MEET, "选择");
        f.perform(authority, "A", f.choice(authority, "A", branch), branch, "已登记");
        return authority;
    }

    private static void performAt(AcademyMainStoryTest.Fixture f, NativeCareerMissions authority, String id,
                                  SectorEntityToken place, String berth, String action) {
        f.position("A", place, berth);
        authority.scan();
        f.perform(authority, "A", f.card(authority, "A", id), action, "已登记");
    }
}

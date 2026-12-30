package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainPlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.academy.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.awt.Color;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyResearchBoardLifecycleTest {
    enum Offer {
        RUINS("gaData", CoopAcademyRuinsMission::new, GADataFromRuins.Stage.GO_TO_RUINS),
        WRECK("gaDA", GADerelictArtifact::new, GADerelictArtifact.Stage.GO_TO_DERELCIT),
        SCAN("gaCO", GACelestialObject::new, GACelestialObject.Stage.GO_TO_OBJECT),
        PROBE("gaProbe", GAProbePackage::new, GAProbePackage.Stage.GO_TO_PROBE),
        VIP("gaVIP", GADeliverVIP::new, GADeliverVIP.Stage.DELIVER_VIP),
        OUTPOST("gaOp", GAOutpost::new, GAOutpost.Stage.GO_TO_OUTPOST),
        BUY("gaBA", GABuyArtifact::new, GABuyArtifact.Stage.GO_TO_MARKET),
        RANSOM("gaRR", GARansomResearcher::new, GARansomResearcher.Stage.GO_TO_MARKET),
        RESCUE("gaTJ", GATransverseJump::new, GATransverseJump.Stage.GO_TO_OUTPOST);

        final String spec;
        final Supplier<BaseHubMission> make;
        final Object start;

        Offer(String spec, Supplier<BaseHubMission> make, Object start) {
            this.spec = spec;
            this.make = make;
            this.start = start;
        }
    }

    @ParameterizedTest
    @EnumSource(Offer.class)
    void acceptingEveryRegisteredResearchSpecKeepsTheOriginalObjectAndOwner(Offer offer) throws Exception {
        try (var room = new Room()) {
            var mission = room.prepare(offer);
            room.world.hub.getOfferedMissions().add(mission);
            room.accept(offer, mission);
        }
    }

    @Test
    void unopenedBoardGeneratesAnOriginalVipOfferThroughTheNativeContactHub() throws Exception {
        exerciseNativeHub(false);
    }

    @Test void kaRecentlyOpenedColdHubRebuildsOnlyTransientOffersWithoutAdvancingCooldown() throws Exception {
        exerciseNativeHub(true);
    }

    private void exerciseNativeHub(boolean cold) throws Exception {
        try (var room = new Room()) {
            var source = new PersonMissionSpec(new JSONObject().put("mission id", "gaVIP")
                    .put("person id", room.world.officer.getId()).put("plugin", GADeliverVIP.class.getName()));
            float previousInterval=BaseMissionHub.UPDATE_INTERVAL;
            float originalKanta = GADeliverVIP.PROB_KANTA;
            float originalPirates = GADeliverVIP.PROB_PIRATE_KIDNAPPER;
            float originalMercenaries = GADeliverVIP.PROB_MERC_KIDNAPPER;
            try {
                GADeliverVIP.PROB_KANTA = GADeliverVIP.PROB_PIRATE_KIDNAPPER = GADeliverVIP.PROB_MERC_KIDNAPPER = 0f;
                room.settings(List.of(source));
                if (cold) {
                    BaseMissionHub.UPDATE_INTERVAL=30f;
                    room.world.officer.getMemoryWithoutUpdate().set("$mHub_lastOpenedTimestamp", -55659902110000L);
                    NativeContactProductionLifecycleTest.field(BaseMissionHub.class, room.world.hub,"offered", null);
                    assertNull(room.world.hub.getOfferedMissions());
                    assertEquals(-55659902110000L,BaseMissionHub.getLastOpenedTimestamp(room.world.officer));
                }
                new BarEventManager();
                var authority = room.world.authority();
                var query = authority.cards("A").stream().filter(card -> card.id().equals(AcademyResearchOffers.REQUEST))
                        .findFirst().orElseThrow();
                assertEquals("委托列表已更新", authority.execute("A", query, AcademyResearchOffers.REFRESH));
                if (cold) {
                    assertEquals(-55659902110000L,BaseMissionHub.getLastOpenedTimestamp(room.world.officer));
                    var board=new AcademyResearchOffers(room.world.sector);
                    assertFalse(board.refresh(CoopGuestMirrorHandle.current("A")));
                }
                var generated = assertInstanceOf(GADeliverVIP.class, room.world.hub.getOfferedMissions().get(0));
                assertSame(room.world.colony.market(), CoopAcademyVipDelivery.destination(generated));
                assertSame(generated, room.world.memory.get(CoopAcademyVipDelivery.REFERENCE));
                room.accept(Offer.VIP, generated);
            } finally {
                BaseMissionHub.UPDATE_INTERVAL=previousInterval;
                GADeliverVIP.PROB_KANTA = originalKanta;
                GADeliverVIP.PROB_PIRATE_KIDNAPPER = originalPirates;
                GADeliverVIP.PROB_MERC_KIDNAPPER = originalMercenaries;
            }
        }
    }

    @Test
    void aHubRemovalWithoutTheExactNativeIntelCannotAssignTheOffer() throws Exception {
        try (var room = new Room()) {
            var mission = room.prepare(Offer.WRECK);
            var hub = new BaseMissionHub(room.world.officer) {
                @Override public void accept(InteractionDialogAPI dialog, Map<String, MemoryAPI> scope, String spec) {
                    mission.setCurrentStage(Offer.WRECK.start, null, null);
                    getOfferedMissions().remove(mission);
                }
            };
            BaseMissionHub.set(room.world.officer, hub);
            hub.getOfferedMissions().add(mission);
            var authority = room.world.authority();
            var choice = room.offer(authority);
            assertThrows(IllegalStateException.class, () -> authority.execute("A", choice, AcademyResearchOffers.ACCEPT));
            assertNull(NativeCareerMissions.savedIdentity(room.world.sector, mission));
            assertTrue(room.world.intel.isEmpty());
        }
    }

    @Test
    void aFailedNativeRefreshDoesNotConsumeTheContactOpeningWindow() {
        try (var room = new Room()) {
            var hub = new BaseMissionHub(room.world.officer) {
                @Override public void updateOfferedMissions(InteractionDialogAPI dialog, Map<String, MemoryAPI> scope) {
                    throw new IllegalStateException("contact generation interrupted");
                }
            };
            BaseMissionHub.set(room.world.officer, hub);
            var board = new AcademyResearchOffers(room.world.sector);
            var actor = CoopGuestMirrorHandle.current("A");
            assertEquals(Long.MIN_VALUE, BaseMissionHub.getLastOpenedTimestamp(room.world.officer));
            assertThrows(IllegalStateException.class, () -> board.refresh(actor));
            assertEquals(Long.MIN_VALUE, BaseMissionHub.getLastOpenedTimestamp(room.world.officer));
            assertEquals(AcademyResearchOffers.REQUEST, board.cards("A", actor).get(0).id());
        }
    }

    private static final class Room implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final FactoryAPI previousFactory = Global.getFactory();
        final int min;
        final int max;
        final int maxWithBonus;
        final NativeAcademyVipAcceptanceTest.World world;

        Room() {
            Global.setSettings(ApiProxies.whiteSettings());
            settings(List.of());
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createMemory")
                    ? ApiProxies.memory(new HashMap<>()) : null));
            min = BaseMissionHub.MIN_TO_SHOW;
            max = BaseMissionHub.MAX_TO_SHOW;
            maxWithBonus = BaseMissionHub.MAX_TO_SHOW_WITH_BONUS;
            BaseMissionHub.MIN_TO_SHOW = BaseMissionHub.MAX_TO_SHOW = BaseMissionHub.MAX_TO_SHOW_WITH_BONUS = 1;
            world = new NativeAcademyVipAcceptanceTest.World();
            Global.setSector(world.sector);
        }

        void settings(List<PersonMissionSpec> specs) {
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getCurrentState" -> GameState.CAMPAIGN;
                case "getColor" -> Color.WHITE;
                case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 0f;
                case "getAllMissionSpecs" -> specs;
                case "getAllBarEventSpecs" -> List.of();
                case "getInstanceOfScript" -> new GADeliverVIP();
                default -> null;
            }));
        }

        BaseHubMission prepare(Offer offer) throws Exception {
            var mission = offer.make.get();
            mission.setMissionId(offer.spec);
            mission.setPersonOverride(world.officer);
            mission.setCreditReward(20000);
            mission.setStartingStage(offer.start);
            mission.setGenRandom(new Random(45));
            mission.setCreator(proxy(HubMissionCreator.class, (name, args) -> switch (name) {
                case "getSpecId" -> offer.spec;
                case "getAcceptedTimeoutDuration" -> 30f;
                default -> null;
            }));
            assertTrue(mission.setGlobalReference("$" + offer.spec + "_ref"));
            if (offer == Offer.WRECK) {
                NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "variation", GADerelictArtifact.Variation.BASIC);
                NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "entity", world.colony.market().getPrimaryEntity());
                NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "widget", "a research instrument");
            }
            if (offer == Offer.PROBE) {
                var plugin = proxy(CampaignTerrainPlugin.class, (name, args) -> switch (name) {
                    case "getTerrainName", "getNameForTooltip" -> "nebula";
                    default -> null;
                });
                var nebula = proxy(CampaignTerrainAPI.class, (name, args) -> switch (name) {
                    case "getPlugin" -> plugin;
                    case "getLocationInHyperspace" -> world.colony.position();
                    default -> null;
                });
                NativeContactProductionLifecycleTest.field(GAProbePackage.class, mission, "variation", GAProbePackage.Variation.BASIC);
                NativeContactProductionLifecycleTest.field(GAProbePackage.class, mission, "object", nebula);
                NativeContactProductionLifecycleTest.field(GAProbePackage.class, mission, "system", world.colony.system());
            }
            if (offer == Offer.RUINS)
                NativeContactProductionLifecycleTest.field(GADataFromRuins.class, mission, "variation", GADataFromRuins.Variation.BASIC);
            if (offer == Offer.BUY || offer == Offer.RANSOM)
                NativeContactProductionLifecycleTest.field(mission.getClass(), mission, "costNormal", 10000);
            return mission;
        }

        CareerBoard.Card offer(NativeCareerMissions authority) {
            return authority.cards("A").stream().filter(card -> card.id().startsWith(AcademyResearchOffers.OFFER))
                    .findFirst().orElseThrow();
        }

        void accept(Offer offer, BaseHubMission mission) {
            var authority = world.authority();
            var card = offer(authority);
            assertFalse(authority.execute("B", card, AcademyResearchOffers.ACCEPT).contains("已接取"));
            assertEquals("原生研究委托已接取", authority.execute("A", card, AcademyResearchOffers.ACCEPT));
            assertEquals(offer.start, mission.getCurrentStage());
            assertEquals(List.of(mission), world.intel);
            assertEquals(List.of(mission), world.scripts);
            assertTrue(world.hub.getOfferedMissions().isEmpty());
            var id = NativeCareerMissions.savedIdentity(world.sector, mission);
            assertNotNull(id);
            var reloaded = world.authority();
            reloaded.scan();
            assertEquals("A", CareerBoard.table(world.save, "owners").get(id));
            assertSame(mission, world.intel.get(0));
            assertFalse(reloaded.execute("B", card, AcademyResearchOffers.ACCEPT).contains("已接取"));
        }

        @Override public void close() {
            CoopGuestMirrorHandle.clear();
            BaseMissionHub.MIN_TO_SHOW = min;
            BaseMissionHub.MAX_TO_SHOW = max;
            BaseMissionHub.MAX_TO_SHOW_WITH_BONUS = maxWithBonus;
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }
}

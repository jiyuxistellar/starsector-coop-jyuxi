package coop.career;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToBaird;
import coop.campaign.CoopStoryChainGate;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcademyBairdFlowTest {
    private FactoryAPI oldFactory;
    private final String chapter = "baird";
    private final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
    private final MemoryAPI academyMemory = ApiProxies.memory(new HashMap<>());
    private final Map<String, Object> save = new LinkedHashMap<>();
    private final Map<IntelInfoPlugin, String> assignments = new LinkedHashMap<>();
    private final LocationAPI location = proxy(LocationAPI.class, method -> null);
    private final MarketAPI academy = proxy(MarketAPI.class,
            method -> method.equals("getMemoryWithoutUpdate") ? academyMemory : null);
    private final PersonAPI baird = proxy(PersonAPI.class, method -> method.equals("getMarket") ? academy : null);
    private final ImportantPeopleAPI people = proxy(ImportantPeopleAPI.class,
            method -> method.equals("getPerson") ? baird : null);
    private final SectorEntityToken station = proxy(SectorEntityToken.class, method -> switch (method) {
        case "getMarket" -> academy;
        case "getContainingLocation" -> location;
        case "getLocation" -> new Vector2f(0, 0);
        default -> null;
    });
    private final SectorAPI sector = proxy(SectorAPI.class, method -> switch (method) {
        case "getEntityById" -> station;
        case "getImportantPeople" -> people;
        case "getMemoryWithoutUpdate" -> memory;
        case "getPersistentData" -> save;
        default -> null;
    });
    private final CampaignFleetAPI near = fleet(100);
    private final CampaignFleetAPI far = fleet(1000);
    private Intro intro;

    @BeforeEach
    void setup() {
        oldFactory = Global.getFactory();
        Global.setFactory(CareerEngineFixture.factory());
        intro = new Intro(academyMemory);
        memory.set("$gaTTB_ref", intro);
        memory.set("$bairdWantsToTalk", true);
        save.put(NativeCareerMissions.REFERENCES, Map.of(chapter, intro));
    }

    @AfterEach
    void restore() {
        Global.setFactory(oldFactory);
    }

    @Test
    void savedChoiceBelongsToThePlayerWhoMetBairdAndRequiresTheirFleetAtTheAcademy() {
        var before = flow();
        assertTrue(before.choices(chapter, intro, "A", far).isEmpty());
        assertEquals(List.of(AcademyBairdFlow.MEET), optionIds(before, "A"));
        assertFalse(AcademyBairdFlow.blocksNativeShuttle(sector));
        enter(before, "A");

        assertTrue(AcademyBairdFlow.blocksNativeShuttle(sector));
        assertEquals(GATalkToBaird.Stage.TALK_TO_BAIRD, intro.getCurrentStage());
        var restored = flow();
        assertEquals(List.of(AcademyBairdFlow.PROBES, AcademyBairdFlow.FIKENHILD), optionIds(restored, "A"));
        assertTrue(optionIds(restored, "B").isEmpty());
        assertTrue(restored.choices(chapter, intro, "A", far).isEmpty());
        assertTrue(restored.execute(chapter, intro, "B", near, AcademyBairdFlow.FIKENHILD,
                assignments::put).contains("已变化"));
    }

    @Test
    void successfulNativeHandoffSettlesOnceAndPaysThePlayerWhoChoseThePath() {
        var before = flow();
        enter(before, "A");
        // Actual native types with saved acceptance state, as seen after the first effects committed.
        var archive = new Archive();
        var coureuse = new Coureuse(memory);
        memory.set("$gaKA_ref", archive);
        memory.set("$gaFC_ref", coureuse);

        var restored = flow();
        assertTrue(restored.execute(chapter, intro, "A", near, AcademyBairdFlow.PROBES,
                assignments::put).contains("已登记"));
        assertEquals(GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS, coureuse.getCurrentStage());
        assertEquals(GATalkToBaird.Stage.COMPLETED, intro.getCurrentStage());
        assertEquals(Map.of(archive, "A", coureuse, "A"), assignments);
        assertFalse(memory.contains("$bairdWantsToTalk"));
        assertFalse(AcademyBairdFlow.blocksNativeShuttle(sector));
        restored.advance(chapter, intro, assignments::put);
        assertTrue(optionIds(restored, "B").isEmpty());
        assertTrue(restored.execute(chapter, intro, "A", near, AcademyBairdFlow.FIKENHILD,
                assignments::put).contains("已变化"));
        var effects = new CareerTransfers(save, "test");
        assertTrue(effects.pending("B").isEmpty());
        assertEquals(List.of(new CareerTransfers.Effect(chapter + ".baird.story", "A", "STORY", "", "", 1)),
                effects.pending("A"));
        assertEquals(1, intro.calls);
        assertEquals(1, coureuse.calls);
    }

    @Test
    void localGuestCopyNeverRunsTheShuttleDialogue() {
        memory.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        assertTrue(AcademyBairdFlow.blocksNativeShuttle(sector));
    }

    private List<String> optionIds(AcademyBairdFlow flow, String player) {
        return flow.choices(chapter, intro, player, near).stream().map(CareerBoard.Choice::id).toList();
    }

    private AcademyBairdFlow flow() {
        return new AcademyBairdFlow(sector, new CareerTransfers(save, "test"));
    }

    private void enter(AcademyBairdFlow flow, String player) {
        assertTrue(flow.execute(chapter, intro, player, near, AcademyBairdFlow.MEET,
                assignments::put).contains("选择"));
    }

    private CampaignFleetAPI fleet(float x) {
        return proxy(CampaignFleetAPI.class, method -> switch (method) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(x, 0);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = answer.apply(method.getName());
            return value != null ? value : ProxyDefaults.defaultValue(method.getReturnType());
        }));
    }

    private static final class Intro extends GATalkToBaird {
        private final MemoryAPI memory;
        int calls;
        Intro(MemoryAPI memory) {
            this.memory = memory;
            currentStage = Stage.TALK_TO_BAIRD;
        }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> scope) {
            if (memory.getBoolean("$gaTTB_completed")) {
                currentStage = Stage.COMPLETED;
                calls++;
            }
        }
    }

    private static final class Archive extends GAKallichore {
        Archive() { currentStage = Stage.TALK_TO_ARROYO; }
    }

    private static final class Coureuse extends GAFindingCoureuse {
        private final MemoryAPI memory;
        int calls;
        Coureuse(MemoryAPI memory) {
            this.memory = memory;
            currentStage = Stage.CHOOSE_PATH;
        }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> scope) {
            if (memory.getBoolean("$gaFC_pickedBranchProbes")) currentStage = Stage.FOLLOW_THE_EXPERIMENTS;
            else if (memory.getBoolean("$gaFC_pickedBranchFikenhild")) currentStage = Stage.INVESTIGATE_FIKENHILD;
            calls++;
        }
    }
}

package coop.time;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import com.fs.starfarer.api.impl.campaign.missions.MercsOnTheRun;
import com.fs.starfarer.api.impl.campaign.missions.SecurityCodes;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithBarEvent;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.RemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** The stock mission quotes, memory, BarCMD and debit run with a generated mission fixture. */
class CoopBarQuotedPrice117Test {
    @TempDir static Path runtime;
    private SectorAPI sector;
    private FactoryAPI factory;
    private SettingsAPI settings;

    @BeforeAll static void startRuntime() throws Exception {
        CoopBarReturnMemory297Test.nativeRoot = runtime;
        CoopBarReturnMemory297Test.nativeRuntime();
    }
    @AfterAll static void stopRuntime() throws Exception { CoopBarReturnMemory297Test.closeNativeRuntime(); }
    @BeforeEach void remember() {
        sector = Global.getSector();
        factory = Global.getFactory();
        settings = Global.getSettings();
        Global.setSettings(CoopBarDecisionMemory304Test.nativeSettings(false));
        Global.setFactory(api(FactoryAPI.class, (method, args) -> method.equals("createCargo")
                ? api(CargoAPI.class, (cargoMethod, cargoArgs) -> List.of()) : null));
    }
    @AfterEach void restore() {
        Global.setSector(sector);
        Global.setFactory(factory);
        Global.setSettings(settings);
    }

    @TestFactory Collection<DynamicTest> acceptedQuotesSettleExactlyOnceAfterWorldAdvance() {
        var cases = new ArrayList<DynamicTest>();
        for (int seats : List.of(2, 3, 4)) {
            for (int index = 0; index < seats; index++) {
                int seat = index;
                for (String id : List.of("seco", "sitm", "motr")) {
                    cases.add(DynamicTest.dynamicTest(seats + " players " + "HABC".charAt(seat) + " " + id,
                            () -> quote(seats, seat, id, true)));
                }
            }
        }
        for (String id : List.of("seco", "sitm", "motr")) {
            cases.add(DynamicTest.dynamicTest("instant control " + id, () -> quote(2, 0, id, false)));
        }
        return cases;
    }

    private static void quote(int count, int seat, String id, boolean wait) throws Exception {
        var room = new CoopBarReturnMemory297Test.Room(count);
        try (var view = new CoopBarReturnMemory297Test.View(room.players.get(seat), true, true)) {
            var market = view.target.getMarket();
            var person = api(PersonAPI.class, (method, args) -> switch (method) {
                case "getMemory", "getMemoryWithoutUpdate" -> view.local;
                case "getName" -> new FullName("Bar", "Giver", FullName.Gender.ANY);
                case "getManOrWoman", "getHisOrHer", "getHeOrShe", "getNameString" -> "Fixture";
                default -> null;
            });
            var activePerson = new AtomicReference<>(person);
            view.target = api(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> "jangala";
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> view.entity;
                case "getActivePerson" -> activePerson.get();
                case "setActivePerson" -> {
                    activePerson.set((PersonAPI) args[0]);
                    view.clearedPeople++;
                    view.trace.add("clearActivePerson");
                    yield null;
                }
                default -> null;
            });
            view.openTask();
            var accepted = new AtomicInteger();
            HubMissionWithBarEvent mission = switch (id) {
                case "seco" -> new Codes(person, accepted);
                case "sitm" -> new Blueprint(person, accepted);
                case "motr" -> new Mercenaries(person, accepted);
                default -> throw new IllegalArgumentException(id);
            };
            var wrapper = new Offer(id, mission);
            wrapper.wasShownAtMarket(market);
            PortsideBarData.getInstance().getEvents().add(wrapper);
            new BarEventManager();
            mission.updateInteractionData(view.dialog, view.map);
            CoopBarInputMemory312Test.rule(view, "$missionId = " + id);
            String key = "$" + id + "_price";
            assertEquals(0f, view.local.getExpire(key), "native mission publishes a zero-duration quote");
            if (wait) {
                view.protection.tick(view.sector);
                view.worldFrame();
                view.protection.tick(view.sector);
                view.worldFrame();
            }
            assertTrue(new BarCMD().execute("native-accept", view.dialog, Misc.tokenize("accept $missionId"), view.map));
            assertEquals(1, accepted.get(), "the open bar event reaches its native accept boundary");

            var cash = new MutableValue(1000f);
            var marines = new MutableValue(0f);
            var cargo = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCredits" -> cash;
                case "addCommodity" -> {
                    assertEquals("marines", args[0]);
                    marines.add(((Number) args[1]).floatValue());
                    yield null;
                }
                default -> null;
            });
            var fleet = api(CampaignFleetAPI.class, (method, args) -> method.equals("getCargo") ? cargo : null);
            var playerMemory = CoopBarReturnMemory297Test.memory();
            var character = api(CharacterDataAPI.class,
                    (method, args) -> method.equals("getMemoryWithoutUpdate") ? playerMemory : null);
            var wrappedSector = api(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> fleet;
                case "getCharacterData" -> character;
                default -> null;
            });
            var text = api(TextPanelAPI.class, (method, args) -> method.startsWith("add")
                    ? api(LabelAPI.class, (labelMethod, labelArgs) -> null) : null);
            var dialog = api(InteractionDialogAPI.class, (method, args) -> method.equals("getTextPanel") ? text : null);
            Global.setSector(wrappedSector);
            assertTrue(new RemoveCommodity().execute(id + "PostAccept", dialog, Misc.tokenize("credits " + key), view.map));
            if (id.equals("motr")) {
                // The renderer is outside the settlement fixture.
                assertTrue(new AddCommodity().execute("MOTRpostAccept", dialog,
                        Misc.tokenize("marines $motr_numberOfMarines false"), view.map));
            }
            assertAll(
                    () -> assertEquals(400f, cash.get(), "stock post-accept script must deduct the full quote exactly once"),
                    () -> assertEquals(id.equals("motr") ? 7f : 0f, marines.get(), "only the offered marines are added"));
            view.returnTask();
            assertNull(activePerson.get());
            view.worldFrame();
            assertFalse(view.local.contains(key), "closing this event releases the quoted price");
        }
    }

    private static final class Offer extends HubMissionBarEventWrapper {
        Offer(String id, HubMissionWithBarEvent mission) {
            super(id);
            this.mission = mission;
        }
    }

    private static final class Codes extends SecurityCodes {
        private final AtomicInteger accepts;
        Codes(PersonAPI person, AtomicInteger accepts) {
            missionId = "seco";
            isBarEvent = true;
            personOverride = person;
            price = 600;
            faction = api(FactionAPI.class, (method, args) -> switch (method) {
                case "getBaseUIColor" -> java.awt.Color.WHITE;
                case "getPersonNamePrefix" -> "Fixture";
                default -> null;
            });
            this.accepts = accepts;
        }
        @Override public void accept(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            accepts.incrementAndGet();
        }
    }

    private static final class Mercenaries extends MercsOnTheRun {
        private final AtomicInteger accepts;
        Mercenaries(PersonAPI person, AtomicInteger accepts) {
            missionId = "motr";
            isBarEvent = true;
            personOverride = person;
            price = 600;
            quantity = 7;
            this.accepts = accepts;
        }
        @Override public void accept(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            accepts.incrementAndGet();
        }
    }

    private static final class Blueprint extends BlueprintIntel {
        private final AtomicInteger accepts;
        Blueprint(PersonAPI person, AtomicInteger accepts) {
            missionId = "sitm";
            isBarEvent = true;
            personOverride = person;
            price = 600;
            system = api(StarSystemAPI.class, (method, args) -> "Fixture");
            this.accepts = accepts;
        }
        @Override protected String getItemName() { return "a Fixture Blueprint"; }
        @Override public void accept(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            accepts.incrementAndGet();
        }
    }
}

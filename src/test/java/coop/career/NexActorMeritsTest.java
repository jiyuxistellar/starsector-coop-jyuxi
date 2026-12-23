package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.magiclib.achievements.MagicAchievement;
import org.magiclib.achievements.MagicAchievementManager;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexActorMeritsTest {
    private static final String PROFILE_FILE = "magic_achievements.json";
    private static final String FRAGMENTS = "$nex_remFragments_missionCompleted";
    private static final String SCIENTIST = "$nex_remLostSci_missionCompleted";
    private static final Set<String> A_MERITS = Set.of("nex_spaceland", "nex_remnant1", "nex_remnant3");
    private static final Set<String> B_MERITS = Set.of("nex_oneMansTrash", "nex_remnant2");

    @Test void fiveDefinitionsReloadFromSeparateNativeMagicLibProfiles() throws Exception {
        var priorSector = Global.getSector();
        var priorSettings = Global.getSettings();
        Field singleton = MagicAchievementManager.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        Object priorManager = singleton.get(null);
        try {
            var hostData = new LinkedHashMap<String, Object>();
            var host = sector(hostData, "H");
            for (String merit : A_MERITS) NexActorMerits.queue(host, "A", merit);
            for (String merit : B_MERITS) NexActorMerits.queue(host, "B", merit);
            NexActorMerits.queue(host, "A", "nex_spaceland");
            var recovered = new LinkedHashMap<String, Object>();
            CareerBoard.table(recovered, "effects").putAll(CareerBoard.table(hostData, "effects"));
            var ledger = new CareerTransfers(recovered, "room");
            assertTrue(ledger.pending("H").isEmpty());

            var a = new Profile("A");
            var b = new Profile("B");
            var originalA = ledger.pending("A");
            var originalB = ledger.pending("B");
            a.apply(singleton, originalA, originalB);
            b.apply(singleton, originalB, originalA);

            a.readBack(singleton, A_MERITS);
            b.readBack(singleton, B_MERITS);
            new Profile("H").readBack(singleton, Set.of());
        } finally {
            singleton.set(null, priorManager);
            Global.setSector(priorSector);
            Global.setSettings(priorSettings);
        }
    }

    @Test void hostFinishesTheStockChapterWithoutBorrowingTheGuestsCompletionFlag() {
        var data = new LinkedHashMap<String, Object>();
        var sector = sector(data, "H");
        var flags = sector.getMemoryWithoutUpdate();
        flags.set(FRAGMENTS, true);
        var chapters = CareerBoard.table(data, "personalRemnantChapters");
        chapters.put(CareerBoard.hash("A") + ".fragments", "native-chapter-a");
        String finale = "nex_remLostSci_returnMidnight3HavePaper";
        assertEquals(FRAGMENTS, NexActorMerits.borrowedRemnantChapter(sector, "H", finale));
        assertNull(NexActorMerits.borrowedRemnantChapter(sector, "A", finale));
        assertTrue(NexActorMerits.withPersonalRemnantHistory(flags, FRAGMENTS, () -> {
            assertFalse(flags.getBoolean(FRAGMENTS));
            assertNull(NexActorMerits.borrowedRemnantChapter(sector, "H", finale));
            flags.set(SCIENTIST, true);
            return true;
        }));
        assertTrue(flags.getBoolean(FRAGMENTS));
        assertTrue(flags.getBoolean(SCIENTIST));
        chapters.clear();
        chapters.put(CareerBoard.hash("B") + ".scientist", "native-chapter-b");
        String reverse = "nex_remFragments_return_explanation3";
        assertEquals(SCIENTIST, NexActorMerits.borrowedRemnantChapter(sector, "H", reverse));
        assertThrows(IllegalStateException.class, () -> NexActorMerits.withPersonalRemnantHistory(flags, SCIENTIST, () -> {
            throw new IllegalStateException("interrupted native dialogue");
        }));
        assertTrue(flags.getBoolean(SCIENTIST));
        assertEquals(SCIENTIST, NexActorMerits.borrowedRemnantChapter(sector, "H", reverse));
    }

    private static SectorAPI sector(Map<String, Object> book, String player) {
        var flags = memory(new LinkedHashMap<>());
        var person = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> player;
            case "getName" -> new FullName(player, "Pilot", FullName.Gender.FEMALE);
            default -> null;
        });
        return proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> book;
            case "getMemoryWithoutUpdate" -> flags;
            case "getPlayerPerson" -> person;
            default -> null;
        });
    }

    private static final class Profile {
        final String player;
        final SectorAPI sector;
        final Map<String, String> common = new LinkedHashMap<>(Map.of(PROFILE_FILE, "{\"achievements\":[]}"));

        Profile(String player) {
            this.player = player;
            sector = sector(new LinkedHashMap<>(), player);
        }

        MagicAchievementManager reopen(Field singleton) throws Exception {
            singleton.set(null, null);
            var mod = proxy(ModSpecAPI.class, (name, args) -> switch (name) {
                case "getId" -> "nexerelin";
                case "getName" -> "Nexerelin";
                default -> null;
            });
            var mods = proxy(ModManagerAPI.class, (name, args) -> switch (name) {
                case "isModEnabled" -> Set.of("nexerelin", "MagicLib").contains(args[0]);
                case "getEnabledModsCopy" -> List.of(mod);
                default -> null;
            });
            var definitions = new JSONArray();
            for (String id : List.of("nex_spaceland", "nex_oneMansTrash", "nex_remnant1", "nex_remnant2", "nex_remnant3")) {
                String implementation = "nex_spaceland".equals(id) ? "exerelin.campaign.achievements.SpaceLandBattle" : MagicAchievement.class.getName();
                definitions.put(new JSONObject().put("id", id).put("name", id).put("description", id)
                        .put("tooltip", "").put("script", implementation));
            }
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getModManager" -> mods;
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "loadCSV" -> definitions;
                case "fileExistsInCommon" -> common.containsKey(args[0]);
                case "readTextFileFromCommon" -> common.get(args[0]);
                case "writeTextFileToCommon" -> { common.put((String) args[0], (String) args[1]); yield null; }
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            var manager = MagicAchievementManager.getInstance();
            manager.reloadAchievements(false);
            return manager;
        }

        void apply(Field singleton, List<CareerTransfers.Effect> owned, List<CareerTransfers.Effect> fromOtherSeat) throws Exception {
            var manager = reopen(singleton);
            var transfers = new CareerTransfers(sector.getPersistentData(), "guest");
            for (var effect : fromOtherSeat) assertEquals("REFUSED", transfers.apply(player, effect, null));
            for (var effect : owned) {
                assertEquals("APPLIED", transfers.apply(player, effect, null));
                var first = manager.getAchievement(effect.item()).getDateCompleted();
                assertNotNull(first);
                assertEquals("APPLIED", transfers.apply(player, effect, null));
                assertEquals(first, manager.getAchievement(effect.item()).getDateCompleted());
            }
        }

        void readBack(Field singleton, Set<String> expected) throws Exception {
            var manager = reopen(singleton);
            assertEquals(5, manager.getAchievements().size());
            var complete = manager.getAchievements().values().stream().filter(MagicAchievement::isComplete)
                    .collect(java.util.stream.Collectors.toMap(MagicAchievement::getSpecId, MagicAchievement::getCompletedByUserId));
            assertEquals(expected, complete.keySet());
            assertTrue(complete.values().stream().allMatch(player::equals));
        }
    }
}

package coop.compat;

import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexQuestPreferences119Test {
    private static final String FILE = "nex_questSkip";

    @ParameterizedTest
    @ValueSource(strings = {"0.12.2D", "0.12.2d"})
    void firstLaunchSeedsWhatNexCanReadImmediately(String version) throws Exception {
        var files = new CommonFiles(true, version);
        assertThrows(org.json.JSONException.class, files::readLikeNex);
        CoopNexWorldgenProfile.prepareQuestSkipPreferences(files.settings);
        assertEquals(0, files.readLikeNex().getJSONArray("quests").length());
        assertEquals(1, files.writes);
        CoopNexWorldgenProfile.prepareQuestSkipPreferences(files.settings);
        assertEquals(1, files.writes);
    }

    @Test
    void preservesPreferencesThatAreInNativeCacheBeforeTheDiskWrite() throws Exception {
        var files = new CommonFiles(true, "0.12.2d");
        files.cache = "{\"quests\":[\"existing_story\"]}";
        CoopNexWorldgenProfile.prepareQuestSkipPreferences(files.settings);
        assertEquals("existing_story", files.readLikeNex().getJSONArray("quests").getString(0));
        assertEquals(0, files.writes);
    }

    @Test
    void preservesNonemptyMalformedPreferenceFile() {
        var files = new CommonFiles(true, "0.12.2d");
        files.disk = "invalid JSON";
        CoopNexWorldgenProfile.prepareQuestSkipPreferences(files.settings);
        assertEquals("invalid JSON", files.disk);
        assertEquals(0, files.writes);
    }

    @Test
    void skipsAbsentAndUnauditedNexerelin() {
        var disabled = new CommonFiles(false, "0.12.2d");
        var unknown = new CommonFiles(true, "0.12.1");
        CoopNexWorldgenProfile.prepareQuestSkipPreferences(disabled.settings);
        CoopNexWorldgenProfile.prepareQuestSkipPreferences(unknown.settings);
        assertEquals(0, disabled.reads + unknown.reads);
        assertEquals(0, disabled.writes + unknown.writes);
    }

    private static final class CommonFiles {
        final SettingsAPI settings;
        String disk = "";
        String cache;
        int reads;
        int writes;

        CommonFiles(boolean enabled, String version) {
            ModSpecAPI spec = proxy(ModSpecAPI.class, (name, args) -> version);
            ModManagerAPI mods = proxy(ModManagerAPI.class, (name, args) -> switch (name) {
                case "isModEnabled" -> enabled && CoopNexerelinCompat.NEXERELIN_ID.equals(args[0]);
                case "getModSpec" -> spec;
                default -> throw new UnsupportedOperationException(name);
            });
            settings = proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getModManager" -> mods;
                case "readJSONFromCommon" -> {
                    assertEquals(FILE, args[0]);
                    assertEquals(Boolean.TRUE, args[1]);
                    reads++;
                    if (cache == null) cache = disk;
                    yield new JSONObject(cache);
                }
                case "readTextFileFromCommon" -> {
                    assertEquals(FILE, args[0]);
                    reads++;
                    yield disk;
                }
                case "writeJSONToCommon" -> {
                    assertEquals(FILE, args[0]);
                    assertEquals(Boolean.TRUE, args[2]);
                    writes++;
                    // The audited engine updates its cache before its background write.
                    cache = args[1].toString();
                    yield null;
                }
                default -> throw new UnsupportedOperationException(name);
            });
        }

        JSONObject readLikeNex() throws Exception {
            return settings.readJSONFromCommon(FILE, true);
        }
    }

    private interface Invoke {
        Object execute(String name, Object[] args) throws Exception;
    }

    private static <T> T proxy(Class<T> type, Invoke invoke) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> invoke.execute(method.getName(), args)));
    }
}

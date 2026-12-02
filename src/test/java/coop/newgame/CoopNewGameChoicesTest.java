package coop.newgame;

import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import coop.config.CoopOptionsStore;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopNewGameChoicesTest {

    @Test
    void absentPropertiesKeepThePanelDefaults() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve(null, null, "normal", StarAge.OLD);

        assertEquals("normal", choices.sectorSize());
        assertEquals(StarAge.OLD, choices.sectorAge());
        assertTrue(choices.warnings().isEmpty());
    }

    @Test
    void blankPropertiesKeepThePanelDefaults() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve("   ", "\t", "small", StarAge.YOUNG);

        assertEquals("small", choices.sectorSize());
        assertEquals(StarAge.YOUNG, choices.sectorAge());
        assertTrue(choices.warnings().isEmpty());
    }

    @Test
    void missingPanelDefaultsFallBackToTheEngineInitialValues() {
        // CharacterCreationData inits sectorSize to "normal" and leaves sectorAge null, which
        // SectorProcGen reads as ANY.
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve(null, null, null, null);

        assertEquals("normal", choices.sectorSize());
        assertEquals(StarAge.ANY, choices.sectorAge());
        assertTrue(choices.warnings().isEmpty());
    }

    @Test
    void propertiesOverrideThePanelDefaults() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve("small", "young", "normal", StarAge.ANY);

        assertEquals("small", choices.sectorSize());
        assertEquals(StarAge.YOUNG, choices.sectorAge());
        assertTrue(choices.warnings().isEmpty());
    }

    @Test
    void propertyParsingIsCaseInsensitive() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve(" SMALL ", " Average ", "normal", StarAge.ANY);

        assertEquals("small", choices.sectorSize());
        assertEquals(StarAge.AVERAGE, choices.sectorAge());
        assertTrue(choices.warnings().isEmpty());
    }

    @Test
    void mixedIsAcceptedAsTheAnyStarAgeLabel() {
        assertEquals(StarAge.ANY, CoopNewGameChoices.parseStarAge("mixed"));
        assertEquals(StarAge.ANY, CoopNewGameChoices.parseStarAge("ANY"));
        assertNull(CoopNewGameChoices.parseStarAge("ancient"));
        assertNull(CoopNewGameChoices.parseStarAge(null));
    }

    @Test
    void badSectorSizeFallsBackToTheDefaultAndWarns() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve("huge", null, "small", StarAge.OLD);

        assertEquals("small", choices.sectorSize());
        assertEquals(StarAge.OLD, choices.sectorAge());
        assertEquals(1, choices.warnings().size());
        String warning = choices.warnings().get(0);
        assertTrue(warning.contains("coop.sectorSize=huge"), warning);
        assertTrue(warning.contains("small"), warning);
    }

    @Test
    void badStarAgeFallsBackToTheDefaultAndWarns() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve(null, "ancient", "normal", StarAge.AVERAGE);

        assertEquals("normal", choices.sectorSize());
        assertEquals(StarAge.AVERAGE, choices.sectorAge());
        assertEquals(1, choices.warnings().size());
        String warning = choices.warnings().get(0);
        assertTrue(warning.contains("coop.sectorAge=ancient"), warning);
        assertTrue(warning.contains("AVERAGE"), warning);
    }

    @Test
    void bothBadValuesWarnIndependently() {
        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve("enormous", "prehistoric", "normal", null);

        assertEquals("normal", choices.sectorSize());
        assertEquals(StarAge.ANY, choices.sectorAge());
        assertEquals(2, choices.warnings().size());
    }

    /**
     * Phase 31: {@code CoopNewGameDialogPlugin} used to read these two off
     * {@code System.getProperty}, which made the settings file invisible for them - and the file is
     * the launcher's only channel, because it never edits {@code vmparams}. This joins the two
     * halves the plugin now wires together: the store's one-shot read and this resolver.
     */
    @Test
    void aSectorSizeAndAgeSetOnlyInTheSettingsFileAreHonoured() {
        CoopOptionsStore store = storeWithUserFile(Map.of(
                "coop.sectorSize", "small",
                "coop.sectorAge", "old"));

        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve(
                store.rawOneShot(CoopNewGameChoices.SECTOR_SIZE_PROPERTY),
                store.rawOneShot(CoopNewGameChoices.SECTOR_AGE_PROPERTY),
                "normal",
                StarAge.ANY);

        assertEquals("small", choices.sectorSize());
        assertEquals(StarAge.OLD, choices.sectorAge());
        assertTrue(choices.warnings().isEmpty(), String.valueOf(choices.warnings()));
    }

    @Test
    void aCommandLineValueStillOutranksTheSettingsFile() {
        CoopOptionsStore store = new CoopOptionsStore(
                userFileSource(Map.of("coop.sectorSize", "small")),
                key -> "coop.sectorSize".equals(key) ? "normal" : null);

        CoopNewGameChoices.Choices choices = CoopNewGameChoices.resolve(
                store.rawOneShot(CoopNewGameChoices.SECTOR_SIZE_PROPERTY), null, "small",
                StarAge.ANY);

        assertEquals("normal", choices.sectorSize());
    }

    private static CoopOptionsStore storeWithUserFile(Map<String, String> values) {
        return new CoopOptionsStore(userFileSource(values), key -> null);
    }

    private static CoopOptionsStore.JsonSource userFileSource(Map<String, String> values) {
        JSONObject json = new JSONObject();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            try {
                json.put(entry.getKey(), entry.getValue());
            } catch (JSONException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return new CoopOptionsStore.JsonSource() {
            @Override
            public JSONObject shipped() {
                return null;
            }

            @Override
            public JSONObject common() {
                return json;
            }
        };
    }

    @Test
    void guestBannerNamesTheInviteAsTheSourceOfTheSeed() {
        String banner = CoopNewGameChoices.bannerText(CoopConnectionRole.GUEST, "10.0.0.5", 7777, "MN-42");

        assertTrue(banner.contains("加入联机 · 房主 10.0.0.5:7777"), banner);
        assertTrue(banner.contains("共享种子：MN-42"), banner);
        assertTrue(banner.contains("星区大小：标准"), banner);
        assertTrue(banner.contains("恒星年龄：混合"), banner);
        assertTrue(banner.contains("星区指纹检查"), banner);
        assertTrue(banner.contains("\n共享种子：MN-42"), banner);
        assertTrue(banner.contains("\n星区大小：标准"), banner);
        assertFalse(banner.contains("\\n"), "Banner must not show a literal backslash-n: " + banner);
        assertFalse(banner.contains("settings come from the host"), banner);
    }

    @Test
    void hostBannerNamesThePortAndTheSeed() {
        String banner = CoopNewGameChoices.bannerText(CoopConnectionRole.HOST, "", 7777, "coop-seed");

        assertTrue(banner.contains("创建联机 · 房主监听端口 7777"), banner);
        assertTrue(banner.contains("共享种子：coop-seed"), banner);
        assertTrue(banner.contains("星区大小：标准"), banner);
        assertTrue(banner.contains("恒星年龄：混合"), banner);
        assertTrue(banner.contains("\n共享种子：coop-seed"), banner);
        assertFalse(banner.contains("\\n"), "Banner must not show a literal backslash-n: " + banner);
    }

    @Test
    void bannerIsEmptyWithoutACoopRole() {
        assertEquals("", CoopNewGameChoices.bannerText(CoopConnectionRole.NONE, "host", 1, "seed"));
        assertEquals("", CoopNewGameChoices.bannerText(null, "host", 1, "seed"));
    }

    @Test
    void inGameContinueOptionClearlyNamesTheMultiplayerAction() {
        assertEquals("开始联机 · 房主端口 7777",
                CoopNewGameChoices.continueLabel(CoopConnectionRole.HOST, "", 7777));
        assertEquals("加入联机 · 10.0.0.5:7777",
                CoopNewGameChoices.continueLabel(CoopConnectionRole.GUEST, "10.0.0.5", 7777));
        assertEquals("继续", CoopNewGameChoices.continueLabel(CoopConnectionRole.NONE, "", 0));
    }

    @Test
    void pinnedLogLineCarriesEveryPinnedValueAndTheRole() {
        assertEquals("Coop new game pinned seed=coop-seed sectorSize=small sectorAge=YOUNG (role GUEST)",
                CoopNewGameChoices.pinnedLogLine("coop-seed", "small", StarAge.YOUNG, CoopConnectionRole.GUEST));
        assertEquals("Coop new game pinned seed=coop-seed sectorSize=normal sectorAge=ANY (role HOST)",
                CoopNewGameChoices.pinnedLogLine(" coop-seed ", "normal", StarAge.ANY, CoopConnectionRole.HOST));
    }

    @Test
    void hostAndGuestLaunchesAreCoopLaunches() {
        assertTrue(CoopNewGameChoices.isCoopLaunch(configFrom(CoopNetStartupConfig.HOST_PORT_PROPERTY, "7777")));

        Properties guest = new Properties();
        guest.setProperty(CoopNetStartupConfig.CONNECT_HOST_PROPERTY, "127.0.0.1");
        guest.setProperty(CoopNetStartupConfig.CONNECT_PORT_PROPERTY, "7777");
        assertTrue(CoopNewGameChoices.isCoopLaunch(CoopNetStartupConfig.from(guest)));
    }

    @Test
    void soloAndSeedOnlyLaunchesAreNotCoopLaunches() {
        assertFalse(CoopNewGameChoices.isCoopLaunch(null));
        assertFalse(CoopNewGameChoices.isCoopLaunch(CoopNetStartupConfig.from(new Properties())));
        // A bare seed property is not a session; the dialog must stay vanilla.
        assertFalse(CoopNewGameChoices.isCoopLaunch(
                configFrom(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "coop-seed")));
    }

    private static CoopNetStartupConfig configFrom(String key, String value) {
        Properties properties = new Properties();
        properties.setProperty(key, value);
        return CoopNetStartupConfig.from(properties);
    }
}

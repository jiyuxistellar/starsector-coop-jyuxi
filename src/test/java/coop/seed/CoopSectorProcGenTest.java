package coop.seed;

import com.fs.starfarer.api.characters.CharacterCreationData;
import coop.net.CoopNetStartupConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import coop.rng.CoopRandom;
import coop.testing.LogCapture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

class CoopSectorProcGenTest {
    private String previousProperty;
    private Consumer<Random> previousMiscRandomSink;
    private Consumer<Random> previousStarSystemRandomSink;

    @BeforeEach
    void capturePreviousProperty() {
        previousProperty = System.getProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY);
        previousMiscRandomSink = CoopSectorProcGen.miscRandomSink;
        previousStarSystemRandomSink = CoopSectorProcGen.starSystemRandomSink;
        System.clearProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY);
    }

    @AfterEach
    void restorePreviousProperty() {
        CoopSectorProcGen.miscRandomSink = previousMiscRandomSink;
        CoopSectorProcGen.starSystemRandomSink = previousStarSystemRandomSink;
        if (previousProperty == null) {
            System.clearProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY);
        } else {
            System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, previousProperty);
        }
    }

    @Test
    void procgenBoundaryReinstallsBothSeededRandomStreams() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");
        AtomicReference<Random> installedMisc = new AtomicReference<>();
        AtomicReference<Random> installedStarSystem = new AtomicReference<>();
        CoopSectorProcGen.miscRandomSink = installedMisc::set;
        CoopSectorProcGen.starSystemRandomSink = installedStarSystem::set;

        LogCapture probeLog = LogCapture.attach(CoopSectorProcGen.class);
        try {
            CoopSectorProcGen.reseedProcgenRandom("first");
            Random firstMisc = installedMisc.get();
            Random firstStarSystem = installedStarSystem.get();
            assertEquals(CoopRandom.ofOrDefault("Misc.random").nextLong(), firstMisc.nextLong());
            assertEquals(CoopRandom.ofOrDefault("StarSystemGenerator.random").nextLong(), firstStarSystem.nextLong(),
                    "the RNG used by vanilla SectorProcGen must be reset as well");
            firstMisc.nextLong();
            firstStarSystem.nextLong(); // A later boundary must not inherit either advanced stream.

            CoopSectorProcGen.reseedProcgenRandom("second");
            Random secondMisc = installedMisc.get();
            Random secondStarSystem = installedStarSystem.get();
            assertEquals(CoopRandom.ofOrDefault("Misc.random").nextLong(), secondMisc.nextLong());
            assertEquals(CoopRandom.ofOrDefault("StarSystemGenerator.random").nextLong(), secondStarSystem.nextLong());

            List<String> probeLines = probeLog.messages.stream()
                    .filter(message -> message.contains("Coop reset shared RNGs at sector procgen boundary"))
                    .toList();
            assertEquals(2, probeLines.size());
            for (String line : probeLines) {
                assertTrue(line.contains("miscRngProbe="), line);
                assertTrue(line.contains("starSystemRngProbe="), line);
            }
            String expectedMiscProbe = probeValue("Misc.random");
            String expectedStarSystemProbe = probeValue("StarSystemGenerator.random");
            assertEquals(expectedMiscProbe, probeValueInLog(probeLines.get(0), "miscRngProbe="));
            assertEquals(expectedMiscProbe, probeValueInLog(probeLines.get(1), "miscRngProbe="),
                    "the Misc RNG signature must be identical at both boundaries for the same seed");
            assertEquals(expectedStarSystemProbe,
                    probeValueInLog(probeLines.get(0), "starSystemRngProbe="));
            assertEquals(expectedStarSystemProbe,
                    probeValueInLog(probeLines.get(1), "starSystemRngProbe="));
        } finally {
            probeLog.detach();
        }
    }

    @Test
    void warnsThatEitherSharedRngMayHaveFailedAtProcgenBoundary() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");
        CoopSectorProcGen.miscRandomSink = ignored -> { };
        CoopSectorProcGen.starSystemRandomSink = ignored -> {
            throw new IllegalStateException("injected star-system RNG sink failure");
        };
        LogCapture appender = LogCapture.attach(CoopSectorProcGen.class);
        try {
            CoopSectorProcGen.reseedProcgenRandom("generate");

            assertTrue(appender.warnings().stream().anyMatch(message ->
                            message.contains("Could not reset shared RNGs at sector procgen boundary")
                                    && message.contains("stage=generate")
                                    && message.contains("miscRandom=seeded")
                                    && message.contains("starSystemRandom=failed")),
                    "the warning must identify that either shared RNG reset may have failed: "
                            + appender.warnings());
            assertFalse(appender.warnings().stream().anyMatch(message ->
                            message.contains("Could not reset shared Misc.random")),
                    "the warning must not blame Misc.random when the star-system RNG sink failed");
        } finally {
            appender.detach();
        }
    }

    @Test
    void stillResetsStarSystemRandomWhenMiscRandomSinkFails() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");
        CoopSectorProcGen.miscRandomSink = ignored -> {
            throw new IllegalStateException("injected Misc RNG sink failure");
        };
        AtomicReference<Random> installedStarSystem = new AtomicReference<>();
        CoopSectorProcGen.starSystemRandomSink = installedStarSystem::set;
        LogCapture appender = LogCapture.attach(CoopSectorProcGen.class);
        try {
            CoopSectorProcGen.reseedProcgenRandom("generate");

            assertTrue(installedStarSystem.get() != null,
                    "the vanilla StarSystemGenerator RNG must still be reset if Misc.random fails");
            assertTrue(appender.warnings().stream().anyMatch(message ->
                            message.contains("Could not reset shared RNGs at sector procgen boundary")
                                    && message.contains("stage=generate")
                                    && message.contains("miscRandom=failed")
                                    && message.contains("starSystemRandom=seeded")),
                    "the warning must show which reset succeeded and which failed: "
                            + appender.warnings());
        } finally {
            appender.detach();
        }
    }

    @Test
    void procgenBoundaryDoesNotReplaceRandomStreamsOutsideCoop() {
        AtomicReference<Random> installedMisc = new AtomicReference<>();
        AtomicReference<Random> installedStarSystem = new AtomicReference<>();
        CoopSectorProcGen.miscRandomSink = installedMisc::set;
        CoopSectorProcGen.starSystemRandomSink = installedStarSystem::set;

        CoopSectorProcGen.reseedProcgenRandom("solo");

        assertNull(installedMisc.get());
        assertNull(installedStarSystem.get());
    }

    @Test
    void appliesSeedToCharacterCreationDataWhenPropertyIsSet() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");
        Map<String, Object> calls = new HashMap<>();
        CharacterCreationData data = recordingCharacterCreationData(calls);

        CoopSectorProcGen.applyCoopSeedIfPresent(data);

        assertEquals("MN-1234567890123456789", calls.get("seedString"));
        long expectedSeedLong = CoopSeedSync.seedDataFromSeedString("MN-1234567890123456789").seedLong();
        assertEquals(expectedSeedLong, calls.get("seed"));
    }

    @Test
    void doesNothingWhenPropertyIsUnset() {
        Map<String, Object> calls = new HashMap<>();
        CharacterCreationData data = recordingCharacterCreationData(calls);

        CoopSectorProcGen.applyCoopSeedIfPresent(data);

        assertFalse(calls.containsKey("seed"));
        assertFalse(calls.containsKey("seedString"));
    }

    @Test
    void doesNothingWhenPropertyIsBlank() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "   ");
        Map<String, Object> calls = new HashMap<>();
        CharacterCreationData data = recordingCharacterCreationData(calls);

        CoopSectorProcGen.applyCoopSeedIfPresent(data);

        assertFalse(calls.containsKey("seed"));
        assertFalse(calls.containsKey("seedString"));
    }

    /**
     * config-plugin-3: the New Game dialog re-pins the panel on every frame, and this line went out
     * with it - thousands of identical INFO lines while a player picked a portrait.
     */
    @Test
    void theQuietOverloadStillAppliesTheSeedButDoesNotLogIt() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");
        Map<String, Object> calls = new HashMap<>();
        CharacterCreationData data = recordingCharacterCreationData(calls);
        LogCapture appender = LogCapture.attach(CoopSectorProcGen.class);
        try {
            CoopSectorProcGen.applyCoopSeedIfPresent(data, false);

            assertEquals("MN-1234567890123456789", calls.get("seedString"),
                    "quiet means quiet, not inert: the panel can write its own seed back any frame");
            assertTrue(appender.messages.isEmpty(), appender.messages.toString());

            CoopSectorProcGen.applyCoopSeedIfPresent(data, true);

            assertEquals(1, appender.messages.size(), "the once-per-new-game callers still say so");
        } finally {
            appender.detach();
        }
    }

    @Test
    void tolerantOfNullCharacterCreationData() {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");

        CoopSectorProcGen.applyCoopSeedIfPresent(null);
    }

    @Test
    void settingsJsonRegistersCoopSectorProcGen() throws Exception {
        String settingsJson = Files.readString(Path.of("data", "config", "settings.json"));

        assertTrue(settingsJson.contains("\"newGameSectorProcGen\":\"coop.seed.CoopSectorProcGen\""));
    }

    @Test
    void settingsJsonNoLongerOverridesCampaignSpeedupMult() throws Exception {
        // Phase 7b: the static 1x override is gone — the multiplier is now forced at runtime
        // (2x for a coop session, 1x only when CoopFastForwardLock's handles are unavailable), so a
        // solo game with the mod enabled gets vanilla fast-forward back.
        String settingsJson = Files.readString(Path.of("data", "config", "settings.json"));

        assertFalse(settingsJson.contains("campaignSpeedupMult"));
    }

    private static String probeValue(String topic) {
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, "MN-1234567890123456789");
        Random probe = CoopRandom.ofOrDefault(topic);
        return String.format("%016x-%016x", probe.nextLong(), probe.nextLong());
    }

    private static String probeValueInLog(String line, String prefix) {
        int start = line.indexOf(prefix);
        if (start < 0) {
            return "";
        }
        start += prefix.length();
        int end = line.indexOf(' ', start);
        return end < 0 ? line.substring(start) : line.substring(start, end);
    }

    private static CharacterCreationData recordingCharacterCreationData(Map<String, Object> calls) {
        return (CharacterCreationData) Proxy.newProxyInstance(
                CharacterCreationData.class.getClassLoader(),
                new Class<?>[]{CharacterCreationData.class},
                (proxy, method, args) -> {
                    if ("setSeed".equals(method.getName())) {
                        calls.put("seed", args[0]);
                        return null;
                    }
                    if ("setSeedString".equals(method.getName())) {
                        calls.put("seedString", args[0]);
                        return null;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    if (method.getReturnType() == long.class) {
                        return 0L;
                    }
                    if (method.getReturnType() == float.class) {
                        return 0f;
                    }
                    return null;
                });
    }
}

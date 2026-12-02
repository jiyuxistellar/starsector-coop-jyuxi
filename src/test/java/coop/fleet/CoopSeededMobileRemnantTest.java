package coop.fleet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import coop.campaign.CoopWorldWire299;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class CoopSeededMobileRemnantTest {
    private static final String CONFIG = MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN;
    private static final String SEED = MemFlags.SALVAGE_SEED;
    private SettingsAPI priorSettings;

    @BeforeEach
    void setNativeSettings() {
        priorSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach
    void restoreNativeSettings() {
        Global.setSettings(priorSettings);
    }

    @Test
    void hostCaptureRequiresActualSeededManagerEvenWhenMissionConfigAndSeedMatch() {
        var nativeRandom = StarSystemGenerator.random;
        try {
            StarSystemGenerator.random = new Random(3);
            var manager = new RemnantSeededFleetManager(null, 0, 0, 0, 0, 0);
            var host = new Fleet();
            host.memory.put(CONFIG, new RemnantFleetInteractionConfigGen());
            host.memory.put(SEED, Long.MIN_VALUE);
            assertNull(CoopSeededMobileRemnant.capture(host.api, "remnant"));
            host.listeners = List.of(manager);
            assertEquals(Long.MIN_VALUE, CoopSeededMobileRemnant.capture(host.api, "remnant"));
            assertNull(CoopSeededMobileRemnant.capture(host.api, "independent"));
            host.station = true;
            assertNull(CoopSeededMobileRemnant.capture(host.api, "remnant"));
            host.station = false;
            host.drops = List.of("mission-drop");
            assertNull(CoopSeededMobileRemnant.capture(host.api, "remnant"));
            host.drops = List.of();
            host.memory.put(BaseSalvageSpecial.EXTRA_SALVAGE, new BaseSalvageSpecial.ExtraSalvage(null));
            assertNull(CoopSeededMobileRemnant.capture(host.api, "remnant"));
        } finally {
            StarSystemGenerator.random = nativeRandom;
        }
    }

    @Test
    void signedSeedRemainsExactAcrossTheActualNpcCodecAndWorldAddressRemapping() {
        var ordinary = snapshot(null);
        var seeded = snapshot(Long.MAX_VALUE);
        assertEquals(ordinary, CoopNpcFleetSnapshot.decode(ordinary.encode()));
        assertEquals(seeded, CoopNpcFleetSnapshot.decode(seeded.encode()));
        assertEquals(0L, CoopNpcFleetSnapshot.decode(snapshot(0L).encode()).remnantSalvageSeed());
        assertNotEquals(CoopNpcFleetSetSnapshot.create(List.of(ordinary)).setHash(),
                CoopNpcFleetSetSnapshot.create(List.of(seeded)).setHash());
        assertNotEquals(CoopNpcFleetSetSnapshot.computeNearHash(List.of(ordinary), java.util.Set.of("origin")),
                CoopNpcFleetSetSnapshot.computeNearHash(List.of(seeded), java.util.Set.of("origin")));
        var world = new CoopWorldWire299.Ids(UnaryOperator.identity(), UnaryOperator.identity(), ignored -> "mapped");
        var mapped = CoopWorldWire299.npcSet(CoopNpcFleetSetSnapshot.create(List.of(seeded)), world);
        var recovered = CoopNpcFleetSetSnapshot.decode(mapped.encode()).fleets().get(0);
        assertEquals("mapped", recovered.locationId());
        assertEquals(Long.MAX_VALUE, recovered.remnantSalvageSeed());
        assertThrows(IllegalArgumentException.class, () -> CoopNpcFleetSnapshot.decode(ordinary.encode() + "|remnant-seed:NaN"));
    }

    @Test
    void mirrorInstallsTheUnmodifiedStockRetreatRuleAndReleasesOnlyOwnedMemory() {
        var mirror = new Fleet();
        var installed = new CoopSeededMobileRemnant();
        installed.apply(mirror.mem, -79L);
        var generator = assertInstanceOf(RemnantFleetInteractionConfigGen.class, mirror.memory.get(CONFIG));
        var context = new BattleCreationContext(null, FleetGoal.ATTACK, null, FleetGoal.ATTACK);
        context.aiRetreatAllowed = true;
        generator.createConfig().delegate.battleContextCreated(null, context);
        assertFalse(context.aiRetreatAllowed);
        assertEquals(-79L, mirror.memory.get(SEED));
        installed.apply(mirror.mem, 0L);
        assertSame(generator, mirror.memory.get(CONFIG));
        assertEquals(0L, mirror.memory.get(SEED));
        var unrelated = new Object();
        mirror.memory.put(CONFIG, unrelated);
        installed.apply(mirror.mem, null);
        assertSame(unrelated, mirror.memory.get(CONFIG));
        assertFalse(mirror.memory.containsKey(SEED));
        installed.apply(mirror.mem, 7L);
        assertSame(unrelated, mirror.memory.get(CONFIG));
        assertFalse(mirror.memory.containsKey(SEED));
    }

    private static CoopNpcFleetSnapshot snapshot(Long seed) {
        return CoopNpcFleetSnapshot.create("exact-mobile", "remnant", "Ordo", "origin",
                0, 0, 0, 0, false, CoopSensorSync.Profile.UNKNOWN, "", List.of(), false, seed);
    }

    private static final class Fleet {
        final Map<String, Object> memory = new HashMap<>();
        boolean station;
        List<?> listeners = List.of();
        List<?> drops = List.of();
        final MemoryAPI mem = api(MemoryAPI.class, (name, args) -> switch (name) {
            case "get" -> memory.get(args[0]);
            case "contains" -> memory.containsKey(args[0]);
            case "set" -> { memory.put((String) args[0], args[1]); yield null; }
            case "unset" -> { memory.remove(args[0]); yield null; }
            default -> null;
        });
        final CampaignFleetAPI api = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getMemoryWithoutUpdate", "getMemory" -> mem;
            case "getEventListeners" -> listeners;
            case "getDropRandom", "getDropValue" -> drops;
            case "isStationMode" -> station;
            case "isPlayerFleet" -> false;
            default -> null;
        });
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> answer.apply(method.getName(), args)));
    }
}

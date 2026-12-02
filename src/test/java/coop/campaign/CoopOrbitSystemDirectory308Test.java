package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import coop.seed.CoopWorldIdentity;
import coop.seed.CoopWorldIdentityRegistry;
import coop.testing.GraphWorld299;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Finite address/cache checks; no timing, load, renderer or simulated performance measurement. */
class CoopOrbitSystemDirectory308Test {
    @AfterEach void clearWorld() { CoopWorldIdentityRegistry.invalidate(); Global.setSector(null); }

    @Test void stableSlotsResolveOnceAcrossTwoRotationsWithoutReadingTagsInTheNativeNamespace() {
        var world = new SectorState();
        var systems = List.of(new SystemState("corvus"), new SystemState("magec"), new SystemState("duzahk"));
        int[] resolutions = {0};
        var directory = new CoopOrbitSystemDirectory(system -> { resolutions[0]++; return system.getId(); });
        for (int tick = 0; tick < 6; tick++) {
            directory.prepare(world.sector, null, 3);
            var current = systems.get(tick % 3);
            assertEquals(current.id, directory.keyAt(tick % 3, current.system));
        }
        assertEquals(3, resolutions[0], "only the first visit to each stable slot resolves its address");
        assertEquals(0, systems.stream().mapToInt(s -> s.tagReads).sum(), "native fallback never depended on tags");
    }

    @Test void replacementReorderingNativeIdChangesAndNullSlotsCannotReuseAnOldAddress() {
        var world = new SectorState(); var a = new SystemState("a"); var b = new SystemState("b");
        var replacement = new SystemState("a"); int[] resolutions = {0};
        var directory = new CoopOrbitSystemDirectory(system -> system.getId() + ":" + ++resolutions[0]);
        directory.prepare(world.sector, null, 2);
        assertEquals("a:1", directory.keyAt(0, a.system));
        assertEquals("b:2", directory.keyAt(1, b.system));
        assertEquals("a:3", directory.keyAt(0, replacement.system), "same ID is not the same engine object");
        assertEquals("b:4", directory.keyAt(0, b.system));
        assertEquals("a:5", directory.keyAt(1, replacement.system));
        replacement.id = "renamed";
        assertEquals("renamed:6", directory.keyAt(1, replacement.system));
        assertNull(directory.keyAt(1, null));
        assertEquals("renamed:7", directory.keyAt(1, replacement.system));
    }

    @Test void sectorSaveDataAddressEpochAndCardinalityEachInvalidateTheDirectory() {
        var first = new SectorState(); var second = new SectorState(); var current = new SystemState("native");
        int[] resolutions = {0}; var epoch = new Object();
        var directory = new CoopOrbitSystemDirectory(system -> "address-" + ++resolutions[0]);
        directory.prepare(first.sector, epoch, 1);
        assertEquals("address-1", directory.keyAt(0, current.system));
        directory.prepare(first.sector, epoch, 1);
        assertEquals("address-1", directory.keyAt(0, current.system));
        first.saved = new HashMap<>(); directory.prepare(first.sector, epoch, 1);
        assertEquals("address-2", directory.keyAt(0, current.system));
        epoch = new Object(); directory.prepare(first.sector, epoch, 1);
        assertEquals("address-3", directory.keyAt(0, current.system));
        directory.prepare(second.sector, epoch, 1);
        assertEquals("address-4", directory.keyAt(0, current.system));
        directory.prepare(second.sector, epoch, 2);
        assertEquals("address-5", directory.keyAt(0, current.system));
        directory.prepare(second.sector, epoch, 0);
        directory.prepare(second.sector, epoch, 2);
        assertEquals("address-6", directory.keyAt(0, current.system));
        directory.clear(); directory.clear(); directory.prepare(second.sector, epoch, 2);
        assertEquals("address-7", directory.keyAt(0, current.system));
    }

    @Test void temporaryStatusChangesRecheckTheAuthoritativeResolverAndFailedKeysAreNeverPublished() {
        var world = new SectorState(); var current = new SystemState("dynamic"); int[] resolutions = {0};
        var directory = new CoopOrbitSystemDirectory(system -> {
            resolutions[0]++;
            if (current.temporary) throw new IllegalArgumentException("temporary location has no address");
            return "address-" + resolutions[0];
        });
        directory.prepare(world.sector, new Object(), 1);
        assertEquals("address-1", directory.keyAt(0, current.system));
        current.temporary = true;
        assertThrows(IllegalArgumentException.class, () -> directory.keyAt(0, current.system));
        assertThrows(IllegalArgumentException.class, () -> directory.keyAt(0, current.system));
        current.temporary = false;
        assertEquals("address-4", directory.keyAt(0, current.system), "recovery cannot reuse the pre-failure slot");
        assertEquals("address-4", directory.keyAt(0, current.system));
    }

    @Test void unreadableOptionalMetadataFallsBackToTheResolverInsteadOfAddingAFailure() {
        var world = new SectorState(); var current = new SystemState("indexed"); int[] resolutions = {0};
        var directory = new CoopOrbitSystemDirectory(system -> "verified-" + ++resolutions[0]);
        var epoch = new Object(); directory.prepare(world.sector, epoch, 1);
        current.idUnavailable = true;
        assertEquals("verified-1", directory.keyAt(0, current.system));
        assertEquals("verified-2", directory.keyAt(0, current.system));
        current.idUnavailable = false; current.tagUnavailable = true;
        assertEquals("verified-3", directory.keyAt(0, current.system));
        current.tagUnavailable = false;
        assertEquals("verified-4", directory.keyAt(0, current.system));
        assertEquals("verified-4", directory.keyAt(0, current.system));
        world.dataUnavailable = true; directory.prepare(world.sector, epoch, 1);
        assertEquals("verified-5", directory.keyAt(0, current.system));
        world.dataUnavailable = false; directory.prepare(world.sector, epoch, 1);
        assertEquals("verified-6", directory.keyAt(0, current.system));
    }

    @Test void anUnavailableOrBlankAddressCanRecoverWithoutAnyMetadataChange() {
        var world = new SectorState(); var current = new SystemState("dynamic"); int[] resolutions = {0};
        var directory = new CoopOrbitSystemDirectory(system -> switch (++resolutions[0]) {
            case 1 -> null; case 2 -> ""; default -> "ready";
        });
        directory.prepare(world.sector, null, 1);
        assertNull(directory.keyAt(0, current.system));
        assertEquals("", directory.keyAt(0, current.system));
        assertEquals("ready", directory.keyAt(0, current.system));
        assertEquals("ready", directory.keyAt(0, current.system));
        assertEquals(3, resolutions[0]);
    }

    @Test void actualWorldRegistryStillRejectsSameIdReplacementUntilItIsRecaptured() throws Exception {
        var world = new GraphWorld299.World(); world.use();
        var original = world.systems.get(0); var firstIndex = CoopWorldIdentity.capture(world.sector);
        CoopWorldIdentityRegistry.install(world.sector, firstIndex);
        var directory = new CoopOrbitSystemDirectory(CoopWorldIdentityRegistry::locationKey);
        directory.prepare(world.sector, firstIndex, 1);
        String address = directory.keyAt(0, original);
        assertTrue(CoopWorldIdentity.reserved(address));
        var replacement = new GraphWorld299.World().systems.get(0);
        assertEquals(original.getId(), replacement.getId()); world.systems.set(0, replacement);
        assertThrows(IllegalArgumentException.class, () -> directory.keyAt(0, replacement));
        var refreshed = CoopWorldIdentity.capture(world.sector); CoopWorldIdentityRegistry.install(world.sector, refreshed);
        directory.prepare(world.sector, refreshed, 1);
        assertEquals(address, directory.keyAt(0, replacement));
        CoopWorldIdentityRegistry.invalidate(); directory.prepare(world.sector, null, 1);
        assertEquals(replacement.getId(), directory.keyAt(0, replacement), "an invalidated index cannot keep a reserved key alive");
    }

    @SuppressWarnings("unchecked") static <T> T api(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getName().equals("equals")) return proxy == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            if (method.getName().equals("toString")) return type.getSimpleName() + "-orbit-fixture";
            Object value = answers.apply(method.getName(), args == null ? new Object[0] : args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        });
    }

    static final class SystemState {
        String id; boolean temporary, idUnavailable, tagUnavailable; int idReads, tagReads;
        float angle; final List<JumpPointAPI> jumps = new ArrayList<>(); final StarSystemAPI system;
        SystemState(String id) {
            this.id = id;
            system = api(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getId" -> { idReads++; if (idUnavailable) throw new IllegalStateException("id unavailable"); yield this.id; }
                case "hasTag" -> { tagReads++; if (tagUnavailable) throw new LinkageError("tag unavailable"); yield temporary; }
                case "getName" -> this.id;
                case "getPlanets", "getCustomEntities" -> List.of();
                case "getJumpPoints", "getAllEntities" -> jumps;
                default -> null;
            });
            OrbitAPI orbit = api(OrbitAPI.class, (method, args) -> null);
            jumps.add(api(JumpPointAPI.class, (method, args) -> switch (method) {
                case "getId" -> "fringe-" + this.id;
                case "getOrbit" -> orbit;
                case "getCircularOrbitRadius" -> 14000f;
                case "getCircularOrbitPeriod" -> 200f;
                case "getCircularOrbitAngle" -> angle;
                case "getContainingLocation" -> system;
                default -> null;
            }));
        }
    }

    static final class SectorState {
        final List<StarSystemAPI> systems = new ArrayList<>(); Map<String, Object> saved = new HashMap<>();
        boolean nullDirectory, dataUnavailable; int directoryReads; CampaignFleetAPI host;
        final ListenerManagerAPI listeners = api(ListenerManagerAPI.class, (method, args) -> null);
        final SectorAPI sector = api(SectorAPI.class, (method, args) -> switch (method) {
            case "getStarSystems" -> { directoryReads++; yield nullDirectory ? null : new ArrayList<>(systems); }
            case "getPersistentData" -> { if (dataUnavailable) throw new IllegalStateException("save data unavailable"); yield saved; }
            case "getPlayerFleet" -> host;
            case "getListenerManager" -> listeners;
            default -> null;
        });
    }
}

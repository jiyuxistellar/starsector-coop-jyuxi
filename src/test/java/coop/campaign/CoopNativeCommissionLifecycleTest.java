package coop.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.FactionCommissionIntel;
import coop.career.PersonalCommissions;
import coop.net.CoopConnectionRole;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CoopNativeCommissionLifecycleTest {
    private final SectorAPI priorSector = Global.getSector();
    private final SettingsAPI priorSettings = Global.getSettings();

    @AfterEach
    void restoreGlobals() {
        Global.setSector(priorSector);
        Global.setSettings(priorSettings);
    }

    @Test
    void nativeCommissionFromHostSaveStopsPayingAsGuestAndResumesExactlyOnceOnHost() {
        var f = new Fixture();
        f.nativeIntel.missionAccepted(); // The real game API registers both callbacks.
        assertEquals(List.of(f.nativeIntel), f.scripts);
        assertTrue(f.listeners.contains(f.nativeIntel));
        assertEquals("hegemony", f.character.get(MemFlags.FCM_FACTION));

        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        assertTrue(f.scripts.isEmpty());
        assertTrue(f.listeners.isEmpty());
        assertEquals(List.of(f.nativeIntel), f.intel, "native Intel is still in the inherited save");
        assertSame(f.nativeIntel, f.character.get(MemFlags.FCM_EVENT));
        assertFalse(f.character.containsKey(MemFlags.FCM_FACTION));
        assertEquals("", f.character.get(PersonalCommissions.LOCAL));

        // Exercise the authoritative campaign transition against its saved memory.
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.HOST);
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.HOST);
        assertEquals(List.of(f.nativeIntel), f.scripts);
        assertEquals(Set.of(f.nativeIntel), f.listeners);
        assertEquals("hegemony", f.character.get(MemFlags.FCM_FACTION));
        assertFalse(f.character.containsKey(PersonalCommissions.LOCAL));
        assertEquals(2, f.scriptAdds);
        assertEquals(2, f.listenerAdds);
    }

    @Test
    void aDifferentOrAlreadyDormantNativeIntelIsNeverNewlyScheduled() {
        var f = new Fixture();
        f.character.put(MemFlags.FCM_EVENT, f.nativeIntel);
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.NONE);
        assertTrue(f.scripts.isEmpty());
        assertTrue(f.listeners.isEmpty());

        f.nativeIntel.missionAccepted();
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        var replacement = fixtureIntel("different-faction");
        f.character.put(MemFlags.FCM_EVENT, replacement);
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.NONE);
        assertTrue(f.scripts.isEmpty());
        assertTrue(f.listeners.isEmpty());
        assertEquals("different-faction", f.character.get(MemFlags.FCM_FACTION));
    }

    @Test
    void guestSuspendsOnlyTheNativeCommissionNamedInInheritedCharacterMemory() {
        var f = new Fixture();
        f.nativeIntel.missionAccepted();
        var unrelated = fixtureIntel("persean");
        f.scripts.add(unrelated);
        f.listeners.add(unrelated);
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        assertEquals(List.of(unrelated), f.scripts);
        assertEquals(Set.of(unrelated), f.listeners);
    }

    private static FactionCommissionIntel fixtureIntel(String faction) {
        return new FactionCommissionIntel(proxy(FactionAPI.class, (method, args) ->
                List.of("getId", "getDisplayName").contains(method) ? faction : null));
    }

    private static final class Fixture {
        final Map<String, Object> character = new HashMap<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<Object> intel = new ArrayList<>();
        final Set<Object> listeners = Collections.newSetFromMap(new IdentityHashMap<>());
        final FactionCommissionIntel nativeIntel;
        final SectorAPI sector;
        int scriptAdds;
        int listenerAdds;

        Fixture() {
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> null));
            nativeIntel = fixtureIntel("hegemony");
            MemoryAPI characterMemory = ApiProxies.memory(character);
            MemoryAPI sectorMemory = ApiProxies.memory(new HashMap<>());
            var data = proxy(CharacterDataAPI.class, (method, args) -> method.equals("getMemoryWithoutUpdate")
                    ? characterMemory : null);
            var manager = proxy(ListenerManagerAPI.class, (method, args) -> switch (method) {
                case "hasListener" -> listeners.contains(args[0]);
                case "addListener" -> {
                    listeners.add(args[0]);
                    listenerAdds++;
                    yield null;
                }
                case "removeListener" -> {
                    listeners.remove(args[0]);
                    yield null;
                }
                default -> null;
            });
            var news = proxy(IntelManagerAPI.class, (method, args) -> {
                if (method.equals("addIntel")) intel.add(args[0]);
                return null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getCharacterData" -> data;
                case "getMemoryWithoutUpdate" -> sectorMemory;
                case "getScripts" -> List.copyOf(scripts);
                case "getIntelManager" -> news;
                case "getListenerManager" -> manager;
                case "addScript" -> {
                    scripts.add((EveryFrameScript) args[0]);
                    scriptAdds++;
                    yield null;
                }
                case "removeScript" -> {
                    scripts.remove(args[0]);
                    yield null;
                }
                default -> null;
            });
            Global.setSector(sector);
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(method.getName(), args);
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.career.NativeStorySchema.Scope;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NativeStorySchemaTest {
    private record Entry(Object value, float expiry) {}

    private static final class StoryMemory {
        private final Map<Scope, Map<String, Entry>> values = new EnumMap<>(Scope.class);
        private final Map<Scope, MemoryAPI> memories = new EnumMap<>(Scope.class);

        void put(Scope scope, String key, Object value, float expiry) {
            values.computeIfAbsent(scope, ignored -> new HashMap<>()).put(key, new Entry(value, expiry));
        }

        void remove(Scope scope, String key) {
            values.get(scope).remove(key);
        }

        MemoryAPI forScope(Scope scope) {
            return memories.computeIfAbsent(scope, ignored -> (MemoryAPI) Proxy.newProxyInstance(
                    MemoryAPI.class.getClassLoader(), new Class<?>[]{MemoryAPI.class}, (proxy, method, args) -> {
                        var entry = values.getOrDefault(scope, Map.of()).get(args[0]);
                        return switch (method.getName()) {
                            case "contains" -> entry != null;
                            case "get" -> entry == null ? null : entry.value();
                            case "getExpire" -> entry == null ? 0f : entry.expiry();
                            default -> throw new AssertionError("Unexpected memory call " + method.getName());
                        };
                    }));
        }
    }

    private static NativeStorySchema.Schema academy(String simpleName) {
        return NativeStorySchema.MISSIONS.get("com.fs.starfarer.api.impl.campaign.missions.academy." + simpleName);
    }

    @Test
    void bairdSnapshotUsesPlayerAndAcademyMarketMemoryAndTheNativeReference() {
        var memory = new StoryMemory();
        var mission = new Object();
        var baird = academy("GATalkToBaird");
        memory.put(Scope.GLOBAL, "$gaTTB_ref", mission, -1);
        String base = baird.identity(memory::forScope, mission);

        memory.put(Scope.GLOBAL, "$metBaird", true, -1);
        memory.put(Scope.GLOBAL, "$gaTTB_completed", true, -1);
        assertEquals(base, baird.identity(memory::forScope, mission));
        assertTrue(baird.references(memory.forScope(Scope.GLOBAL), mission));

        memory.put(Scope.PLAYER, "$metBaird", "true", -1);
        assertTrue(baird.identity(memory::forScope, mission).contains("PLAYER:$metBaird=invalid"));
        memory.put(Scope.PLAYER, "$metBaird", false, -1);
        memory.put(Scope.ACADEMY_MARKET, "$gaTTB_completed", true, 0);
        String changed = baird.identity(memory::forScope, mission);
        assertTrue(changed.contains("PLAYER:$metBaird=false:permanent"));
        assertTrue(changed.contains("ACADEMY_MARKET:$gaTTB_completed=true:frame"));

        memory.put(Scope.GLOBAL, "$gaTTB_ref", new Object(), -1);
        assertFalse(baird.references(memory.forScope(Scope.GLOBAL), mission));
        assertTrue(baird.identity(memory::forScope, mission).startsWith("$gaTTB_ref=other|"));
        assertEquals("$gaTTS_ref", academy("GATalkToSebestyen").reference());
    }

    @Test
    void theGatesTracksBothNativeFinishFlagsAndSeparatesEpiphanyFromSectorFlags() {
        var memory = new StoryMemory();
        var mission = new Object();
        var gates = academy("GAAtTheGates");
        memory.put(Scope.GLOBAL, "$gaATG_ref", mission, -1);
        memory.put(Scope.GLOBAL, "$gaATG_findingLoke", true, -1);
        memory.put(Scope.EPIPHANY_MARKET, "$gaATG_findingLoke", false, -1);
        memory.put(Scope.GLOBAL, "$gaATG_completed", true, -1);

        String before = gates.identity(memory::forScope, mission);
        assertTrue(before.contains("GLOBAL:$gaATG_findingLoke=true:permanent"));
        assertTrue(before.contains("EPIPHANY_MARKET:$gaATG_findingLoke=false:permanent"));
        assertTrue(before.contains("GLOBAL:$gaATG_completed=true:permanent"));
        assertTrue(before.contains("GLOBAL:$gaATG_missionCompleted=absent"));

        memory.put(Scope.GLOBAL, "$gaATG_missionCompleted", true, -1);
        assertTrue(gates.identity(memory::forScope, mission).contains("GLOBAL:$gaATG_missionCompleted=true:permanent"));
    }

    @Test
    void expiryDoesNotChurnRequestsAndAnObservedExpiryCannotReviveAnEarlierRevisionAfterLoad() {
        var memory = new StoryMemory();
        var mission = new Object();
        var baird = academy("GATalkToBaird");
        var savedIdentities = new HashMap<String, String>();
        var saveData = new HashMap<String, Object>();
        memory.put(Scope.GLOBAL, "$gaTTB_ref", mission, -1);
        String initial = revision(savedIdentities, baird, memory, mission);

        memory.put(Scope.GLOBAL, "$bairdWantsToTalk", true, 2);
        String active = revision(savedIdentities, baird, memory, mission);
        assertNotEquals(initial, active);
        memory.put(Scope.GLOBAL, "$bairdWantsToTalk", true, 1);
        assertEquals(active, revision(savedIdentities, baird, memory, mission));
        memory.remove(Scope.GLOBAL, "$bairdWantsToTalk");

        var restored = new HashMap<>(savedIdentities);
        String expired = revision(restored, baird, memory, mission);
        assertNotEquals(initial, expired);
        assertNotEquals(active, expired);
        assertEquals(expired, revision(restored, baird, memory, mission));

        var board = new CareerBoard(saveData, new CareerBoard.Actions() {
            @Override public List<CareerBoard.Card> view(String player) {
                return List.of(card(revision(restored, baird, memory, mission)));
            }

            @Override public String execute(String player, CareerBoard.Card card, String option) {
                return "已处理";
            }
        });
        assertEquals("可用操作已变化，请刷新", board.apply("A", "previous", "baird", card(initial).revision(), "TAKE"));
        assertEquals("已处理", board.apply("B", "current", "baird", card(expired).revision(), "TAKE"));
    }

    private static String revision(Map<String, String> saved, NativeStorySchema.Schema schema, StoryMemory memory,
                                   Object mission) {
        return NativeStorySchema.rememberIdentity(saved, "baird", schema.identity(memory::forScope, mission));
    }

    private static CareerBoard.Card card(String identity) {
        return CareerBoard.Card.of("baird", 1, "拜尔德", "", "", "station_galatia_academy", "进行中",
                identity, List.of(new CareerBoard.Choice("TAKE", "接手")));
    }
}

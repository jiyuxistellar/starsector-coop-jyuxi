package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.alliances.Alliance;
import exerelin.campaign.alliances.AllianceEventListener;
import exerelin.campaign.alliances.AllianceVoter.VoteResult;
import exerelin.campaign.intel.AllianceVoteIntel;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class NexAllianceVoteReceiptsTest {
    private SectorAPI previousSector;
    private SettingsAPI previousSettings;

    @BeforeEach void remember() { previousSector = Global.getSector(); previousSettings = Global.getSettings(); }
    @AfterEach void restore() { Global.setSector(previousSector); Global.setSettings(previousSettings); }

    @Test void actualNexVotesIncludingFailuresReachOnlyTheirAuthenticatedFactionAndHost() throws Exception {
        var f = new Fixture();
        f.receipts.attach();
        f.receipts.attach();
        assertEquals(1, f.listeners.size());
        assertInstanceOf(AllianceEventListener.class, f.listeners.get(0));
        var failed = f.vote(false, true, 10L);
        f.publish(failed);
        f.publish(failed);
        f.publish(f.vote(true, false, 12L));
        f.publish(f.vote(true, true, 14L));
        var states = List.of("原生宣战议案已通过", "原生议和议案已通过", "原生议案未通过");
        assertEquals(states, f.states("A"));
        assertEquals(states, f.states("host"));
        assertTrue(f.states("B").isEmpty());
        assertTrue(f.receipts.cards("A").stream().allMatch(card -> card.choices().isEmpty()));
        f.alliance.addMember("pirates");
        assertTrue(f.states("B").isEmpty(), "members added after the native vote cannot read its old results");
        f.reload();
        f.publish(failed);
        assertEquals(states, f.states("A"));
        f.active = false;
        f.publish(f.vote(false, true, 18L));
        f.receipts.advance();
        assertTrue(f.listeners.isEmpty());
        f.active = true;
        assertEquals(states, f.states("A"));
    }

    @Test void waitsForNativePublicationAndRejectsAmbiguousSpriteSignatures() throws Exception {
        var f = new Fixture();
        f.receipts.attach();
        var pending = f.vote(false, false, null);
        f.publish(pending);
        assertTrue(f.states("A").isEmpty());
        pending.setPlayerVisibleTimestamp(100L);
        f.reload();
        f.receipts.advance();
        assertEquals(List.of("原生议案未通过"), f.states("A"));
        f.ambiguous = true;
        f.publish(f.vote(true, false, 120L));
        assertEquals(List.of("原生议案未通过"), f.states("A"));
    }

    @Test void vanillaAndUnknownNexVersionsNeverRegisterAnOptionalListener() throws Exception {
        var f = new Fixture();
        f.nexEnabled = false;
        f.receipts.attach();
        assertTrue(f.listeners.isEmpty());
        f.nexEnabled = true;
        f.version = "unknown";
        f.receipts.attach();
        assertTrue(f.listeners.isEmpty());
        assertTrue(f.states("host").isEmpty());
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final ArrayList<Object> listeners = new ArrayList<>();
        final ArrayList<IntelInfoPlugin> intel = new ArrayList<>();
        final SectorAPI sector;
        final Alliance alliance;
        NexAllianceVoteReceipts receipts;
        boolean nexEnabled = true;
        boolean active = true;
        boolean ambiguous;
        String version = System.getProperty("coop.test.nexVoteVersion", "0.12.2d");

        Fixture() throws Exception {
            var spec = proxy(ModSpecAPI.class, (m, a) -> m.equals("getVersion") ? version : null);
            var mods = proxy(ModManagerAPI.class, (m, a) -> switch (m) {
                case "isModEnabled" -> nexEnabled;
                case "getModSpec" -> spec;
                default -> null;
            });
            var names = new JSONObject("{\"namesByAlignment\":{},\"prefixes\":{\"common\":[]},\"staticNames\":{}}");
            var settings = proxy(SettingsAPI.class, (m, a) -> switch (m) {
                case "getModManager" -> mods;
                case "getSpriteName" -> ambiguous ? "one-icon" : "intel-" + a[1];
                case "getMergedJSONForMod" -> names;
                case "getFloat" -> 1f;
                case "getInt" -> 1;
                case "getBoolean", "isDevMode" -> false;
                default -> null;
            });
            var intelManager = proxy(IntelManagerAPI.class, (m, a) -> m.equals("getIntel")
                    ? intel.stream().filter(((Class<?>) a[0])::isInstance).toList() : null);
            var listenerManager = proxy(ListenerManagerAPI.class, (m, a) -> switch (m) {
                case "addListener" -> { assertEquals(Boolean.TRUE, a[1]); listeners.add(a[0]); yield null; }
                case "removeListener" -> { listeners.remove(a[0]); yield null; }
                case "getListeners" -> listeners.stream().filter(((Class<?>) a[0])::isInstance).toList();
                default -> null;
            });
            var memory = proxy(MemoryAPI.class, (m, a) -> m.equals("contains") || m.equals("getBoolean") ? false : null);
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> save;
                case "getListenerManager" -> listenerManager;
                case "getIntelManager" -> intelManager;
                case "getMemoryWithoutUpdate" -> memory;
                case "getFaction" -> proxy(FactionAPI.class, (op, inner) -> op.equals("getId") ? a[0] : null);
                default -> null;
            });
            Global.setSettings(settings);
            Global.setSector(sector);
            alliance = new Alliance("The League", Alliance.Alignment.DIPLOMATIC, "hegemony", "player");
            CareerBoard.table(save, "commissions").put("A", json(Map.of("faction", "hegemony")));
            CareerBoard.table(save, "commissions").put("B", json(Map.of("faction", "pirates")));
            receipts = new NexAllianceVoteReceipts(sector, "host", () -> active);
        }
        AllianceVoteIntel vote(boolean passed, boolean war, Long timestamp) {
            var result = new VoteResult(passed, Set.of("hegemony"), passed ? Set.of() : Set.of("player"), Set.of(), Set.of());
            var vote = new AllianceVoteIntel(alliance.uuId, result, "pirates", false, war);
            vote.setPlayerVisibleTimestamp(timestamp);
            return vote;
        }
        void publish(AllianceVoteIntel vote) {
            if (!intel.contains(vote)) intel.add(vote);
            AllianceManager.reportAllianceVote(alliance, vote);
        }
        void reload() {
            receipts.release();
            receipts = new NexAllianceVoteReceipts(sector, "host", () -> active);
            receipts.attach();
        }
        List<String> states(String actor) { return receipts.cards(actor).stream().map(CareerBoard.Card::state).toList(); }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> answer.apply(method.getName(), args);
                }));
    }
}

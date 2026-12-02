package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static coop.career.NativePlanetkillerRelay.*;
import static org.junit.jupiter.api.Assertions.*;

class NativePlanetkillerRelayTest {
    @Test
    void exactOperationalRelayAdvancesTheRealMissionStageOnce() {
        fixture(f -> {
            assertSame(f.relay, available(f.sector, f.mission, Factions.TRITACHYON, f.actor));
            assertTrue(contact(f.sector, f.mission, Factions.TRITACHYON, f.actor, action(f.relay)));
            assertEquals(RecoverAPlanetkiller.Stage.RECOVER_PK, f.mission.stage);
            assertEquals(Boolean.TRUE, f.flags.get(COORDINATES));
            assertFalse(contact(f.sector, f.mission, Factions.TRITACHYON, f.actor, action(f.relay)));
            assertEquals(1, f.mission.calls);
            assertFalse(f.flags.containsKey("$pk_recovered"));
            assertFalse(f.flags.containsKey("$pk_completed"));
        });
    }

    @Test
    void noHostCommissionOrWrongProximityCanAuthorizeAGuest() {
        fixture(f -> {
            assertFalse(contact(f.sector, f.mission, "", f.actor, action(f.relay)));
            assertFalse(contact(f.sector, f.mission, Factions.HEGEMONY, f.actor, action(f.relay)));
            f.position.set(600f, 0f);
            assertFalse(contact(f.sector, f.mission, Factions.TRITACHYON, f.actor, action(f.relay)));
            f.position.set(0f, 0f);
            f.relayFlags.put(MemFlags.OBJECTIVE_NON_FUNCTIONAL, true);
            assertFalse(contact(f.sector, f.mission, Factions.TRITACHYON, f.actor, action(f.relay)));
            assertFalse(f.flags.containsKey(COORDINATES));
        });
    }

    @Test
    void staleRelayChoiceWrongMissionOrWrongRecordedSystemCannotSelectTheBranch() {
        fixture(f -> {
            assertFalse(contact(f.sector, f.mission, Factions.TRITACHYON, f.actor, ACTION_PREFIX + "forged"));
            f.flags.put("$core_pkNexus", "other-system");
            assertNull(available(f.sector, f.mission, Factions.TRITACHYON, f.actor));
            f.flags.put("$core_pkNexus", "nexus-system");
            f.flags.put(REF, "wrong mission");
            assertNull(available(f.sector, f.mission, Factions.TRITACHYON, f.actor));
            f.flags.put(REF, f.mission);
            f.mission.getData(RecoverAPlanetkiller.Stage.GO_TO_NEXUS).important.clear();
            assertNull(available(f.sector, f.mission, Factions.TRITACHYON, f.actor));
            assertFalse(f.flags.containsKey(COORDINATES));
        });
    }

    private static void fixture(Consumer<Fixture> callback) {
        var old = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, (m, a) -> null));
        try {
            callback.accept(new Fixture());
        } finally {
            Global.setFactory(old);
        }
    }

    private static final class Fixture {
        final Map<String, Object> flags = new HashMap<>();
        final Map<String, Object> relayFlags = new HashMap<>();
        final Map<String, Object> campaign = new HashMap<>();
        final MemoryAPI global = memory(flags);
        final MemoryAPI relayMemory = memory(relayFlags);
        final Vector2f position = new Vector2f();
        final StarSystemAPI system = proxy(StarSystemAPI.class, (m, a) -> switch (m) {
            case "getEntitiesWithTag" -> Tags.COMM_RELAY.equals(a[0]) ? relays() : List.of();
            case "getId" -> "nexus-system";
            default -> null;
        });
        final SectorEntityToken relay = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
            case "getMemoryWithoutUpdate" -> relayMemory;
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            case "getId" -> "nexus-relay";
            case "isAlive" -> true;
            default -> null;
        });
        final CampaignFleetAPI actor = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
            case "isAlive" -> true;
            case "getContainingLocation" -> system;
            case "getLocation" -> position;
            default -> null;
        });
        final CampaignFleetAPI nexus = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
            case "isAlive" -> true;
            case "getStarSystem", "getContainingLocation" -> system;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
            case "getMemoryWithoutUpdate" -> global;
            case "getPersistentData" -> campaign;
            default -> null;
        });
        final Mission mission = new Mission();

        Fixture() {
            flags.put(REF, mission);
            flags.put("$pk_inProgress", true);
            flags.put("$core_pkNexus", "nexus-system");
            campaign.put("$core_pkNexus", nexus);
            var role = new RecoverAPlanetkiller.ImportanceData();
            role.entity = nexus;
            role.flag = "$pk_nexus";
            mission.getData(RecoverAPlanetkiller.Stage.GO_TO_NEXUS).important.add(role);
        }

        private List<SectorEntityToken> relays() {
            return List.of(relay);
        }

        private final class Mission extends RecoverAPlanetkiller {
            Stage stage = Stage.GO_TO_NEXUS;
            int calls;
            @Override public Object getCurrentStage() { return stage; }
            @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memories) {
                calls++;
                if (Boolean.TRUE.equals(Fixture.this.flags.get(COORDINATES))) stage = Stage.RECOVER_PK;
            }
        }
    }

    private static MemoryAPI memory(Map<String, Object> fields) {
        return proxy(MemoryAPI.class, (m, args) -> switch (m) {
            case "get", "getString" -> fields.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(fields.get(args[0]));
            case "set" -> fields.put((String) args[0], args[1]);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, m, args) -> {
            var value = result.apply(m.getName(), args);
            if (value != null) return value;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == float.class) return 0f;
            return null;
        }));
    }
}

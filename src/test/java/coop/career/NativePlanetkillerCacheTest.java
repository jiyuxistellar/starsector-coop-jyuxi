package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativePlanetkillerCacheTest {
    private FactoryAPI originalFactory;

    @BeforeEach void initializeMissionFactory() {
        originalFactory = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, (method, args) -> null));
    }

    @AfterEach void restoreFactory() { Global.setFactory(originalFactory); }

    @Test void claimRequiresTheExactSecuredCacheAndAnActorOnSite() {
        var f = new Fixture();
        assertNull(f.adapter.available(f.mission, f.actor));
        f.securing.put("$defenderFleetDefeated", true);
        f.securing.put("$defenderFleet", f.actor);
        assertNull(f.adapter.available(f.mission, f.actor));
        f.securing.remove("$defenderFleet");
        f.position.set(1000f, 0f);
        assertNull(f.adapter.available(f.mission, f.actor));
        f.position.set(0f, 0f);
        f.entities.add(f.newCache("ambiguous"));
        assertNull(f.adapter.available(f.mission, f.actor));
        f.entities.remove(1);
        assertSame(f.cache, f.adapter.available(f.mission, f.actor));
        assertFalse(f.adapter.begin("mission", f.mission, "A", f.actor, NativePlanetkillerCache.ACTION_PREFIX + "stale"));
        assertFalse(f.expired);
        assertFalse(f.flags.containsKey("$pk_recovered"));
    }

    @Test void nativeCompletionSurvivesAHostReloadAndGrantsOnlyTheRecordedGuest() {
        var f = new Fixture();
        f.securing.put("$defenderFleetDefeated", true);
        f.mission.interruptAfterCompletion = true;
        String option = NativePlanetkillerCache.action(f.cache);
        assertThrows(IllegalStateException.class, () -> f.adapter.begin("mission", f.mission, "A", f.actor, option));
        assertEquals(RecoverAPlanetkiller.Stage.COMPLETED, f.mission.stage);
        assertFalse(f.expired);
        assertTrue(f.adapter.pending("mission"));
        assertTrue(f.personal.cards("A").isEmpty());

        var reloaded = new NativePlanetkillerCache(f.sector, f.personal);
        reloaded.resume(Map.of("different-mission", f.mission));
        assertFalse(f.expired);
        reloaded.resume(Map.of("mission", f.mission));
        assertTrue(f.expired);
        assertTrue(f.flags.get("$pk_recovered") instanceof Boolean recovered && recovered);
        assertFalse(reloaded.pending("mission"));
        assertEquals(1, f.mission.transitions);
        assertFalse(reloaded.begin("other", f.mission, "B", f.actor, option));
        assertTrue(f.personal.cards("B").isEmpty());

        var card = f.personal.cards("A").get(0);
        assertEquals("该物品无法领取", f.personal.execute("B", card, "CLAIM"));
        assertEquals("已确认领取，正在核对到账", f.personal.execute("A", card, "CLAIM"));
        var effect = f.hostTransfers.pending("A").get(0);
        assertEquals(Items.PLANETKILLER, effect.item());
        var guestSave = new LinkedHashMap<String, Object>();
        assertEquals("APPLIED", new CareerTransfers(guestSave, "guest").apply("A", effect, f.actor));
        assertEquals("APPLIED", new CareerTransfers(guestSave, "guest").apply("A", effect, f.actor));
        f.hostTransfers.acknowledge("A", effect.id(), "APPLIED");
        f.personal.advance();
        reloaded.resume(Map.of("mission", f.mission));
        assertEquals(1, f.nativeAdds);
        assertEquals("已处理", f.personal.cards("A").get(0).state());
    }

    @Test void missingRecipientReceiptNeverAddsAnotherNativeUniqueItem() {
        var f = new Fixture();
        var effect = new CareerTransfers.Effect("known-pk", "A", "SPECIAL", Items.PLANETKILLER, "", 1);
        f.cargoCount = 1f;
        assertEquals("APPLIED", new CareerTransfers(new LinkedHashMap<>(), "A").apply("A", effect, f.actor));
        assertEquals(0, f.nativeAdds);
        f.cargoCount = 2f;
        assertEquals("REFUSED", new CareerTransfers(new LinkedHashMap<>(), "A").apply("A", effect, f.actor));
        assertEquals(0, f.nativeAdds);
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, Object> flags = new LinkedHashMap<>();
        final Map<String, Object> securing = new LinkedHashMap<>();
        final ArrayList<SectorEntityToken> entities = new ArrayList<>();
        final Vector2f position = new Vector2f();
        boolean expired;
        float cargoCount;
        int nativeAdds;
        CargoStackAPI stock;
        final StarSystemAPI system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
            case "getId" -> "old-cache-system";
            case "getAllEntities" -> entities;
            case "getEntityById" -> entities.stream().filter(entity -> args[0].equals(entity.getId())).findFirst().orElse(null);
            default -> null;
        });
        final SectorEntityToken cache = newCache("native-pk-cache");
        final MemoryAPI global = memory(flags);
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getQuantity" -> cargoCount;
            case "getStacksCopy" -> stock == null ? List.of() : List.of(stock);
            case "addSpecial" -> {
                assertEquals(new SpecialItemData(Items.PLANETKILLER, null), args[0]);
                cargoCount += (Float) args[1];
                nativeAdds++;
                stock = proxy(CargoStackAPI.class, (name, values) -> switch (name) {
                    case "isSpecialStack" -> true;
                    case "getSpecialDataIfSpecial" -> args[0];
                    case "getSize" -> cargoCount;
                    case "getCargo" -> cargoIdentity();
                    default -> null;
                });
                yield null;
            }
            default -> null;
        });
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class, (method, args) -> null);
        final CampaignFleetAPI actor = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "isAlive" -> true;
            case "getLocation" -> position;
            case "getContainingLocation" -> system;
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> global;
            case "getPersistentData" -> save;
            default -> null;
        });
        final Mission mission = new Mission();
        final CareerTransfers hostTransfers = new CareerTransfers(save, "host");
        final CareerEntitlements personal = new CareerEntitlements(save, hostTransfers, new NativeJanusConclusion(sector));
        final NativePlanetkillerCache adapter = new NativePlanetkillerCache(sector, personal);

        private CargoAPI cargoIdentity() { return cargo; }

        Fixture() {
            save.put("$core_pkSystem", system);
            flags.put("$core_pkSystem", "old-cache-system");
            flags.put("$pk_ref", mission);
            flags.put("$pk_inProgress", true);
            securing.put("$core_pkCache", true);
            entities.add(cache);
        }

        SectorEntityToken newCache(String id) {
            var siteMemory = memory(securing);
            return proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getContainingLocation" -> system;
                case "getCustomEntityType" -> Entities.HIDDEN_CACHE;
                case "getMemoryWithoutUpdate" -> siteMemory;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> !expired;
                case "isExpired" -> expired;
                case "setExpired" -> expired = (Boolean) args[0];
                default -> null;
            });
        }

        private final class Mission extends RecoverAPlanetkiller {
            Stage stage = Stage.RECOVER_PK;
            boolean interruptAfterCompletion;
            int transitions;

            @Override public Object getCurrentStage() { return stage; }

            @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memories) {
                assertEquals(Boolean.TRUE, Fixture.this.flags.get("$pk_recovered"));
                assertEquals(Boolean.TRUE, Fixture.this.flags.get("$pk_completed"));
                transitions++;
                stage = Stage.COMPLETED;
                flags.remove("$pk_ref");
                if (interruptAfterCompletion) throw new IllegalStateException("simulated interrupted completion");
            }
        }
    }

    private static MemoryAPI memory(Map<String, Object> fields) {
        return proxy(MemoryAPI.class, (method, args) -> switch (method) {
            case "get", "getString", "getFleet" -> fields.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(fields.get(args[0]));
            case "set" -> fields.put((String) args[0], args[1]);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (object, method, args) -> {
            var value = result.apply(method.getName(), args);
            if (value != null) return value;
            if (method.getReturnType() == boolean.class) return false;
            if (method.getReturnType() == float.class) return 0f;
            return null;
        }));
    }
}

package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant.Stage;
import static coop.career.NativeKnightOptions.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeKnightOptionsTest {
    @Test
    void twoExclusiveOutcomesUseDistinctNativeStagesAndRemainDistinctAfterRebuilding() {
        withFixture(f -> {
            f.mission.stage = Stage.CONTACT_BORNANEW;
            f.flags.put("$lke_contactBornanew", true);
            assertTrue(f.permits(ESCORT));
            assertTrue(f.permits(RELEASE));
            assertFalse(f.permits("lke_jethroDeadOut3a"));
            assertFalse(f.permits("lke_jethroDeadOut3b"));
            assertTrue(isBranchInput("lke_jethroDeadOut3a"));
            assertTrue(isBranchInput("lke_jethroDeadOut3b"));
            f.flags.put("$lke_foundBornanew", true);
            assertFalse(f.verified(ESCORT), "changing a flag without the original stage cannot confirm a choice");
            f.mission.stage = Stage.RETURN_TO_GILEAD;
            assertTrue(f.verified(ESCORT));
            assertFalse(f.verified(RELEASE));
            assertFalse(f.permits(RELEASE));

            var restored = new Fixture(new HashMap<>(f.flags));
            restored.mission.stage = Stage.RETURN_TO_GILEAD;
            assertTrue(restored.verified(ESCORT));
            assertFalse(restored.permits(RELEASE));
            return null;
        });
    }

    @Test
    void exactMarketReferenceAndNativeFlagsRequiredBeforeAndAfterCallback() {
        withFixture(f -> {
            f.mission.stage = Stage.GO_TO_MAZALOT;
            assertTrue(f.permits(CONTACT));
            assertFalse(permits(f.mission, f.sector, f.otherTarget, CONTACT));
            f.flags.put("$lke_ref", "replaced");
            assertFalse(f.permits(CONTACT));
            f.flags.put("$lke_ref", f.mission);
            f.mission.stage = Stage.CONTACT_VIRENS;
            assertFalse(f.verified(CONTACT));
            f.flags.put("$lke_contactVirens", true);
            assertTrue(f.permits(FOLLOW_LEAD));
            assertTrue(f.permits(FOLLOW_RAID_LEAD));
            f.flags.put("$lke_gotVirensContactFreebie", true);
            assertTrue(f.verified(CONTACT));
            f.flags.put("$lke_contactBornanew", true);
            f.mission.stage = Stage.CONTACT_BORNANEW;
            assertFalse(f.verified(FOLLOW_LEAD));
            f.flags.remove("$lke_contactVirens");
            assertTrue(f.verified(FOLLOW_LEAD));
            assertTrue(f.verified(FOLLOW_RAID_LEAD));
            return null;
        });
    }

    @Test
    void fakeDeathDecisionUsesItsOwnNativeFlagWithoutReplayingRelease() {
        withFixture(f -> {
            f.mission.stage = Stage.CONTACT_BORNANEW;
            f.flags.put("$lke_contactBornanew", true);
            f.person = "virens";
            assertFalse(f.permits(RELEASE));
            f.person = "bornanew";
            assertTrue(f.permits(RELEASE));
            f.flags.put("$lke_foundBornanew2", true);
            f.mission.stage = Stage.RETURN_TO_GILEAD2;
            assertTrue(f.verified(RELEASE));
            assertFalse(f.verified(ESCORT));
            assertTrue(f.permits(SUBSTITUTION));
            assertFalse(f.verified(SUBSTITUTION));
            f.flags.put("$lke_helpedFakeBornanewDeath", true);
            assertFalse(f.permits(SUBSTITUTION));
            assertTrue(f.verified(SUBSTITUTION));
            return null;
        });
    }

    @Test
    void hostNativeInputRespectsPersistedGuestOwnerAndLeavesSoloInputAvailable() {
        withFixture(f -> {
            var host = new NativeCareerMissions(f.sector, "host", id -> true, () -> 1, () -> 1,
                    new CareerTransfers(f.save, "fixture"), null, (player, market) -> false);
            CareerBoard.table(f.save, "owners").put("mission", "guest");
            assertTrue(host.blocksNativeStoryChoice(f.sector, REF));
            assertFalse(CoopCareerIntel.blocksNativeStoryChoice(f.sector, RELEASE), "solo does not attach a channel");
            f.flags.put(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(f.sector, RELEASE));
            assertFalse(CoopCareerIntel.blocksNativeStoryChoice(f.sector, "unrelated"));
            CareerBoard.table(f.save, "owners").put("mission", "host");
            assertFalse(host.blocksNativeStoryChoice(f.sector, REF));
            return null;
        });
    }

    private static void withFixture(Function<Fixture,Object> operation) {
        var prior = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, method -> null));
        try {
            operation.apply(new Fixture(new HashMap<>()));
        } finally {
            Global.setFactory(prior);
        }
    }

    private static final class Fixture {
        final Map<String, Object> flags;
        final Map<String, Object> save = new HashMap<>();
        final Mission mission = new Mission();
        String person = "bornanew";
        final MarketAPI market = proxy(MarketAPI.class, method -> method.equals("getId") ? MARKET : null);
        final MarketAPI impostor = proxy(MarketAPI.class, method -> method.equals("getId") ? MARKET : null);
        final PersonAPI active = proxy(PersonAPI.class, method -> method.equals("getId") ? person : null);
        final SectorEntityToken target = proxy(SectorEntityToken.class, method -> switch (method) {
            case "getMarket" -> market;
            case "getActivePerson" -> active;
            default -> null;
        });
        final SectorEntityToken otherTarget = proxy(SectorEntityToken.class, method -> method.equals("getMarket") ? impostor : null);
        final EconomyAPI economy = proxy(EconomyAPI.class, method -> method.equals("getMarket") ? market : null);
        final MemoryAPI global;
        final SectorAPI sector;

        Fixture(Map<String, Object> flags) {
            this.flags = flags;
            flags.put("$lke_ref", mission);
            global = (MemoryAPI) Proxy.newProxyInstance(MemoryAPI.class.getClassLoader(), new Class<?>[]{MemoryAPI.class},
                    (obj, m, args) -> switch (m.getName()) {
                        case "get" -> flags.get(args[0]);
                        case "getBoolean" -> Boolean.TRUE.equals(flags.get(args[0]));
                        default -> null;
                    });
            sector = proxy(SectorAPI.class, method -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getEconomy" -> economy;
                default -> null;
            });
            save.put(NativeCareerMissions.REFERENCES, new HashMap<>(Map.of("mission", mission)));
        }

        boolean verified(String option) { return NativeKnightOptions.verified(mission, global, option); }
        boolean permits(String option) { return NativeKnightOptions.permits(mission, sector, target, option); }
    }

    private static final class Mission extends LuddicKnightErrant {
        Stage stage;
        @Override public Object getCurrentStage() { return stage; }
    }

    private static <T> T proxy(Class<T> type, Function<String,Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (obj, method, args) -> {
            var result = answer.apply(method.getName());
            if (result == null && method.getReturnType() == boolean.class) return false;
            return result;
        }));
    }
}

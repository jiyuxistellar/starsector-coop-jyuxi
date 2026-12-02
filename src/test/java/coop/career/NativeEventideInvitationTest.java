package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static coop.career.NativeEventideInvitation.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeEventideInvitationTest {
    @Test
    void eventideDeclineExecutesTheNativeFlagAndOnlyOneStageTransitionWithoutAHostDialog() {
        fixture(f -> {
            assertSame(f.market, available(f.sector, f.mission));
            assertTrue(decline(f.sector, f.mission));
            assertEquals(SwordOfEventide.Stage.COMPLETED, f.mission.stage);
            assertFalse(f.flags.containsKey(COMPLETE));
            assertEquals(1, f.mission.calls);
            assertFalse(decline(f.sector, f.mission));
            assertEquals(1, f.mission.calls);
        });
    }

    @Test
    void refusalIsUnavailableWithDifferentReferenceMissingInviteOrEnteredParty() {
        fixture(f -> {
            f.flags.put(REF, "another native reference");
            assertFalse(decline(f.sector, f.mission));
            f.flags.put(REF, f.mission);
            f.marketFlags.clear();
            assertFalse(decline(f.sector, f.mission));
            f.marketFlags.put(INVITATION, true);
            f.flags.put(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_PARTY);
            assertFalse(decline(f.sector, f.mission));
            f.flags.remove(SwordOfEventide.SOE_MUSIC_STATE);
            f.mission.getData(SwordOfEventide.Stage.GO_TO_EVENTIDE).important.clear();
            assertFalse(decline(f.sector, f.mission));
            assertFalse(f.flags.containsKey(COMPLETE));
        });
    }

    @Test
    void activeHostDialogMustStillOfferRefusalAndGuestNativeInputIsGuarded() {
        fixture(f -> {
            f.option = "soe_toBallConnections";
            assertNull(available(f.sector, f.mission));
            f.option = "soe_arriveAttendNever";
            assertSame(f.market, available(f.sector, f.mission));
            assertFalse(CoopCareerIntel.blocksNativeStoryChoice(f.sector, f.option));
            f.flags.put(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(f.sector, "soe_arriveAttendNever"));
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(f.sector, "soe_deleteInvite"));
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(f.sector, "soe_arriveAttendNow"));
            assertFalse(CoopCareerIntel.blocksNativeStoryChoice(f.sector, "unrelated"));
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
        final Map<String, Object> marketFlags = new HashMap<>();
        final MemoryAPI global = memory(flags);
        final MemoryAPI marketMemory = memory(marketFlags);
        String option;
        final MarketAPI market = proxy(MarketAPI.class, (m, a) -> switch (m) {
            case "isInEconomy" -> true;
            case "getMemoryWithoutUpdate" -> marketMemory;
            default -> null;
        });
        final SectorEntityToken target = proxy(SectorEntityToken.class, (m, a) -> m.equals("getMarket") ? market : null);
        final OptionPanelAPI options = proxy(OptionPanelAPI.class, (m, a) -> m.equals("hasOption") && a[0].equals(option));
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (m, a) -> switch (m) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> options;
            default -> null;
        });
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class,
                (m, a) -> m.equals("getCurrentInteractionDialog") && option != null ? dialog : null);
        final EconomyAPI economy = proxy(EconomyAPI.class,
                (m, a) -> m.equals("getMarket") && MARKET.equals(a[0]) ? market : null);
        final SectorAPI sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
            case "getMemoryWithoutUpdate" -> global;
            case "getEconomy" -> economy;
            case "getCampaignUI" -> ui;
            default -> null;
        });
        final Mission mission = new Mission();

        Fixture() {
            flags.put(REF, mission);
            marketFlags.put(INVITATION, true);
            var role = new SwordOfEventide.ImportanceData();
            role.market = market;
            role.flag = INVITATION;
            mission.getData(SwordOfEventide.Stage.GO_TO_EVENTIDE).important.add(role);
        }

        private final class Mission extends SwordOfEventide {
            Stage stage = Stage.GO_TO_EVENTIDE;
            int calls;
            @Override public Object getCurrentStage() { return stage; }
            @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memories) {
                calls++;
                if (Boolean.TRUE.equals(Fixture.this.flags.remove(COMPLETE))) {
                    stage = Stage.COMPLETED;
                    result = new HubMissionResult();
                    result.success = true;
                    ending = true;
                }
            }
        }
    }

    private static MemoryAPI memory(Map<String, Object> fields) {
        return proxy(MemoryAPI.class, (m, args) -> switch (m) {
            case "get" -> fields.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(fields.get(args[0]));
            case "contains" -> fields.containsKey(args[0]);
            case "set" -> fields.put((String) args[0], args[1]);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, m, args) -> {
            Object value = result.apply(m.getName(), args);
            return value == null && m.getReturnType() == boolean.class ? false : value;
        }));
    }
}

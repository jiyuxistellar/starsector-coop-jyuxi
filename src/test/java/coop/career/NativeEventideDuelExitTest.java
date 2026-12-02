package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.awt.Color;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeEventideDuelExitTest {
    private FactoryAPI oldFactory;
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private Fixture f;

    @BeforeEach
    void setUp() {
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> method.equals("getColor") ? Color.WHITE : null));
        f = new Fixture();
        Global.setSector(f.sector);
        f.bindMission();
    }

    @AfterEach
    void restore() {
        Global.setSector(oldSector);
        Global.setFactory(oldFactory);
        Global.setSettings(oldSettings);
    }

    @Test
    void nativeInvitationRefusalReadsBackSuccessAfterTheGameClearsItsTrigger() {
        f.open = false;
        f.global.unset(SwordOfEventide.SOE_MUSIC_STATE);
        assertTrue(NativeEventideInvitation.decline(f.sector, f.mission));
        assertTrue(f.mission.getResult().success);
        assertFalse(f.global.contains(NativeEventideInvitation.COMPLETE));
        assertFalse(NativeEventideInvitation.decline(f.sector, f.mission));
    }

    @Test
    void assignedGuestMayUseOnlyTheCurrentlyOfferedStockDeparture() {
        var exit = new NativeEventideDuelExit(f.sector);
        for (String denied : List.of("host", "A", "C")) {
            assertFalse(exit.begin("scene", f.mission, denied, f.dialog));
        }
        f.option = "soe_duelStart";
        assertFalse(exit.begin("scene", f.mission, "B", f.dialog));
        f.option = NativeEventideDuelExit.OPTION;
        f.open = false;
        assertFalse(exit.begin("scene", f.mission, "B", f.dialog));
        f.open = true;
        assertTrue(exit.begin("scene", f.mission, "B", f.dialog));
        assertEquals(1, f.departures);
        assertEquals(1, f.musicStops);
        assertEquals(SwordOfEventide.Stage.COMPLETED, f.mission.getCurrentStage());
        assertTrue(f.mission.getResult().success);
        assertFalse(f.global.contains(NativeEventideInvitation.COMPLETE));
        assertFalse(f.global.contains("$soe_playerWonDuel"));
        assertFalse(f.global.contains("$soe_playerLostDuel"));
        assertFalse(exit.pending("scene"));
        assertEquals("已确认从原生决斗离场", exit.note("scene"));
        assertFalse(exit.begin("scene", f.mission, "B", f.dialog));
    }

    @Test
    void interruptedCallIsResolvedReadOnlyAgainstTheOriginalNativeMission() {
        var exit = new NativeEventideDuelExit(f.sector);
        f.interrupt = true;
        assertThrows(IllegalStateException.class, () -> exit.begin("scene", f.mission, "B", f.dialog));
        assertTrue(exit.pending("scene"));
        assertTrue(exit.locksOwner("scene", f.mission));
        var replacement = new Mission();
        replacement.setCurrentStage(SwordOfEventide.Stage.COMPLETED, null, null);
        var restored = new NativeEventideDuelExit(f.sector);
        restored.reconcile("scene", replacement);
        assertTrue(restored.pending("scene"));

        f.open = false;
        var transfers = new CareerTransfers(f.save, "eventide");
        var controller = new NativeCareerMissions(f.sector, "host", player -> false, () -> 1, () -> 1,
                transfers, new CareerEntitlements(f.save, transfers, null), (player, market) -> false);
        controller.scan();
        assertFalse(restored.pending("scene"));
        assertEquals(1, f.departures);
        assertEquals(1, f.musicStops);
    }

    @Test
    void aLaterNativeVictoryCannotProveAnInterruptedWithdrawal() {
        var exit = new NativeEventideDuelExit(f.sector);
        f.interruptBeforeDeparture = true;
        assertThrows(IllegalStateException.class, () -> exit.begin("scene", f.mission, "B", f.dialog));
        f.mission.callEvent("soeFightWin", f.dialog, List.of(new Token("postDuel", TokenType.LITERAL)), Map.of());
        f.mission.setCurrentStage(SwordOfEventide.Stage.COMPLETED, null, null);
        assertTrue(f.mission.getResult().success);
        exit.reconcile("scene", f.mission);
        assertTrue(exit.pending("scene"));
        assertEquals(0, f.musicStops);
    }

    @Test
    void liveNativeDuelAndItsResultBlockNewOwnershipWithoutPersistingTheTransientLock() {
        var exit = new NativeEventideDuelExit(f.sector);
        f.transientDuel = true;
        f.global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_DUEL);
        assertTrue(exit.locksOwner("scene", f.mission));
        assertFalse(exit.begin("scene", f.mission, "B", f.dialog));
        f.global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_POST_DUEL);
        assertTrue(exit.locksOwner("scene", f.mission));
        f.transientDuel = false;
        assertFalse(exit.locksOwner("scene", f.mission));
        f.global.set(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        for (var option : List.of("soe_duelAccept", "soe_duelStart", "soe_duelPrepStudied", "soe_fightWinPrevail",
                "soe_fightLoseLeave", NativeEventideDuelExit.OPTION)) {
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(f.sector, option));
        }
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI marketMemory = ApiProxies.memory(new HashMap<>());
        String option = NativeEventideDuelExit.OPTION;
        boolean open = true;
        boolean interrupt;
        boolean interruptBeforeDeparture;
        boolean transientDuel;
        int departures;
        int musicStops;
        Mission mission;
        final MarketAPI market = proxy(MarketAPI.class, (method, args) -> switch (method) {
            case "isInEconomy" -> true;
            case "getMemoryWithoutUpdate" -> marketMemory;
            default -> null;
        });
        final SectorEntityToken target = proxy(SectorEntityToken.class, (method, args) -> method.equals("getMarket") ? market : null);
        final EconomyAPI economy = proxy(EconomyAPI.class,
                (method, args) -> method.equals("getMarket") && NativeEventideInvitation.MARKET.equals(args[0]) ? market : null);
        final OptionPanelAPI options = proxy(OptionPanelAPI.class,
                (method, args) -> method.equals("hasOption") ? args[0].equals(option) : null);
        final InteractionDialogPlugin plugin = (InteractionDialogPlugin) Proxy.newProxyInstance(
                InteractionDialogPlugin.class.getClassLoader(), new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class},
                (self, method, args) -> {
                    if (method.getName().equals("optionSelected")) depart(args[1]);
                    return ProxyDefaults.defaultValue(method.getReturnType());
                });
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> options;
            case "getPlugin" -> plugin;
            default -> null;
        });
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class,
                (method, args) -> method.equals("getCurrentInteractionDialog") && open ? dialog : null);
        final IntelManagerAPI manager = proxy(IntelManagerAPI.class, (method, args) -> method.equals("getIntel") ? List.of() : null);
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getEconomy" -> economy;
            case "getCampaignUI" -> ui;
            case "getIntelManager" -> manager;
            case "hasTransientScript" -> transientDuel;
            default -> null;
        });

        void bindMission() {
            mission = new Mission();
            mission.trackMusic(() -> musicStops++);
            var role = new SwordOfEventide.ImportanceData();
            role.market = market;
            role.memory = marketMemory;
            role.flag = NativeEventideInvitation.INVITATION;
            mission.getData(SwordOfEventide.Stage.GO_TO_EVENTIDE).important.add(role);
            marketMemory.set(NativeEventideInvitation.INVITATION, true);
            global.set(NativeEventideInvitation.REF, mission);
            global.set("$soe_inProgress", true);
            global.set(SwordOfEventide.SOE_MUSIC_STATE, SwordOfEventide.SOE_STATE_PRE_DUEL);
            save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("scene", mission)));
            CareerBoard.table(save, "owners").put("scene", "B");
        }

        void depart(Object stockOption) {
            assertEquals(NativeEventideDuelExit.OPTION, stockOption);
            if (interruptBeforeDeparture) throw new IllegalStateException("interrupted before native departure");
            departures++;
            mission.callEvent("soeDuelPrepLeaveEnd", dialog,
                    List.of(new Token("cleanUpMusicPlayer", TokenType.LITERAL)), Map.of());
            global.set(NativeEventideInvitation.COMPLETE, true);
            mission.callEvent("soeDuelPrepLeaveEnd", dialog,
                    List.of(new Token("updateStage", TokenType.LITERAL)), Map.of());
            if (interrupt) throw new IllegalStateException("interrupted after the native departure");
        }
    }

    private static final class Mission extends SwordOfEventide {
        Mission() {
            currentStage = Stage.GO_TO_EVENTIDE;
            addSuccessStages(Stage.COMPLETED);
            setStageOnGlobalFlag(Stage.COMPLETED, NativeEventideInvitation.COMPLETE);
            setRepFactionChangesNone();
            setRepPersonChangesNone();
        }

        void trackMusic(Runnable stopped) {
            player = new SOEMusicPlayer() {
                @Override public void stop() { stopped.run(); }
            };
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = result.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}

package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.combat.CoopBattleBridge;
import coop.net.*;
import coop.rewards.CoopSharedRewardService;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Real guest permit, native reward wrappers and callbacks; no real game clients or combat engine. */
class CoopGuestSoloNative293Test {
    @BeforeAll static void initialize() throws Exception { CoopD11BDRecoveryTest.initialize(); }
    static final class Net extends CoopNetService {
        final CoopConnectionRole role; final String id; final List<CoopMessages.Message> sent = new ArrayList<>();
        Net(CoopConnectionRole role, String id) { this.role = role; this.id = id; }
        public CoopConnectionRole role() { return role; }
        public boolean isConnected() { return true; }
        public void send(CoopMessages.Message message) { sent.add(message.withSenderId(id)); }
        public boolean sendToPeerIfConnected(String player, CoopMessages.Message message) { send(message); return true; }
    }
    static void set(Object object, String name, Object value) throws Exception {
        var field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
    static Object get(Object object, String name) throws Exception {
        var field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    @TestFactory Collection<DynamicTest> everyGuestSeatKeepsNativeRecoveryLootAndExit() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) for (int seat = 1; seat < count; seat++)
            for (boolean recover : List.of(false, true)) {
                int players = count, owner = seat;
                cases.add(DynamicTest.dynamicTest(players + "p solo " + "HABC".charAt(owner)
                        + (recover ? " recover" : " decline recovery"), () -> nativeSequence(players, owner, recover)));
            }
        return cases;
    }
    void nativeSequence(int count, int seat, boolean recover) throws Exception {
        try (var world = new CoopD11BDRecoveryTest.World()) {
            var host = new CoopSessionState(); host.startHost("H");
            var guests = new ArrayList<CoopSessionState>();
            for (int i = 1; i < count; i++) {
                var guest = new CoopSessionState(); guest.startGuest("" + "HABC".charAt(i));
                host.hostAcceptGuest(new CoopPlayerInfo(guest.localPlayerId(), guest.localName()), 3);
                String sid = host.hostAcceptHandshakeForPeer(guest.localPlayerId());
                guest.guestAcceptLobby(host.provisionalLobbyId(), new CoopPlayerInfo(host.localPlayerId(), "H"));
                guest.guestAcceptHandshake(sid, host.peerRegistry().find(guest.localPlayerId()).orElseThrow().peerSessionId());
                guest.recordSeedLock(123, "seed", "fingerprint");
                guests.add(guest);
            }
            host.recordSeedLock(123, "seed", "fingerprint");
            var local = guests.get(seat - 1);
            var hostNet = new Net(CoopConnectionRole.HOST, host.localPlayerId());
            var guestNet = new Net(CoopConnectionRole.GUEST, local.localPlayerId());
            var hostRewards = new CoopSharedRewardService(hostNet, host);
            String permit = hostRewards.authorizeBattle("npc", local.localPlayerId(), Set.of(local.localPlayerId()));
            var rewards = new CoopSharedRewardService(guestNet, local);
            for (var message : hostNet.sent) rewards.handle(message);
            assertTrue(rewards.ownsRewardPermit(permit));
            var selected = new AtomicReference<List<FleetMemberAPI>>();
            var picker = new AtomicReference<FleetMemberPickerListener>();
            var loot = new AtomicReference<CoreInteractionListener>();
            var lootOpens = new AtomicInteger(); var lootClosed = new AtomicInteger(); var exits = new AtomicInteger();
            var showing = new AtomicBoolean(true);
            var visual = api(VisualPanelAPI.class, (m, a) -> {
                if (m.equals("showLoot")) { lootOpens.incrementAndGet(); loot.set((CoreInteractionListener) a[a.length - 1]); }
                return null;
            });
            var memory = coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId", "npc")));
            var target = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getId" -> "npc";
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            var real = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> world.menu;
                case "getInteractionTarget" -> target;
                case "getVisualPanel" -> visual;
                case "showFleetMemberRecoveryDialog" -> { picker.set((FleetMemberPickerListener) a[a.length - 1]); yield null; }
                case "dismiss" -> { showing.set(false); exits.incrementAndGet(); yield null; }
                default -> null;
            });
            var fleet = (CampaignFleetAPI) Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                    new Class<?>[]{CampaignFleetAPI.class}, (p, m, a) -> m.getName().equals("getBattle")
                            ? world.battle : m.invoke(world.player, a));
            var ui = api(CampaignUIAPI.class, (m, a) -> m.equals("getCurrentInteractionDialog") && showing.get() ? real : null);
            Global.setSector(api(SectorAPI.class, (m, a) -> switch (m) {
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> world.saved;
                case "getCampaignUI" -> ui;
                default -> null;
            }));
            var pause = new CoopSharedPauseCoordinator();
            try (var bridge = new CoopBattleBridge(guestNet, local, () -> 1_000L, pause)) {
                set(bridge, "rewards", rewards); set(bridge, "permittedGuestSoloFleetId", "npc");
                set(bridge, "permittedGuestSoloPermit", permit); set(bridge, "permittedGuestSoloUntil", Long.MAX_VALUE);
                var begin = CoopBattleBridge.class.getDeclaredMethod("beginLocalBattle",
                        com.fs.starfarer.api.combat.CombatEngineAPI.class, CoopMessages.BattleKind.class, String.class, List.class);
                begin.setAccessible(true); begin.invoke(bridge, null, CoopMessages.BattleKind.PLAYER, "enemy", List.of("npc"));
                assertEquals("", get(bridge, "permittedGuestSoloFleetId"));
                assertEquals(permit, ((Map<?, ?>) get(bridge, "soloRewardPermits")).get(world.battle));
                set(bridge, "localBattleActive", false);
                assertFalse(bridge.onSharedGuestSettlement(real, null), "guest singleton must reach native recovery and salvage");
                assertEquals(Set.of(local.localPlayerId()), bridge.rewardPlayers(real));
                var worldContinues = CoopBattleBridge.class.getMethod("continuesWorldForGuestEncounter", InteractionDialogAPI.class);
                assertEquals(true, worldContinues.invoke(bridge, real), "post-combat native recovery must not freeze the absent host's world");
                var foreignBattle = api(BattleAPI.class, (m, a) -> null);
                var foreignContext = api(FleetEncounterContextPlugin.class, (m, a) -> m.equals("getBattle") ? foreignBattle : null);
                var foreignPlugin = api(InteractionDialogPlugin.class, (m, a) -> m.equals("getContext") ? foreignContext : null);
                var foreignDialog = api(InteractionDialogAPI.class, (m, a) -> m.equals("getPlugin") ? foreignPlugin : null);
                assertEquals(false, worldContinues.invoke(bridge, foreignDialog), "unrelated native dialogs retain normal pause policy");
                assertFalse(bridge.blockSharedGuestSettlementOption(real, OptionId.RECOVERY_SELECT));
                var wrapped = CoopNativeRewardHooks.bind(world.menu, real);
                var hull = world.ship("solo-recovered", false, false);
                CoopNativeRewardHooks.run(world.menu, real, rewards, Set.of(local.localPlayerId()),
                        OptionId.RECOVERY_SELECT, permit, () -> wrapped.showFleetMemberRecoveryDialog("Recover",
                                new ArrayList<>(List.of(hull)), new FleetMemberPickerListener() {
                                    public void pickedFleetMembers(List<FleetMemberAPI> ships) { assertEquals(permit, rewards.currentCapturePermit()); selected.set(ships); world.owned.addAll(ships); }
                                    public void cancelledFleetMemberPicking() { assertEquals(permit, rewards.currentCapturePermit()); selected.set(List.of()); }
                                }));
                assertNotNull(picker.get()); assertNull(selected.get()); assertTrue(CoopRewardUiGuard.active(real));
                if (recover) picker.get().pickedFleetMembers(List.of(hull)); else picker.get().cancelledFleetMemberPicking();
                assertEquals(recover ? List.of(hull) : List.of(), selected.get());
                assertEquals(recover ? List.of(hull) : List.of(), world.owned);
                assertFalse(CoopRewardUiGuard.active(real));
                CoopNativeRewardHooks.run(world.menu, real, rewards, Set.of(local.localPlayerId()),
                        OptionId.CONTINUE_LOOT, permit, () -> wrapped.getVisualPanel().showLoot("Loot", world.cargo, true, () -> { assertEquals(permit, rewards.currentCapturePermit()); lootClosed.incrementAndGet(); }));
                assertEquals(1, lootOpens.get()); assertEquals(0, lootClosed.get()); assertTrue(CoopRewardUiGuard.active(real));
                loot.get().coreUIDismissed(); assertEquals(1, lootClosed.get()); assertFalse(CoopRewardUiGuard.active(real));
                CoopNativeRewardHooks.run(world.menu, real, rewards, Set.of(local.localPlayerId()), OptionId.LEAVE, permit, wrapped::dismiss);
                assertFalse(showing.get()); assertEquals(1, exits.get());
                assertEquals(0, world.pools(), "a sole guest keeps native cargo/ship choices, without a shared reward pool");
                assertEquals("", rewards.currentCapturePermit(), "native callback scope must be restored after exit");
                String sharedPermit = hostRewards.authorizeBattle("npc", local.localPlayerId(), Set.of(local.localPlayerId(), host.localPlayerId()));
                for (var message : hostNet.sent) rewards.handle(message);
                ((Map<com.fs.starfarer.api.campaign.BattleAPI, String>) get(bridge, "soloRewardPermits")).put(world.battle, sharedPermit);
                assertEquals(false, worldContinues.invoke(bridge, real), "host-participating native encounters retain their world hold");
            }
        }
    }
}

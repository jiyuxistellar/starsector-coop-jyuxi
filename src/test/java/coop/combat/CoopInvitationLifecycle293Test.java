package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite real bridge/coordinator regressions; native callbacks are observable API doubles. */
class CoopInvitationLifecycle293Test {
    final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() { settings.setup(); }
    @AfterEach void restore() { settings.reset(); }

    @TestFactory Collection<DynamicTest> spectatorKeepsItsFleetWhenTheHostRejectsAnOccupiedTarget() {
        var cases = new ArrayList<DynamicTest>();
        for (boolean wrapped : List.of(false, true)) for (boolean ongoing : List.of(false, true))
            cases.add(DynamicTest.dynamicTest("wrapped=" + wrapped + " ongoingNpcEngagement=" + ongoing,
                    () -> rejectProvisionalSpectator(wrapped, ongoing)));
        return cases;
    }

    private void rejectProvisionalSpectator(boolean wrapped, boolean ongoing) {
        var previousSector = Global.getSector();
        var events = new ArrayList<String>();
        AtomicReference<BattleAPI> playerBattle = new AtomicReference<>();
        AtomicReference<BattleAPI> targetBattle = new AtomicReference<>();
        var fleetData = api(FleetDataAPI.class, (name, args) -> switch (name) {
            case "getMembersListCopy" -> List.of();
            case "syncIfNeeded" -> { events.add("syncRoster"); yield null; }
            default -> null;
        });
        var player = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getBattle" -> playerBattle.get();
            case "getFleetData" -> fleetData;
            default -> null;
        });
        var target = api(CampaignFleetAPI.class, (name, args) -> name.equals("getBattle") ? targetBattle.get() : null);
        var battle = api(BattleAPI.class, (name, args) -> switch (name) {
            case "isInvolved" -> args[0] == player || args[0] == target;
            case "getPlayerCombined" -> player;
            case "getNonPlayerCombined" -> target;
            case "getPlayerSide", "getSideOne" -> List.of(player);
            case "leave" -> {
                assertSame(player, args[0]); assertEquals(false, args[1]);
                playerBattle.set(null); events.add("returnPlayerShips"); yield null;
            }
            case "finish" -> {
                assertEquals(BattleAPI.BattleSide.NO_JOIN, args[0]); assertEquals(false, args[1]);
                events.add("neutralFinish"); yield null;
            }
            default -> null;
        });
        playerBattle.set(battle);
        targetBattle.set(battle);
        Global.setSector(api(SectorAPI.class, (name, args) -> name.equals("getPlayerFleet") ? player : null));
        try {
            class Contact extends com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl {
                Contact() { context.setBattle(battle); ongoingBattle = ongoing; }
                void hostile(boolean state) { context.setEngagedInHostilities(state); }
            }
            var nativeDialog = new Contact();
            InteractionDialogPlugin plugin = wrapped ? new CoopFleetInteractionDialogWrapper(nativeDialog,
                    (d, id, option, source) -> false) : nativeDialog;
            var dialog = api(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getPlugin" -> plugin;
                case "getInteractionTarget" -> target;
                default -> null;
            });
            nativeDialog.hostile(true);
            assertFalse(CoopFleetInteractionDialogWrapper.prepareRejectedDismissal(dialog, player));
            nativeDialog.hostile(false);
            targetBattle.set(null);
            assertFalse(CoopFleetInteractionDialogWrapper.prepareRejectedDismissal(dialog, player));
            assertTrue(events.isEmpty());
            targetBattle.set(battle);
            assertTrue(CoopFleetInteractionDialogWrapper.prepareRejectedDismissal(dialog, player));
            assertTrue(CoopFleetInteractionDialogWrapper.prepareRejectedDismissal(dialog, player));
            assertEquals(ongoing ? List.of("returnPlayerShips")
                    : List.of("returnPlayerShips", "neutralFinish", "syncRoster"), events);
        } finally {
            Global.setSector(previousSector);
        }
    }

    static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        var method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true); return method.invoke(target, args);
    }
    static final class View implements AutoCloseable {
        final CoopBattleBridge bridge;
        final InteractionDialogAPI dialog;
        final CoopFleetInteractionDialogWrapper wrapper;
        final CoopD11BFContinuationTest.Menu menu;
        boolean left,done,noopLeave,noopFinish,noopDismiss;
        int leaves,finishes,dismissals;
        Runnable onLeave;
        final AtomicBoolean showing = new AtomicBoolean(true);
        final SectorAPI sector;
        final Set<Object> options = new LinkedHashSet<>(List.of(OptionId.ENGAGE, OptionId.LEAVE));
        View(End local, Rig room) {
            bridge = CoopD11BQPursuitTest.fresh(local, room);
            var battle = api(BattleAPI.class, (m, a) -> switch(m) {
                case "isInvolved","isPlayerInvolved" -> !left;
                case "isDone" -> done;
                case "leave" -> {leaves++;if(!noopLeave)left=true;if(onLeave!=null)onLeave.run();yield null;}
                case "finish" -> {finishes++;if(!noopFinish)done=true;yield null;}
                default -> null;
            });
            var location = api(LocationAPI.class, (m, a) -> m.equals("getId") ? "origin" : null);
            var at = new Vector2f(20, 30);
            var player = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getLocation" -> at;
                case "getContainingLocation" -> location;
                case "isHostileTo" -> true;
                default -> null;
            });
            var memory = coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId", "npc")));
            var enemy = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getId" -> "npc";
                case "getBattle" -> battle;
                case "getMemoryWithoutUpdate" -> memory;
                case "isHostileTo" -> true;
                default -> null;
            });
            menu = new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,
                    (m, a) -> m.equals("getBattle") ? battle : null));
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "hasOption" -> options.contains(a[0]);
                case "getSavedOptionList" -> new ArrayList<>(options);
                case "clearOptions" -> { options.clear(); yield null; }
                case "addOption" -> { options.add(a[1]); yield null; }
                case "restoreSavedOptions" -> { options.addAll((List<?>) a[0]); yield null; }
                default -> null;
            });
            var plugin = new AtomicReference<InteractionDialogPlugin>();
            dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> plugin.get();
                case "setPlugin" -> { plugin.set((InteractionDialogPlugin) a[0]); yield null; }
                case "getInteractionTarget" -> enemy;
                case "getOptionPanel" -> panel;
                case "dismiss" -> { dismissals++;if(!noopDismiss)showing.set(false); yield null; }
                default -> null;
            });
            wrapper = CoopFleetInteractionCampaignPlugin.wrap(bridge, menu);
            plugin.set(wrapper); wrapper.attachExisting(dialog);
            var ui = api(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> showing.get() ? dialog : null;
                case "isShowingDialog" -> showing.get();
                default -> null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getPlayerFleet" -> player;
                case "getCampaignUI" -> ui;
                case "getPersistentData" -> room.saved;
                default -> null;
            });
        }
        void show() { Global.setSector(sector); }
        void cancelled() throws Exception {
            assertFalse(showing.get(), "accepted partner must leave this native encounter");
            assertNull(get(bridge, "pendingEngage"));
            wrapper.advance(.016f); wrapper.advance(.016f);
            assertEquals(0, menu.calls, "cancelled native callbacks cannot enter combat later");
        }
        @Override public void close() { bridge.close(); }
    }
    static List<End> trim(Rig room, int count) {
        var all = room.ends;
        for (End absent : all.subList(count, all.size())) {
            room.h.session.removePeer(absent.id()); room.h.net.connected.remove(absent.id());
        }
        room.h.session.recordSeedLock(123, "seed", "fp");
        return all.subList(0, count);
    }
    static CoopMessages.Message message(Rig room, CoopBattleTransition transition, End actor,
                                       CoopMessages.BattleTransitionAction action, String reason) {
        return CoopMessages.battleTransition(room.h.session.sessionId(), 100, room.now.get(),
                transition.transitionId(), transition.battleId(), action, reason, "enemy", "Corvus", "npc")
                .withSenderId(actor.id());
    }
    static void hostOffer(View host, End origin) throws Exception {
        host.show();
        if (origin.net.role() == CoopConnectionRole.HOST) host.wrapper.optionSelected("Attack", OptionId.ENGAGE);
        else {
            set(host.bridge, "initialInitiatorTarget", "npc");
            set(host.bridge, "pendingEncounterInitiator", origin.id());
            set(host.bridge, "acceptedHostEntryDialog", host.dialog);
            set(host.bridge, "acceptedHostEntryTarget", "npc");
            set(host.bridge, "acceptedHostEntryOwner", origin.id());
            set(host.bridge, "acceptedHostEntryDeadline", Long.MAX_VALUE);
            host.bridge.refreshEncounterContinuation(host.dialog);
        }
    }

    @TestFactory Collection<DynamicTest> everyOrderedInvitationPairCancelsWithItsOrigin() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) for (int from = 0; from < count; from++)
            for (int to = 0; to < count; to++) if (from != to) {
                int players = count, origin = from, support = to;
                cases.add(DynamicTest.dynamicTest(players + "p " + "HABC".charAt(origin) + " invites "
                        + "HABC".charAt(support), () -> pairCancellation(players, origin, support)));
            }
        return cases;
    }
    void pairCancellation(int count, int originIndex, int supportIndex) throws Exception {
        try (var room = new Rig()) {
            var all = trim(room, count); End origin = all.get(originIndex), support = all.get(supportIndex);
            if (originIndex != 0 && supportIndex != 0) { delegatedCancellation(room, all, origin, support); return; }
            try (var host = new View(room.h, room); var peer = new View(originIndex == 0 ? support : origin, room)) {
                hostOffer(host, origin);
                var transition = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
                assertNotNull(transition);
                End guest = originIndex == 0 ? support : origin;
                peer.show();
                if (guest == origin) set(peer.bridge, "requestedGuestFleetId", "npc");
                var offered = room.h.net.wire.stream().filter(w -> (w.to().isEmpty() || w.to().equals(guest.id()))
                        && w.m().type() == CoopMessages.Type.BATTLE_TRANSITION
                        && CoopMessages.parseBattleTransition(w.m()).action() == CoopMessages.BattleTransitionAction.OFFER)
                        .map(Wire::m).reduce((a, b) -> b).orElseThrow();
                peer.bridge.handle(offered);
                if (guest != origin) assertTrue(peer.bridge.acceptBattleInvitation(transition.transitionId()));
                host.show();
                for (End remote : all.subList(1, all.size())) host.bridge.handle(message(room, transition, remote,
                        remote == guest ? CoopMessages.BattleTransitionAction.ACCEPT : CoopMessages.BattleTransitionAction.ABORT,
                        remote == guest ? "explicit join" : "participant declined battle invitation"));
                assertEquals(Set.of(guest.id()), transition.participantPlayerIds());
                assertEquals(0, host.menu.calls);
                room.now.addAndGet(60_002);
                if (originIndex == 0) call(host.bridge, "expirePendingPreEngageIfNeeded", new Class<?>[]{long.class}, room.now.get());
                else {
                    peer.show();
                    call(peer.bridge, "driveSharedTransitionInCombat", new Class<?>[]{long.class}, room.now.get());
                    var cancellation = guest.net.wire.stream().map(Wire::m)
                            .filter(m -> m.type() == CoopMessages.Type.BATTLE_TRANSITION
                                    && CoopMessages.parseBattleTransition(m).action() == CoopMessages.BattleTransitionAction.ABORT)
                            .reduce((a, b) -> b).orElseThrow();
                    host.show(); host.bridge.handle(cancellation);
                }
                assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
                host.cancelled();
                peer.show();
                for (Wire wire : new ArrayList<>(room.h.net.wire)) if ((wire.to().isEmpty() || wire.to().equals(guest.id()))
                        && wire.m().type() == CoopMessages.Type.BATTLE_TRANSITION
                        && CoopMessages.parseBattleTransition(wire.m()).action() == CoopMessages.BattleTransitionAction.ABORT)
                    peer.bridge.handle(wire.m());
                peer.cancelled();
                host.show(); host.bridge.handle(message(room, transition, guest, CoopMessages.BattleTransitionAction.ACCEPT, "late replay"));
                assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
                assertEquals(0, host.menu.calls);
            }
        }
    }
    void delegatedCancellation(Rig room, List<End> all, End origin, End support) throws Exception {
        try (var source = new View(origin, room); var partner = new View(support, room)) {
            source.show(); origin.co = (CoopDelegatedBattleCoordinator) call(source.bridge, "delegation", new Class<?>[0]);
            partner.show(); support.co = (CoopDelegatedBattleCoordinator) call(partner.bridge, "delegation", new Class<?>[0]);
            assertTrue(room.h.co.offer("npc", origin.id(), 1, "enemy", "Corvus"));
            for (End remote : all.subList(1, all.size())) { (remote == origin ? source : partner).show(); room.deliver(room.h, remote); }
            for (End remote : all.subList(1, all.size())) if (remote != origin) {
                partner.show(); remote.co.decide(room.invited(remote), remote == support); room.deliver(remote, room.h);
            }
            source.show(); room.deliver(room.h, origin);
            partner.show(); room.deliver(room.h, support);
            assertNotNull(origin.co.binding()); assertEquals(Set.of(origin.id(), support.id()), origin.co.binding().players());
            for (Wire wire : new ArrayList<>(support.net.wire)) if (wire.m().type() == CoopMessages.Type.BATTLE_TRANSITION)
                assertTrue(room.h.co.relayControl(wire.m()));
            source.show(); room.deliver(room.h, origin);
            assertEquals(CoopBattleTransition.Phase.ACCEPTED, ((CoopBattleTransition) get(source.bridge, "sharedBattleTransition")).phase());
            room.now.addAndGet(60_002);
            call(source.bridge, "expirePendingPreEngageIfNeeded", new Class<?>[]{long.class}, room.now.get());
            for (Wire wire : new ArrayList<>(origin.net.wire)) if (wire.m().type() == CoopMessages.Type.BATTLE_TRANSITION)
                assertTrue(room.h.co.relayControl(wire.m()));
            partner.show(); room.deliver(room.h, support); partner.cancelled();
            source.show(); room.deliver(room.h, origin); source.cancelled();
            assertNull(room.h.binding, "campaign host must not become a participant"); assertEquals(0, room.h.solo);
        }
    }

    @TestFactory Collection<DynamicTest> unansweredHostInvitationsNeverBecomeSoloOrStart() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) for (int accepted = 0; accepted <= count - 2; accepted++) {
            int players = count, confirmations = accepted;
            cases.add(DynamicTest.dynamicTest(players + "p unanswered with " + confirmations + " accepted",
                    () -> unanswered(players, confirmations)));
        }
        return cases;
    }
    void unanswered(int count, int accepted) throws Exception {
        try (var room = new Rig(); var host = new View(room.h, room)) {
            var all = trim(room, count); hostOffer(host, room.h);
            var transition = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
            for (int i = 1; i <= accepted; i++) host.bridge.handle(message(room, transition, all.get(i),
                    CoopMessages.BattleTransitionAction.ACCEPT, "explicit join"));
            room.now.addAndGet(60_002); host.show();
            call(host.bridge, "expirePendingPreEngageIfNeeded", new Class<?>[]{long.class}, room.now.get());
            assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
            assertEquals("", get(host.bridge, "hostSoloDeclinedBattleId"));
            assertTrue(room.h.net.wire.stream().noneMatch(w -> w.m().type() == CoopMessages.Type.BATTLE_TRANSITION
                    && CoopMessages.parseBattleTransition(w.m()).action() == CoopMessages.BattleTransitionAction.START));
            host.cancelled();
        }
    }
    @TestFactory Collection<DynamicTest> explicitRefusalStillLetsTheHostOriginUseNativeSolo() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) { int players = count;
            cases.add(DynamicTest.dynamicTest(players + "p explicit refusal", () -> {
                try (var room = new Rig(); var host = new View(room.h, room)) {
                    var all = trim(room, players); hostOffer(host, room.h);
                    var transition = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
                    for (End remote : all.subList(1, all.size())) host.bridge.handle(message(room, transition, remote,
                            CoopMessages.BattleTransitionAction.ABORT, "participant declined battle invitation"));
                    assertEquals(CoopBattleTransition.Phase.ABORTED, transition.phase());
                    assertEquals(transition.battleId(), get(host.bridge, "hostSoloDeclinedBattleId"));
                    assertTrue(host.showing.get(), "explicit refusal preserves initiator's native menu");
                    host.wrapper.advance(.016f); assertEquals(1, host.menu.calls);
                }
            }));
        }
        return cases;
    }

    @Test void hostRemainingInCorvusOffersTheBountyAtSmokAndOnlyThatSceneCanStart() throws Exception {
        try (var room = new Rig(); var host = new View(room.h, room)) {
            trim(room, 4);
            var targetSite = new AtomicReference<LocationAPI>();
            var target = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getId" -> "96ae";
                case "isAlive" -> true;
                case "getFleetData" -> api(FleetDataAPI.class, (op, argv) -> op.equals("getMembersListCopy")
                        ? List.of(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class, (method, ignored) ->
                                method.equals("getId") ? "smok-original" : null)) : null);
                case "getName" -> "Scuttle's Fleet";
                case "getContainingLocation" -> targetSite.get();
                default -> null;
            });
            var smok = api(LocationAPI.class, (m, a) -> switch (m) {
                case "getName" -> "Smok Star System";
                case "getFleets" -> List.of(target);
                default -> null;
            });
            targetSite.set(smok);
            var corvus = api(LocationAPI.class, (m,a) -> m.equals("getName") ? "Corvus Star System"
                    : m.equals("getFleets") ? List.of() : null);
            var hostFleet = api(CampaignFleetAPI.class, (m,a) -> m.equals("getContainingLocation") ? corvus : null);
            Global.setSector(api(SectorAPI.class, (m,a) -> switch (m) {
                case "getPlayerFleet" -> hostFleet;
                case "getAllLocations" -> List.of(corvus,smok);
                case "getPersistentData" -> room.saved;
                default -> null;
            }));
            host.bridge.handle(CoopMessages.battleInvite(room.h.session.sessionId(),41,1,false,"96ae",41)
                    .withSenderId(room.c.id()));
            call(host.bridge,"declineHostInvitation",new Class<?>[]{boolean.class},true);
            var invites = room.h.net.wire.stream().filter(w -> w.m().type() == CoopMessages.Type.DELEGATED_BATTLE)
                    .map(w -> CoopMessages.payload(w.m())).filter(payload -> "INVITE".equals(payload.optionalString("action",""))).toList();
            assertEquals(2,invites.size());
            for (var invite : invites) {
                assertEquals("Smok Star System",invite.requiredString("location"));
                assertEquals("96ae",invite.requiredString("target"));
            }
            assertSame(corvus,hostFleet.getContainingLocation());
            try (var support = new View(room.b,room)) {
                set(support.bridge,"sharedTransitionLocationName",invites.get(0).requiredString("location"));
                set(support.bridge,"localBattleLocationName","Smok Star System");
                ((List<String>)get(support.bridge,"sharedTransitionNpcFleetIds")).add("96ae");
                ((List<String>)get(support.bridge,"localBattleNpcFleetIds")).add("96ae");
                assertEquals(true,call(support.bridge,"matchesSharedTransitionScene",new Class<?>[0]));
                set(support.bridge,"localBattleLocationName","Corvus Star System");
                assertEquals(false,call(support.bridge,"matchesSharedTransitionScene",new Class<?>[0]));
                set(support.bridge,"localBattleLocationName","Smok Star System");
                ((List<String>)get(support.bridge,"localBattleNpcFleetIds")).clear();
                ((List<String>)get(support.bridge,"localBattleNpcFleetIds")).add("other");
                assertEquals(false,call(support.bridge,"matchesSharedTransitionScene",new Class<?>[0]));
            }
        }
    }

    @Test void occupiedTargetAfterHostAcceptsReleasesOnlyTheOriginalGuestBeforeOffer() throws Exception {
        try (var room = new Rig(); var host = new View(room.h, room); var guest = new View(room.a, room)) {
            trim(room, 3);
            host.show();
            var request = CoopMessages.battleInvite(room.h.session.sessionId(), 41, 1, false, "npc", 41)
                    .withSenderId(room.a.id());
            host.bridge.handle(request);
            set(host.bridge, "requestedHostFleetId", "");
            set(host.bridge, "initialInitiatorTarget", "npc");
            set(host.bridge, "pendingEncounterInitiator", room.a.id());
            room.h.net.wire.clear();
            host.bridge.handle(request);
            assertTrue(room.h.net.wire.isEmpty(), "a retransmission must not cancel the original invitation");
            host.bridge.handle(CoopMessages.battleInvite(room.h.session.sessionId(), 19, 1, false, "other", 19)
                    .withSenderId(room.b.id()));
            assertEquals(room.b.id(), room.h.net.wire.get(0).to());
            assertEquals(room.a.id(), get(host.bridge, "requestedHostInvitePlayerId"));
            room.h.net.wire.clear();
            set(guest.bridge, "requestedGuestInviteSeq", 41L);
            set(guest.bridge, "requestedGuestFleetId", "npc");
            var world = new CoopD11AORegressionTest.World();
            world.inBattle = true;
            var uiMessages = new ArrayList<String>();
            var ui = api(CampaignUIAPI.class, (m, a) -> {
                if (m.equals("showMessageDialog")) uiMessages.add((String) a[0]);
                return null;
            });
            assertEquals(false, call(host.bridge, "stageAcceptedRemoteJoin", new Class<?>[]{SectorAPI.class,
                    CampaignFleetAPI.class, CampaignFleetAPI.class, CampaignUIAPI.class, String.class, String.class},
                    world.sector, world.player, world.target, ui, "Smuggler", "npc"));
            assertSame(world.original, world.current[0]);
            assertEquals(1, uiMessages.size());
            assertTrue(uiMessages.get(0).contains("目标舰队已进入另一场战斗"));
            assertEquals("", get(host.bridge, "initialInitiatorTarget"));
            assertEquals("", get(host.bridge, "requestedHostInvitePlayerId"));
            assertEquals(1, room.h.net.wire.size());
            var cancel = room.h.net.wire.get(0);
            assertEquals(room.a.id(), cancel.to());
            guest.show();
            guest.bridge.handle(cancel.m());
            guest.cancelled();
            assertEquals("", get(guest.bridge, "requestedGuestFleetId"));
            assertEquals("", get(guest.bridge, "permittedGuestSoloFleetId"));
            host.show();
            host.bridge.handle(CoopMessages.battleInvite(room.h.session.sessionId(), 43, 1, false, "other", 43)
                    .withSenderId(room.b.id()));
            assertEquals("other", get(host.bridge, "requestedHostFleetId"));
        }
    }

    @TestFactory Collection<DynamicTest> earlySourceCancellationRequiresTheExactRequestOwnerSequenceAndTarget() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2, 3, 4)) for (int seat = 1; seat < count; seat++)
            for (boolean offered : List.of(false, true)) for (String mismatch : List.of("none", "sequence", "target", "owner")) {
                int players = count, origin = seat;
                cases.add(DynamicTest.dynamicTest(players + "p " + "HABC".charAt(origin)
                        + (offered ? " after OFFER " : " accepted before OFFER ") + mismatch,
                        () -> earlySourceCancellation(players, origin, offered, mismatch)));
            }
        return cases;
    }
    void earlySourceCancellation(int count, int seat, boolean offered, String mismatch) throws Exception {
        try (var room = new Rig(); var host = new View(room.h, room)) {
            var all = trim(room, count); End origin = all.get(seat); host.show();
            host.bridge.handle(CoopMessages.battleInvite(room.h.session.sessionId(), 41, 1, false, "npc", 41).withSenderId(origin.id()));
            assertEquals("npc", get(host.bridge, "requestedHostFleetId"));
            // The actual Join callback stages these fields and clears only the prompt target.
            set(host.bridge, "requestedHostFleetId", "");
            set(host.bridge, "initialInitiatorTarget", "npc");
            set(host.bridge, "pendingEncounterInitiator", origin.id());
            set(host.bridge, "acceptedHostEntryDialog", host.dialog);
            set(host.bridge, "acceptedHostEntryTarget", "npc");
            set(host.bridge, "acceptedHostEntryOwner", origin.id());
            set(host.bridge, "acceptedHostEntryDeadline", Long.MAX_VALUE);
            if (offered) host.bridge.refreshEncounterContinuation(host.dialog);
            var model = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
            assertEquals(offered, model != null);
            Object acceptedBefore = get(host.bridge, "acceptedHostEntryDialog");
            Object pendingBefore = get(host.bridge, "pendingPreEngageDialog");
            Object initiatorBefore = get(host.bridge, "pendingEncounterInitiator");
            End actor = mismatch.equals("owner") ? all.stream().filter(e -> e != origin && e != room.h).findFirst().orElse(room.h) : origin;
            host.bridge.handle(CoopMessages.battleInvite(room.h.session.sessionId(), 99, 1, true,
                    mismatch.equals("target") ? "other-npc" : "npc", mismatch.equals("sequence") ? 40 : 41).withSenderId(actor.id()));
            if (mismatch.equals("none")) {
                host.cancelled();
                assertNull(get(host.bridge, "acceptedHostEntryDialog"));
                assertEquals("", get(host.bridge, "pendingEncounterInitiator"));
                if (model != null) assertEquals(CoopBattleTransition.Phase.ABORTED, model.phase());
            } else {
                assertTrue(host.showing.get()); assertSame(acceptedBefore, get(host.bridge, "acceptedHostEntryDialog"));
                assertSame(pendingBefore, get(host.bridge, "pendingPreEngageDialog"));
                assertEquals(initiatorBefore, get(host.bridge, "pendingEncounterInitiator"));
                if (model != null) assertEquals(CoopBattleTransition.Phase.OFFERED, model.phase());
                assertEquals(0, host.menu.calls);
            }
        }
    }

    @TestFactory Collection<DynamicTest> delegatedPendingSourceCancellationAlsoRequiresTheExactRequest() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(3, 4)) for (int seat = 1; seat < count; seat++)
            for (String mismatch : List.of("none", "sequence", "target", "owner")) {
                int players = count, origin = seat;
                cases.add(DynamicTest.dynamicTest(players + "p pending " + "HABC".charAt(origin) + " " + mismatch, () -> {
                    try (var room = new Rig()) {
                        var all = trim(room, players); End source = all.get(origin);
                        assertTrue(room.h.co.offer("npc", source.id(), 41, "enemy", "Corvus"));
                        End actor = mismatch.equals("owner") ? all.stream().filter(e -> e != source && e != room.h).findFirst().orElseThrow() : source;
                        assertEquals(mismatch.equals("none"), room.h.co.cancelInvitationRequest(actor.id(),
                                mismatch.equals("target") ? "other-npc" : "npc", mismatch.equals("sequence") ? 40 : 41));
                        var journal = (Map<?, ?>) room.saved.get("coop.delegatedBattleJournal.v1");
                        assertEquals(mismatch.equals("none"), journal.keySet().stream().anyMatch(k -> k.toString().endsWith(":fault")));
                        assertNull(room.h.rewardPlayers); assertEquals(0, room.h.solo);
                    }
                }));
            }
        return cases;
    }

    @TestFactory Collection<DynamicTest> obsoleteJoinDialogsDismissWithoutAcceptOrDeclineCallbacks() {
        var cases = new ArrayList<DynamicTest>();
        for (String action : List.of("join", "decline", "advance")) cases.add(DynamicTest.dynamicTest(action, () -> {
            var joined = new AtomicInteger(); var declined = new AtomicInteger(); var dismissed = new AtomicInteger();
            var current = new AtomicBoolean(true);
            var options = api(OptionPanelAPI.class, (m, a) -> null);
            var text = api(TextPanelAPI.class, (m, a) -> null);
            var dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getOptionPanel" -> options;
                case "getTextPanel" -> text;
                case "dismiss" -> { dismissed.incrementAndGet(); yield null; }
                default -> null;
            });
            var prompt = new CoopBattleJoinDialog("A", "enemy", joined::incrementAndGet, declined::incrementAndGet, current::get);
            prompt.init(dialog); current.set(false);
            if (action.equals("advance")) prompt.advance(.016f);
            else prompt.optionSelected("", action.equals("join") ? CoopBattleJoinDialog.JOIN : CoopBattleJoinDialog.DECLINE);
            prompt.optionSelected("", CoopBattleJoinDialog.JOIN); prompt.advance(.016f);
            assertEquals(1, dismissed.get()); assertEquals(0, joined.get()); assertEquals(0, declined.get());
        }));
        return cases;
    }
}

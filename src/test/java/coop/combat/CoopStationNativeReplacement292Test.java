package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.compat.CoopStationMarketDialog;
import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real station wrapper and native FID entry, with the market command's plugin swap as an API boundary double. */
class CoopStationNativeReplacement292Test {
    final CoopAcceptedNativeEntry292Test nativeFixture = new CoopAcceptedNativeEntry292Test();
    @BeforeEach void setup() { nativeFixture.setup(); }
    @AfterEach void restore() { nativeFixture.restore(); }

    @TestFactory Collection<DynamicTest> acceptedStationAdmissionSurvivesTheNativeFleetPluginReplacement() {
        var cases = new ArrayList<DynamicTest>();
        for (int size : List.of(2, 3, 4)) {
            int players = size;
            cases.add(DynamicTest.dynamicTest(players + " players station-to-fleet handoff", () -> {
                try (var room = new Rig()) {
                    var all = List.of(room.h, room.a, room.b, room.c);
                    for (End absent : all.subList(players, all.size())) room.h.session.removePeer(absent.id());
                    var station = new CoopD11CEStationConsentTest.Station("host-local-station");
                    try (var host = new CoopAcceptedNativeEntry292Test.NativeUI(room, room.h, false, station)) {
                        host.target.set(station.token);
                        host.options.clear();
                        host.options.put("mktEngage", CoopAcceptedNativeEntry292Test.savedOption("mktEngage"));
                        host.options.put("mktGoBack", CoopAcceptedNativeEntry292Test.savedOption("mktGoBack"));
                        var nativeMarketCalls = new AtomicInteger();
                        var marketBoundary = new RuleBasedInteractionDialogPluginImpl() {
                            @Override public void advance(float amount) { }
                            @Override public void optionSelected(String text, Object option) {
                                assertEquals("mktEngage", option);
                                nativeMarketCalls.incrementAndGet();
                                host.target.set(host.enemy);
                                host.plugin.set(host.nativeDialog);
                                // MarketCMD constructs and initializes a straight-to-engage FID here.
                                // Execute the genuine native ENGAGE step, while keeping rendering outside this test.
                                host.nativeDialog.optionSelected("Native station engagement", OptionId.ENGAGE);
                                assertTrue(host.options.containsKey(OptionId.CONTINUE_INTO_BATTLE));
                            }
                        };
                        var market = new CoopStationMarketDialog(marketBoundary, host.bridge, host.dialog);
                        host.plugin.set(market);
                        host.show();
                        assertEquals("station-market:jangala", CoopStationFleetIdentity.id(host.enemy));
                        set(host.bridge, "initialInitiatorTarget", "station-market:jangala");
                        set(host.bridge, "pendingEncounterInitiator", room.a.id());
                        set(host.bridge, "acceptedHostEntryDialog", host.dialog);
                        set(host.bridge, "acceptedHostEntryTarget", "station-market:jangala");
                        set(host.bridge, "acceptedHostEntryOwner", room.a.id());
                        set(host.bridge, "acceptedHostEntryDeadline", Long.MAX_VALUE);
                        host.bridge.refreshEncounterContinuation(host.dialog);
                        var transition = (CoopBattleTransition) get(host.bridge, "sharedBattleTransition");
                        assertNotNull(transition);
                        assertEquals(players - 1, transition.participantPlayerIds().size());
                        assertEquals(0, nativeMarketCalls.get());
                        assertTrue(host.starts.isEmpty());
                        for (End participant : all.subList(1, players)) host.bridge.handle(CoopMessages.battleTransition(
                                room.h.session.sessionId(), 100, 1, transition.transitionId(), transition.battleId(),
                                CoopMessages.BattleTransitionAction.ACCEPT, "explicit station join", "station", "Corvus", "station-market:jangala")
                                .withSenderId(participant.id()));
                        assertEquals(CoopBattleTransition.Phase.ACCEPTED, transition.phase());
                        assertTrue(host.starts.isEmpty());
                        var offer = CoopStationAcceptedEntry290Test.continuationOffer(room, room.a);
                        String token = CoopMessages.payload(offer).requiredString("token");
                        host.bridge.handle(CoopD11BFContinuationTest.choice(room, room.a.id(), token, "ENGAGE"));
                        assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());
                        market.advance(.01f);
                        assertEquals(1, nativeMarketCalls.get(), "only one confirmed native market command is allowed");
                        var installed = assertInstanceOf(CoopFleetInteractionDialogWrapper.class, host.plugin.get());
                        assertSame(host.nativeDialog, installed.nativeDelegate());
                        host.bridge.refreshEncounterContinuation(host.dialog);
                        installed.advance(.01f);
                        assertEquals(1, host.starts.size(), "the accepted dialog must carry admission across the plugin swap to native startBattle");
                        assertSame(host.own, host.starts.get(0).getPlayerFleet());
                        assertSame(host.enemy, host.starts.get(0).getOtherFleet());
                        assertFalse(host.starts.get(0).objectivesAllowed, "native station battle configuration is retained");
                        host.bridge.handle(CoopD11BFContinuationTest.choice(room, room.a.id(), token, "ENGAGE"));
                        installed.advance(.01f);
                        assertEquals(1, host.starts.size());
                        assertEquals(1, nativeMarketCalls.get());
                        assertEquals(room.h.id(), transition.authorityPlayerId());
                        assertEquals(room.a.id(), get(host.bridge, "sharedEncounterInitiator"));
                    }
                }
            }));
        }
        return cases;
    }
}

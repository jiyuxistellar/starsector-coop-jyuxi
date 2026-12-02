package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import coop.time.CoopSharedPauseCoordinator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopParallelBattleInvitationTest {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() { settings.setup(); }
    @AfterEach void restore() { settings.reset(); }

    private CoopBattleBridge host(Rig r) throws Exception {
        r.h.session.recordSeedLock(123, "seed", "fp");
        var bridge = new CoopBattleBridge(r.h.net, r.h.session, r.now::get, new CoopSharedPauseCoordinator());
        set(bridge, "delegated", r.h.co);
        return bridge;
    }

    @Test void hostJoiningSpectatorInvitesOnlyThatFreePlayer() throws Exception {
        try (var r = new Rig()) {
            var bridge = host(r);
            String first = r.invite("first");
            r.active(first);
            var location = api(LocationAPI.class, (m, a) -> m.equals("getName") ? "Corvus" : null);
            var battle = api(BattleAPI.class, (m, a) -> m.equals("isInvolved") ? true : null);
            var player = api(CampaignFleetAPI.class, (m, a) -> m.equals("getContainingLocation") ? location : null);
            var target = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getBattle" -> battle;
                case "getId" -> "second";
                case "getName" -> "Ganymede";
                case "isHostileTo" -> true;
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (m, a) -> switch (m) {
                case "getPlayerFleet" -> player;
                case "getPersistentData" -> r.saved;
                default -> null;
            }));
            var dialog = api(InteractionDialogAPI.class, (m, a) -> m.equals("getInteractionTarget") ? target : null);
            set(bridge, "pendingEncounterInitiator", r.c.id());
            set(bridge, "acceptedHostEntryDialog", dialog);
            set(bridge, "acceptedHostEntryOwner", r.c.id());
            set(bridge, "acceptedHostEntryTarget", "second");
            r.h.net.wire.clear();
            assertTrue(bridge.onHostFleetEngageSelected(dialog, "Engage", OptionId.ENGAGE, "native"));
            var second = (CoopBattleTransition) get(bridge, "sharedBattleTransition");
            assertNotEquals(first, second.battleId());
            assertEquals(Set.of(r.c.id()), second.participantPlayerIds());
            assertEquals(Set.of(r.c.id()), r.h.net.wire.stream()
                    .filter(row -> row.m().type() == CoopMessages.Type.BATTLE_TRANSITION)
                    .map(Wire::to).collect(Collectors.toSet()));
            assertEquals(first, r.a.binding.battleId());
            assertEquals(first, r.b.binding.battleId());
            assertEquals(Set.of(r.a.id(), r.b.id()), r.a.binding.players());
        }
    }

    @Test void independentNativeHostSceneStaysSoloWhenAllGuestsAlreadyReserved() throws Exception {
        try (var r = new Rig()) {
            var bridge = host(r);
            assertTrue(r.h.co.offer("first", r.a.id(), 1, "Scuttle", "Smok"));
            r.h.net.wire.clear();
            set(bridge, "localBattleId", "host-second");
            set(bridge, "localBattleActive", true);
            @SuppressWarnings("unchecked") var targets = (List<String>) get(bridge, "localBattleNpcFleetIds");
            targets.add("second");
            var lateOffer = CoopBattleBridge.class.getDeclaredMethod("offerSharedTransitionForLocalBattle");
            lateOffer.setAccessible(true);
            lateOffer.invoke(bridge);
            assertNull(get(bridge, "sharedBattleTransition"));
            assertEquals("host-second", get(bridge, "hostSoloDeclinedBattleId"));
            assertTrue(r.h.net.wire.isEmpty());
        }
    }
}

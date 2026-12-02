package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.combat.CoopBattleBridge;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static coop.net.CoopD11DCBattleInteractionTest.field;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CoopReturnedBattleInteractionTest {
    private final SectorAPI previous = Global.getSector();
    private final CoopNetPump pump = CoopD11CPInteractionNameTest.pump("A");
    private final BattleAPI first = api(BattleAPI.class, (m,a) -> null);
    private final AtomicReference<BattleAPI> currentBattle = new AtomicReference<>(first);
    private final CampaignFleetAPI target = api(CampaignFleetAPI.class,
            (m,a) -> m.equals("getId") ? "local-fleet-id" : null);
    private final FleetEncounterContextPlugin context = api(FleetEncounterContextPlugin.class,
            (m,a) -> m.equals("getBattle") ? currentBattle.get() : null);
    private final InteractionDialogPlugin plugin = api(InteractionDialogPlugin.class,
            (m,a) -> m.equals("getContext") ? context : null);
    private final InteractionDialogAPI original = menu();
    private final AtomicReference<InteractionDialogAPI> open = new AtomicReference<>(original);
    private final CampaignUIAPI ui = api(CampaignUIAPI.class,
            (m,a) -> m.equals("getCurrentInteractionDialog") ? open.get() : null);
    private final SectorAPI sector = api(SectorAPI.class,
            (m,a) -> m.equals("getCampaignUI") ? ui : null);

    @AfterEach void restore() { Global.setSector(previous); }

    private InteractionDialogAPI menu() {
        return api(InteractionDialogAPI.class, (method,args) -> switch (method) {
            case "getInteractionTarget" -> target;
            case "getPlugin" -> plugin;
            default -> null;
        });
    }

    private void detect() throws Exception {
        CoopD11CPInteractionNameTest.call(pump,"detectLocalInteraction",new Class[]{SectorAPI.class},sector);
    }

    private List<CoopMessages.Type> sent() throws Exception {
        var transport = (RecordingNetService) field(pump, "service");
        return transport.sent.stream().map(CoopMessages.Message::type).toList();
    }

    private void recordReturn() throws Exception {
        Global.setSector(sector);
        Object returned = field(field(pump, "battleBridge"), "guestPursuit");
        var won = returned.getClass().getDeclaredMethod("won", String.class, InteractionDialogAPI.class, BattleAPI.class);
        won.setAccessible(true);
        won.invoke(returned, "original-shared-round", original, first);
    }

    @Test void victoryReleasesTheOriginalLocalClaimOnceAndKeepsThePersonalMenuOpen() throws Exception {
        detect();
        recordReturn();
        detect();
        open.set(menu());
        detect();
        assertEquals(List.of(CoopMessages.Type.INTERACTION_CLAIM, CoopMessages.Type.INTERACTION_RELEASE),sent());
    }

    @Test void aNewVisitCanClaimTheSameFleetAfterTheExpiredMenuCloses() throws Exception {
        recordReturn();
        ((CoopBattleBridge) field(pump,"battleBridge")).expireGuestPursuit();
        CoopD11CPInteractionNameTest.call(pump,"resetInteractionState",new Class[]{});
        detect();
        open.set(menu());
        detect();
        assertEquals(List.of(),sent());
        open.set(null);
        detect();
        currentBattle.set(api(BattleAPI.class, (m,a) -> null));
        open.set(menu());
        detect();
        assertEquals(List.of(CoopMessages.Type.INTERACTION_CLAIM),sent());
    }
}

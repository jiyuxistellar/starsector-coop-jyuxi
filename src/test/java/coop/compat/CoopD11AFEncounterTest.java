package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.compat.CoopD11ADRegressionTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AFEncounterTest {
 @Test void nativeDefeatContinueAlsoReceivesTemporarySideView(){assertTrue(CoopEncounterSideView.settlement(OptionId.ATTEMPT_TO_DISENGAGE));assertTrue(CoopEncounterSideView.settlement(OptionId.GO_TO_MAIN));assertFalse(CoopEncounterSideView.settlement(OptionId.PURSUE));}
 @Test void tacticalAiGetSideForIteratorSurvivesCleanup(){var player=api(CampaignFleetAPI.class,(m,a)->null);var enemy=api(CampaignFleetAPI.class,(m,a)->null);var battle=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(player):m.equals("getNonPlayerSideSnapshot")?List.of(enemy):null);var view=CoopEncounterSideView.view(battle);assertSame(enemy,view.getSideFor(enemy).iterator().next());assertSame(player,view.getSideFor(player).iterator().next());assertNull(battle.getSideFor(enemy));}
}

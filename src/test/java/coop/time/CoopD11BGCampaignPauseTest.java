package coop.time;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BGCampaignPauseTest {
 @Test void aAndBCombatIntentsDoNotFreezeHostAndC(){var p=new CoopSharedPauseCoordinator();p.applyGuestKeyPauseIntent("A",true,1);p.applyGuestScreenPauseIntent("A",true,2);p.applyGuestKeyPauseIntent("B",true,1);p.applyGuestScreenPauseIntent("B",true,2);p.setGuestsInCombat(Set.of("A","B"));p.setEitherInCombat(false);assertFalse(p.effectivePaused());p.applyGuestScreenPauseIntent("C",true,1);assertTrue(p.effectivePaused());p.applyGuestScreenPauseIntent("C",false,2);assertFalse(p.effectivePaused());}
 @Test void hostCombatAndReconnectRemainWorldHolds(){var p=new CoopSharedPauseCoordinator();p.setGuestsInCombat(Set.of("A","B"));p.setEitherInCombat(true);assertTrue(p.effectivePaused());p.setEitherInCombat(false);p.setReconnectHold(true);assertTrue(p.effectivePaused());}
 @Test void campaignPlayersKeepTheirNormalManualPause(){var p=new CoopSharedPauseCoordinator();p.setGuestsInCombat(Set.of("A","B"));p.applyGuestKeyPauseIntent("C",true,1);assertTrue(p.effectivePaused());p.applyGuestKeyPauseIntent("C",false,2);assertFalse(p.effectivePaused());p.setHostPauseIntent(true);assertTrue(p.effectivePaused());}
}

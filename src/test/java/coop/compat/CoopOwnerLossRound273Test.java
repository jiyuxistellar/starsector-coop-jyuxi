package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Non-total lost engagement followed by another round; not a gameover resurrection path. */
class CoopOwnerLossRound273Test {
    @BeforeAll static void init() throws Exception {CoopD11BDRecoveryTest.initialize();}
    static class RoundContext extends FleetEncounterContext {
        final CoopD11BDRecoveryTest.World world;
        RoundContext(CoopD11BDRecoveryTest.World w){world=w;lastOutcome=EngagementOutcome.BATTLE_ENEMY_WIN;setBattle(w.battle);}
        void win(){lastOutcome=EngagementOutcome.BATTLE_PLAYER_WIN;}
        public boolean hasWinnerAndLoser(){return didPlayerWinLastEngagement();}
        public DataForEncounterSide getWinnerData(){return didPlayerWinLastEngagement()?world.side:null;}
        public DataForEncounterSide getLoserData(){return didPlayerWinLastEngagement()?world.loser:null;}
        public DataForEncounterSide getDataFor(CampaignFleetAPI fleet){return fleet==world.player?world.side:world.loser;}
    }
    @TestFactory java.util.stream.Stream<DynamicTest> earlierLostRoundOwnLossReachesLaterWinningOwnerFormOnce(){
        return java.util.stream.Stream.of(Status.DISABLED,Status.DESTROYED).map(status->DynamicTest.dynamicTest(status.toString(),()->{
            try(var w=new CoopD11BDRecoveryTest.World()){
                var own=w.ship("earlier-lost-round",false,false);var context=new RoundContext(w);var menu=new CoopD11BDRecoveryTest.Menu(context,w.player,w.enemy);
                w.rewards.setRecoveryOwner(member->member==own?new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(),own.getId()):null);
                w.side.addOwn(own,status);
                assertFalse(context.didPlayerWinLastEngagement());assertFalse(context.isBattleOver(),"native non-total enemy win permits another round");
                CoopFullShipRecovery.remember(menu);assertFalse(CoopFullShipRecovery.capture(menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertEquals(0,w.pools());
                w.side.getOwnCasualties().clear();context.win();
                assertTrue(CoopFullShipRecovery.capture(menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());
                String body=w.saved.get("coop.sharedRewardPools.v1").toString();assertTrue(body.contains("earlier-lost-round"));assertTrue(body.contains("\"resolved\":false"));
                CoopFullShipRecovery.capture(menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT);assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());
            }
        }));
    }
    @Test void losingTerminalDoesNotOfferOrAutomaticallyResurrectJournaledLoss(){
        try(var w=new CoopD11BDRecoveryTest.World()){
            var own=w.ship("no-winning-form",false,false);var context=new RoundContext(w);var menu=new CoopD11BDRecoveryTest.Menu(context,w.player,w.enemy);
            w.rewards.setRecoveryOwner(member->member==own?new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(),own.getId()):null);
            w.side.addOwn(own,Status.DESTROYED);CoopFullShipRecovery.remember(menu);
            assertFalse(CoopFullShipRecovery.capture(menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));
            assertFalse(CoopFullShipRecovery.captureOwnerLosses(menu,w.rewards,Set.of(w.session.localPlayerId()),OptionId.RECOVERY_SELECT));
            assertEquals(0,w.pools());assertTrue(w.owned.isEmpty());
        }
    }
}

package coop.rewards;
import coop.combat.CoopBattleResult;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BGBountyPermitTest {
 @Test void onlyTheAuthorizedProducerAndClosedBattleCanReportBountyTargets(){try(var p=new Party()){
  var ledger=new CoopRewardCampaignLedger(p.host.net,p.host.session,(to,body)->{});
  var id=ledger.authorize("bounty-target",p.a.id(),Set.of(p.a.id(),p.b.id()),"battle-A");
  var valid=new CoopBattleResult("battle-A",p.a.id(),"WIN",2,List.of("bounty-target","foreign-target"),List.of());
  assertTrue(ledger.authorizedBountyTargets(valid).isEmpty());ledger.settled(id);assertEquals(Set.of("bounty-target"),ledger.authorizedBountyTargets(valid));
  assertTrue(ledger.authorizedBountyTargets(new CoopBattleResult("battle-B",p.a.id(),"WIN",2,List.of("bounty-target"),List.of())).isEmpty());
  assertTrue(ledger.authorizedBountyTargets(new CoopBattleResult("battle-A",p.c.id(),"WIN",2,List.of("bounty-target"),List.of())).isEmpty());
 }}
}

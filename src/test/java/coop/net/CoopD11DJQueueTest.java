package coop.net;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJQueueTest {
 @Test void removalAckCoalescesOnlyTheSameBattleAndEntity(){var one=CoopMessages.combatEntityAck("s",1,1,"b","ship",1);assertNotNull(CoopNetService.coalesceKey(one));assertEquals(CoopNetService.coalesceKey(one),CoopNetService.coalesceKey(CoopMessages.combatEntityAck("s",2,2,"b","ship",2)));assertNotEquals(CoopNetService.coalesceKey(one),CoopNetService.coalesceKey(CoopMessages.combatEntityAck("s",3,3,"other","ship",1)));assertNotEquals(CoopNetService.coalesceKey(one),CoopNetService.coalesceKey(CoopMessages.combatEntityAck("s",3,3,"b","another",1)));}
 @Test void rebuildRequestIsBattleScopedAndRewardTransactionsRemainReliable(){assertNotNull(CoopNetService.coalesceKey(CoopMessages.combatEntityRequest("s",1,1,"b","1,2","lease")));var reward=new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,"s",1,1,"{}");assertNull(CoopNetService.coalesceKey(reward));}
}

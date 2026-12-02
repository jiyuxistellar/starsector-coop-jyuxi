package coop.net;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DDStationPolicyTest {
 @Test void coalesceByMarket(){var a=new CoopMessages.Message(CoopMessages.Type.STATION_STATE,"s",1,1,"{\"market\":\"a\"}");var b=new CoopMessages.Message(CoopMessages.Type.STATION_STATE,"s",2,1,"{\"market\":\"b\"}");assertEquals("STATION_STATE|a",CoopNetService.coalesceKey(a));assertNotEquals(CoopNetService.coalesceKey(a),CoopNetService.coalesceKey(b));}
 @Test void connectionPolicies(){assertTrue(CoopNetService.isConnectionScopedControl(CoopMessages.Type.STATION_STATE));assertFalse(CoopMessages.isReliableOneShot(CoopMessages.Type.STATION_STATE));assertFalse(CoopNetPump.survivesTheDropEdge(CoopMessages.Type.STATION_STATE));assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.STATION_STATE));}
 @Test void malformedStateHasNoQueueKey(){assertNull(CoopNetService.coalesceKey(new CoopMessages.Message(CoopMessages.Type.STATION_STATE,"s",1,1,"{}")));}
}

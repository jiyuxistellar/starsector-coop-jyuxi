package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AVCadenceTest {
 @Test void defaultSendsEveryOneOfSixtyRenderedFrames(){var c=new CoopCombatFrameCadence(1);int n=0;for(int i=0;i<60;i++)if(c.due(i*16,false,false))n++;assertEquals(60,n);}
 @Test void duplicateCallbackDoesNotDoubleSend(){var c=new CoopCombatFrameCadence(1);assertTrue(c.due(100,false,false));assertFalse(c.due(100,false,false));}
 @Test void pausedCombatUsesHeartbeatAndDoesNotCatchUp(){var c=new CoopCombatFrameCadence(1);assertTrue(c.due(0,true,false));assertFalse(c.due(199,true,false));assertTrue(c.due(200,true,false));assertTrue(c.due(10000,true,false));assertFalse(c.due(10000,true,false));}
 @Test void queuePressureBacksOffAndNormalFramesResumeImmediately(){var c=new CoopCombatFrameCadence(1);assertTrue(c.due(0,false,false));assertFalse(c.due(16,false,true));assertFalse(c.due(99,false,true));assertTrue(c.due(100,false,true));assertTrue(c.due(116,false,false));}
 @Test void lowerRateConfigurationSkipsFramesRatherThanBurstingLater(){var c=new CoopCombatFrameCadence(3);int n=0;for(int i=0;i<60;i++)if(c.due(i*16,false,false))n++;assertEquals(20,n);}
 @Test void resetAndClockRollbackDoNotKeepAnOldSessionBlocked(){var c=new CoopCombatFrameCadence(1);assertTrue(c.due(2000,false,false));assertTrue(c.due(1,false,true));c.reset();assertTrue(c.due(1,false,false));}
}

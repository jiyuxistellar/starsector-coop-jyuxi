package coop.campaign;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** Same native cloud location can diverge even with equal elapsed time. Baseline-compatible test. */
class CoopD11CNWeatherGapTest {
 static class Grid extends HyperspaceTerrainPlugin {
  Grid(float waitTime){tiles=new int[2][2];activeCells=new CellStateTracker[2][2];activeCells[0][0]=new CellStateTracker(0,0,waitTime,10);}
  public float getTileSize(){return 100;}public float[] getTileCenter(int i,int j){return new float[]{i*100,j*100};}public void forceClearSampleCache(){}
 }
 @Test void equalElapsedTimeAloneDoesNotConvergeNativeCloudPhases() throws Exception {
  var host=new Grid(5);var guest=new Grid(1);host.getActiveCells()[0][0].advance(2);guest.getActiveCells()[0][0].advance(2);
  assertNotEquals(host.getActiveCells()[0][0].state,guest.getActiveCells()[0][0].state,"native local timing actually differs before replication");
  try{var type=Class.forName("coop.campaign.CoopHyperspaceWeatherSync");String payload=(String)type.getMethod("capture",HyperspaceTerrainPlugin.class,int.class,int.class).invoke(null,host,0,0);
      type.getMethod("apply",HyperspaceTerrainPlugin.class,String.class).invoke(null,guest,payload);
  }catch(ClassNotFoundException baseline){}
  assertEquals(host.getActiveCells()[0][0].state,guest.getActiveCells()[0][0].state,"receiving a host patch must replace the independently advanced cloud phase");
 }
}

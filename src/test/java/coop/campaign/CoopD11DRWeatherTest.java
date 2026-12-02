package coop.campaign;
import com.fs.starfarer.api.impl.campaign.terrain.*;
import coop.presence.CoopWeatherAccess;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
/** Native API simulation, not a rendered game or Windows acceptance test. */
class CoopD11DRWeatherTest {
 static class Grid extends HyperspaceTerrainPlugin {
  Grid(int w,int h){tiles=new int[w][h];activeCells=new CellStateTracker[w][h];auto=new HyperspaceAutomaton(w,h,1.5f,2.5f);}
  public float getTileSize(){return 100;}
  public float[] getTileCenter(int i,int j){return new float[]{i*100,j*100};}
  public void forceClearSampleCache(){}
  void evolve(float seconds){auto.advance(seconds);}
 }
 @Test void refractoryStateInEitherNativeBufferIsLegal()throws Exception{
  var h=new Grid(8,5);var g=new Grid(8,5);CoopWeatherAccess.grid(h,false)[2][3]=2;CoopWeatherAccess.grid(h,true)[6][4]=2;
  CoopHyperspaceWeatherSync.apply(g,CoopHyperspaceWeatherSync.capture(h,3,2));
  assertEquals(2,CoopWeatherAccess.grid(g,false)[2][3]);assertEquals(2,CoopWeatherAccess.grid(g,true)[6][4]);
 }
 @Test void nativeEvolutionActuallyGeneratesTwoAndPacketStillApplies(){
  var h=new Grid(8,5);var g=new Grid(8,5);for(var column:CoopWeatherAccess.grid(h,false))Arrays.fill(column,1);h.evolve(3);
  assertTrue(Arrays.stream(CoopWeatherAccess.grid(h,false)).flatMapToInt(Arrays::stream).anyMatch(v->v==2));
  assertDoesNotThrow(()->CoopHyperspaceWeatherSync.apply(g,CoopHyperspaceWeatherSync.capture(h,3,2)));
  assertTrue(Arrays.deepEquals(CoopWeatherAccess.grid(h,false),CoopWeatherAccess.grid(g,false)));
 }
 @TestFactory Collection<DynamicTest> farApartTwoToFourPlayersReceiveAllThreeStates(){
  var result=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int players=n;result.add(DynamicTest.dynamicTest("players="+n,()->{
   var h=new Grid(810,500);var centers=new ArrayList<int[]>();for(int i=0;i<players;i++)centers.add(new int[]{50+i*200,50+i*110});
   var keys=CoopHyperspaceWeatherSync.region(h,centers);for(long key:keys){int x=(int)(key>>>32),y=(int)key;h.getTiles()[x][y]=2;CoopWeatherAccess.grid(h,false)[x][y]=(x+y)%3;CoopWeatherAccess.grid(h,true)[x][y]=(x+y+1)%3;}
   String packet=CoopHyperspaceWeatherSync.captureRegions(h,centers,10,12);assertEquals(players*625,new JSONObject(packet).getJSONArray("cells").length());
   for(int guest=1;guest<players;guest++){var g=new Grid(810,500);CoopHyperspaceWeatherSync.apply(g,packet);for(long key:keys){int x=(int)(key>>>32),y=(int)key;assertEquals(h.getTiles()[x][y],g.getTiles()[x][y]);assertEquals(CoopWeatherAccess.grid(h,false)[x][y],CoopWeatherAccess.grid(g,false)[x][y]);assertEquals(CoopWeatherAccess.grid(h,true)[x][y],CoopWeatherAccess.grid(g,true)[x][y]);}}
  }));}return result;
 }
 @TestFactory Collection<DynamicTest> illegalStatesRemainAtomic(){var result=new ArrayList<DynamicTest>();for(int value:List.of(-2,3,999)){result.add(DynamicTest.dynamicTest("invalid="+value,()->{
  var h=new Grid(8,5);var g=new Grid(8,5);g.getTiles()[0][0]=99;var p=new JSONObject(CoopHyperspaceWeatherSync.capture(h,3,2));var cells=p.getJSONArray("cells");cells.getJSONArray(cells.length()-1).put(10,value);
  assertThrows(IllegalArgumentException.class,()->CoopHyperspaceWeatherSync.apply(g,p.toString()));assertEquals(99,g.getTiles()[0][0]);
 }));}return result;}
}

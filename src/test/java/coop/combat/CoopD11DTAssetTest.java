package coop.combat;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DTAssetTest {
 @Test void theActuallyReferencedReinforcementButtonTextureIsPackagedAndDecodes()throws Exception{var p=Path.of(CoopReinforcementButton.TEXTURE);assertTrue(Files.isRegularFile(p));var image=ImageIO.read(p.toFile());assertNotNull(image);assertTrue(image.getWidth()>0&&image.getHeight()>0);}
 @Test void addedCarriersUseUndamagedNativeHullsAndFullAirGroups()throws Exception{
  for(var row:List.of(new Object[]{"coop_perf_legion_ready","legion",4},new Object[]{"coop_perf_astral_ready","astral",6})){var j=new JSONObject(Files.readString(Path.of("data/variants",row[0]+".variant")));assertEquals(row[1],j.getString("hullId"));assertEquals(row[2],j.getJSONArray("wings").length());assertTrue(j.getJSONArray("weaponGroups").length()>0);assertTrue(j.getJSONArray("permaMods").toString().contains("coop_test_supplies_01"));}
 }
 @Test void repeatedTopEntriesHaveSeparateSafeSlotsInsideUpperBoundary(){var e=CoopCombatEngineReplicaTest.api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->switch(m){case "getMapWidth","getMapHeight"->12000f;case "getShips"->List.of();default->null;});var used=new ArrayList<CoopCombatSpawnPlacement.Reserved>();for(int i=0;i<4;i++){var at=CoopCombatSpawnPlacement.reinforcement(e,300,used);assertNotNull(at);assertTrue(at.y<6000&&at.y>3000);for(var old:used)assertTrue(org.lwjgl.util.vector.Vector2f.sub(at,old.at(),null).length()>=750);used.add(new CoopCombatSpawnPlacement.Reserved(at,300));}}
}

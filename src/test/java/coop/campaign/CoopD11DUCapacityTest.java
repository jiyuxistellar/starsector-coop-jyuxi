package coop.campaign;
import org.junit.jupiter.api.Test;
import org.json.JSONObject;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DUCapacityTest {
 @Test void requestedStartingResourcesFitTheFullFifteenShipCapacity()throws Exception{
  var j=new JSONObject(Files.readString(Path.of("src/test/resources/coop/d11du/starting-capacity.json")));assertEquals(15,j.getJSONArray("ships").length());var base=j.getJSONObject("native_base");assertEquals(5870,base.getDouble("cargo")+j.getJSONObject("native_logistics_additions").getDouble("cargo"));assertEquals(6910,base.getDouble("fuel")+900);assertEquals(7190,base.getDouble("crew"));
  var commands=CoopD11DQStartFlowTest.rule("coopBattlePerformancePicked");assertTrue(commands.contains("crew 7190"));assertTrue(commands.contains("supplies 5870"));assertTrue(commands.contains("fuel 6910"));assertTrue(commands.contains("NGCAddCredits 10000000"));
 }
}

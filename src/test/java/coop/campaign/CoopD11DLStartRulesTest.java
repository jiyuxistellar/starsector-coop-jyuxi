package coop.campaign;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DLStartRulesTest {
 @Test void performanceStartUsesRequestedHostFleetWithUnchangedTenMillionCredits()throws Exception{
  var method=CoopRulesFileTest.class.getDeclaredMethod("rows");method.setAccessible(true);var rows=(List<List<String>>)method.invoke(null);var original=rows.stream().filter(r->r.get(0).equals("coopZigguratPicked")).findFirst().orElseThrow();var added=rows.stream().filter(r->r.get(0).equals("coopBattlePerformancePicked")).findFirst().orElseThrow();
  assertTrue(original.get(3).contains("NGCAddCredits 1000000"));
  for(String id:List.of("coop_perf_ziggurat_ready","coop_perf_falcon_ready","coop_perf_colossus3_ready","coop_perf_prometheus_ready","coop_perf_eagle_ready","coop_perf_dominator_assault_ready","coop_perf_atlas_ready","coop_perf_dominator_support_ready","coop_perf_executor_ready","coop_perf_eagle_ready","coop_perf_eagle_ready","coop_perf_dominator_xiv_ready","coop_perf_onslaught_ready","coop_perf_legion_ready","coop_perf_astral_ready"))assertTrue(added.get(3).contains("NGCAddShip "+id));
  assertTrue(added.get(3).contains("NGCAddCargo RESOURCES crew 7190"));assertTrue(added.get(3).contains("NGCAddCargo RESOURCES fuel 6910"));assertTrue(added.get(3).contains("NGCAddCargo RESOURCES supplies 5870"));
  assertEquals("$option == coopBattlePerformance",added.get(2));assertTrue(rows.stream().anyMatch(r->r.get(0).equals("coopBattlePerformanceStart")&&r.get(5).equals("7:coopBattlePerformance:战斗性能测试开局")));assertTrue(Files.readString(Path.of("data/campaign/rules.csv")).contains("6:coopZiggurat:COOP TEST"));
 }
}

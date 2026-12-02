package coop.rewards;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import org.json.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11DNRulePaymentBoundaryTest {
    static JSONObject rule(String name)throws Exception{var root=new JSONObject(Files.readString(Path.of("compatibility/native-contract-rules.json")));var rules=root.getJSONArray("rules");for(int i=0;i<rules.length();i++){var row=rules.getJSONObject(i);if(name.equals(row.getString("id")))return row;}throw new AssertionError(name);}
    @Test void procurementNativeScriptPaysAndRemovesCargoBeforeReportingSuccessfulStage()throws Exception{
        var script=rule("proComDeliverOptionSel").getString("script");int money=script.indexOf("AddCommodity credits $proCom_totalPrice"),cargo=script.indexOf("RemoveCommodity $proCom_commodityId $proCom_quantity"),complete=script.indexOf("$proCom_completed = true"),stage=script.indexOf("Call $proCom_ref updateStage");assertTrue(money>=0&&cargo>money&&complete>cargo&&stage>complete);
    }
    @Test void coreTurnInKeepsOriginalNativeCommandRatherThanReplacingFactionPricing()throws Exception{
        assertEquals("AICores selectCores",rule("aiCores_turnInOptionSelected").getString("script"));String rules=Files.readString(Path.of("data/campaign/rules.csv"));assertFalse(rules.contains("aiCores_turnInOptionSelected"));
    }
}

package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.testing.ApiProxies.proxy;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class CoopTargetVersion24Test {
    @Test void diagnosticFieldsDoNotReplaceTheOriginalVersion(){
        float[] values={1f,.7f};
        var fleet=fleet(values,new BattleAPI[1]);
        var old=coop.handshake.CoopChecksum.sha256Text(json(List.of("npc","pirates","system",
                new TreeMap<>(Map.of("ship",json(List.of("wolf","wolf_Hull",Float.toHexString(1f),Float.toHexString(.7f))))))));
        var a=CoopWorldEvidence.inspect(fleet);
        assertEquals(old,a.version());
        values[1]=Math.nextUp(values[1]);
        var b=CoopWorldEvidence.inspect(fleet);
        assertNotEquals(a.version(),b.version());
        assertEquals(a.detail().split(" cr=")[0],b.detail().split(" cr=")[0]);
        values[0]=.8f;
        var c=CoopWorldEvidence.inspect(fleet);
        assertNotEquals(b.version(),c.version());
        assertEquals(b.detail().split(" cr=")[1],c.detail().split(" cr=")[1]);
        assertNotEquals(b.detail().split(" hull=")[1],c.detail().split(" hull=")[1]);
        assertEquals("",CoopWorldEvidence.inspect(null).version());
    }
    static CampaignFleetAPI fleet(float[] values,BattleAPI[] occupied){
        var status=proxy(FleetMemberStatusAPI.class,(m,a)->m.equals("getHullFraction")?values[0]:null);
        var tracker=proxy(RepairTrackerAPI.class,(m,a)->m.equals("getCR")?values[1]:null);
        var spec=proxy(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"wolf":null);
        var variant=proxy(ShipVariantAPI.class,(m,a)->m.equals("getHullVariantId")?"wolf_Hull":null);
        var member=proxy(FleetMemberAPI.class,(m,a)->switch(m){
            case "getId"->"ship";case "getHullSpec"->spec;case "getVariant"->variant;
            case "getStatus"->status;case "getRepairTracker"->tracker;default->null;
        });
        var data=proxy(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):null);
        var faction=proxy(FactionAPI.class,(m,a)->m.equals("getId")?"pirates":null);
        var location=proxy(LocationAPI.class,(m,a)->m.equals("getId")?"system":null);
        return proxy(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getBattle"->occupied[0];case "isAlive"->true;case "getId"->"npc";case "getFaction"->faction;
            case "getContainingLocation"->location;case "getFleetData"->data;default->null;
        });
    }
}

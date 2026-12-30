package coop.rewards;

import org.junit.jupiter.api.Test;
import java.util.*;
import coop.handshake.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopCrGuard.*;

class CoopCrGuardTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false","false,true","true,false","true,true"})
    void originalLossWithNoSurvivorsDoesNotRequireFictitiousCrRows(boolean received,boolean wiped){
        String flag="coop.crSettlementV1", prior=System.getProperty(flag);
        try{
            System.setProperty(flag,"true");
            String op="shared:round:owner",side=received?CoopRewardLossDelivery.IN:CoopRewardLossDelivery.OUT;
            var outcome=new coop.combat.CoopAllyBattleOutcome("owner",wiped?List.of("lost"):List.of(),List.of());
            var raw=coop.net.CoopMessages.allyBattleResult("room",1,10,op,"host",outcome).payloadJson();
            var loss=new CoopRewardJson.ObjectValue().put("owner","owner").put("producer","host")
                    .put("ledger",op).put("battle","round").put("authority","host").put("permit","")
                    .put("players",new CoopRewardJson.ArrayValue(List.of("owner","host"))).put("payload",raw);
            CoopRewardLossDelivery.validate(loss);
            var data=new HashMap<String,Object>();
            data.put(side,Map.of(op,loss.toString()));var before=new HashMap<>(data);
            verifyArchive(data);
            assertTrue(canResume(data),"no surviving hull has an unbound fee");
            assertEquals(before,data);
            data.put(side,Map.of("another-op",loss.toString()));assertFalse(canResume(data));
            data.put(side,Map.of(op,loss.put("owner","elsewhere").toString()));assertFalse(canResume(data));
            var live=new coop.combat.CoopAllyBattleOutcome("owner",List.of(),
                    List.of(new coop.combat.CoopAllyBattleOutcome.Survivor("ship",.81f,.7f)));
            loss.put("owner","owner").put("payload",coop.net.CoopMessages.allyBattleResult("room",1,10,op,"host",live).payloadJson());
            data.put(side,Map.of(op,loss.toString()));assertFalse(canResume(data));
            assertTrue(rows(data).isEmpty());
        } finally {if(prior==null)System.clearProperty(flag);else System.setProperty(flag,prior);}
    }
    @Test void outstandingLegacyLossIsNeverImported(){
        var data=new LinkedHashMap<String,Object>();
        var before=System.getProperty("coop.crSettlementV1");
        try{
            System.setProperty("coop.crSettlementV1","true");
            assertTrue(canResume(data));assertTrue(data.isEmpty());
            for(var side:List.of(CoopRewardLossDelivery.OUT,CoopRewardLossDelivery.IN)){
                data.put(side,Map.of("unknown","legacy"));
                var old=new LinkedHashMap<>(data);
                assertFalse(canResume(data));assertEquals(old,data);data.remove(side);
            }
        }finally{if(before==null)System.clearProperty("coop.crSettlementV1");else System.setProperty("coop.crSettlementV1",before);}
    }
    @Test void repairIsPerOriginalHullAndDowngradeRequiresFinalReceipt(){
        String flag="coop.crSettlementV1", prior=System.getProperty(flag);
        try {
            Map<String,Object> data=new HashMap<>();
            canPublish(data);assertTrue(data.isEmpty());
            System.setProperty(flag,"false");
            var old=new CoopHandshakeManifest("RC8",version("033"),"same",List.of());
            System.setProperty(flag,"true");
            var live=new CoopHandshakeManifest("RC8",version("033"),"same",List.of());
            assertFalse(CoopHandshakeDiff.compare(live,old).lines().isEmpty());
            assertTrue(CoopHandshakeDiff.compare(live,live).lines().isEmpty());
            data.put("coop.campaignId","world");
            var row=new TreeMap<String,String>();
            for(String k:List.of("campaign","branch","ledger","session","encounter","owner","member","battle","origin"))
                row.put(k,k);
            row.put("v","1");row.put("campaign","world");row.put("role","OWNER");row.put("state","WAIT");
            save(data,row);var pending=Map.copyOf(data);
            save(data,row);assertEquals(pending,data);
            assertFalse(allowsRepair(data,"owner","member"));
            assertTrue(allowsRepair(data,"B","member"));assertTrue(allowsRepair(data,"owner","reserve"));
            System.setProperty(flag,"false");
            assertThrows(IllegalStateException.class,()->canPublish(data));
            assertThrows(IllegalStateException.class,()->save(data,row));assertEquals(pending,data);
            System.setProperty(flag,"true");
            var other=new TreeMap<>(row);other.put("origin","changed");
            assertThrows(IllegalStateException.class,()->save(data,other));
            row.put("state","DONE");row.put("receipt",hash("readback"));
            save(data,row);save(data,row);assertTrue(allowsRepair(data,"owner","member"));
            System.setProperty(flag,"false");canPublish(data);
            assertEquals(1,rows(data).size());
            data.put(KEY,Map.of(id(row),"broken"));
            assertThrows(IllegalStateException.class,()->canPublish(data));
        } finally {if(prior==null)System.clearProperty(flag);else System.setProperty(flag,prior);}
    }
}

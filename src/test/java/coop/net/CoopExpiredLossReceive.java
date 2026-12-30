package coop.net;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import coop.combat.*;
import java.util.*;
import static coop.net.Coop274LossPumpTest.api;
import static org.junit.jupiter.api.Assertions.*;

public class CoopExpiredLossReceive{
    @SuppressWarnings("unchecked")
    public static Map<String,Object> readBack(Map<String,Object> data,java.nio.file.Path file)throws Exception {
        var stream=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        new coop.CoopModPlugin().configureXStream(stream);
        java.nio.file.Files.writeString(file,stream.toXML(new LinkedHashMap<>(data)));
        return (Map<String,Object>) stream.fromXML(java.nio.file.Files.readString(file));
    }
    public static void check(CoopNetService net,coop.session.CoopSessionState session,CoopMessages.Message m,CoopMessages.AllyBattleResult row,java.nio.file.Path dir)throws Exception {
        var old=Global.getSector();var oldSettings=Global.getSettings();
        var disk=new LinkedHashMap<String,Object>();
        int[] writes={0,0,0};float[] values={1,.7f};
        try{
            Global.setSettings(api(SettingsAPI.class,(n,x)->switch(n){case "getCurrentState"->GameState.CAMPAIGN;case "getColor"->java.awt.Color.WHITE;default->null;}));
            for(int i=0;i<3;i++){
                var ledger=new LinkedHashMap<>(disk);
                var members=new ArrayList<FleetMemberAPI>();
                members.add(api(FleetMemberAPI.class,(n,x)->n.equals("getId")?"lost":null));
                var tracker=api(RepairTrackerAPI.class,(n,x)->switch(n){
                    case "getCR","getBaseCR"->values[1];case "setCR"->{writes[1]++;values[1]=(float)x[0];yield null;}default->null;});
                var status=api(FleetMemberStatusAPI.class,(n,x)->switch(n){
                    case "getHullFraction"->values[0];case "setHullFraction"->{writes[0]++;values[0]=(float)x[0];yield null;}default->null;});
                members.add(api(FleetMemberAPI.class,(n,x)->switch(n){
                    case "getId"->"damaged";case "getRepairTracker"->tracker;case "getStatus"->status;default->null;}));
                var data=api(FleetDataAPI.class,(n,x)->switch(n){
                    case "getMembersListCopy"->List.copyOf(members);case "removeFleetMember"->{writes[2]++;members.remove(x[0]);yield null;}default->null;});
                var fleet=api(CampaignFleetAPI.class,(n,x)->n.equals("getFleetData")?data:null);
                var ui=api(CampaignUIAPI.class,(n,x)->null);
                Global.setSector(api(SectorAPI.class,(n,x)->switch(n){case "getPlayerFleet"->fleet;case "getCampaignUI"->ui;case "getPersistentData"->ledger;default->null;}));
                try(var pump=new CoopNetPump(net,session,()->71000L)){
                    pump.installAllyFleetOpsForTest(()->CoopAllyLossApplier.ops(fleet));
                    var bridge=(CoopBattleBridge)Coop274LossPumpTest.field(pump,"battleBridge");
                    bridge.handle(m);bridge.handle(m);
                    assertEquals(true,ledger.get("coop.appliedSharedLoss:"+row.ledgerId()));
                    assertArrayEquals(new int[]{1,1,1},writes);
                    assertEquals(i==0?1:2,members.size());
                    assertArrayEquals(i==0?new float[]{.45f,.61f}:new float[]{.21f,.30f},values,.0001f);
                    values[0]=.21f;values[1]=.30f;
                }
                disk.clear();
                if(i<2)disk.putAll(readBack(ledger,dir.resolve("A"+i+".xml")));
            }
        }finally{Global.setSector(old);Global.setSettings(oldSettings);}
    }
}

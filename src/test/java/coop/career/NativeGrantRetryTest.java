package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import static coop.testing.CoopD11CMFixtures.api;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;

class NativeGrantRetryTest {
    long xp=50,bonus=10;
    int goods=8,paid,issued,levels;
    boolean cut=true;
    final Map<String,Object> saved=new LinkedHashMap<>();
    void cold(){
        for(var entry:List.copyOf(saved.entrySet()))
            if(entry.getValue() instanceof Map<?,?> m) entry.setValue(new LinkedHashMap<>(m));
    }
    @ParameterizedTest @ValueSource(strings={"before","after","partial","unrelated","bonus","level","mismatch"})
    void originalExperienceOnly(String gap) {
        var old=Global.getSector();
        var fleet=api(CampaignFleetAPI.class,(m,a)->null);
        var stats=api(MutableCharacterStatsAPI.class,(m,a)->{
            switch(m) {
                case "getXP":return xp;
                case "getBonusXp":return bonus;
                case "getBonusXPUsed":return bonus;
                case "addXP":
                    if(cut&&gap.equals("before"))throw new IllegalStateException("before");
                    paid++;xp+=((Number)a[0]).longValue()+bonus;bonus=0;
                    if(cut){
                        if(gap.equals("partial"))xp-=1;
                        if(gap.equals("bonus")){xp=50;}
                        if(!gap.equals("level"))throw new IllegalStateException("after");
                    }
                    break;
                case "levelUpIfNeeded":
                    levels++;
                    if(cut&&gap.equals("level"))throw new IllegalStateException("level");
            }return null;
        });
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->fleet;case "getPlayerStats"->stats;case "getPersistentData"->saved;default->null;}));
        var effect=new CareerTransfers.Effect("mcb.original.xp","A","XP","","",1500);
        try{
            try{new CareerTransfers(saved,"campaign").apply("A",effect,fleet);}catch(IllegalStateException expected){}
            assertEquals(gap.equals("before")?0:1,paid);
            cut=false;cold();
            var tx=new CareerTransfers(saved,"campaign");
            if(gap.equals("mismatch")){
                assertEquals("REVIEW",tx.apply("A",new CareerTransfers.Effect(effect.id(),"A","XP","","",5100),fleet));
                assertEquals("REFUSED",tx.apply("B",effect,fleet));
            }
            if(gap.equals("unrelated"))xp+=120;
            boolean held=Set.of("partial","bonus","level").contains(gap);
            for(int i=0;i<2;i++){cold();assertEquals(held?"REVIEW":"APPLIED",new CareerTransfers(saved,"campaign").apply("A",effect,fleet));}
            assertEquals(1,paid);assertTrue(levels<=1);
            if(!held){assertEquals(gap.equals("unrelated")?1680:1560,xp);assertEquals(1,levels);}
            System.out.println("NATIVE-GRANT xp gap="+gap+" total="+xp+" calls="+paid+" level="+levels+" held="+held);
        }finally{Global.setSector(old);}
    }
    @ParameterizedTest @ValueSource(ints={1,2})
    void originalCreditReceipt(int gap) {
        var a=new CareerAssetCheckpointTest.Assets("A",100);
        var host=new CareerTransfers(new HashMap<>(),"host");
        String id=UUID.randomUUID()+"."+CareerBoard.hash("A")+".credits";
        var effect=new CareerTransfers.Effect(id,"A","CREDITS","","",9000);
        host.queue(effect);String ticket=(String)host.transport(effect).get("assetAuthority");
        a.wallet.cut=gap;
        String first=a.transfers.applyHosted("A",effect,ticket,a.fleet);
        assertEquals(gap==1?"PENDING":"APPLIED",first);
        assertEquals(gap==1?100f:9100f,a.wallet.get());
        if(gap==1)host.acknowledge("A",id,first);assertEquals(1,host.pending("A").size());
        a.wallet.add(500);
        var tx=new CareerTransfers(a.save,"local");
        for(int i=0;i<2;i++)assertEquals("APPLIED",tx.applyHosted("A",effect,ticket,a.fleet));
        assertEquals(9600f,a.wallet.get());
        assertEquals(1,host.acceptCheckpoint("A",CareerAssetCheckpoint.validate(a.image(),"A")));
        assertEquals(0,host.acceptCheckpoint("A",CareerAssetCheckpoint.validate(a.image(),"A")));
        assertEquals("APPLIED",host.status(id));
        System.out.println("NATIVE-GRANT cash cut="+gap+" actual=9600 earned=9000 other=500");
    }

    @ParameterizedTest @ValueSource(strings={"before","after","partial","unrelated"})
    void originalCargoOnly(String gap) {
        var cargo=api(CargoAPI.class,(m,a)->{
            if(m.equals("getCommodityQuantity"))return (float)goods;
            if(m.equals("addCommodity")){
                if(cut&&gap.equals("before"))throw new IllegalStateException("before");
                issued++;goods+=((Number)a[1]).intValue();
                if(cut){if(gap.equals("partial"))goods--;throw new IllegalStateException("after");}
            }
            return null;
        });
        var data=api(FleetDataAPI.class,(m,a)->null);
        var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getCargo"->cargo;case "getFleetData"->data;default->null;});
        var effect=new CareerTransfers.Effect("mcb.original.cargo","A","COMMODITY","supplies","",4);
        try{new CareerTransfers(saved,"campaign").apply("A",effect,fleet);}catch(IllegalStateException expected){}
        assertEquals(gap.equals("before")?0:1,issued);cut=false;
        if(gap.equals("unrelated"))goods+=7;
        if(gap.equals("partial"))goods++; // an unrelated movement must not clear a known ambiguity
        for(int i=0;i<2;i++){cold();assertEquals(gap.equals("partial")?"REVIEW":"APPLIED",new CareerTransfers(saved,"campaign").apply("A",effect,fleet));}
        assertEquals(1,issued);assertEquals(gap.equals("unrelated")?19:12,goods);
        System.out.println("NATIVE-GRANT cargo gap="+gap+" total="+goods+" writes="+issued);
    }
}

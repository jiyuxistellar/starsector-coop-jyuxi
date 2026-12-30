package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.lang.reflect.Proxy;
import java.util.List;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeCasualtyOverlap33Test {
    private static <T> T view(Class<T> api,Map<String,Object> values){
        return api.cast(Proxy.newProxyInstance(api.getClassLoader(),new Class<?>[]{api},
            (p,m,a)->values.get(m.getName())));
    }
    private FleetMemberAPI member(String name){
        return view(FleetMemberAPI.class,Map.of("getId","member-A","getShipName",name,"isFighterWing",false));
    }
    private Map<String,CoopCasualtyNotices.Status> sample(List<FleetMemberAPI> disabled,List<FleetMemberAPI> destroyed){
        var manager=view(CombatFleetManagerAPI.class,Map.of("getDisabledCopy",disabled,"getDestroyedCopy",destroyed));
        CombatEngineAPI engine=(CombatEngineAPI) Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{CombatEngineAPI.class},
            (p,m,a)->m.getName().equals("getFleetManager") && a[0].equals(1)?manager:null);
        return CoopCasualtyNotices.sample(engine);
    }
    @Test void f27SimultaneousFlagshipAndEscortSurviveTheRollingTailOncePerMember(){
        var flagship=member("HSS Undaunted");
        var escort=view(FleetMemberAPI.class,Map.of("getId","member-B","getShipName","Azimuth","isFighterWing",false));
        var report=sample(List.of(flagship,escort),List.of(flagship)).values().stream().map(CoopCasualtyNotices.Status::display).toList();
        var feed=new CoopCasualtyNotices.Feed();
        for(int seq=1;seq<5;seq++){
            var source=new CoopBattleStatus("r1",seq,2048,List.of(),seq==1?report.subList(0,1):report);
            var decoded=CoopBattleStatus.decode("r1",seq,2048,source.encodeBody());
            var lines=feed.receive(decoded);
            assertEquals(seq<=2?1:0,lines.size());
            if(seq==1)assertEquals("敌方 HSS Undaunted [member-A] 被毁",lines.get(0));
            if(seq==2)assertEquals("敌方 Azimuth [member-B] 失能",lines.get(0));
        }
        assertEquals(2,feed.receive(new CoopBattleStatus("r2",1,2048,List.of(),report)).size());
    }
    @Test void n18SevenTemporaryIdsWithTheSameHudPrefixAreDistinctBeforePresentation(){
        var feed=new CoopCasualtyNotices.Feed();
        var rows=java.util.stream.IntStream.range(0,7).mapToObj(i->"战场单位 ["+LONG_ID.substring(0,35)+i+"] 失能").toList();
        var source=new CoopBattleStatus("r1",1,2048,List.of(),rows);
        var first=feed.receive(CoopBattleStatus.decode("r1",1,2048,source.encodeBody()));
        assertEquals(7,first.size());assertTrue(feed.receive(source).isEmpty());
        assertEquals(7,first.stream().map(s->feed.labels.render("r1",s)).distinct().count(),"visually distinct original units");
    }
    @Test void rc8ShipDestroyedAlsoAddsDeployedMemberToDisabled(){
        var original=member("HSS Undaunted");
        var facts=sample(List.of(original),List.of(original));
        assertEquals(1,facts.size());
        assertEquals(CoopBattleStatus.ShipState.DESTROYED,facts.get("1/member-A").state());
        assertEquals("敌方 HSS Undaunted [member-A] 被毁",facts.get("1/member-A").display());
    }
    @Test void conflictingObjectsAndNamesStayUnclassified(){
        assertTrue(sample(List.of(member("same")),List.of(member("other"))).isEmpty());
        assertTrue(sample(List.of(member("same")),List.of(member("same"))).isEmpty());
    }
    @Test void disabledAloneAndDestroyedAloneRetainTheirOwnDisposition(){
        var a=member("HSS Portunes");
        assertEquals(CoopBattleStatus.ShipState.DISABLED,sample(List.of(a),List.of()).get("1/member-A").state());
        assertEquals(CoopBattleStatus.ShipState.DESTROYED,sample(List.of(),List.of(a)).get("1/member-A").state());
        assertTrue(sample(List.of(),List.of()).isEmpty());
    }
    private static final String LONG_ID = "083d8fbf-9dcf-4923-a1ea-a969d5bb79ea";

    private FleetMemberAPI temporary(boolean attached){
        var values=new java.util.HashMap<String,Object>();
        values.put("getId",LONG_ID);values.put("getShipName","temp");values.put("isFighterWing",false);
        if(attached)values.put("getFleetData",view(FleetDataAPI.class,Map.of()));
        return view(FleetMemberAPI.class,values);
    }

    private CoopCasualtyNotices.Status casualty(FleetMemberAPI member,FleetMemberAPI deployed){
        var ship=view(ShipAPI.class,Map.of("isStationModule",true,"getFleetMember",deployed));
        var record=view(DeployedFleetMemberAPI.class,Map.of("getMember",deployed,"getShip",ship));
        var manager=view(CombatFleetManagerAPI.class,Map.of("getDisabledCopy",List.of(member),
                "getDestroyedCopy",List.of(member),"getAllEverDeployedCopy",List.of(record)));
        var engine=(CombatEngineAPI)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{CombatEngineAPI.class},
                (p,m,a)->m.getName().equals("getFleetManager")&&a[0].equals(0)?manager:null);
        return CoopCasualtyNotices.sample(engine).get("0/"+LONG_ID);
    }

    @Test void stationModuleNeedsTheSameDeployedMember(){
        var member=temporary(false);
        var row=casualty(member,member);
        assertEquals("0/"+LONG_ID,row.key());
        assertEquals("空间站模块",row.name());
        assertTrue(row.display().contains(LONG_ID));
    }

    @Test void unrelatedSameIdCannotProveStationOrEraseNamedShip(){
        var detached=temporary(false);
        assertEquals("战场单位",casualty(detached,temporary(false)).name());
        var attached=temporary(true);
        assertEquals("temp",casualty(attached,temporary(false)).name());
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import exerelin.campaign.SectorManager.VictoryType;
import exerelin.campaign.intel.VictoryIntel;
import exerelin.campaign.ui.VictoryScreenScript.CustomVictoryParams;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NexPersonalVictoryTest {
    @Test void theNativeAcademyEndingReachesTheWholeRoomAndRetirementOnlyReachesItsPlayer() {
        var save=new LinkedHashMap<String,Object>();
        var players=Map.of("H",Factions.PLAYER,"A",Factions.HEGEMONY,"B",Factions.LUDDIC_CHURCH,"C",Factions.TRITACHYON);
        CareerBoard.table(save,"nexVictoryAlignments").putAll(players);
        var endings=new ArrayList<VictoryIntel>();
        var intel=proxy(IntelManagerAPI.class,(name,args)->"getIntel".equals(name)?endings:null);
        var sector=proxy(SectorAPI.class,(name,args)->switch(name) {
            case "getPersistentData" -> save;
            case "getIntelManager" -> intel;
            case "getFaction" -> proxy(FactionAPI.class,(method,parameters)->"getDisplayName".equals(method)?args[0]:null);
            default -> null;
        });
        var params=new CustomVictoryParams();
        params.name="学院胜利";
        var academy=new VictoryIntel(Factions.PLAYER,VictoryType.CUSTOM,true,params);
        academy.setPlayerVisibleTimestamp(111L);
        endings.add(academy);
        var victory=new NexPersonalVictory(sector,"H",players::keySet);
        victory.readVictory();
        for (String player:players.keySet()) {
            var card=victory.cards(player).get(0);
            assertEquals("剧情胜利",card.state());
            assertTrue(card.detail().contains("学院胜利"));
        }
        var retired=new VictoryIntel(Factions.PLAYER,VictoryType.RETIRED,false,null);
        retired.setPlayerVisibleTimestamp(112L);
        endings.add(retired);
        victory=new NexPersonalVictory(sector,"H",players::keySet);
        victory.readVictory();
        assertEquals("本人已退休",victory.cards("H").get(0).state());
        for (String seat:List.of("A","B","C")) assertEquals("剧情胜利",victory.cards(seat).get(0).state());
        CareerBoard.table(save,"nexVictoryAlignments").put("late",Factions.TRITACHYON);
        victory=new NexPersonalVictory(sector,"H",players::keySet);
        victory.readVictory();
        assertEquals("剧情胜利",victory.cards("late").get(0).state());
        assertEquals("本人已退休",victory.cards("H").get(0).state());
    }

    @Test void oneNativeVictoryProducesFourIndependentFactionResults() {
        var affiliations=Map.of("H","hegemony","A","hegemony","B","luddic_church","C","tritachyon");
        BiPredicate<String,String> allied=(winner,side)->"hegemony".equals(winner)&&"luddic_church".equals(side);
        var results=new LinkedHashMap<String,String>();
        affiliations.forEach((seat,side)->results.put(seat,NexPersonalVictory.classify("hegemony",side,true,allied)));
        assertEquals(Map.of("H","己方获胜","A","己方获胜","B","盟友获胜","C","对手获胜"),results);
        assertEquals("对手获胜",NexPersonalVictory.classify("hegemony","luddic_church",false,allied));
        assertEquals("",NexPersonalVictory.classify("hegemony",null,true,allied));
    }
}

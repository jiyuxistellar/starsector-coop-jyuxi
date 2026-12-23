package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.MilestoneTracker;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMilestoneArchiveTest {
    @Test void recordsStayWithTheirOwnSeatAndRestorationDoesNotGrantStoryPoints() throws Exception {
        var originalSector=Global.getSector();
        var originalSettings=Global.getSettings();
        var configured=new JSONObject();
        for (String id:List.of("firstBattle","firstColony","colonySize5","survey100")) configured.put(id,
                new JSONObject().put("name",id).put("desc",id).put("points",1));
        var settings=new JSONObject().put("milestones",configured);
        try {
            Global.setSettings(proxy(SettingsAPI.class,(name,args)->"getMergedJSONForMod".equals(name)?settings:null));
            var seats=List.of("H","A","B","C");
            var unlocks=List.of("firstBattle","firstColony","colonySize5","survey100");
            var points=new AtomicInteger();
            for (int seat=0;seat<seats.size();seat++) {
                var milestone=new MilestoneTracker();
                var world=ApiProxies.memory(new HashMap<>(Map.of(MilestoneTracker.MEMORY_KEY,milestone)));
                var personal=ApiProxies.memory(new HashMap<>());
                var character=proxy(CharacterDataAPI.class,(name,args)->"getMemoryWithoutUpdate".equals(name)?personal:null);
                var stats=proxy(MutableCharacterStatsAPI.class,(name,args)->{
                    if ("addStoryPoints".equals(name)) points.addAndGet((Integer)args[0]);
                    return null;
                });
                var sector=proxy(SectorAPI.class,(name,args)->switch(name) {
                    case "getMemoryWithoutUpdate" -> world;
                    case "getCharacterData" -> character;
                    case "getPlayerStats" -> stats;
                    default -> null;
                });
                Global.setSector(sector);
                var before=CoopJson.parseObject(json(NexMilestoneArchive.capture(sector)));
                String owned=unlocks.get(seat);
                var archived=Map.of("awarded",Map.of(owned,List.of(seat+1,2,207)),
                        "progress",Map.of("survey100",Float.toString(11+seat)),
                        "tesseract",Boolean.toString(seat==2));
                var wire=CoopJson.parseObject(json(archived));
                NexMilestoneArchive.restore(sector,wire);
                NexMilestoneArchive.restore(sector,wire);
                assertEquals(wire,CoopJson.parseObject(json(NexMilestoneArchive.capture(sector))));
                for (String other:unlocks) assertEquals(owned.equals(other),milestone.wasMilestoneAwarded(other),seats.get(seat));
                assertEquals(seat==2,personal.getBoolean("$nex_defeatedTesseract"));
                assertThrows(IllegalArgumentException.class,()->NexMilestoneArchive.restore(sector,
                        Map.of("awarded",Map.of(owned,List.of(1,13,207)),"progress",Map.of(),"tesseract","false")));
                assertEquals(wire,CoopJson.parseObject(json(NexMilestoneArchive.capture(sector))));
                NexMilestoneArchive.restore(sector,before);
                assertEquals(before,CoopJson.parseObject(json(NexMilestoneArchive.capture(sector))));
            }
            assertEquals(0,points.get());
        } finally {
            Global.setSector(originalSector);
            Global.setSettings(originalSettings);
        }
    }
}

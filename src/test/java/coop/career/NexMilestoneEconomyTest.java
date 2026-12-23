package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.listeners.SurveyPlanetListener;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.colony.CoopColonyProvenance;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.MilestoneTracker;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMilestoneEconomyTest {
    @Test void sizeFiveUsesThePersonalColonyAndTheStockListenerReturnsBeforeSave() throws Exception {
        var oldSector=Global.getSector();
        var oldSettings=Global.getSettings();
        var definitions=new JSONObject();
        for (String id:List.of("firstBattle","firstColony","colonySize5","survey100"))
            definitions.put(id,new JSONObject().put("name",id).put("desc",id).put("points",1));
        var stockDefinitions=new JSONObject().put("milestones",definitions);
        try {
            Global.setSettings(proxy(SettingsAPI.class,(method,args)->"getMergedJSONForMod".equals(method)?stockDefinitions:null));
            for (String actor:List.of("H","A","B","C")) {
                var stock=new Milestones();
                var listeners=new ArrayList<Object>(List.of(stock));
                var manager=proxy(ListenerManagerAPI.class,(method,args)->switch(method) {
                    case "getListeners" -> listeners.stream().filter(((Class<?>)args[0])::isInstance).toList();
                    case "hasListener" -> listeners.contains(args[0]);
                    case "addListener" -> { listeners.add(args[0]); yield null; }
                    case "removeListener" -> { listeners.remove(args[0]); yield null; }
                    default -> null;
                });
                var ownSize=new AtomicInteger(4);
                var own=market(actor,ownSize);
                var teammate=market("A".equals(actor)?"B":"A",new AtomicInteger(6));
                var legacy=market(null,new AtomicInteger("H".equals(actor)?4:7));
                var economy=proxy(EconomyAPI.class,(method,args)->"getMarketsCopy".equals(method)?List.of(own,teammate,legacy):null);
                var world=ApiProxies.memory(new HashMap<>(Map.of(MilestoneTracker.MEMORY_KEY,stock)));
                var sector=proxy(SectorAPI.class,(method,args)->switch(method) {
                    case "getEconomy" -> economy;
                    case "getMemoryWithoutUpdate" -> world;
                    case "getListenerManager" -> manager;
                    default -> null;
                });
                Global.setSector(sector);
                var wrapper=new NexMilestoneEconomy(sector,actor,"H".equals(actor));
                wrapper.attach();
                wrapper.attach();
                assertEquals(List.of(wrapper),listeners);
                manager.getListeners(EconomyTickListener.class).get(0).reportEconomyTick(0);
                assertTrue(stock.awarded.isEmpty(),actor);
                ownSize.set(5);
                manager.getListeners(EconomyTickListener.class).get(0).reportEconomyTick(1);
                manager.getListeners(EconomyTickListener.class).get(0).reportEconomyTick(1);
                assertEquals(List.of("colonySize5"),stock.awarded);
                manager.getListeners(SurveyPlanetListener.class).get(0).reportPlayerSurveyedPlanet(null);
                assertEquals(1,stock.surveys);
                NexMilestoneEconomy.prepareSave(sector);
                assertEquals(List.of(stock),listeners);
                wrapper.attach();
                assertEquals(List.of(wrapper),listeners);
                wrapper.detach();
                assertEquals(List.of(stock),listeners);
            }
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    private static MarketAPI market(String owner,AtomicInteger size) {
        var flags=new HashMap<String,Object>();
        var memory=proxy(MemoryAPI.class,(method,args)->switch(method) {
            case "getString" -> flags.get(args[0]);
            case "set" -> { flags.put((String)args[0],args[1]); yield null; }
            default -> null;
        });
        var market=proxy(MarketAPI.class,(method,args)->switch(method) {
            case "getSize" -> size.get();
            case "isInEconomy","isPlayerOwned" -> true;
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
        CoopColonyProvenance.record(market,owner);
        return market;
    }

    private static final class Milestones extends MilestoneTracker {
        final List<String> awarded=new ArrayList<>();
        int surveys;
        @Override public boolean wasMilestoneAwarded(String id) { return awarded.contains(id); }
        @Override public void awardMilestone(String id) { awarded.add(id); }
        @Override public void reportPlayerSurveyedPlanet(PlanetAPI planet) { surveys++; }
    }
}

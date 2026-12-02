package coop.testing;

import coop.config.CoopNexWorldgenData;
import java.util.LinkedHashMap;
import java.util.Map;

public final class NexWorldgen300 {
    private NexWorldgen300() { }
    public static Map<String,Object> fields() {
        Map<String,Object> values=new LinkedHashMap<>();
        for(String name:CoopNexWorldgenData.FIELDS)values.put(name,0L);
        values.put("numSystems",16L);values.put("numPlanets",36L);values.put("numStations",12L);
        values.put("maxPlanetsPerSystem",3L);values.put("maxMarketsPerSystem",4L);
        values.put("randomColoniesMaxSize",4L);
        values.put("factions",Map.of("hegemony",1L,"pirates",1L));
        values.put("corvusMode",1L);values.put("homeworldAllowNeighbors",1L);
        values.put("prismMarketPresent",1L);values.put("randomAntiochEnabled",1L);
        values.put("useFactionWeights",1L);
        values.put("startRelationsMode","DEFAULT");values.put("homeworldPickMode","ANY");
        values.put("startScenario","<unset>");
        return values;
    }
    public static CoopNexWorldgenData profile() {
        return new CoopNexWorldgenData(fields(),Map.of("galatia",Map.of("academy",0L,"gates",1L)),true);
    }
}

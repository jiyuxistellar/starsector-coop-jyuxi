package coop.testing;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.seed.CoopSeedSync;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;
import org.json.JSONArray;
import org.lwjgl.util.vector.Vector2f;

/** API output of native loading, built from audited primitive fixtures. The fixture's system,
 * body and external-focus fields are real native-save values. Market objects below are explicit
 * scaffolding using vanilla market_+planetId naming; they do not represent replayed saved assets.
 * No native XML loader, defeat, renderer, sockets or battle simulation is fabricated here. */
public final class GraphWorld299 {
    private GraphWorld299() {}
    @FunctionalInterface public interface Read { Object value(String method,Object[] args) throws Exception; }
    @SuppressWarnings("unchecked") public static <T>T api(Class<T> type,Read read) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)-> {
            if(m.getName().equals("hashCode"))return System.identityHashCode(p);
            if(m.getName().equals("equals"))return p==a[0];
            if(m.getName().equals("toString"))return type.getSimpleName()+"-graph-fixture";
            Object value=read.value(m.getName(),a==null?new Object[0]:a);
            return value==null?ProxyDefaults.defaultValue(m.getReturnType()):value;
        });
    }
    public static JSONObject fixture(String alias) throws Exception {
        var value=resource(alias+"-structure.json");var flags=resource(alias+"-body-star-flags.json");
        var byId=new HashMap<String,JSONObject>();var bodies=flags.getJSONArray("bodies");
        for(int i=0;i<bodies.length();i++) {var b=bodies.getJSONObject(i);if(byId.put(b.getString("id"),b)!=null)throw new IllegalStateException("ambiguous star sidecar");}
        var systems=value.getJSONArray("systems");int matched=0;
        for(int i=0;i<systems.length();i++) {
            var row=systems.getJSONObject(i);var planets=row.getJSONArray("planets");
            for(int n=0;n<planets.length();n++) {var b=planets.getJSONObject(n);var flag=byId.get(b.getString("id"));
                if(flag==null||!flag.getString("type").equals(b.getString("type")))throw new IllegalStateException("star sidecar differs");
                b.put("isStar",flag.getBoolean("isStar"));matched++;}
            var stars=flags.getJSONArray("nativePrimaryStars");
            for(int n=0;n<stars.length();n++){var star=stars.getJSONObject(n);
                if(star.getString("systemId").equals(row.getString("systemId"))&&World.samePoint(star.getJSONArray("systemAnchor"),row.getJSONArray("anchor")))
                    row.put("nativePrimaryStarId",star.optString("primaryStarId",""));}
        }
        if(matched!=bodies.length())throw new IllegalStateException("incomplete star sidecar");return value;
    }
    private static JSONObject resource(String name) throws Exception {
        String configured=System.getProperty("coop299.fixtures","");
        if(!configured.isBlank()) {
            Path directory=Path.of(configured);if(!directory.isAbsolute())throw new IllegalArgumentException("fixture directory must be absolute");
            return new JSONObject(Files.readString(directory.resolve(name)));
        }
        try(var in=GraphWorld299.class.getResourceAsStream("/coop299/structure/"+name)) {
            if(in==null)throw new IllegalStateException("Missing audited fixture "+name);
            return new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
    }
    public static JSONObject minimal() throws Exception {
        var star=new JSONObject().put("id","sun").put("type","star_yellow").put("isStar",true).put("radius",600);
        var orbit=new JSONObject().put("class","COrbt").put("focusId","sun").put("radius",4000).put("period",100);
        var planet=new JSONObject().put("id","planet_3_0").put("type","barren").put("isStar",false).put("radius",120).put("orbit",orbit);
        var system=new JSONObject().put("systemId","galatia").put("systemType","SINGLE")
                .put("anchor",new JSONArray(List.of(2850,-11550))).put("planets",new JSONArray(List.of(star,planet)));
        return new JSONObject().put("systems",new JSONArray().put(system)).put("externalFocusEntities",new JSONArray());
    }
    public static final class World {
        public final JSONObject definition;
        public final List<StarSystemAPI> systems=new ArrayList<>();
        public final List<PlanetAPI> bodies=new ArrayList<>();
        public final List<SectorEntityToken> externalFocuses=new ArrayList<>();
        public final List<MarketAPI> markets=new ArrayList<>();
        public final Map<String,Object> saved=new LinkedHashMap<>();
        public final SectorAPI sector;
        public final MarketAPI coreMarket;
        public String seed="MN-2014524622338312087",faction="independent",displayName="unchanged";
        public int size=4;
        public boolean colony,visited;
        public float angle;
        public World() throws Exception {this(minimal());}
        public World(JSONObject input) throws Exception {
            definition=new JSONObject(input.toString());
            if(definition.has("seedString"))seed=definition.getString("seedString");
            if(definition.has("coopCampaignId"))campaign(definition.getString("coopCampaignId"));
            if(definition.has("storedFingerprint"))saved.put(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT,definition.getString("storedFingerprint"));
            saved.put(CoopSeedSync.PERSISTENT_SEED_STRING,seed);
            saved.put(CoopSeedSync.PERSISTENT_SEED_LONG,CoopSeedSync.seedDataFromSeedString(seed).seedLong());
            var rows=definition.getJSONArray("systems");
            for(int i=0;i<rows.length();i++) {
                var row=rows.getJSONObject(i);var coords=row.getJSONArray("anchor");
                var self=new StarSystemAPI[1];
                var entities=new LinkedHashMap<String,SectorEntityToken>();
                var planets=new ArrayList<PlanetAPI>();var generatedMarkets=new IdentityHashMap<PlanetAPI,MarketAPI>();
                var anchor=api(SectorEntityToken.class,(m,a)->switch(m) {
                    case "getId"->row.getString("systemId")+"_anchor";
                    case "getLocationInHyperspace","getLocation"->point(coords);
                    default->null;
                });
                var bodyRows=row.getJSONArray("planets");
                for(int n=0;n<bodyRows.length();n++) {
                    var body=bodyRows.getJSONObject(n);var token=new PlanetAPI[1];
                    token[0]=api(PlanetAPI.class,(m,a)-> {
                        JSONObject orbit=body.optJSONObject("orbit");
                        return switch(m) {
                            case "getId"->body.getString("id");
                            case "getName","getNameWithType"->displayName;
                            case "getTypeId"->body.getString("type");
                            case "getRadius"->(float)body.getDouble("radius");
                            case "isStar"->body.optBoolean("isStar",body.getString("type").startsWith("star_")||body.getString("type").equals("black_hole"));
                            case "getOrbit"->orbit==null?null:api(OrbitAPI.class,(on,oa)->switch(on) {
                                case "getFocus"->entities.get(orbit.getString("focusId"));
                                case "getOrbitalPeriod"->(float)orbit.getDouble("period");
                                default->null;
                            });
                            case "getOrbitFocus"->orbit==null?null:entities.get(orbit.getString("focusId"));
                            case "getCircularOrbitRadius"->orbit==null?0f:(float)orbit.getDouble("radius");
                            case "getCircularOrbitPeriod"->orbit==null?0f:(float)orbit.getDouble("period");
                            case "getCircularOrbitAngle","getFacing"->angle;
                            case "getLocation"->new Vector2f(angle*13f,angle*17f);
                            case "getContainingLocation","getStarSystem"->self[0];
                            case "getMarket"->generatedMarkets.get(token[0]);
                            default->null;
                        };
                    });
                    if(entities.put(body.getString("id"),token[0])!=null)
                        throw new IllegalArgumentException("Duplicate native body id inside one fixture system");
                    planets.add(token[0]);bodies.add(token[0]);
                }
                var externalRows=definition.optJSONArray("externalFocusEntities");
                if(externalRows!=null)for(int n=0;n<externalRows.length();n++) {
                    var external=externalRows.getJSONObject(n);
                    if(!external.getString("systemId").equals(row.getString("systemId"))
                            ||!samePoint(external.getJSONArray("systemAnchor"),coords))continue;
                    var token=api(SectorEntityToken.class,(m,a)->switch(m) {
                        case "getId"->external.getString("id");
                        case "getLocation"->point(external.getJSONArray("location"));
                        case "isSystemCenter"->true;
                        case "getContainingLocation","getStarSystem"->self[0];
                        case "getOrbit"->external.optBoolean("hasOrbit",false)?api(OrbitAPI.class,(on,oa)->null):null;
                        default->null;
                    });
                    if(entities.put(external.getString("id"),token)!=null)
                        throw new IllegalArgumentException("Duplicate external-focus id inside fixture system");
                    externalFocuses.add(token);
                }
                self[0]=api(StarSystemAPI.class,(m,a)->switch(m) {
                    case "getId"->row.getString("systemId");
                    case "getName"->displayName;
                    case "getType"->StarSystemType.valueOf(row.getString("systemType"));
                    case "getHyperspaceAnchor"->anchor;
                    case "getLocation"->point(coords);
                    case "getPlanets"->planets;
                    case "getStar"->row.has("nativePrimaryStarId")?entities.get(row.optString("nativePrimaryStarId","")):planets.stream().filter(PlanetAPI::isStar).findFirst().orElse(null);
                    case "getCenter"->entities.values().stream().filter(x->!(x instanceof PlanetAPI)).findFirst().orElseGet(()->planets.isEmpty()?null:planets.get(0));
                    case "getAllEntities"->new ArrayList<>(entities.values());
                    case "getEntityById"->entities.get((String)a[0]);
                    case "isEnteredByPlayer"->visited;
                    default->null;
                });
                systems.add(self[0]);
                for(var planet:planets)if(!planet.isStar()) {
                    var market=api(MarketAPI.class,(m,a)->switch(m) {
                        case "getId"->"market_"+planet.getId();
                        case "getPrimaryEntity"->planet;
                        case "getStarSystem"->self[0];
                        case "getContainingLocation"->self[0];
                        case "getSize"->size;
                        case "getFactionId"->faction;
                        case "isPlayerOwned"->colony;
                        case "getConnectedEntities"->List.of(planet);
                        default->null;
                    });
                    generatedMarkets.put(planet,market);markets.add(market);
                }
            }
            // Synthetic explicit-ID core market verifies that declared IDs retain normal lookup.
            coreMarket=api(MarketAPI.class,(m,a)->switch(m) {
                case "getId"->"declared_core_market";
                case "getSize"->size;
                case "getFactionId"->faction;
                case "getStarSystem"->systems.isEmpty()?null:systems.get(0);
                default->null;
            });
            markets.add(coreMarket);
            var economy=api(EconomyAPI.class,(m,a)->switch(m) {
                case "getMarketsCopy"->new ArrayList<>(markets);
                case "getMarket"->markets.stream().filter(x->Objects.equals(x.getId(),a[0])).findFirst().orElse(null);
                default->null;
            });
            sector=api(SectorAPI.class,(m,a)->switch(m) {
                case "getStarSystems"->systems;
                case "getAllLocations"->new ArrayList<LocationAPI>(systems);
                case "getStarSystem"->systems.stream().filter(x->Objects.equals(x.getId(),a[0])).findFirst().orElse(null);
                case "getEntityById"->systems.stream().map(x->x.getEntityById((String)a[0])).filter(Objects::nonNull).findFirst().orElse(null);
                case "getEconomy"->economy;
                case "getPersistentData"->saved;
                case "getSeedString"->seed;
                default->null;
            });
        }
        public void use() {Global.setSector(sector);}
        public String campaign() {return Objects.toString(saved.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID),"");}
        public void campaign(String id) {saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,id);}
        public JSONObject firstBody() throws Exception {return definition.getJSONArray("systems").getJSONObject(0).getJSONArray("planets").getJSONObject(1);}
        private static Vector2f point(JSONArray coords) throws Exception {
            return new Vector2f((float)coords.getDouble(0),(float)coords.getDouble(1));
        }
        private static boolean samePoint(JSONArray a,JSONArray b) throws Exception {
            return Float.floatToIntBits((float)a.getDouble(0))==Float.floatToIntBits((float)b.getDouble(0))
                    &&Float.floatToIntBits((float)a.getDouble(1))==Float.floatToIntBits((float)b.getDouble(1));
        }
    }
}

package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.enc.AbyssalLocationDespawner;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.seed.CoopWorldIdentity;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.GraphWorld299.api;
import static org.junit.jupiter.api.Assertions.*;

class TransientSurvey789Test {
    static final class World {
        final List<StarSystemAPI> systems=new ArrayList<>();
        final EconomyAPI economy=api(EconomyAPI.class,(k,a)->k.equals("getMarketsCopy")?List.of():null);
        final SectorAPI sector=api(SectorAPI.class,(k,a)->switch(k){
            case "getStarSystems","getAllLocations"->systems;
            case "getEconomy"->economy;
            default->null;
        });
        final StarSystemAPI stable=api(StarSystemAPI.class,(k,a)->switch(k){
            case "getId"->"permanent";
            case "getLocation"->new Vector2f(100,20);
            case "getPlanets","getEntitiesWithTag"->List.of();
            default->null;
        });
        final Set<String> tags=new HashSet<>(List.of(Tags.SYSTEM_ABYSSAL,Tags.TEMPORARY_LOCATION,Tags.THEME_HIDDEN,Tags.THEME_SPECIAL));
        String flag="";
        MarketAPI.SurveyLevel level=MarketAPI.SurveyLevel.NONE;
        PlanetAPI body;
        MarketAPI market;
        StarSystemAPI pocket;
        SectorEntityToken nativeCentre;
        World() {
            nativeCentre=api(SectorEntityToken.class,(k,a)->switch(k){
                case "getId"->flag.equals("wrongParent")?"different":"9d3e";
                case "getLocation"->new Vector2f();
                case "getTags"->flag.equals("extraTag")?Set.of(Tags.AMBIENT_LS,Tags.MISSION_ITEM):Set.of(Tags.AMBIENT_LS);
                case "getContainingLocation"->flag.equals("detached")?stable:pocket;
                case "getMarket"->flag.equals("colony")?market:null;
                case "getScripts"->flag.equals("scripts")?List.of(new AbyssalLocationDespawner(pocket)):List.of();
                default->null;
            });
            systems.add(stable);
            pocket=api(StarSystemAPI.class,(k,a)->switch(k){
                case "getId"->"9d3e";
                case "getLocation"->new Vector2f(9.9999959E9f,9.9999998E10f);
                case "getType"->StarSystemType.DEEP_SPACE;
                case "getPlanets"->List.of(body);
                case "getCenter"->flag.equals("noCentre")||flag.isEmpty()?null:nativeCentre;
                case "getAllEntities"->switch(flag){
                    case ""->List.of(body);
                    case "other"->List.of(body,api(SectorEntityToken.class,(m,u)->null));
                    case "extra"->List.of(body,nativeCentre,api(SectorEntityToken.class,(m,u)->null));
                    case "wrong"->List.of(nativeCentre,nativeCentre);
                    case "absent"->List.of(body);
                    case "reverse"->List.of(body,nativeCentre);
                    default->List.of(nativeCentre,body);
                };
                case "getEntitiesWithTag","getFleets","getFleetStubs"->List.of();
                case "getScripts"->flag.equals("script")?List.of():List.of(new AbyssalLocationDespawner(pocket));
                case "hasTag"->tags.contains(a[0]) || (flag.equals("story") && Tags.MISSION_LOCATION.equals(a[0]));
                case "isProcgen","isDeepSpace"->true;
                case "getLastPlayerVisitTimestamp"->flag.equals("visited")?-55661310432000L:0L;
                case "isCurrentLocation"->flag.equals("here");
                default->null;
            });
            market=api(MarketAPI.class,(k,a)->switch(k){
                case "getId"->"market_9d3e:planet_0";
                case "getPrimaryEntity"->body;
                case "getSurveyLevel"->level;
                case "isPlanetConditionMarketOnly"->true;
                case "isInEconomy","isPlayerOwned"->flag.equals("owner");
                case "hasCondition"->flag.equals("ruins");
                default->null;
            });
            body=api(PlanetAPI.class,(k,a)->switch(k){
                case "getId"->"9d3e:planet_0";
                case "getTypeId"->"barren";
                case "getRadius"->140.4909f;
                case "getLocation"->new Vector2f();
                case "getMarket"->market;
                case "getContainingLocation","getStarSystem"->pocket;
                // RC8 writes the planet override. The base entity description is a different field.
                case "getDescriptionIdOverride"->flag.equals("description")||flag.equals("customOnly")?null:"barren_deep_space";
                case "getCustomDescriptionId"->flag.equals("customOnly")?"barren_deep_space":flag.equals("edited")?"colony_override":null;
                case "hasTag"->flag.equals("mission")&&Tags.MISSION_ITEM.equals(a[0]);
                default->null;
            });
        }
        String shared(){return CoopAppliedWorld.events(sector,CoopWorldIdentity.capture(sector));}
        String local(){return CoopAppliedWorld.events(sector);}
    }
    @Test void differentLocalEvidenceStillSurvivesColdCheck() {
        var w=new World();var without=w.local();w.systems.add(w.pocket);
        var before=w.local();assertNotEquals(without,before);
        w.shared();assertEquals(before,w.local());
        w.level=MarketAPI.SurveyLevel.SEEN;assertNotEquals(before,w.local());
    }
    @Test void untouchedDisposablePocketMatchesNoSurveyProgress() {
        var w=new World();String before=w.shared();w.systems.add(w.pocket);
        assertEquals(before,w.shared());assertEquals(2,w.systems.size());
        assertSame(w.market,w.body.getMarket());assertSame(MarketAPI.SurveyLevel.NONE,w.level);
    }
    @ParameterizedTest @ValueSource(strings={"SEEN","PRELIMINARY","FULL","visited","here","owner","ruins","mission","script","permanent","notAbyssal","other","story","description","customOnly","edited","wrongParent","detached","extraTag","colony","scripts","extra","wrong","absent","noCentre"})
    void realSurveyOrMissingWitnessCannotMatchAbsence(String caseId) {
        var w=new World();String before=w.shared();w.systems.add(w.pocket);
        if(caseId.equals("permanent"))w.tags.remove(Tags.TEMPORARY_LOCATION);
        if(caseId.equals("notAbyssal"))w.tags.remove(Tags.SYSTEM_ABYSSAL);
        for(var value:MarketAPI.SurveyLevel.values())if(value.name().equals(caseId))w.level=value;
        w.flag=caseId;
        assertNotEquals(before,w.shared());
    }

    @Test void rc8NativeAmbientCentreHasNoIndependentSurvey() {
        var w=new World();String before=w.shared();
        w.flag="native";w.systems.add(w.pocket);
        assertEquals(before,w.shared());
        w.flag="reverse";assertEquals(before,w.shared());
        assertSame(w.nativeCentre,w.pocket.getCenter());
        assertEquals(2,w.pocket.getAllEntities().size());
    }

    @Test void proofIsSpecificAndNeverConsumesAnyState() {
        var rows=new TreeMap<>(Map.of("local","NONE","other","NONE","progress","FULL"));
        var proof=Set.of("local");
        assertEquals(Map.of("other","NONE","progress","FULL"),CoopAbyssalSurvey.progress(rows,proof));
        assertEquals(3,rows.size());
        assertThrows(IllegalStateException.class,()->CoopAbyssalSurvey.progress(rows,Set.of("missing")));
        rows.put("local","SEEN");
        assertThrows(IllegalStateException.class,()->CoopAbyssalSurvey.progress(rows,proof));
        assertEquals("SEEN",rows.get("local"));
    }
}

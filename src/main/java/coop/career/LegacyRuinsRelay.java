package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import java.lang.invoke.*;
import java.util.List;

/** Upgrade only the original RC8 relay predicate, keeping the saved mission, target, timers and triggers. */
final class LegacyRuinsRelay implements BaseHubMission.ConditionChecker {
    private final GADataFromRuins mission;
    private LegacyRuinsRelay(GADataFromRuins mission){this.mission=mission;}
    static VarHandle field(Class<?> cls,String name,Class<?> type){
        try{return MethodHandles.privateLookupIn(cls,MethodHandles.lookup()).findVarHandle(cls,name,type);}
        catch(ReflectiveOperationException unavailable){return null;}
    }
    private static final VarHandle LINKS=field(BaseHubMission.class,"connections",List.class),
            PLANET=field(GADataFromRuins.class,"planet",PlanetAPI.class),
            VARIATION=field(GADataFromRuins.class,"variation",GADataFromRuins.Variation.class),
            PIRATES=field(GADataFromRuins.class,"piratePayment",int.class);
    private static BaseHubMission.StageConnection relay(GADataFromRuins m){
        if(m.getClass()!=GADataFromRuins.class || LINKS==null || !(LINKS.get(m) instanceof List<?> links))return null;
        BaseHubMission.StageConnection found=null;
        for(var raw:links)if(raw instanceof BaseHubMission.StageConnection c && c.from==GADataFromRuins.Stage.GET_IN_COMMS_RANGE
                && c.to==GADataFromRuins.Stage.COMPLETED){
            if(found!=null || c.checker==null || !(c.checker.getClass()==BaseHubMission.InCommRelayRangeChecker.class
                    || c.checker instanceof LegacyRuinsRelay previous && previous.mission==m))return null;
            found=c;
        }
        return found;
    }
    static boolean bind(SectorAPI sector,GADataFromRuins m){
        if(sector.getMemoryWithoutUpdate()==null || sector.getMemoryWithoutUpdate().get(CoopAcademyRuinsMission.REFERENCE)!=m || m.isEnded() || m.isEnding()
                || !(m.getCurrentStage()==GADataFromRuins.Stage.GO_TO_RUINS || m.getCurrentStage()==GADataFromRuins.Stage.GET_IN_COMMS_RANGE))return false;
        var link=relay(m);
        if(link==null)return false;
        if(!(link.checker instanceof LegacyRuinsRelay))link.checker=new LegacyRuinsRelay(m);
        return true;
    }
    @Override public boolean conditionsMet(){
        var sector=Global.getSector();
        return sector!=null && !CoopAcademyResearchAuthority.blocksLocalOperation(sector,mission)
                && sector.getIntelManager()!=null && sector.getIntelManager().isPlayerInRangeOfCommRelay();
    }
    static boolean managed(GADataFromRuins m){
        if(m instanceof CoopAcademyRuinsMission)return true;
        var link=relay(m);
        return link!=null && link.checker instanceof LegacyRuinsRelay;
    }
    static SectorEntityToken target(GADataFromRuins m){
        var kind = variation(m);
        return kind == null || kind == GADataFromRuins.Variation.DECIV ? null : readySite(m);
    }
    static SectorEntityToken distractionTarget(GADataFromRuins m) {
        return variation(m) == GADataFromRuins.Variation.DECIV ? readySite(m) : null;
    }
    static PlanetAPI originalPlanet(GADataFromRuins m) { return PLANET == null ? null : (PlanetAPI) PLANET.get(m); }
    static GADataFromRuins.Variation variation(GADataFromRuins m) {
        return VARIATION == null ? null : (GADataFromRuins.Variation) VARIATION.get(m);
    }
    static int piratePayment(GADataFromRuins m) {
        var kind = variation(m);
        return PIRATES != null && (kind == GADataFromRuins.Variation.DECIV || kind == GADataFromRuins.Variation.BASIC)
                ? (int) PIRATES.get(m) : 0;
    }
    private static PlanetAPI readySite(GADataFromRuins m) {
        if (!managed(m) || m.getCurrentStage() != GADataFromRuins.Stage.GO_TO_RUINS
                || piratePayment(m) > 0 && CoopAcademyRuinsMission.originalPirate(m) == null) return null;
        return markedSite(m);
    }
    private static PlanetAPI markedSite(GADataFromRuins m) {
        var planet = originalPlanet(m);
        var data=m.getData(m.getCurrentStage());
        if(planet==null || !planet.isAlive() || data==null || data.important==null)return null;
        var relevant=data.important.stream().filter(mark->mark!=null && "$gaData_targetPlanet".equals(mark.flag)).toList();
        var memory=planet.getMemoryWithoutUpdate();
        if(relevant.size()==1 && relevant.get(0).entity==planet && relevant.get(0).memory==memory
                && memory!=null && memory.getBoolean("$gaData_targetPlanet"))return planet;
        // Reuse the exact planet from the saved objective when the original display marker was missing.
        var sector=Global.getSector();
        return relevant.isEmpty() && sector!=null && sector.getMemoryWithoutUpdate()!=null
                && sector.getMemoryWithoutUpdate().get(CoopAcademyRuinsMission.REFERENCE)==m
                && planet.getId()!=null && sector.getEntityById(planet.getId())==planet?planet:null;
    }
    static boolean assignable(GADataFromRuins m){
        if (!managed(m)) return false;
        if (m.getCurrentStage() == GADataFromRuins.Stage.GET_IN_COMMS_RANGE) return true;
        return m.getCurrentStage() == GADataFromRuins.Stage.GO_TO_RUINS && variation(m) != null && markedSite(m) != null
                && (piratePayment(m) <= 0 || CoopAcademyRuinsMission.originalPirate(m) != null
                || CoopAcademyRuinsMission.pirateTrigger(m) != null);
    }

    static void rebindPlanet(SectorAPI sector, GADataFromRuins mission) {
        var saved = originalPlanet(mission);
        var memory = sector.getMemoryWithoutUpdate();
        if (PLANET==null || !managed(mission) || mission.getCurrentStage() != GADataFromRuins.Stage.GO_TO_RUINS
                || memory == null || memory.get(CoopAcademyRuinsMission.REFERENCE) != mission || memory.getBoolean("$gaData_gotData")
                || memory.getBoolean("$gaData_gaveCoordsToPirates")) return;
        var data = mission.getData(GADataFromRuins.Stage.GO_TO_RUINS);
        var marks = data.important.stream().filter(mark -> "$gaData_targetPlanet".equals(mark.flag)).toList();
        if (saved==null) {
            var live=LegacyAcademyPlanet.fromMarker(sector,mission,"$gaData_targetPlanet");
            if (live==null || marks.size()>1 || marks.size()==1 && (marks.get(0).entity!=live || marks.get(0).memory!=live.getMemoryWithoutUpdate())) return;
            PLANET.set(mission,live);
            if (piratePayment(mission)>0 && CoopAcademyRuinsMission.originalPirate(mission)==null && CoopAcademyRuinsMission.pirateTrigger(mission)==null) {
                PLANET.set(mission,null);
                return;
            }
            if (marks.isEmpty()) mission.makeImportant(live,"$gaData_targetPlanet",GADataFromRuins.Stage.GO_TO_RUINS);
            return;
        }
        if (saved.getId()==null || sector.getEntityById(saved.getId())==saved) return;
        var replacement=LegacyAcademyPlanet.replacement(sector,saved);
        if (replacement==null) return;
        if (marks.size()>1 || marks.size()==1 && (marks.get(0).entity!=saved || marks.get(0).memory!=saved.getMemoryWithoutUpdate())) return;
        if (piratePayment(mission)>0 && !CoopAcademyRuinsMission.rebindOriginalPatrol(mission,saved,replacement)) return;
        data.important.removeAll(marks);
        PLANET.set(mission, replacement);
        mission.makeImportant(replacement, "$gaData_targetPlanet", GADataFromRuins.Stage.GO_TO_RUINS);
    }
}

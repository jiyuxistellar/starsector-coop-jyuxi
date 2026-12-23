package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.JailbreakMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import java.util.ArrayList;
import java.util.List;

/** The original escapee can be surrendered only to this mission's own mercenary fleet. */
final class JailbreakMercenaryDeal {
    private static final String CHOICE="MISSION_PORT_SURRENDER.";
    private static final String WANTS="$fwt_wantsThing";

    private JailbreakMercenaryDeal() {}

    static boolean isChoice(String option) {return option.startsWith(CHOICE);}
    static String targetId(String option) {return option.substring(CHOICE.length());}

    static boolean blocksStock(SectorAPI sector,SectorEntityToken target) {
        if (sector==null || !(target instanceof CampaignFleetAPI fleet)
                || fleet.getMemoryWithoutUpdate()==null) return false;
        var memory=fleet.getMemoryWithoutUpdate();
        return memory.get("$jabr_ref") instanceof JailbreakMission mission && memory.get("$fwt_ref")==mission
                && MarketRaidContracts.managesJailbreak(sector,mission);
    }

    static List<CareerBoard.Choice> choices(SectorAPI sector,BaseHubMission mission,CampaignFleetAPI actor) {
        var location=actor.getContainingLocation();
        if(location==null || location.getFleets()==null)return List.of();
        var choices=new ArrayList<CareerBoard.Choice>();
        for(var fleet:location.getFleets()) {
            String id=fleet.getId();
            if(id!=null && !id.isBlank() && id.length()<=120 && sector.getEntityById(id)==fleet && canSurrender(mission,actor,fleet))
                choices.add(new CareerBoard.Choice(CHOICE+id,"把越狱者交给索人的佣兵并放弃委托"));
        }
        return choices;
    }

    private static boolean canSurrender(BaseHubMission mission,CampaignFleetAPI actor,CampaignFleetAPI fleet) {
        if (mission.getClass()!=JailbreakMission.class || mission.getCurrentStage()!=JailbreakMission.Stage.RETURN
                || fleet==actor || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || fleet.getBattle()!=null || !NativeCareerMissions.near(actor,fleet)) return false;
        return demandsEscapee(mission,fleet);
    }

    private static boolean demandsEscapee(BaseHubMission mission,CampaignFleetAPI fleet) {
        var memory=fleet.getMemoryWithoutUpdate();
        if(memory==null || memory.get("$fwt_ref")!=mission || memory.get("$jabr_ref")!=mission
                || !memory.getBoolean(WANTS) || !memory.getBoolean("$fwt_aggressive")
                || !"FWTDefaultFailTrigger".equals(memory.get("$fwt_missionFailTrigger"))) return false;
        var faction=fleet.getFaction();
        if (faction==null || !(Factions.MERCENARY.equals(faction.getId()) || Factions.INDEPENDENT.equals(faction.getId())
                && Factions.MERCENARY.equals(memory.get("$fwt_originalFaction")))) return false;
        var payment=memory.get("$fwt_payment");
        return "0".equals(payment) || payment instanceof Number amount && amount.doubleValue()==0;
    }

    static List<CampaignFleetAPI> activePursuit(SectorAPI sector,BaseHubMission mission) {
        if(sector.getAllLocations()==null)return List.of();
        var result=new ArrayList<CampaignFleetAPI>();
        for(var location:sector.getAllLocations()) {
            if(location.getFleets()==null)continue;
            for(var fleet:location.getFleets())if(fleet.isAlive() && !fleet.isDespawning() && demandsEscapee(mission,fleet)
                    && !result.contains(fleet))result.add(fleet);
        }
        return result;
    }

    static boolean surrender(SectorAPI sector,BaseHubMission mission,CampaignFleetAPI actor,String id) {
        if (id==null || !(sector.getEntityById(id) instanceof CampaignFleetAPI fleet) || !canSurrender(mission,actor,fleet)) return false;
        var memory=fleet.getMemoryWithoutUpdate();
        Misc.clearFlag(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        Misc.clearFlag(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF);
        memory.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        memory.unset(MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF);
        Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"generic",true,-1f);
        if(fleet.getAI()!=null) fleet.getAI().setActionTextOverride(null);
        if(fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(fleet,true);
        mission.setCurrentStage(JailbreakMission.Stage.FAILED,null,null);
        memory.unset(WANTS);
        return true;
    }
}

package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import org.lwjgl.util.vector.Vector2f;

import java.util.Objects;

/** One persistent owner for a mission fleet, including when that player gets a new mirror. */
final class CoopMissionPursuit implements EveryFrameScript {
    static final String OWNER = "$coopMissionPursuitOwner";
    private final CampaignFleetAPI patrol;
    private final String owner;
    private final float duration;
    private final BaseHubMission jailbreak;
    private final boolean mining;
    private final boolean tutorial;
    private BornanewFilesFalseIdols falseIdols;
    private BaseHubMission stationConstruction;
    private float elapsed;
    private CampaignFleetAPI lastActor;
    private transient String missionId;

    private CoopMissionPursuit(CampaignFleetAPI patrol, String owner, float duration, BaseHubMission jailbreak, boolean mining,
                               boolean tutorial, BornanewFilesFalseIdols falseIdols) {
        this.patrol = patrol;
        this.owner = owner;
        this.duration = duration;
        this.jailbreak=jailbreak;
        this.mining=mining;
        this.tutorial = tutorial;
        this.falseIdols = falseIdols;
    }

    static boolean bind(CampaignFleetAPI patrol, String owner, float days) {
        return bind(patrol,owner,days,null);
    }

    static boolean bind(CampaignFleetAPI patrol,String owner,float days,BaseHubMission jailbreak) {
        return bind(patrol,owner,days,jailbreak,false,false,null);
    }

    static boolean bindMining(CampaignFleetAPI patrol,String owner) {
        return bind(patrol,owner,15.5f,null,true,false,null);
    }

    static boolean bindTutorial(CampaignFleetAPI patrol, String owner, float days) {
        return bind(patrol, owner, days, null, false, true, null);
    }

    static boolean bindFalseIdols(CampaignFleetAPI patrol, String owner, BornanewFilesFalseIdols mission) {
        for (var script : patrol.getScripts()) {
            if (script instanceof CoopMissionPursuit pursuit && pursuit.patrol == patrol && pursuit.jailbreak == null
                    && !pursuit.mining && !pursuit.tutorial && (pursuit.falseIdols == null || pursuit.falseIdols == mission)) {
                pursuit.falseIdols = mission;
                return true;
            }
        }
        return bind(patrol, owner, 1000f, null, false, false, mission);
    }

    static boolean adoptFalseIdols(CampaignFleetAPI patrol, String owner, BornanewFilesFalseIdols mission, CampaignFleetAPI host) {
        var order = patrol.getCurrentAssignment();
        if (order == null || order.getAssignment() != FleetAssignment.INTERCEPT || order.getTarget() != host) return true;
        float remaining = order.getMaxDurationInDays() - order.getElapsedDays();
        if (!Float.isFinite(remaining)) return false;
        if (remaining <= 0f) return true;
        patrol.removeFirstAssignment();
        return bind(patrol, owner, remaining, null, false, false, mission);
    }

    private static boolean bind(CampaignFleetAPI patrol, String owner, float days, BaseHubMission jailbreak, boolean mining,
                                boolean tutorial, BornanewFilesFalseIdols falseIdols) {
        if (patrol == null || !patrol.isAlive() || patrol.isDespawning() || patrol.getMemoryWithoutUpdate() == null
                || owner == null || owner.isBlank() || !Float.isFinite(days) || days <= 0f) return false;
        var memory = patrol.getMemoryWithoutUpdate();
        var assigned = memory.get(OWNER);
        if (assigned != null && (!tutorial || !owner.equals(assigned) || patrol.hasScriptOfClass(CoopMissionPursuit.class)))
            return owner.equals(assigned);
        memory.set(OWNER, owner);
        var pursuit = new CoopMissionPursuit(patrol, owner, days, jailbreak, mining, tutorial, falseIdols);
        patrol.addScript(pursuit);
        pursuit.retarget();
        return true;
    }

    static void adoptJailbreak(CampaignFleetAPI patrol,String owner,BaseHubMission mission,CampaignFleetAPI host) {
        if(patrol.getMemoryWithoutUpdate().contains(OWNER) || Misc.isFleetReturningToDespawn(patrol))return;
        var order=patrol.getCurrentAssignment();
        if(order==null || order.getAssignment()!=FleetAssignment.INTERCEPT || order.getTarget()!=host)return;
        float remaining=order.getMaxDurationInDays()-order.getElapsedDays();
        if(!Float.isFinite(remaining) || remaining<=0f)return;
        patrol.removeFirstAssignment();
        bind(patrol,owner,remaining,mission);
    }

    @Override public boolean isDone() {
        return !patrol.isAlive() || patrol.isDespawning() || patrol.getMemoryWithoutUpdate().getBoolean(KnightPatherPatrol.PEACE)
                || tutorial && !patrol.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE);
    }
    @Override public boolean runWhilePaused() { return false; }

    @Override public void advance(float amount) {
        var sector = Global.getSector();
        if (isDone() || sector == null || sector.getClock() == null || patrol.getBattle() != null) return;
        elapsed += sector.getClock().convertToDays(amount);
        retarget();
    }

    private void retarget() {
        var sector = Global.getSector();
        if (sector == null || patrol.getAI() == null || patrol.getBattle() != null) return;
        var mirrors = CoopGuestMirrorHandle.allCurrent();
        var memory=patrol.getMemoryWithoutUpdate();
        if (stationConstruction==null && memory.getBoolean("$nex_buildStation_interception")
                && memory.get("$nex_buildStation_ref") instanceof BaseHubMission mission
                && "nex_buildStation".equals(mission.getMissionId())) stationConstruction=mission;
        String currentOwner=owner;
        if(jailbreak!=null || stationConstruction!=null) {
            if(missionId==null)missionId=NativeCareerMissions.savedIdentity(sector,jailbreak!=null?jailbreak:stationConstruction);
            if(missionId!=null)currentOwner=CareerBoard.table(sector.getPersistentData(),"owners").getOrDefault(missionId,owner);
            if(!currentOwner.equals(memory.get(OWNER)))memory.set(OWNER,currentOwner);
        } else if (falseIdols != null) {
            if (missionId == null) missionId = NativeCareerMissions.savedIdentity(sector, falseIdols);
            if (missionId != null) currentOwner = CareerBoard.table(sector.getPersistentData(), "owners").get(missionId);
            if (currentOwner == null) memory.unset(OWNER);
            else if (!currentOwner.equals(memory.get(OWNER))) memory.set(OWNER, currentOwner);
        }
        var actor = NexMissionTravel.returnActor(sector, currentOwner);
        if (actor != null && (!actor.isAlive() || actor.isDespawning())) actor = null;
        var commander = sector.getPlayerFleet();
        if (commander != null && commander != actor) patrol.getAI().doNotAttack(commander, 1f);
        for (var observer : mirrors.values()) if (observer != actor) patrol.getAI().doNotAttack(observer, 1f);
        boolean finished=jailbreak!=null && (jailbreak.isEnding() || jailbreak.isEnded() || jailbreak.getResult()!=null
                || jailbreak.getCurrentStage()!=com.fs.starfarer.api.impl.campaign.missions.JailbreakMission.Stage.RETURN);
        finished |= stationConstruction!=null && (stationConstruction.isEnding() || stationConstruction.isEnded()
                || stationConstruction.getResult()!=null || Misc.isFleetReturningToDespawn(patrol)
                || !"DELIVER".equals(Objects.toString(stationConstruction.getCurrentStage())));
        finished |= falseIdols != null && (falseIdols.isEnding() || falseIdols.isEnded() || falseIdols.getResult() != null
                || falseIdols.getCurrentStage() != BornanewFilesFalseIdols.Stage.INVESTIGATE_PATHER_STATION);
        if(finished && lastActor!=null) {
            var order=patrol.getCurrentAssignment();
            if(order!=null && order.getAssignment()==FleetAssignment.INTERCEPT && order.getTarget()==lastActor)patrol.removeFirstAssignment();
            if(patrol.getCurrentAssignment()==null)Misc.giveStandardReturnToSourceAssignments(patrol);
            lastActor=null;
        }
        if(finished){if(actor!=null)patrol.getAI().doNotAttack(actor,1f);return;}
        var current = patrol.getCurrentAssignment();
        boolean miningOrderLost = mining && actor != null && (current == null || current.getTarget() != actor
                || current.getAssignment() != FleetAssignment.INTERCEPT && current.getAssignment() != FleetAssignment.ATTACK_LOCATION);
        if (lastActor == actor && !miningOrderLost) return;
        if (mining && lastActor != null && lastActor != actor) patrol.getAI().doNotAttack(lastActor, 1f);
        if(mining && lastActor!=null && current!=null && current.getAssignment()==FleetAssignment.ATTACK_LOCATION && current.getTarget()==lastActor) {
            patrol.removeFirstAssignment();current=patrol.getCurrentAssignment();
        }
        if (lastActor != null && current != null && current.getAssignment() == FleetAssignment.INTERCEPT
                && current.getTarget() == lastActor) patrol.removeFirstAssignment();
        if(mining && current!=null && current.getAssignment()==FleetAssignment.HOLD)patrol.removeFirstAssignment();
        lastActor = actor;
        float remaining = duration - elapsed;
        if (actor != null && remaining > 0f) {
            if (jailbreak != null || tutorial || falseIdols != null)
                patrol.getMemoryWithoutUpdate().set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(actor.getLocation()), remaining);
            if (patrol.getAI() instanceof ModularFleetAIAPI modular) modular.getTacticalModule().setTarget(actor);
            float approach=mining?Math.max(0,0.5f-elapsed):0;
            patrol.addAssignmentAtStart(FleetAssignment.INTERCEPT, actor, remaining-approach, null);
            if(approach>0f)patrol.addAssignmentAtStart(FleetAssignment.ATTACK_LOCATION,actor,approach,null);
        } else if(mining && remaining>0f && patrol.getContainingLocation()!=null) {
            var position=patrol.getLocation();
            patrol.addAssignmentAtStart(FleetAssignment.HOLD,patrol.getContainingLocation().createToken(position.x,position.y),remaining,null);
        }
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;
import org.lwjgl.util.vector.Vector2f;

/** Retains the generated mission triggers and stock one-shot removal, substituting their actual traveller. */
final class NexMissionTravel {
    private NexMissionTravel() {}
    static void bind(BaseHubMission mission,String owner) {
        for (var trigger:mission.getTriggers()) {
            var condition=trigger.getCondition();
            if (condition instanceof BaseHubMission.InHyperRangeOfEntityChecker || condition instanceof BaseHubMission.InRangeOfEntityChecker
                    || condition instanceof BaseHubMission.EnteredLocationChecker) trigger.setCondition(new Travel(owner,condition));
            else if (condition instanceof Travel travel && !Objects.equals(owner, travel.owner))
                trigger.setCondition(new Travel(owner,travel.stock));
            boolean patherRoute = mission instanceof LuddicKnightErrant
                    && trigger.getStages().contains(LuddicKnightErrant.Stage.GO_TO_MAZALOT)
                    || mission instanceof BornanewFilesFalseIdols
                    && trigger.getStages().contains(BornanewFilesFalseIdols.Stage.INVESTIGATE_PATHER_STATION);
            var actions=trigger.getActions();
            for (int i=0;i<actions.size();i++) {
                if (patherRoute && bindPatherAction(actions, i, owner)) continue;
                if (actions.get(i) instanceof Intercept old && !Objects.equals(owner, old.owner)) {
                    actions.set(i,new Intercept(owner,old.hostile));
                    continue;
                }
                if (!(actions.get(i) instanceof HubMissionWithTriggers.OrderFleetInterceptPlayerAction action)) continue;
                try {
                    var field=MethodHandles.privateLookupIn(action.getClass(),MethodHandles.lookup())
                            .findVarHandle(HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class,"makeHostile",boolean.class);
                    actions.set(i,new Intercept(owner,(boolean)field.get(action)));
                } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
            }
        }
    }

    private static boolean bindPatherAction(java.util.List<MissionTrigger.TriggerAction> actions, int slot, String owner) {
        var action = actions.get(slot);
        if (action instanceof KnightIntercept || action instanceof Intercept
                || action instanceof HubMissionWithTriggers.OrderFleetInterceptPlayerAction) {
            if (!(action instanceof KnightIntercept order) || !Objects.equals(owner, order.owner()))
                actions.set(slot,new KnightIntercept(owner));
            return true;
        }
        if (GuestPosition.available()) {
            if (action instanceof HubMissionWithTriggers.PickLocationTowardsPlayerAction)
                actions.set(slot,new GuestPosition(owner,action));
            else if (action instanceof GuestPosition old && !Objects.equals(owner, old.owner()))
                actions.set(slot,new GuestPosition(owner,old.original()));
        }
        return false;
    }

    private record KnightIntercept(String owner) implements MissionTrigger.TriggerAction {
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var patrol = context.fleet;
            String flag = context.mission instanceof BornanewFilesFalseIdols ? "$bffi_patherIntercept" : KnightPatherPatrol.STOCK;
            if (owner == null || patrol == null || !patrol.getMemoryWithoutUpdate().getBoolean(flag)) return;
            if (patrol.getAI() == null) patrol.setAI(Global.getFactory().createFleetAI(patrol));
            if (context.mission instanceof BornanewFilesFalseIdols falseIdols)
                CoopMissionPursuit.bindFalseIdols(patrol, owner, falseIdols);
            else CoopMissionPursuit.bind(patrol, owner, 1000f);
            if (!patrol.hasScriptOfClass(MissionFleetAutoDespawn.class))
                patrol.addScript(new MissionFleetAutoDespawn(context.mission,patrol));
        }
    }

    static void bindJailbreakReturn(BaseHubMission mission,String owner) {
        for(var trigger:mission.getTriggers()){
            if(!trigger.getStages().contains(com.fs.starfarer.api.impl.campaign.missions.JailbreakMission.Stage.RETURN))continue;
            var condition=trigger.getCondition();
            if(condition instanceof Travel travel) {
                int intercept=CoopKallichorePatrol.uniqueAction(trigger,GuestReturnIntercept.class);
                int placement=CoopKallichorePatrol.uniqueAction(trigger,GuestPosition.class);
                if(intercept<0 || placement<0 || !GuestPosition.available() || owner.equals(travel.owner))continue;
                var actions=trigger.getActions();
                var previous=(GuestPosition)actions.get(placement);
                actions.set(placement,new GuestPosition(owner,previous.original()));
                actions.set(intercept,new GuestReturnIntercept(owner));
                trigger.setCondition(new Travel(owner,travel.stock));
                continue;
            }
            if(!(condition instanceof BaseHubMission.InHyperRangeOfEntityChecker || condition instanceof BaseHubMission.EnteredLocationChecker))continue;
            var actions=trigger.getActions();
            int intercept=CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class);
            int placement=CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.PickLocationTowardsPlayerAction.class);
            int stop=CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.OrderFleetStopPursuingPlayerUnlessInStage.class);
            if(intercept<0 || placement<0 || stop<0 || !GuestPosition.available()) continue;
            actions.set(placement,new GuestPosition(owner,actions.get(placement)));
            actions.set(intercept,new GuestReturnIntercept(owner));
            actions.remove(stop);
            trigger.setCondition(new Travel(owner,condition));
        }
    }

    static CampaignFleetAPI returnActor(SectorAPI sector,String owner) {
        if (owner == null) return null;
        if(sector!=null && sector.getPersistentData()!=null
                && owner.equals(sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))) return sector.getPlayerFleet();
        return CoopGuestMirrorHandle.current(owner);
    }

    private record GuestReturnIntercept(String owner) implements MissionTrigger.TriggerAction {
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var actor=returnActor(Global.getSector(),owner);
            if(actor==null || context.fleet==null || !(context.mission instanceof BaseHubMission mission))return;
            var fleet=context.fleet;
            if(fleet.getAI()==null) fleet.setAI(Global.getFactory().createFleetAI(fleet));
            fleet.getMemoryWithoutUpdate().set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET,new Vector2f(actor.getLocation()),1000f);
            CoopMissionPursuit.bind(fleet,owner,1000f,mission);
            if(!fleet.hasScriptOfClass(MissionFleetAutoDespawn.class))
                fleet.addScript(new NativeKantaRetaliation.GuestCleanup(mission,fleet,owner,null));
        }
    }

    record GuestPosition(String owner,MissionTrigger.TriggerAction original) implements MissionTrigger.TriggerAction {
        private static final Class<?> TYPE=HubMissionWithTriggers.PickLocationTowardsPlayerAction.class;
        private static final VarHandle ENTITY=field("entity",SectorEntityToken.class),
                ARC=field("arc",float.class), MIN=field("minDist",float.class),
                MAX=field("maxDist",float.class), SPACING=field("minDistFromPlayer",float.class);

        private static VarHandle field(String name,Class<?> type) {
            try {return MethodHandles.privateLookupIn(TYPE,MethodHandles.lookup()).findVarHandle(TYPE,name,type);}
            catch(ReflectiveOperationException unavailable){return null;}
        }

        static boolean available(){return ENTITY!=null && ARC!=null && MIN!=null && MAX!=null && SPACING!=null;}

        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var actor=returnActor(Global.getSector(),owner);
            var anchor=(SectorEntityToken)ENTITY.get(original);
            if(actor==null || anchor==null || !(context.mission instanceof BaseHubMission m))return;
            var random=m.getGenRandom();
            float angle=actor.getContainingLocation()==anchor.getContainingLocation()
                    ? Misc.getAngleInDegrees(actor.getLocation(),anchor.getLocation())+180f:random.nextFloat()*360f;
            var point=HubMissionWithTriggers.pickLocationWithinArc(random,anchor,angle,(float)ARC.get(original),0f,
                    (float)MIN.get(original),(float)MAX.get(original));
            if(actor.getContainingLocation()==anchor.getContainingLocation() && Misc.getDistance(actor.getLocation(),point)<(float)SPACING.get(original))
                point=HubMissionWithTriggers.pickLocationWithinArc(random,anchor,angle+180f,(float)ARC.get(original),0f,
                        (float)MIN.get(original),(float)MAX.get(original));
            context.coordinates=point;context.containingLocation=anchor.getContainingLocation();
        }
    }
    private static final class Travel implements BaseHubMission.ConditionChecker {
        private final String owner;
        private final BaseHubMission.ConditionChecker stock;
        Travel(String owner,BaseHubMission.ConditionChecker stock) { this.owner=owner;this.stock=stock; }
        @Override public boolean conditionsMet() {
            var fleet=returnActor(Global.getSector(),owner);
            if (fleet==null || !fleet.isAlive() || fleet.isDespawning() || fleet.getContainingLocation()==null) return false;
            if (stock instanceof BaseHubMission.InHyperRangeOfEntityChecker gate)
                return (!gate.requirePlayerInHyperspace || fleet.isInHyperspace()) && Misc.getDistanceLY(fleet,gate.entity)<gate.rangeLY;
            if (stock instanceof BaseHubMission.InRangeOfEntityChecker gate)
                return fleet.getContainingLocation()==gate.entity.getContainingLocation() && Misc.getDistance(fleet,gate.entity)<gate.range;
            return stock instanceof BaseHubMission.EnteredLocationChecker gate && gate.location==fleet.getContainingLocation();
        }
    }
    private static final class Intercept implements MissionTrigger.TriggerAction {
        private final String owner;
        private final boolean hostile;
        Intercept(String owner,boolean hostile) {this.owner=owner;this.hostile=hostile;}
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var fleet=context.fleet;var actor=returnActor(Global.getSector(),owner);
            if (fleet==null || actor==null) return;
            if (fleet.getAI()==null) fleet.setAI(Global.getFactory().createFleetAI(fleet));
            var mem=fleet.getMemoryWithoutUpdate();
            if (hostile) {mem.unset(MemFlags.MEMORY_KEY_MAKE_ALLOW_DISENGAGE);mem.set(MemFlags.MEMORY_KEY_MAKE_HOSTILE,true,1000f);}
            mem.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET,new Vector2f(actor.getLocation()),1000f);
            if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().setTarget(actor);
            fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT,actor,1000f,null);
            if (!fleet.hasScriptOfClass(MissionFleetAutoDespawn.class)) fleet.addScript(new MissionFleetAutoDespawn(context.mission,fleet));
        }
    }
}

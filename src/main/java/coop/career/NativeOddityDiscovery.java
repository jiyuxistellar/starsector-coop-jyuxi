package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.world.NamelessRock;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import org.lwjgl.util.vector.Vector2f;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

/** Starts the stock mission from an authenticated array discovery or Elek's invitation. */
final class NativeOddityDiscovery {
    static final String CARD = "oddity-array-first";
    static final String OPTION = "gaDHO_justFoundArray5";
    static final String INVITATION_CARD = "oddity-elek-invitation";
    static final String INVITATION_OPTION = "coopOddityAnswerInvite";
    private static final String PROOF = "oddityArrayFirst";
    private static final String INVITATION_PROOF = "oddityInvitationPort";
    private static final String INVITED = "$gaDHO_didInvite";
    private static final String REFERENCE = "$gaDHO_ref";
    private static final String FOUND = "$gaDHO_foundArrayFirst";
    private static final String TO_ELEK = "$gaDHO_arrayFirstThenElek";
    private static final String TO_ABYSS = "$gaDHO_arrayFirstThenAbyss";
    private static final String ELEK = "ask-elek", ABYSS = "enter-abyss", ANSWER = "answer-elek";
    private final SectorAPI sector;
    private final String host;
    private final BiFunction<GADetectHyperspaceOddity,String,String> assign;
    private final BiPredicate<String,String> docked;
    private final Map<String,Long> observed = new HashMap<>();
    private final Map<String,Invitation> invitations = new HashMap<>();
    private final Map<String,String> route;
    private record Invitation(String market,long until) {}

    NativeOddityDiscovery(SectorAPI sector,String host,BiFunction<GADetectHyperspaceOddity,String,String> assign,
                         BiPredicate<String,String> docked) {
        this.sector=sector;
        this.host=host;
        this.assign=assign;
        this.docked=docked;
        route=CareerBoard.table(sector.getPersistentData(),"oddityArrayDiscovery");
    }

    private static SectorEntityToken array(SectorAPI sector) {
        if (sector == null || sector.getPersistentData() == null) return null;
        if (!(sector.getPersistentData().get(NamelessRock.ONESLAUGHT_SENSOR_ARRAY) instanceof SectorEntityToken array)
                || !array.isAlive() || array.isExpired() || array.getId() == null || array.getId().isBlank()
                || array.getStarSystem() == null || array.getMemoryWithoutUpdate() == null
                || !array.getMemoryWithoutUpdate().getBoolean(NamelessRock.ONESLAUGHT_SENSOR_ARRAY)) return null;
        return array;
    }

    static boolean nativeInput(SectorAPI sector,InteractionDialogAPI dialog) {
        var original = array(sector);
        return original != null && dialog != null && dialog.getInteractionTarget() == original
                && dialog.getOptionPanel() != null && dialog.getOptionPanel().hasOption(OPTION);
    }

    static boolean nativeInvitation(InteractionDialogAPI dialog) {
        return dialog!=null && dialog.getInteractionTarget()!=null && dialog.getInteractionTarget().getMarket()!=null
                && dialog.getOptionPanel()!=null && dialog.getOptionPanel().hasOption(INVITATION_OPTION);
    }

    static boolean alreadyStarted(SectorAPI sector,InteractionDialogAPI dialog) {
        return dialog != null && array(sector) == dialog.getInteractionTarget() && sector.getMemoryWithoutUpdate() != null
                && sector.getMemoryWithoutUpdate().get(REFERENCE) != null;
    }

    static void write(SectorAPI sector,Map<String,Object> body) {
        var ui = sector.getCampaignUI();
        if (ui != null && nativeInput(sector,ui.getCurrentInteractionDialog())) body.put(PROOF,1);
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if (nativeInvitation(dialog)) body.put(INVITATION_PROOF,dialog.getInteractionTarget().getMarket().getId());
    }

    void observe(String actor,Map<String,Object> body) {
        if (body.get(PROOF) instanceof Number proof && proof.longValue() == 1) observed.put(actor,System.nanoTime());
        else observed.remove(actor);
        if (body.get(INVITATION_PROOF) instanceof String market && !market.isBlank() && market.length()<=200)
            invitations.put(actor,new Invitation(market,System.nanoTime()+5_000_000_000L));
        else invitations.remove(actor);
    }

    private CampaignFleetAPI eligible(String actor) {
        if (!observed.containsKey(actor) || System.nanoTime()-observed.get(actor)>5_000_000_000L) return null;
        var ship=eligibleActor(actor);
        var site=array(sector);
        return ship!=null && site!=null && NativeCareerMissions.near(ship,site) && closestJumpPoint(site,ship)!=null?ship:null;
    }

    private CampaignFleetAPI eligibleActor(String actor) {
        if (actor.equals(host) || sector!=Global.getSector()) return null;
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(REFERENCE) != null || global.getBoolean("$gaDHO_inProgress") || global.getBoolean("$foundOneslaught")
                || global.getBoolean("$gaDHO_missionCompleted") || global.getBoolean("$gaDHO_completed")) return null;
        var ship=CoopGuestMirrorHandle.current(actor);
        return ship!=null && ship.getBattle()==null && !ship.isDespawning() && !ship.isInHyperspaceTransition()?ship:null;
    }

    private MarketAPI invitationPort(String actor,CampaignFleetAPI ship) {
        var visit=invitations.get(actor);
        if (ship==null || visit==null || System.nanoTime()-visit.until()>0 || sector.getEconomy()==null || array(sector)==null
                || sector.getMemoryWithoutUpdate().getBoolean(INVITED) || !docked.test(actor,visit.market())) return null;
        var port=sector.getEconomy().getMarket(visit.market());
        var character=sector.getCharacterData();
        boolean transpose=RoomStoryUnlocks.earned(sector.getPersistentData()).contains(Abilities.TRANSVERSE_JUMP)
                || character!=null && character.getAbilities()!=null && character.getAbilities().contains(Abilities.TRANSVERSE_JUMP);
        return invitationTerms(port,ship,sector.getMemoryWithoutUpdate().getFloat("$daysSinceStart"),transpose)?port:null;
    }

    static boolean invitationTerms(MarketAPI port,CampaignFleetAPI actor,float age,boolean transJump) {
        return port!=null && port.isInEconomy() && !port.isHidden() && port.getSize()>3 && port.getDaysInExistence()>60f
                && port.getFactionId()!=null && !Set.of(Factions.PIRATES,Factions.LUDDIC_PATH,Factions.LUDDIC_CHURCH).contains(port.getFactionId())
                && port.hasCondition(Conditions.COMM_RELAY) && actor.isTransponderOn() && NativeCareerMissions.near(actor,port.getPrimaryEntity())
                && age>365f && transJump;
    }

    List<CareerBoard.Card> cards(String actor) {
        var port=invitationPort(actor,eligibleActor(actor));
        if (port!=null) return List.of(CareerBoard.Card.of(INVITATION_CARD,1,"艾莱克的通讯邀请",port.getName(),actor,port.getId(),
                "等待本人接收",port.getFactionId(),List.of(new CareerBoard.Choice(ANSWER,"接收邀请，前往银河学院见艾莱克"))));
        if (eligible(actor)==null) return List.of();
        var site=array(sector);
        return List.of(CareerBoard.Card.of(CARD,1,"解读原传感阵列的坐标","选择是否先向艾莱克了解情况。",actor,site.getId(),"等待发现者选择",
                site.getId(),List.of(new CareerBoard.Choice(ELEK,"先去银河学院见艾莱克"),new CareerBoard.Choice(ABYSS,"直接前往深渊坐标"))));
    }

    String execute(String actor,CareerBoard.Card card,String choice) {
        if (INVITATION_CARD.equals(card.id())) {
            var visitor=eligibleActor(actor);
            var port=invitationPort(actor,visitor);
            if (!ANSWER.equals(choice) || port==null || !cards(actor).contains(card)) return "原通讯邀请或停靠口已变化";
            return start(actor,visitor,port,ANSWER);
        }
        if (!cards(actor).contains(card) || !Set.of(ELEK,ABYSS).contains(choice)) return "原阵列、出发条件或委托归属已变化";
        var visitor=eligible(actor);
        if (visitor==null) return "原阵列已离开接触范围";
        return start(actor,visitor,array(sector).getMarket(),choice);
    }

    private String start(String actor,CampaignFleetAPI visitor,MarketAPI port,String choice) {
        if (Global.getSettings()==null) return "缺少原版超空间异常委托";
        var site=array(sector);
        var spec=Global.getSettings().getMissionSpec("gaDHO");
        if (spec==null || !(spec.createMission() instanceof GADetectHyperspaceOddity mission)) return "缺少原版超空间异常委托";
        var point=closestJumpPoint(site,visitor);
        var system=site.getStarSystem();
        if (point==null && jumpPoints(system).isEmpty()) return "阵列入口已变化";
        var memory=sector.getMemoryWithoutUpdate();
        boolean hadFound=memory.getBoolean(FOUND);
        if (!ANSWER.equals(choice)) memory.set(FOUND,true);
        try {
            mission.setGenRandom(new Random(BarEventManager.getInstance().getSeed(null,null,"")));
            mission.createAndAbortIfFailed(port,false);
            if (mission.isMissionCreationAborted() || memory.get(REFERENCE)!=mission || !bindPatrol(mission,system,point,visitor)) {
                if (!mission.isMissionCreationAborted()) mission.abort();
                return "原生委托或巡逻入口已变化";
            }
            String id=assign.apply(mission,actor);
            if (ANSWER.equals(choice)) {
                var elek=sector.getImportantPeople().getPerson(People.ELEK);
                if (elek!=null && elek.getMarket()!=null && elek.getMarket().getCommDirectory()!=null) {
                    var entry=elek.getMarket().getCommDirectory().getEntryForPerson(elek.getId());
                    if (entry!=null) entry.setHidden(false);
                }
                memory.set(INVITED,true);
                memory.set("$gaDHO_elekMentionedPatron",true);
                mission.accept(null,null);
                return "已接收艾莱克原版邀请，请前往银河学院";
            }
            route.put(id,choice);
            mission.accept(null,null);
            advance();
            return !route.containsKey(id)
                    ? "已接续原版超空间异常委托" : "已登记委托发现者，原生阶段待核";
        } finally {
            if (memory.get(REFERENCE)!=mission && !hadFound) memory.unset(FOUND);
        }
    }

    void advance() {
        if (route.isEmpty() || sector.getMemoryWithoutUpdate() == null) return;
        var memory=sector.getMemoryWithoutUpdate();
        if (!(memory.get(REFERENCE) instanceof GADetectHyperspaceOddity mission)) return;
        var id=NativeCareerMissions.savedIdentity(sector,mission);
        String choice=id==null?null:route.get(id);
        if (choice==null) return;
        var expected=ELEK.equals(choice)?GADetectHyperspaceOddity.Stage.ARRAY_THEN_ELEK:GADetectHyperspaceOddity.Stage.ARRAY_THEN_ABYSS;
        if (mission.getCurrentStage()==GADetectHyperspaceOddity.Stage.VISIT_ELEK) {
            memory.set(ELEK.equals(choice)?TO_ELEK:TO_ABYSS,true);
            mission.checkStageChangesAndTriggers(null,null);
        }
        if (mission.getCurrentStage()==expected) route.remove(id);
    }

    static SectorEntityToken closestJumpPoint(SectorEntityToken site,CampaignFleetAPI visitor) {
        if (site==null || visitor==null || site.getStarSystem()==null || site.getStarSystem()!=visitor.getContainingLocation()
                || visitor.getLocation()==null) return null;
        return jumpPoints(site.getStarSystem()).stream()
                .min(Comparator.comparingDouble(jump->Misc.getDistance(jump,visitor))).orElse(null);
    }

    private static List<? extends SectorEntityToken> jumpPoints(StarSystemAPI system) {
        return system.getJumpPoints()==null?List.of():system.getJumpPoints().stream().filter(Objects::nonNull)
                .filter(jump->jump.getLocation()!=null).toList();
    }

    private static boolean bindPatrol(GADetectHyperspaceOddity mission,StarSystemAPI system,SectorEntityToken jump,CampaignFleetAPI visitor) {
        var triggers=mission.getTriggers().stream().filter(trigger -> trigger.getStages().equals(Set.of(GADetectHyperspaceOddity.Stage.VISIT_ELEK)))
                .filter(trigger->CoopKallichorePatrol.uniqueAction(trigger,HubMissionWithTriggers.SpawnFleetAtPickedLocationAction.class)>=0).toList();
        if (triggers.size()!=1) return false;
        var stock=triggers.get(0);
        int pick=CoopKallichorePatrol.uniqueAction(stock,HubMissionWithTriggers.PickLocationAtClosestToPlayerJumpPointAction.class);
        if (pick<0) return false;
        if (jump==null) {
            stock.getActions().set(pick,new RemotePatrolOrigin(system));
            return true;
        }
        var origin=new Vector2f(jump.getLocation());
        float range=HubMissionWithTriggers.DEFAULT_MIN_DIST_FROM_PLAYER;
        if (Misc.getDistance(origin,visitor.getLocation())<range) {
            var away=Misc.getUnitVectorAtDegreeAngle(Misc.getAngleInDegrees(visitor.getLocation(),origin));
            away.scale(range);
            Vector2f.add(visitor.getLocation(),away,origin);
        }
        stock.getActions().set(pick,new ArrayPatrolOrigin(jump,origin));
        return true;
    }

    private record RemotePatrolOrigin(StarSystemAPI system) implements MissionTrigger.TriggerAction {
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var points=jumpPoints(system);
            if (points.isEmpty()) return;
            var mission=(GADetectHyperspaceOddity)context.mission;
            var picked=points.get(mission.getGenRandom().nextInt(points.size()));
            context.jumpPoint=picked;
            context.coordinates=new Vector2f(picked.getLocation());
            context.containingLocation=system;
        }
    }

    private record ArrayPatrolOrigin(SectorEntityToken point,Vector2f origin) implements MissionTrigger.TriggerAction {
        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            context.jumpPoint=point;
            context.containingLocation=point.getContainingLocation();
            context.coordinates=new Vector2f(origin);
        }
    }
}

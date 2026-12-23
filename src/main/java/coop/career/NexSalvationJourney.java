package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation;
import exerelin.campaign.intel.missions.remnant.RemnantSalvation.Stage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

/** Authorizes the native finale's visits at the actual campaign sites. */
final class NexSalvationJourney {
    static final String PREFIX=NexMissionWork.PREFIX+"salvationVisit.";
    static final String REF="$nex_remSalvation_ref";
    static final String WITNESS="NEX_SALVATION_ARROYO_WITNESS";
    static final String ABANDON="ABANDON";
    private static final String WITNESSED="$nex_witnessed_arroyo_attempted_assassination";
    private static final String WRECK_MARK="$nex_remSalvation_flagship1_impFlag";
    private static final java.lang.invoke.VarHandle TALKED_ARROYO=NexMissionSite.field(RemnantSalvation.class,"talkedToArroyo",boolean.class);
    private static final java.lang.invoke.VarHandle ABANDON_STAGE=NexMissionSite.field(BaseHubMission.class,"abandonStage",Object.class);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,IntelInfoPlugin> missions;
    private final Map<String,String> owners;
    private final BiPredicate<String,String> dock;

    NexSalvationJourney(SectorAPI sector,String host,CareerTransfers transfers,BiPredicate<String,String> dock,
                       Map<String,IntelInfoPlugin> missions,Map<String,String> owners) {
        this.sector=sector;
        this.host=host;
        this.transfers=transfers;
        this.dock=dock;
        this.missions=missions;
        this.owners=owners;
    }

    static boolean original(SectorAPI sector,RemnantSalvation mission) {
        return mission.getClass()==RemnantSalvation.class && NexMissionWork.REMNANT_SALVATION.equals(mission.getMissionId())
                && mission.getPerson()!=null && RemnantQuestUtils.PERSON_DISSONANT.equals(mission.getPerson().getId())
                && sector.getMemoryWithoutUpdate().get(REF)==mission;
    }

    String accept(String actor,RemnantSalvation mission,BaseMissionHub hub) {
        if (!original(sector,mission) || mission.getCurrentStage()!=null || mission.getHub()!=hub || mission.isMissionCreationAborted()
                || !hub.getOfferedMissions().contains(mission) || hub.getOfferedMissions().stream()
                .filter(offer->NexMissionWork.REMNANT_SALVATION.equals(offer.getMissionId())).count()!=1
                || !NexMissionSite.current(mission.getBase(),sector) || !NexMissionSite.current(mission.getArroyoMarket(),sector)
                || !NexMissionSite.current(mission.getTarget(),sector)) return "异响的原生防御委托或目标市场已变化";
        if (NativeCareerMissions.registerOwnedMission(sector.getPersistentData(),mission,actor)==null)
            return "这份委托已归另一位执行人";
        NexMissionTravel.bind(mission,actor);
        try {
            hub.accept(dialog(mission.getPerson().getMarket().getPrimaryEntity()),scopes(),NexMissionWork.REMNANT_SALVATION);
        } catch (RuntimeException | LinkageError late) {
            CoopLog.warn(getClass(),"Read back the native Remnant Salvation acceptance",late);
        }
        if (mission.getCurrentStage()!=Stage.GO_TO_BASE || !sector.getIntelManager().hasIntel(mission))
            return "原生防御委托的接取结果待核对";
        return "已接取伟大救赎，请前往原遇袭基地";
    }

    private record Visit(String choice,String label,SectorEntityToken site) { }

    private List<Visit> available(String id,String actor,RemnantSalvation mission) {
        var visits=new ArrayList<Visit>();
        if (host.equals(actor) || !actor.equals(owners.get(id)) || !original(sector,mission) || mission.isEnded()
                || mission.isEnding() || mission.getResult()!=null || !(mission.getCurrentStage() instanceof Stage stage)) return visits;
        var fleet=CoopGuestMirrorHandle.current(actor);
        if (fleet==null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle()!=null || fleet.isInHyperspaceTransition()) return visits;
        var issuer=mission.getPerson();
        switch (stage) {
            case GO_TO_BASE -> {
                var base=mission.getBase();
                if (atPort(actor,fleet,base) && base.getMemoryWithoutUpdate().getBoolean("$nex_remSalvation_base_imp"))
                    visits.add(new Visit("BASE","向基地官员核对袭击者和失窃货物，取得调查线索",base.getPrimaryEntity()));
            }
            case INVESTIGATE_LEADS -> {
                var arroyo=sector.getImportantPeople().getPerson(People.ARROYO);
                var directory=mission.getArroyoMarket()==null?null:mission.getArroyoMarket().getCommDirectory();
                var entry=directory==null || arroyo==null?null:directory.getEntryForPerson(arroyo);
                boolean reachable=entry!=null && !entry.isHidden();
                if (!mission.getTalkedToArroyo() && reachable && arroyo.getMemoryWithoutUpdate().getBoolean("$nex_remSalvation_arroyo_imp")
                        && NexMissionSite.correctPort(actor,fleet,arroyo,arroyo.getMarket(),sector,dock))
                    visits.add(new Visit("ARROYO","与原联络人交谈并完成遇刺调查",arroyo.getMarket().getPrimaryEntity()));
                else if (!mission.getTalkedToArroyo() && !reachable && atIssuer(actor,fleet,mission))
                    visits.add(new Visit("ARROYO_CONTACT","向异响索取 Arroyo 的通讯方式",issuer.getMarket().getPrimaryEntity()));
                if (mission.getDefeatedFleet1() && !mission.getTalkedToTowering1()) for (var mark:mission.getData(stage).important) {
                    var wreck=mark.entity;
                    if (WRECK_MARK.equals(mark.flag) && wreck!=null && wreck.isAlive() && NativeCareerMissions.near(fleet,wreck)
                            && wreck.getMemoryWithoutUpdate().getBoolean("$nex_remSalvation_flagship1"))
                        visits.add(new Visit("TOWERING","在原旗舰残骸接听 Mauve Towering",wreck));
                }
            }
            case RETURN_TO_MIDNIGHT -> {
                if (atIssuer(actor,fleet,mission)) visits.add(new Visit("DEFEND","向异响回报，前往原目标殖民地守卫",issuer.getMarket().getPrimaryEntity()));
            }
            case DEFEND_PLANET -> {
                var knight=mission.getKnightFleet();
                if (mission.getFleet2()==null && knight!=null && knight.isAlive() && knight.getBattle()==null
                        && knight.getMemoryWithoutUpdate().getBoolean("$nex_remSalvation_knightFleet_imp") && NativeCareerMissions.near(fleet,knight))
                    visits.add(new Visit("KNIGHT","与原骑士舰队会合，应对防御站故障",knight));
            }
            default -> { }
        }
        if (ABANDON_STAGE.get(mission)==BaseHubMission.Abandon.ABANDON
                && fleet.getContainingLocation()!=null && fleet.getLocation()!=null
                && CareerBoard.table(sector.getPersistentData(),"salvationOwnerOutcome").containsKey(id))
            visits.add(new Visit(ABANDON,"放弃本人的防御委托",fleet));
        return visits;
    }

    private boolean atPort(String actor,CampaignFleetAPI fleet,MarketAPI port) {
        return NexMissionSite.current(port,sector) && dock.test(actor,port.getId()) && NativeCareerMissions.near(fleet,port.getPrimaryEntity());
    }

    private boolean atIssuer(String actor,CampaignFleetAPI fleet,RemnantSalvation mission) {
        return NexMissionSite.correctPort(actor,fleet,mission.getPerson(),mission.getPerson().getMarket(),sector,dock);
    }

    private static CareerBoard.Card card(String id,String actor,RemnantSalvation mission,Visit visit) {
        return CareerBoard.Card.of(PREFIX+visit.choice()+"."+id,11,"伟大救赎 · "+visit.site().getName(),mission.getCurrentStage().toString(),
                actor,visit.site().getId(),"已抵达原任务地点",visit.site().getId(),List.of(new CareerBoard.Choice(visit.choice(),visit.label())));
    }

    List<CareerBoard.Card> cards(String actor) {
        var result=new ArrayList<CareerBoard.Card>();
        missions.forEach((id,intel)->{
            if (intel instanceof RemnantSalvation mission) for (var visit:available(id,actor,mission)) result.add(card(id,actor,mission,visit));
        });
        return result;
    }

    String execute(String actor,CareerBoard.Card expected,String choice) {
        String id=expected.id().substring(expected.id().lastIndexOf('.')+1);
        if (!(missions.get(id) instanceof RemnantSalvation mission)) return "原防御委托已变化";
        for (var visit:available(id,actor,mission)) if (choice.equals(visit.choice()) && expected.equals(card(id,actor,mission,visit))) {
            boolean done=switch (choice) {
                case "BASE" -> call(mission,visit.site(),"beginLeadsStage");
                case "ARROYO_CONTACT" -> call(mission,visit.site(),"setupArroyo");
                case "ARROYO" -> reportArroyo(mission,id,actor);
                case "TOWERING" -> call(mission,visit.site(),"reportTalkedToTowering1");
                case "DEFEND" -> call(mission,visit.site(),"startDefendStage");
                case "KNIGHT" -> call(mission,visit.site(),"reportTalkedToKnight");
                case ABANDON -> abandon(mission);
                default -> false;
            };
            if (done && "TOWERING".equals(choice)) visit.site().getMemoryWithoutUpdate().set("$nex_remSalvation_seenAfterBattle1Dialog",true);
            return done?"已由本人完成原任务步骤":"原生任务正在核对此步骤";
        }
        return "原任务执行人、地点或阶段已变化";
    }

    private static boolean abandon(RemnantSalvation mission) {
        mission.setImportant(false);
        mission.setCurrentStage(BaseHubMission.Abandon.ABANDON,null,null);
        return mission.getCurrentStage()==BaseHubMission.Abandon.ABANDON && mission.getResult()!=null && !mission.getResult().success;
    }

    private boolean reportArroyo(RemnantSalvation mission,String id,String actor) {
        var arroyo=sector.getImportantPeople().getPerson(People.ARROYO);
        mission.makeUnimportant(arroyo,Stage.INVESTIGATE_LEADS);
        TALKED_ARROYO.set(mission,true);
        transfers.queue(new CareerTransfers.Effect(id+".salvation.arroyo.story",actor,"STORY","","",1));
        transfers.queue(new CareerTransfers.Effect(id+".salvation.arroyo.witness",actor,WITNESS,"","",1));
        if (mission.getTalkedToTowering1()) mission.setCurrentStage(Stage.RETURN_TO_MIDNIGHT,null,null);
        return true;
    }

    static String applyWitness(CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        if (sector==null || fleet==null || fleet!=sector.getPlayerFleet() || sector.getCharacterData()==null) return "WAIT";
        sector.getCharacterData().getMemoryWithoutUpdate().set(WITNESSED,true);
        return "APPLIED";
    }

    private boolean call(RemnantSalvation mission,SectorEntityToken site,String action) {
        return mission.callEvent("coopRemnantSalvation",dialog(site),List.of(new Token(action,TokenType.LITERAL)),scopes());
    }

    private Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> scopes() {
        return Map.of(MemKeys.GLOBAL,sector.getMemoryWithoutUpdate());
    }

    /** The native handlers used here need a target and tolerate the absence of a text panel. */
    private static InteractionDialogAPI dialog(SectorEntityToken target) {
        return new DebrisViews.InteractionDialogAPI(){
            @Override public SectorEntityToken getInteractionTarget(){return target;}
            @Override public com.fs.starfarer.api.campaign.TextPanelAPI getTextPanel(){return null;}
        };
    }
}

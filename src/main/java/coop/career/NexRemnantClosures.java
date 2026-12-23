package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.plog.PlaythroughLog;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.fleets.InvasionFleetManager;
import exerelin.campaign.intel.missions.remnant.*;
import exerelin.utilities.StringHelper;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** Settle the three contact epilogues with the actual traveller. The two-part achievement tracks a player's own chapters. */
final class NexRemnantClosures {
    static final String PREFIX=NexMissionWork.PREFIX+"epilogue.";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Map<String,String> owners,receipts,chapters,papers;
    private final Map<String,IntelInfoPlugin> nativeIds;
    private final Map<String,BaseHubMission> pins;
    private final NexSalvationOutcomes salvationOutcomes;
    @SuppressWarnings("unchecked")
    NexRemnantClosures(SectorAPI s,String host,CareerTransfers t,BiPredicate<String,String> d,Map<String,String> owners,Map<String,IntelInfoPlugin> ids) {
        sector=s;this.host=host;transfers=t;dock=d;this.owners=owners;nativeIds=ids;
        var data=s.getPersistentData();
        receipts=CareerBoard.table(data,"remnantEpilogues");chapters=CareerBoard.table(data,"personalRemnantChapters");
        papers=CareerBoard.table(data,"lostScientistPaper");
        pins=(Map<String,BaseHubMission>)data.computeIfAbsent("coop.career.remnantEpilogueRefs.v1",k->new LinkedHashMap<>());
        salvationOutcomes = new NexSalvationOutcomes(sector, transfers);
    }
    private record Ending(String kind,String label,String marker,String tag,int story,String recipient) {
        private Ending(String kind,String label,String marker,String tag,int story) {
            this(kind,label,marker,tag,story,"");
        }
    }
    private boolean supported(Object mission) {
        return mission instanceof RemnantFragments || mission instanceof RemnantLostScientist || mission instanceof RemnantSalvation || mission instanceof RemnantM1;
    }
    List<String> assigned(String host) {
        return nativeIds.entrySet().stream()
                .filter(e -> e.getValue() instanceof BaseHubMission m && supported(m)
                        && m.getMissionId()!=null && !m.isEnded() && !m.isEnding() && m.getResult()==null
                        && sector.getMemoryWithoutUpdate().get("$"+m.getMissionId()+"_ref")==m
                        && owners.get(e.getKey())!=null && !host.equals(owners.get(e.getKey())))
                .map(e -> ((BaseHubMission)e.getValue()).getMissionId()).distinct().sorted().toList();
    }
    boolean managed(Object mission,String host) {
        if (!supported(mission)) return false;
        for (var e:nativeIds.entrySet()) {
            if (e.getValue()!=mission) continue;
            String owner=owners.get(e.getKey());
            return owner!=null && !owner.equals(host);
        }
        return false;
    }
    private Ending ending(String id,String actor,BaseHubMission m) {
        if (!supported(m) || !actor.equals(owners.get(id)) || m.isEnded() || m.isEnding() || m.getResult()!=null) return null;
        String spec=m.getMissionId();
        if (spec==null || sector.getMemoryWithoutUpdate().get("$"+spec+"_ref")!=m) return null;
        var fleet=host.equals(actor) && m instanceof RemnantFragments && NexFragmentsField.savedReward(sector,id)!=null
                ?sector.getPlayerFleet():CoopGuestMirrorHandle.current(actor);
        if(fleet==null || !fleet.isAlive() || fleet.getBattle()!=null)return null;
        if (m instanceof RemnantFragments && m.getCurrentStage()==RemnantFragments.Stage.RETURN
                && at(m,actor,fleet,"$nex_remFragments_return"))
            return new Ending("fragments","向异响汇报「破碎之物」","$nex_remFragments_missionCompleted","fragments",1);
        if (m instanceof RemnantLostScientist scientist && m.getCurrentStage()==RemnantLostScientist.Stage.RETURN) {
            String paper=papers.get(id);
            if (paper==null) return null;
            var r=CoopJson.parseObject(paper);
            if (!actor.equals(r.get("actor")) || "1".equals(r.get("offered"))) return null;
            var towering=scientist.getToweringFleet();
            var person=scientist.getPerson();
            String receiver, label;
            if (towering != null && towering.isAlive() && towering.getMemoryWithoutUpdate().getBoolean("$nex_remLostSci_towering")
                    && NativeCareerMissions.near(fleet,towering)) {
                receiver="towering."+towering.getId();
                label="向 Mauve Towering ";
            } else if (person != null && RemnantQuestUtils.PERSON_DISSONANT.equals(person.getId())
                    && person.getMemoryWithoutUpdate().getBoolean("$nex_remLostSci_return")
                    && NexMissionSite.correctPort(actor,fleet,person,person.getMarket(),sector,dock)) {
                receiver="dissonant."+person.getMarket().getId();
                label="向异响";
            } else return null;
            boolean kept="kept".equals(r.get("paper"));
            return new Ending(kept?"paper":"destroyed",label + (kept?"提交保留的研究论文":"汇报论文已销毁"),
                    "$nex_remLostSci_missionCompleted","scientist",1,receiver);
        }
        if (m instanceof RemnantSalvation salvation && m.getCurrentStage()==RemnantSalvation.Stage.EPILOGUE
                && salvation.getTarget()!=null && (at(m,actor,fleet,"$nex_remSalvation_epilogue") || at(m,actor,fleet,"$nex_remSalvation_knightFleet_epilogue_imp")))
            return new Ending("salvation","交接「伟大救赎」的战后结果","$nex_remSalvation_missionCompleted","salvation",2);
        return null;
    }
    private boolean at(BaseHubMission m,String actor,CampaignFleetAPI fleet,String flag) {
        for (var mark:m.getData(m.getCurrentStage()).important) {
            if (!flag.equals(mark.flag) || mark.memory==null || !mark.memory.getBoolean(flag))continue;
            if (mark.person!=null && NexMissionSite.correctPort(actor,fleet,mark.person,mark.person.getMarket(),sector,dock))return true;
            if (mark.entity!=null && mark.entity.isAlive() && NativeCareerMissions.near(fleet,mark.entity))return true;
        }
        return false;
    }
    List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> rows=new ArrayList<>(salvationOutcomes.cards(actor));
        for (var e:nativeIds.entrySet()) {
            if (receipts.containsKey(e.getKey()) || !(e.getValue() instanceof BaseHubMission m))continue;
            var action=ending(e.getKey(),actor,m);if(action==null)continue;
            var choices=new ArrayList<CareerBoard.Choice>();
            choices.add(new CareerBoard.Choice(action.kind(),"确认交接"));
            if ("paper".equals(action.kind())) choices.add(new CareerBoard.Choice("withhold","隐瞒论文，领取基本报酬"));
            rows.add(CareerBoard.Card.of(PREFIX+e.getKey(),11,action.label(),"个人报酬与 "+action.story()+" 故事点",actor,action.recipient(),"已抵达交接点",
                    action.kind(),choices));
        }
        return rows;
    }
    String execute(String actor,CareerBoard.Card card,String option) {
        String id=card.id().substring(PREFIX.length());
        if(receipts.containsKey(id) || !(nativeIds.get(id) instanceof BaseHubMission m))return "任务结果已登记";
        var action=ending(id,actor,m);
        if (m instanceof RemnantLostScientist && (action == null || !action.recipient().equals(card.target())))
            return "请返回本次对话的原接收人";
        boolean withheld=action!=null && "paper".equals(action.kind()) && "withhold".equals(option);
        if(action==null || !action.kind().equals(option) && !withheld)return "目标、论文或任务阶段已变化";
        if (m instanceof RemnantLostScientist) {
            boolean paper=option.equals("paper");
            m.setCreditReward(RemnantLostScientist.REWARD+(paper?RemnantLostScientist.REWARD2:0));
            if (paper) {m.setRepPersonChangesHigh();m.setRepFactionChangesMedium();}
            else {m.setRepPersonChangesMedium();m.setRepFactionChangesLow();}
        }
        var salvation = m instanceof RemnantSalvation ? salvationOutcomes.terms(id) : null;
        var fragments=m instanceof RemnantFragments?NexFragmentsField.savedReward(sector,id):null;
        String rep=salvation != null ? salvation.rep() : fragments != null ? fragments.reputation() : CoopGuestMilitaryBountyStanding.nativeTerms(m);
        if(rep==null)return "发布人的身份尚未就绪";
        var record=new LinkedHashMap<String,Object>(Map.of("actor",actor,"marker",action.marker(),"tag",action.tag(),"story",action.story(),
                "credits",salvation != null ? salvation.credits() : fragments != null ? fragments.credits() : m.getCreditsReward(),
                "xp",salvation != null ? salvation.xp() : fragments != null ? fragments.xp() : m.getXPReward(),"rep",rep,"state","COMMIT"));
        if (withheld) record.put("withheld",1);
        pins.put(id,m);receipts.put(id,json(record));
        m.setCreditReward(0);m.setXPReward(0);m.setRepPersonChangesNone();m.setRepFactionChangesNone();m.setDoNotAutoAddPotentialContactsOnSuccess();
        if (m instanceof RemnantFragments) m.setCurrentStage(RemnantFragments.Stage.COMPLETED,null,null);
        if (m instanceof RemnantLostScientist) m.setCurrentStage(RemnantLostScientist.Stage.COMPLETED,null,null);
        if (m instanceof RemnantSalvation) m.setCurrentStage(RemnantSalvation.Stage.COMPLETED,null,null);
        finish(id,record,m);return "已提交章节收尾与个人奖励";
    }
    void advance() {
        for(var entry:List.copyOf(nativeIds.entrySet())){
            if (entry.getValue() instanceof RemnantSalvation salvation) {
                String actor = owners.get(entry.getKey());
                if (actor != null && CoopCareerIntel.remoteAssignment(sector, actor))
                    salvationOutcomes.observe(entry.getKey(), salvation, actor, receipts.containsKey(entry.getKey()));
            }
            if(entry.getValue() instanceof CoopRemnantBrawl battle)battle.advanceAssigned(sector,owners.get(entry.getKey()));
            else if(entry.getValue() instanceof RemnantBrawl old && old.getClass()==RemnantBrawl.class
                    && old.getResult()!=null && old.getResult().success && old.getCurrentStage()==RemnantBrawl.Stage.COMPLETED){
                String owner=owners.get(entry.getKey());
                if(owner!=null && CoopCareerIntel.remoteAssignment(sector,owner)){
                    var key=CareerBoard.hash(json(List.of(entry.getKey(),owner)))+".oldBrawl";
                    if(!chapters.containsKey(key)){
                        NexActorMerits.queue(sector,owner,"nex_remnant2");
                        chapters.put(key,"credited");
                    }
                }
            }
        }
        for(var id:List.copyOf(pins.keySet())) {
            String value=receipts.get(id);if(value!=null)finish(id,CoopJson.parseObject(value),pins.get(id));
        }
    }
    private void finish(String id,Map<String,Object> r,BaseHubMission m) {
        if (m==null || m.getResult()==null || !m.getResult().success || !"COMPLETED".equals(String.valueOf(m.getCurrentStage())))return;
        var memory=sector.getMemoryWithoutUpdate();String actor=(String)r.get("actor"),tag=(String)r.get("tag");
        memory.set((String)r.get("marker"),true);
        if ("salvation".equals(tag) && m instanceof RemnantSalvation finale) {
            memory.set("$nex_remSalvation_missionDone",true);
            Misc.setFlagWithReason(sector.getFaction(Factions.REMNANTS).getMemoryWithoutUpdate(),InvasionFleetManager.MEMORY_KEY_DISABLE_RAID_FROM_BASES,"remnantContact",true,-1f);
            if (!r.containsKey("storyLog")) {
                r.put("storyLog",1);receipts.put(id,json(r));
                String line=StringHelper.substituteToken(RemnantQuestUtils.getString("salvation_playthroughLog_line"),"$target",finale.getTarget().getName());
                PlaythroughLog.getInstance().addEntry(StringHelper.substituteToken(line,"$towering",RemnantQuestUtils.getOrCreateTowering().getNameString()),true);
            }
        }
        for (String kind:List.of("credits","xp","story")) {
            int amount=((Number)r.get(kind)).intValue();
            if(amount>0) transfers.queue(new CareerTransfers.Effect(id+".remnant."+kind,actor,kind.toUpperCase(Locale.ROOT),"","",amount));
        }
        if(r.containsKey("withheld")) transfers.queue(new CareerTransfers.Effect(id+".remnant.withhold",actor,"REMNANT_LIE","","",1));
        CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),id,actor,(String)r.get("rep"),true);
        String prefix=CareerBoard.hash(actor)+".";
        chapters.put(prefix+tag,id);
        if(chapters.containsKey(prefix+"fragments") && chapters.containsKey(prefix+"scientist")) NexActorMerits.queue(sector,actor,"nex_remnant1");
        if ("salvation".equals(tag)) NexActorMerits.queue(sector,actor,"nex_remnant3");
        r.put("state","DONE");receipts.put(id,json(r));pins.remove(id);
    }
}

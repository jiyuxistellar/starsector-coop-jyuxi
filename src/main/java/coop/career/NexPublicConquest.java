package coop.career;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import coop.net.CoopJson;
import exerelin.campaign.intel.invasion.InvasionIntel;
import exerelin.campaign.intel.missions.ConquestMissionIntel;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** A posted conquest bulletin pays at most once, using an actual personal invasion or transfer of its original market. */
final class NexPublicConquest {
    static final String PREFIX=NexMissionWork.PREFIX+"publicConquest.";
    private static final String REGISTER="REGISTER";
    private static final String WITHDRAW="WITHDRAW";
    private static final VarHandle TARGET=NexMissionSite.field(ConquestMissionIntel.class,"market",MarketAPI.class);
    private static final VarHandle SPONSOR=NexMissionSite.field(ConquestMissionIntel.class,"faction",FactionAPI.class);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final NexGuestInvasions invasions;
    private final NexDirectConquest direct;
    private final Map<String,String> participants, settlements;
    private final Map<String,ConquestMissionIntel> nativeRefs;

    @SuppressWarnings("unchecked")
    NexPublicConquest(SectorAPI sector,String host,CareerTransfers transfers,NexGuestInvasions invasions,NexDirectConquest direct) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.invasions=invasions;this.direct=direct;
        participants=CareerBoard.table(sector.getPersistentData(),"nexPublicConquestParticipants");
        settlements=CareerBoard.table(sector.getPersistentData(),"nexPublicConquestSettlements");
        nativeRefs=(Map<String,ConquestMissionIntel>)sector.getPersistentData()
                .computeIfAbsent("coop.career.publicConquestRefs.v1",ignored -> new java.util.LinkedHashMap<>());
    }
    private static boolean live(ConquestMissionIntel mission) {
        return mission!=null && !mission.isEnding() && !mission.isEnded() && mission.getMissionResult()==null
                && (mission.isPosted() || mission.isAccepted());
    }
    private List<String> roster(String id) {
        var row=participants.get(id);
        return row==null?List.of():((List<?>)CoopJson.parse(row)).stream().map(String.class::cast).toList();
    }

    void refresh() {
        if (sector.getIntelManager()==null) return;
        var posted=sector.getIntelManager().getIntel(ConquestMissionIntel.class);
        for (var entry:posted) if (entry.getClass()==ConquestMissionIntel.class && entry instanceof ConquestMissionIntel mission
                && live(mission) && mission.isPlayerVisible() && !mission.isHidden()
                && nativeRefs.size()<512 && nativeRefs.values().stream().noneMatch(same -> same==mission))
            nativeRefs.put(UUID.randomUUID().toString(),mission);
        for (var id:List.copyOf(nativeRefs.keySet())) {
            if (settlements.containsKey(id)) settle(id,nativeRefs.get(id));
            if (!live(nativeRefs.get(id)) && (!settlements.containsKey(id) || participants.get(id)==null)) {
                participants.remove(id); nativeRefs.remove(id);
            }
        }
    }

    List<CareerBoard.Card> cards(String actor) {
        if (host.equals(actor)) return List.of();
        var cards=new ArrayList<CareerBoard.Card>();
        for (var entry:nativeRefs.entrySet()) {
            var mission=entry.getValue(); String id=entry.getKey();
            if (!live(mission) || settlements.containsKey(id)) continue;
            var target=(MarketAPI)TARGET.get(mission); var sponsor=(FactionAPI)SPONSOR.get(mission);
            if (!NexMissionSite.current(target,sector) || target.isHidden() || sponsor==null) continue;
            boolean joined=roster(id).contains(actor);
            cards.add(CareerBoard.Card.of(PREFIX+id,10,"公开征服委托 · "+target.getName(),"原发布势力 "+sponsor.getDisplayName(),
                    actor,target.getId(),joined?"本人已登记":"可登记",target.getFactionId(),
                    List.of(new CareerBoard.Choice(joined?WITHDRAW:REGISTER,joined?"取消本人的登记":"登记本人参与本次征服"))));
        }
        return cards;
    }

    String choose(String actor,CareerBoard.Card card,String option) {
        var current=cards(actor).stream().filter(card::equals).findFirst().orElse(null);
        if (current==null || current.choices().stream().noneMatch(choice -> option.equals(choice.id()))) return "原公开征服委托已变化";
        String id=card.id().substring(PREFIX.length());
        var signed=new ArrayList<>(roster(id));
        if (REGISTER.equals(option)) {
            if (signed.size()>=3) return "该公告的客机席位已满";
            signed.add(actor);
        } else signed.remove(actor);
        participants.put(id,json(signed));
        return "本人登记已更新";
    }

    void transferred(MarketAPI target,FactionAPI next,FactionAPI old,boolean player,boolean capture) {
        if (player || next!=target.getFaction()) return;
        for (var entry:nativeRefs.entrySet()) {
            String id=entry.getKey();
            var mission=entry.getValue();
            if (!live(mission) || settlements.containsKey(id) || TARGET.get(mission)!=target || SPONSOR.get(mission)!=next) continue;
            String actor=roster(id).stream().filter(seat -> verified(seat,target,next,old,capture)).findFirst().orElse(null);
            if (actor==null) continue;
            int reward=ConquestMissionIntel.calculateReward(target,true);
            if (reward<0 || reward>100000000) continue;
            settlements.put(id,json(List.of(actor,reward,next.getId(),Float.toHexString(Math.max(.01f,.02f*target.getSize())))));
            settle(id,mission);
        }
    }

    private boolean verified(String seat,MarketAPI target,FactionAPI next,FactionAPI old,boolean capture) {
        if (direct.delivered(seat,target,next,old,capture)) return true;
        if (!capture) return false;
        for (var subject:invasions.captureSubjects(target)) {
            if (subject.intel() instanceof InvasionIntel invasion && invasion.getTarget()==target && invasion.getFaction()==next
                    && invasion.getTargetFaction()==old && invasions.paidCapture(seat,subject,target,old.getId(),next.getId())
                    && NexGuestInvasionCapture.wins(invasion.getGroundBattle(),target,next,old)
                    && NexGuestInvasionCapture.contributed(invasion,invasion.getGroundBattle(),next)) return true;
        }
        return false;
    }

    private void settle(String id,ConquestMissionIntel mission) {
        var row=(List<?>)CoopJson.parse(settlements.get(id));
        String actor=(String)row.get(0);
        int reward=((Number)row.get(1)).intValue();
        if (reward>0) transfers.queue(new CareerTransfers.Effect(id+".public-conquest.credits",actor,"CREDITS","","",reward));
        String rep=PersonalStoryStanding.payload(null,(String)row.get(2),Float.parseFloat((String)row.get(3)),null);
        transfers.queue(new CareerTransfers.Effect(id+".storyrep.0",actor,PersonalStoryStanding.KIND,"",rep,1));
        if (live(mission)) {
            mission.setMissionResult(new BaseMissionIntel.MissionResult(reward,new ReputationAdjustmentResult(0)));
            mission.setMissionState(BaseMissionIntel.MissionState.COMPLETED);
            if (sector.getCampaignUI()==null) mission.endMission();
            else mission.endMissionWithUpdate(false);
        }
        participants.remove(id);
    }
}

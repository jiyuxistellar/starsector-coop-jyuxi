package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.career.NativeMissionChoice.NativeReply;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;

/** RC8 ruins recovery, combat and transmission share one native inventory and owner record. */
record AcademyRuinsMissionActions(SectorAPI sector, String host, Predicate<String> connected,
                                 Function<String, CampaignFleetAPI> fleet, ResearchCustody custody,
                                 CareerTransfers transfers, Map<String, String> owners) {
    static final String RECOVER_DATA="RECOVER_DATA";
    static final String TRANSMIT_DATA="TRANSMIT_DATA";
    boolean dataStillHeld(Object intel, ResearchCustody.Entry entry) {
        return intel instanceof GADataFromRuins ruins && LegacyRuinsRelay.managed(ruins) && entry != null
                && "GET_IN_COMMS_RANGE".equals(entry.stage()) && ruins.getCurrentStage() == GADataFromRuins.Stage.GET_IN_COMMS_RANGE
                && sector.getMemoryWithoutUpdate().get(CoopAcademyRuinsMission.REFERENCE) == intel
                && sector.getMemoryWithoutUpdate().getBoolean("$gaData_gotData");
    }
    boolean canRecoverData(String id, Object intel, String owner, ResearchCustody.Entry entry, String player) {
        if (!(intel instanceof GADataFromRuins ruins) || !LegacyRuinsRelay.managed(ruins) || entry == null || !"BEFORE".equals(entry.state())
                || !owner.isEmpty() && !owner.equals(player)) return false;
        return sector.getMemoryWithoutUpdate().get(CoopAcademyRuinsMission.REFERENCE) == intel && !ruinsPending(id)
                && NativeCareerMissions.near(availableFleet(player), LegacyRuinsRelay.target(ruins));
    }
    boolean ruinsPending(String id) {
        return CoopAcademyRuinsDistraction.pending(sector, id) || CoopAcademyRuinsGroundRaid.pending(sector, id)
                || CoopAcademyRuinsParley.pending(sector, id);
    }

    boolean canTransmitData(String id, Object intel, ResearchCustody.Entry entry, String player) {
        return dataStillHeld(intel, entry) && custody.deliverable(entry, player) && !ruinsPending(id)
                && CoopAcademyRuinsMission.inCommRange(sector, availableFleet(player));
    }

    private CampaignFleetAPI availableFleet(String player) {
        var actor = fleet.apply(player);
        return actor != null && actor.isAlive() && !actor.isDespawning() && !actor.isInHyperspaceTransition()
                && actor.getBattle() == null && (host.equals(player) || connected.test(player)) ? actor : null;
    }
    String encounterChoices(Card row, String player, GADataFromRuins ruins,
                                            ResearchCustody.Entry record, List<Choice> opts) {
        opts.addAll(CoopAcademyRuinsParley.choices(sector, ruins, row.id(), player, fleet.apply(player), record));
        if (CoopAcademyRuinsDistraction.available(sector, ruins, row.id(), player, fleet.apply(player), record))
            opts.add(new Choice(CoopAcademyRuinsDistraction.CHOICE, "投放 10 补给引开居民（1 剧情点，原版奖励经验）"));
        if (CoopAcademyRuinsGroundRaid.available(sector, ruins, row.id(), player, fleet.apply(player), record))
            opts.add(new Choice(CoopAcademyRuinsGroundRaid.CHOICE, "授权在本机开展原版陆战行动"));
        String note = CoopAcademyRuinsDistraction.note(sector, row.id(), player);
        if (player.equals(row.owner()) && CoopAcademyRuinsGroundRaid.pending(sector, row.id()))
            return "请在目标星球继续本机原版陆战行动";
        return note;
    }

    NativeReply execute(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (CoopAcademyRuinsParley.handles(choice)) return parley(player, card, choice, intel);
        return switch (choice) {
            case CoopAcademyRuinsGroundRaid.CHOICE -> groundRaid(player, card, intel);
            case CoopAcademyRuinsDistraction.CHOICE -> distract(player, card, intel);
            case RECOVER_DATA -> recover(player, card, intel);
            case TRANSMIT_DATA -> transmit(player, card, intel);
            default -> null;
        };
    }

    private NativeReply groundRaid(String player, Card card, IntelInfoPlugin intel) {
        if (player.equals(host) || !connected.test(player) || !(intel instanceof GADataFromRuins mission)
                || !CoopAcademyRuinsGroundRaid.begin(sector, mission, card.id(), player, fleet.apply(player), custody, transfers)) {
            return new NativeReply("遗迹、附近敌情或执行权限已变化");
        }
        return new NativeReply("已授权，请在目标星球开启本机原版陆战行动");
    }

    private NativeReply distract(String player, Card card, IntelInfoPlugin intel) {
        if (player.equals(host) || !connected.test(player) || !(intel instanceof GADataFromRuins mission))
            return new NativeReply("遗迹或执行权已变化");
        return new NativeReply(CoopAcademyRuinsDistraction.begin(sector, mission, card.id(), player, fleet.apply(player), custody, transfers)
                ? "等待本人补给和剧情点回执" : "遗迹或执行权已变化");
    }

    private NativeReply parley(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (player.equals(host) || !connected.test(player) || !(intel instanceof GADataFromRuins mission))
            return new NativeReply("原版海盗会谈或研究执行人已变化");
        return new NativeReply(CoopAcademyRuinsParley.apply(sector, mission, card.id(), player, fleet.apply(player),
                custody.get(card.id()), transfers, choice));
    }

    private NativeReply recover(String player, Card card, IntelInfoPlugin intel) {
        if (!canRecoverData(card.id(), intel, card.owner(), custody.get(card.id()), player))
            return new NativeReply("遗迹或任务归属已变化");
        var actor = fleet.apply(player);
        if (CoopAcademyRuinsMission.adjacentThreat(actor)) return new NativeReply("附近敌舰使资料回收暂时无法进行");
        owners.putIfAbsent(card.id(), player);
        sector.getMemoryWithoutUpdate().set("$gaData_gotData", true);
        var mission = (GADataFromRuins) intel;
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() == GADataFromRuins.Stage.GET_IN_COMMS_RANGE) {
            custody.observe(card.id(), GADataFromRuins.Stage.GET_IN_COMMS_RANGE.name(), true, true, player);
        } else if (mission.getCurrentStage() != GADataFromRuins.Stage.COMPLETED || !player.equals(host)) {
            throw new IllegalStateException("Native ruins data acquisition did not complete");
        }
        return new NativeReply("已取得遗迹资料");
    }

    private NativeReply transmit(String player, Card card, IntelInfoPlugin intel) {
        if (!canTransmitData(card.id(), intel, custody.get(card.id()), player) || !custody.beginDelivery(card.id(), player))
            return new NativeReply("通讯中继范围或交付权已变化");
        resumeDelivery(card.id(), (GADataFromRuins) intel);
        return new NativeReply(custody.deliveryPending(card.id()) ? "已提交遗迹资料，等待原委托回执" : "遗迹资料已传回学院");
    }

    void resumeDelivery(String id, GADataFromRuins mission) {
        var record = custody.get(id);
        if (record == null || !LegacyRuinsRelay.managed(mission)) return;
        if (record.deliveryPending() && dataStillHeld(mission, record)) {
            mission.setCurrentStage(GADataFromRuins.Stage.COMPLETED, null, null);
        }
        custody.confirmNativeDelivery(id, host, mission);
    }
}

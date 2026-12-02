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
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import java.util.function.BiPredicate;

/** Keeps the same native eligibility and custody checks in the probe card and its command handlers. */
record AcademyProbeMissionActions(SectorAPI sector, String host, Predicate<String> connected,
                                 Function<String, CampaignFleetAPI> fleet, BiPredicate<String, String> docked,
                                 ResearchCustody custody, CareerTransfers transfers, Map<String, String> owners) {
    record ProbeChoices(String delivery, String custodyNote) {}

    ProbeChoices choices(Card row, String player, IntelInfoPlugin intel, ResearchCustody.Entry record,
                                         List<Choice> opts) {
        String custodyNote = "";
        if (!(intel instanceof GAProbePackage probe)) return new ProbeChoices("", "");
        if (!player.equals(host) && connected.test(player)) {
            opts.addAll(CoopAcademyProbePather.choices(sector, probe, row.id(), player, fleet.apply(player)));
            String early = CoopAcademyProbeEarly.choice(sector, probe, row.id(), player, fleet.apply(player), record);
            if (!early.isEmpty()) opts.add(new Choice(early, "在检查前要求拾荒者交还仪器包（1 剧情点，原版奖励经验）"));
            custodyNote = CoopAcademyProbeEarly.note(sector, row.id(), player);
        }
        String pickup = CoopAcademyProbe.pickupChoice(probe);
        if (canTakeProbe(probe, record, row.id(), player, pickup)) {
            String label = switch (pickup) {
                case CoopAcademyProbe.INSPECT -> "检查探测器并记录遥测";
                case CoopAcademyProbe.TRACE_SCAVENGER -> "检查空探测器并追踪拾荒者";
                case CoopAcademyProbe.TAKE_DAMAGED -> "检查受损探测器并回收仪器包";
                default -> "从探测器回收仪器包";
            };
            opts.add(new Choice(pickup, label));
        }
        if (player.equals(row.owner()) && CoopAcademyProbe.canContactScavenger(sector, probe, fleet.apply(player), row.id(), player)) {
            opts.add(new Choice(CoopAcademyProbe.CONTACT_SCAVENGER, "要求面前的拾荒者交还仪器包"));
        }
        String probeDelivery = CoopAcademyProbe.deliveryChoice(probe);
        if (CoopAcademyProbe.canDeliver(sector, probe, fleet.apply(player), row.id(), player, probeDelivery,
                market -> docked.test(player, market), custody)) {
            opts.add(new Choice(probeDelivery, CoopAcademyProbe.REPORT.equals(probeDelivery)
                    ? "向塞贝斯蒂安提交空壳遥测报告" : "向塞贝斯蒂安交接仪器包"));
        }
        if (CoopAcademyProbe.canDeliver(sector, probe, fleet.apply(player), row.id(), player, CoopAcademyProbe.DELIVER_HAZARD,
                market -> docked.test(player, market), custody)) {
            opts.add(new Choice(CoopAcademyProbe.DELIVER_HAZARD, "交接受损仪器包并申请原版危险补贴"));
        }
        return new ProbeChoices(probeDelivery, custodyNote);
    }

    private boolean canTakeProbe(GAProbePackage probe, ResearchCustody.Entry entry, String id, String player, String choice) {
        String owner = owners.getOrDefault(id, "");
        return entry != null && "BEFORE".equals(entry.state()) && (owner.isEmpty() || owner.equals(player))
                && CoopAcademyProbe.canTake(sector, probe, fleet.apply(player), id, choice);
    }
    NativeReply execute(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (CoopAcademyProbeEarly.isChoice(choice)) return requestEarlyPickup(player, card, choice, intel);
        if (CoopAcademyProbePather.isChoice(choice)) return contactPather(player, card, choice, intel);
        return switch (choice) {
            case CoopAcademyProbe.TAKE, CoopAcademyProbe.TAKE_DAMAGED, CoopAcademyProbe.INSPECT,
                    CoopAcademyProbe.TRACE_SCAVENGER -> pickUp(player, card, choice, intel);
            case CoopAcademyProbe.CONTACT_SCAVENGER -> contactScavenger(player, card, intel);
            case CoopAcademyProbe.DELIVER, CoopAcademyProbe.DELIVER_HAZARD, CoopAcademyProbe.REPORT ->
                    deliver(player, card, choice, intel);
            default -> null;
        };
    }

    private NativeReply requestEarlyPickup(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (player.equals(host) || !connected.test(player) || !(intel instanceof GAProbePackage probe))
            return new NativeReply("原生拾荒舰队或执行人已变化");
        return new NativeReply(CoopAcademyProbeEarly.begin(sector, probe, card.id(), player, fleet.apply(player), choice, custody, transfers)
                ? "等待本人剧情点及原生拾荒者交接" : "原生拾荒舰队或执行人已变化");
    }

    private NativeReply contactPather(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (player.equals(host) || !connected.test(player) || !(intel instanceof GAProbePackage probe)
                || !CoopAcademyProbePather.begin(sector, probe, card.id(), player, fleet.apply(player), choice, transfers)) {
            return new NativeReply("卢德左径原版舰队或委托执行权已变化");
        }
        return new NativeReply(CoopAcademyProbePather.pending(sector, card.id()) ? "等待本人操作的原版回执" : "已结束卢德左径舰队通讯");
    }

    private NativeReply pickUp(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (!(intel instanceof GAProbePackage probe) || !canTakeProbe(probe, custody.get(card.id()), card.id(), player, choice)) {
            return new NativeReply("任务执行权、探测器或附近敌情已变化");
        }
        owners.putIfAbsent(card.id(), player);
        if (!CoopAcademyProbe.take(sector, probe, fleet.apply(player), card.id(), player, choice, custody)) {
            return new NativeReply("探测器处理状态待核对");
        }
        return new NativeReply(switch (choice) {
            case CoopAcademyProbe.INSPECT -> "已核实仪器包缺失并记录遥测";
            case CoopAcademyProbe.TRACE_SCAVENGER -> "已沿空探测器的痕迹锁定原生拾荒舰队";
            default -> "已回收仪器包";
        });
    }

    private NativeReply contactScavenger(String player, Card card, IntelInfoPlugin intel) {
        if (!(intel instanceof GAProbePackage probe) || !player.equals(owners.get(card.id()))
                || !CoopAcademyProbe.contactScavenger(sector, probe, fleet.apply(player), card.id(), player, custody))
            return new NativeReply("拾荒者身份、执行权或距离已变化");
        return new NativeReply("拾荒者已交还仪器包");
    }

    private NativeReply deliver(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (!(intel instanceof GAProbePackage probe)
                || !CoopAcademyProbe.deliver(sector, probe, fleet.apply(player), card.id(), player, choice,
                market -> docked.test(player, market), custody, transfers)) return new NativeReply("交付人、学院停靠或原生任务状态已变化");
        if (custody.get(card.id()).deliveryPending()) return new NativeReply("已提交交付，等待原生结果核对");
        return new NativeReply(switch (choice) {
            case CoopAcademyProbe.REPORT -> "遥测报告已提交";
            case CoopAcademyProbe.DELIVER_HAZARD -> "仪器包已交接，危险补贴已登记";
            default -> "仪器包已交接";
        });
    }
}

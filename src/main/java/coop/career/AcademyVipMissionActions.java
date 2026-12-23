package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import coop.career.CareerBoard.Choice;
import coop.career.NativeMissionChoice.NativeReply;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/** The same custody record controls the VIP's visible offers, native handoff, and recovery after failure. */
record AcademyVipMissionActions(SectorAPI sector, String host, Predicate<String> connected,
                               Function<String, CampaignFleetAPI> fleet, BiPredicate<String, String> docked,
                               ResearchCustody custody, CareerTransfers transfers) {
    private enum EncounterChoice {
        DECOY, PIRATE_SURRENDER, MERCENARY_SURRENDER, KEEP_PASSENGER;

        static EncounterChoice from(String choice) {
            if (CoopAcademyVipMercDecoy.isChoice(choice)) return DECOY;
            if (CoopAcademyVipSurrender.isChoice(choice)) return PIRATE_SURRENDER;
            if (CoopAcademyVipMercSurrender.isChoice(choice)) return MERCENARY_SURRENDER;
            if (CoopAcademyVipParley.handles(choice)) return KEEP_PASSENGER;
            return null;
        }
    }

    boolean stillHeld(Object intel, ResearchCustody.Entry entry) {
        return intel instanceof GADeliverVIP vip && entry != null && "DELIVER_VIP".equals(entry.stage())
                && CoopAcademyVipDelivery.carrying(sector, vip);
    }

    private boolean canDeliver(Object intel, ResearchCustody.Entry record, String player) {
        if (!stillHeld(intel, record) || !custody.deliverable(record, player)) return false;
        var market = CoopAcademyVipDelivery.destination((GADeliverVIP) intel);
        return NativeCareerMissions.near(fleet.apply(player), market.getPrimaryEntity()) && docked.test(player, market.getId());
    }

    ResearchCustody.Entry reconcileHolder(String id, GADeliverVIP vip) {
        var record = custody.confirmNativeVipFailure(id, vip);
        if (record != null && record.stage().equals("DELIVER_VIP") && ResearchCustody.carries(record)) {
            CoopAcademyVipAmbush.follow(vip, record.executor(), host, fleet.apply(record.executor()));
        }
        return record;
    }

    String addChoices(String id, String player, Object intel, ResearchCustody.Entry record, List<Choice> choices) {
        if (canDeliver(intel, record, player))
            choices.add(new Choice(CoopAcademyVipDelivery.CHOICE, "在已获准停靠的目的地交接贵宾"));
        if (player.equals(host) || !(intel instanceof GADeliverVIP vip) || !connected.test(player)) return "";
        CoopAcademyVipParley.addKantaChoices(sector, vip, id, player, fleet.apply(player), record, choices);
        if (CoopAcademyVipParley.chosen(sector, id)) return CoopAcademyVipParley.note(sector, id, player);
        CoopAcademyVipParley.addChoices(sector, vip, id, player, fleet.apply(player), record, choices);
        addPirateOffer(id, player, vip, record, choices);
        String note = CoopAcademyVipSurrender.note(sector, id, player);
        addMercenaryOffer(id, player, vip, record, choices);
        if (note.isEmpty()) note = CoopAcademyVipMercSurrender.note(sector, id, player);
        var decoy = CoopAcademyVipMercDecoy.offer(sector, vip, id, player, fleet.apply(player), record);
        if (decoy != null) choices.add(new Choice(decoy.choice(), "用诱饵骗过佣兵，收取 " + decoy.payment()
                + " 星币（消耗 1 剧情点，保留贵宾）"));
        return note.isEmpty() ? CoopAcademyVipMercDecoy.note(sector, id, player) : note;
    }

    private void addPirateOffer(String id, String player, GADeliverVIP vip, ResearchCustody.Entry record, List<Choice> choices) {
        var offer = CoopAcademyVipSurrender.offer(sector, vip, id, player, fleet.apply(player), record);
        if (offer == null) return;
        choices.add(new Choice(offer.choice(false), "把贵宾交给面前的海盗（委托失败）"));
        if (offer.payment() > 0)
            choices.add(new Choice(offer.choice(true), "向海盗收取 " + offer.payment() + " 星币后交出贵宾（委托失败）"));
    }

    private void addMercenaryOffer(String id, String player, GADeliverVIP vip, ResearchCustody.Entry record, List<Choice> choices) {
        var offer = CoopAcademyVipMercSurrender.offer(sector, vip, id, player, fleet.apply(player), record);
        if (offer == null) return;
        choices.add(new Choice(offer.choice(false), "把贵宾交给面前的佣兵（委托失败）"));
        choices.add(new Choice(offer.choice(true), "向佣兵收取 " + offer.payment() + " 星币后交出贵宾（委托失败）"));
    }

    NativeReply execute(String player, String id, String choice, Object intel) {
        var encounter = EncounterChoice.from(choice);
        if (encounter == null) return choice.equals(CoopAcademyVipDelivery.CHOICE) ? deliver(id, player, intel) : null;
        if (player.equals(host) || !connected.test(player) || !(intel instanceof GADeliverVIP vip)) {
            return new NativeReply(encounter == EncounterChoice.PIRATE_SURRENDER
                    ? "贵宾持有人或海盗舰队已变化" : "贵宾持有人或佣兵舰队已变化");
        }
        var actor = fleet.apply(player);
        if (CoopAcademyVipParley.informsKanta(choice))
            return new NativeReply(CoopAcademyVipParley.inform(sector, vip, id, player, choice, actor, custody)
                    ? "已向原海盗出示坎塔的委托，贵宾留在本人舰队" : "贵宾或附近海盗已变化");
        if (CoopAcademyVipParley.chosen(sector, id))
            return new NativeReply("已经处理这次原生拦截");
        return switch (encounter) {
            case PIRATE_SURRENDER -> new NativeReply(CoopAcademyVipSurrender.execute(sector, vip, id, player, choice, actor, custody, transfers));
            case DECOY -> new NativeReply(CoopAcademyVipMercDecoy.begin(sector, vip, id, player, choice, actor, custody, transfers)
                    ? "等待贵宾持有人确认剧情点支出" : "贵宾持有人或佣兵舰队已变化");
            case MERCENARY_SURRENDER -> new NativeReply(CoopAcademyVipMercSurrender.begin(sector, vip, id, player, choice, actor, custody, transfers)
                    ? CoopAcademyVipMercSurrender.note(sector, id, player) : "贵宾持有人或佣兵舰队已变化");
            case KEEP_PASSENGER -> new NativeReply(CoopAcademyVipParley.begin(sector, vip, id, player, choice, actor, custody, transfers)
                    ? CoopAcademyVipParley.note(sector, id, player) : "贵宾持有人或原拦截舰队已变化");
        };
    }

    private NativeReply deliver(String id, String player, Object intel) {
        if (!canDeliver(intel, custody.get(id), player))
            return new NativeReply("贵宾持有人或目的地停靠权限已变化");
        var vip = (GADeliverVIP) intel;
        if (host.equals(player)) {
            if (!custody.beginDelivery(id, player)) return new NativeReply("贵宾持有人或目的地停靠权限已变化");
            if (!CoopAcademyVipDelivery.deliver(sector, vip)) {
                custody.rejectDelivery(id, player);
                return new NativeReply("贵宾持有人或目的地停靠权限已变化");
            }
            custody.confirmNativeDelivery(id, host, vip);
        } else {
            if (!CoopAcademyVipDelivery.beginGuest(sector, vip, id, player, custody))
                return new NativeReply("贵宾交接或本人声望条款已变化");
            CoopAcademyVipDelivery.resumeGuest(sector, vip, id, host, custody, transfers);
        }
        return new NativeReply(custody.get(id).deliveryPending() ? "已提交交付，等待原生结果核对" : "贵宾已交接");
    }
}

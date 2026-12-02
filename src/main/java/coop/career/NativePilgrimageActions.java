package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.career.NativeMissionChoice.NativeReply;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** Offers and rechecks the same pilgrimage site, payment and executor for the current visit. */
record NativePilgrimageActions(String host, Map<String, String> owners, Function<String, CampaignFleetAPI> fleet,
                              BiPredicate<String, String> docked, NativePilgrimVisits pilgrimVisits,
                              NativeHesperusPayment hesperusPayment, NativePilgrimFinale pilgrimFinale) {
    void addChoices(Card row, String player, LuddicPilgrimsPath pilgrimage, InteractionDialogAPI dialog, List<Choice> opts) {
        if (mayFinishPilgrimage(row.id(), pilgrimage, player)) {
            opts.add(new Choice(NativePilgrimFinale.CHOICE, "完成基列朝圣终章"));
        }
        for (var shrine : NativePilgrimVisits.Shrine.values()) {
            if (!mayVisitShrine(row.id(), pilgrimage, player, shrine, dialog)) continue;
            opts.add(new Choice(shrine.choice(), shrine.label));
            if (shrine == NativePilgrimVisits.Shrine.GILEAD)
                opts.add(new Choice(NativeGileadBook.OFFER_CHOICE, "参访基列圣地并献上科顿的经书"));
        }
        var payment = hesperusPayment.choice(row.id(), pilgrimage, player);
        if (payment != null) opts.add(payment);
        if (mayVisitPaidHesperus(row.id(), pilgrimage, player)) {
            for (var reply : NativeHesperusReply.values()) opts.add(new Choice(reply.paidChoice(),
                    reply.label.replace("潜入", "参访")));
        }
        if (maySneakHesperus(row.id(), pilgrimage, player)) {
            for (var reply : NativeHesperusReply.values()) opts.add(new Choice(reply.choice(), reply.label));
        }
    }

    private boolean mayVisitShrine(String identity, LuddicPilgrimsPath mission, String player, NativePilgrimVisits.Shrine shrine, InteractionDialogAPI dialog) {
        return pilgrimVisits.permits(identity, mission, dialog, shrine, player)
                && NativeCareerMissions.near(fleet.apply(player), pilgrimVisits.site(shrine)) && (!shrine.market || docked.test(player, shrine.site));
    }

    private boolean mayVisitPaidHesperus(String identity, LuddicPilgrimsPath mission, String player) {
        return hesperusPayment.ownsVisit(identity, player) && hesperusPayment.atHesperus(player)
                && pilgrimVisits.permitsHesperusPaidVisit(identity, mission, player);
    }

    private boolean maySneakHesperus(String identity, LuddicPilgrimsPath mission, String player) {
        if (host.equals(player) || !player.equals(owners.get(identity))) return false;
        var actor = fleet.apply(player);
        var shrine = NativePilgrimVisits.Shrine.HESPERUS;
        return pilgrimVisits.permitsHesperusStealth(identity, mission, actor)
                && NativeCareerMissions.near(actor, pilgrimVisits.site(shrine)) && docked.test(player, shrine.site);
    }

    boolean mayDeferJaspis(String identity, String owner, String player) {
        return !host.equals(player) && pilgrimFinale.canDeferJaspis(identity, owner, player)
                && NativeCareerMissions.near(fleet.apply(player), pilgrimVisits.site(NativePilgrimVisits.Shrine.GILEAD))
                && docked.test(player, NativePilgrimFinale.MARKET);
    }

    private boolean mayFinishPilgrimage(String identity, LuddicPilgrimsPath mission, String player) {
        return !host.equals(player) && !pilgrimVisits.hasPendingVisit(identity)
                && pilgrimFinale.permits(identity, mission, owners.getOrDefault(identity, ""), player)
                && NativeCareerMissions.near(fleet.apply(player), pilgrimVisits.site(NativePilgrimVisits.Shrine.GILEAD))
                && docked.test(player, NativePilgrimFinale.MARKET);
    }
    NativeReply chooseVisit(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (NativeHesperusReply.BRIBE.equals(choice))
            return new NativeReply(hesperusPayment.submit(card.id(), intel, player));
        var paidReply = NativeHesperusReply.forPaidChoice(choice);
        if (paidReply != null) {
            if (!(intel instanceof LuddicPilgrimsPath mission) || !mayVisitPaidHesperus(card.id(), mission, player)
                    || !pilgrimVisits.beginHesperusPaidVisit(card.id(), mission, player, paidReply))
                return new NativeReply("贿赂许可、停靠或任务执行权已变化");
            return new NativeReply("已登记参访和新兵对话，正在核对本人记录");
        }
        var hesperusReply = NativeHesperusReply.forChoice(choice);
        if (hesperusReply != null) {
            if (!(intel instanceof LuddicPilgrimsPath mission)
                    || !maySneakHesperus(card.id(), mission, player)
                    || !pilgrimVisits.beginHesperusStealth(card.id(), mission, player, fleet.apply(player), hesperusReply))
                return new NativeReply("潜入条件、停靠或任务执行权已变化");
            return new NativeReply("已登记潜入和新兵对话，正在核对本人记录");
        }
        return null;
    }

    NativeReply chooseFinale(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (NativePilgrimFinale.DEFER_JASPIS.equals(choice)) {
            return new NativeReply(mayDeferJaspis(card.id(), card.owner(), player) && pilgrimFinale.deferJaspis(card.id(), card.owner(), player)
                    ? "已暂缓前往修道院，之后可再访基列" : "修道院邀请、停靠或任务执行权已变化");
        }
        if (NativePilgrimFinale.CHOICE.equals(choice)) {
            if (!(intel instanceof LuddicPilgrimsPath mission)
                    || !mayFinishPilgrimage(card.id(), mission, player)
                    || !pilgrimFinale.begin(card.id(), mission, owners.getOrDefault(card.id(), ""), player)) {
                return new NativeReply("终章选项、停靠或任务执行权已变化");
            }
            String status = pilgrimFinale.note(card.id());
            return new NativeReply(status.isEmpty() ? "原生朝圣终章已完成" : status);
        }
        return null;
    }

    NativeReply chooseShrine(String player, Card card, String choice, IntelInfoPlugin intel, InteractionDialogAPI dialog) {
        var shrine = NativePilgrimVisits.forChoice(choice);
        if (shrine != null) {
            String owner = owners.getOrDefault(card.id(), "");
            if (!(intel instanceof LuddicPilgrimsPath pilgrimage) || !owner.isEmpty() && !owner.equals(player)
                    || !mayVisitShrine(card.id(), pilgrimage, player, shrine, dialog)) return new NativeReply("圣地、停靠或任务执行权已变化");
            owners.putIfAbsent(card.id(), player);
            return new NativeReply(pilgrimVisits.begin(card.id(), pilgrimage, player, dialog, shrine, NativeGileadBook.OFFER_CHOICE.equals(choice))
                    ? "圣地参访已登记" : "原生参访状态待核对");
        }
        return null;
    }
}

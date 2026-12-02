package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.career.NativeMissionChoice.NativeReply;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/** Options and native execution for the Academy archive mission and its pursuing patrol. */
record AcademyKallichoreMissionActions(SectorAPI sector, String host, Function<String, CampaignFleetAPI> fleet,
                                      BiPredicate<String, String> docked, Map<String, String> owners, CareerTransfers transfers) {
    void addChoices(Card row, String player, GAKallichore kallichore, CampaignFleetAPI fleet, List<Choice> opts) {
        String patrol = NativeKallichorePatrolChoice.choice(sector, kallichore, fleet, player);
        if (player.equals(row.owner()) && patrol != null) opts.add(new Choice(patrol, "说服追捕档案的霸主巡逻队（1 剧情点）"));
        for (var node : CoopKallichoreAction.NativeNode.values()) {
            if ((node != CoopKallichoreAction.NativeNode.DELIVER || !NativeKallichorePatrolChoice.pending(sector, row.id()))
                    && CoopKallichoreAction.available(sector, kallichore, fleet, market -> docked.test(player, market),
                    node, row.id(), player)) opts.add(new Choice(node.choice(), node.label));
        }
        if (CoopKallichoreAction.canAct(sector, kallichore, fleet,
                market -> docked.test(player, market), CoopKallichoreAction.ARROYO))
            opts.add(new Choice(CoopKallichoreAction.ARROYO, "联系拉扬·阿罗约，确认会面"));
        if (CoopKallichoreAction.canAct(sector, kallichore, fleet,
                market -> false, CoopKallichoreAction.INSTALL))
            opts.add(new Choice(CoopKallichoreAction.INSTALL, "秘密安装中继入侵装置"));
    }

    NativeReply execute(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (CoopKallichoreAction.ARROYO.equals(choice) || CoopKallichoreAction.INSTALL.equals(choice))
            return meetOrInstall(player, card, choice, intel);
        if (NativeKallichorePatrolChoice.isChoice(choice)) return negotiatePatrol(player, card.id(), choice, intel);
        var node = CoopKallichoreAction.NativeNode.forChoice(choice);
        return node == null ? null : visitNode(player, card.id(), node, intel);
    }

    private NativeReply meetOrInstall(String player, Card card, String choice, IntelInfoPlugin intel) {
        if (!(intel instanceof GAKallichore mission) || player.equals(host)
                || !card.owner().isEmpty() && !player.equals(card.owner())
                || !CoopKallichoreAction.act(sector, mission, fleet.apply(player), market -> docked.test(player, market), choice))
            return new NativeReply("任务阶段、停靠或隐蔽条件已变化");
        owners.putIfAbsent(card.id(), player);
        return new NativeReply("学院原生任务已推进");
    }

    private NativeReply negotiatePatrol(String player, String id, String choice, IntelInfoPlugin intel) {
        if (!(intel instanceof GAKallichore mission) || player.equals(host) || !player.equals(owners.get(id))
                || !NativeKallichorePatrolChoice.begin(sector, mission, id, fleet.apply(player), player, choice, transfers))
            return new NativeReply("档案执行权、原版巡逻队或拦截状态已变化");
        return new NativeReply("已登记交涉，等待本人剧情点及巡逻队回执");
    }

    private NativeReply visitNode(String player, String id, CoopKallichoreAction.NativeNode node, IntelInfoPlugin intel) {
        String owner = owners.getOrDefault(id, "");
        if (!(intel instanceof GAKallichore mission) || player.equals(host) || !owner.isEmpty() && !owner.equals(player))
            return new NativeReply("任务执行权已变化");
        if (node == CoopKallichoreAction.NativeNode.DELIVER && NativeKallichorePatrolChoice.pending(sector, id))
            return new NativeReply("正在核对巡逻队交涉，请稍后交付档案");
        var actor = fleet.apply(player);
        Predicate<String> confirmedDock = market -> docked.test(player, market);
        if (!CoopKallichoreAction.available(sector, mission, actor, confirmedDock, node, id, player))
            return new NativeReply("原生阶段、联系人或停靠状态已变化");
        owners.putIfAbsent(id, player);
        return new NativeReply(CoopKallichoreAction.executeNode(sector, mission, node, id, player, actor, confirmedDock, transfers)
                ? "学院原生任务已推进" : "原生任务状态待核对");
    }
}

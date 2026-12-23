package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates.Stage;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.career.AcademyContactRaid.EPIPHANY_LOKE;
import static coop.career.AcademyContactRaid.KANTA_ZAL;
import static coop.compat.CoopNexCommandLedger.json;

/** Connects the two original Gates extractions to the executing guest's ground-raid receipt. */
record AcademyGateRaids(SectorAPI sector, CareerTransfers transfers) {
    static final String AT_KANTA = "ACADEMY_GATE_RAID.KANTA";
    static final String AT_EPIPHANY = "ACADEMY_GATE_RAID.EPIPHANY";
    static final String DISARM = "ACADEMY_GATE_RAID.DISARM";
    static final String RELEASE_LOKE = "ACADEMY_GATE_RAID.RELEASE_LOKE";
    static final String AIRLOCK = "ACADEMY_GATE_RAID.AIRLOCK";
    private static final String RECHECK_KANTA = "ACADEMY_GATE_RAID.RECHECK_KANTA";
    private static final String RECHECK_EPIPHANY = "ACADEMY_GATE_RAID.RECHECK_EPIPHANY";
    private static final String FOUND_LOKE = "$gaATG_foundLoke", FOUND_ZAL = "$gaATG_foundZal";
    private static final String RAID_LOKE = "$gaATG_gotLokeViaRaid", RAID_ZAL = "$gaATG_gotZalViaRaid";

    private record Raid(CareerTransfers.Effect permit, String departure, List<CareerTransfers.Effect> consequences) {
        AcademyContactRaid objective() { return AcademyContactRaid.named(permit.item()); }
        String encode() {
            return json(Map.of("permit", permit.wire(), "departure", departure,
                    "consequences", consequences.stream().map(CareerTransfers.Effect::wire).toList()));
        }
        static Raid read(String raw) {
            if (raw == null) return null;
            var data = CoopJson.parseObject(raw);
            var effects = ((List<?>) data.get("consequences")).stream()
                    .map(value -> CareerTransfers.Effect.parse(CoopJson.parseObject(json(value)))).toList();
            return new Raid(CareerTransfers.Effect.parse(CoopJson.parseObject(json(data.get("permit")))),
                    (String) data.get("departure"), effects);
        }
    }

    private static AcademyContactRaid objective(String action) {
        return switch (action) {
            case AT_KANTA, DISARM, RELEASE_LOKE, AIRLOCK, RECHECK_KANTA -> KANTA_ZAL;
            case AT_EPIPHANY, RECHECK_EPIPHANY -> EPIPHANY_LOKE;
            default -> null;
        };
    }

    static boolean handles(String action) { return objective(action) != null; }

    static boolean fits(String action, SectorEntityToken target) {
        var kind = objective(action);
        var market = target == null ? null : target.getMarket();
        return kind != null && market != null && market.getPrimaryEntity() == target && kind.variation.equals(market.getId());
    }

    boolean pending(String id) { return orders().containsKey(id); }

    List<CareerBoard.Choice> choices(String id, GAAtTheGates mission, String actor, CampaignFleetAPI fleet) {
        if (!owns(id, mission, actor) || fleet == null || !fleet.isAlive() || fleet.isDespawning()
                || fleet.isInHyperspaceTransition() || fleet.getBattle() != null) return List.of();
        var raid = Raid.read(orders().get(id));
        if (raid == null) {
            for (var objective : List.of(KANTA_ZAL, EPIPHANY_LOKE)) {
                var site = site(mission, objective);
                if (!before(mission, objective) || !NativeCareerMissions.near(fleet, site)
                        || CoopAcademyRuinsMission.adjacentThreat(fleet)) continue;
                return List.of(new CareerBoard.Choice(objective == KANTA_ZAL ? AT_KANTA : AT_EPIPHANY, objective.label));
            }
            return List.of();
        }
        var site = site(mission, raid.objective());
        if (site == null || !actor.equals(raid.permit().player()) || !raid.permit().payload().equals(site.getId())
                || !NativeCareerMissions.near(fleet, site)) return List.of();
        String state = transfers.status(raid.permit().id());
        if ("REVIEW".equals(state)) return List.of(new CareerBoard.Choice(
                raid.objective() == KANTA_ZAL ? RECHECK_KANTA : RECHECK_EPIPHANY, "复核本人此次陆战行动的原回执"));
        if (!"APPLIED".equals(state) || raid.objective() != KANTA_ZAL || !raid.departure().isEmpty()
                || !before(mission, KANTA_ZAL) || !AcademyMagecPassage.canPrepareDeparture(sector, mission)) return List.of();
        if (!sector.getMemoryWithoutUpdate().getBoolean(FOUND_LOKE))
            return List.of(new CareerBoard.Choice(DISARM, "请扎尔解除隐形地雷，前往 Magec 星门"));
        return List.of(new CareerBoard.Choice(RELEASE_LOKE, "让洛克携生存装备离船，解除地雷并前往 Magec 星门"),
                new CareerBoard.Choice(AIRLOCK, "命令洛克不穿生存装备离船，再前往 Magec 星门"));
    }

    String choose(String id, GAAtTheGates mission, String actor, CampaignFleetAPI fleet, String action) {
        if (choices(id, mission, actor, fleet).stream().noneMatch(choice -> action.equals(choice.id()))) return "原港口、当前执行人或突袭状态已变化";
        if (AT_KANTA.equals(action) || AT_EPIPHANY.equals(action)) {
            var objective = objective(action);
            var site = site(mission, objective);
            var permit = new CareerTransfers.Effect("academy.raid." + UUID.randomUUID(), actor, AcademyContactRaid.KIND,
                    objective.name(), objective.address(site), 1);
            orders().put(id, new Raid(permit, "", List.of()).encode());
            transfers.queue(permit);
            return "已授权本人陆战队，请重新打开本站互动以准备突袭";
        }
        var raid = Raid.read(orders().get(id));
        if (RECHECK_KANTA.equals(action) || RECHECK_EPIPHANY.equals(action)) {
            return transfers.recheck(raid.permit()) ? "已重新请求本机原突袭回执" : "原突袭回执已变化";
        }
        var effects = AcademyKantaJourney.departureStanding(sector, CareerBoard.hash(raid.permit().id()), actor, AIRLOCK.equals(action));
        if (effects == null || effects.stream().anyMatch(effect -> !transfers.canQueue(effect))) return "暂缺原人物声望数据，已保留本次突袭";
        orders().put(id, new Raid(raid.permit(), action, effects).encode());
        resume(id, mission, actor);
        return pending(id) ? "撤离命令已登记，等待核对原剧情" : "已带扎尔脱离地雷，前往 Magec 星门";
    }

    void resume(String id, GAAtTheGates mission, String owner) {
        var raid = Raid.read(orders().get(id));
        if (raid == null || !owns(id, mission, owner) || !owner.equals(raid.permit().player())) return;
        var objective = raid.objective();
        var site = site(mission, objective);
        if (site == null || !raid.permit().payload().equals(objective.address(site))) return;
        switch (transfers.status(raid.permit().id())) {
            case "PENDING" -> { transfers.queue(raid.permit()); return; }
            case "REFUSED" -> { orders().remove(id); return; }
            case "APPLIED" -> { if (!transfers.belongsTo(raid.permit())) return; }
            default -> { return; }
        }
        boolean kanta = objective == KANTA_ZAL;
        var memory = sector.getMemoryWithoutUpdate();
        if (kanta && raid.departure().isEmpty()) return;
        if (before(mission, objective)) {
            if (kanta) {
                if (!AcademyMagecPassage.prepareDeparture(sector, mission)) return;
                if (AIRLOCK.equals(raid.departure())) memory.set("$murderedCloneLoke", true);
                memory.unset("$gaATG_workingForKanta");
                memory.set(RAID_ZAL, true);
                memory.set(FOUND_ZAL, true);
            } else {
                memory.set("$bairdWillTalk", false);
                memory.unset("$gaATG_findingLoke");
                memory.set(RAID_LOKE, true);
                memory.set(FOUND_LOKE, true);
            }
        }
        if (!memory.getBoolean(kanta ? RAID_ZAL : RAID_LOKE) || !memory.getBoolean(kanta ? FOUND_ZAL : FOUND_LOKE)) return;
        mission.checkStageChangesAndTriggers(null, null);
        Stage target = kanta ? Stage.GO_TO_MAGEC_GATE : Stage.RETURN_TO_KANTA;
        if (mission.getCurrentStage() != target && !(kanta && mission.getCurrentStage() == Stage.ZAL_TO_GALATIA)) return;
        if (AIRLOCK.equals(raid.departure())) HamatsuKantaProtection.revoke(sector, owner);
        for (var effect : raid.consequences()) transfers.queue(effect);
        orders().remove(id);
    }

    private boolean owns(String id, GAAtTheGates mission, String actor) {
        var memory = sector.getMemoryWithoutUpdate();
        return actor != null && memory != null && memory.get("$gaATG_ref") == mission && !mission.isEnded() && !mission.isEnding()
                && id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                && actor.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id));
    }

    private boolean before(GAAtTheGates mission, AcademyContactRaid objective) {
        var memory = sector.getMemoryWithoutUpdate();
        var stage = mission.getCurrentStage();
        if (objective == EPIPHANY_LOKE) return stage == Stage.FINDING_LOKE && memory.getBoolean("$gaATG_findingLoke")
                && !memory.getBoolean(FOUND_LOKE) && !memory.getBoolean(FOUND_ZAL);
        return (stage == Stage.TALK_TO_KANTA || stage == Stage.FINDING_LOKE || stage == Stage.RETURN_TO_KANTA)
                && memory.getBoolean("$gaATG_gotKantaToken") && !memory.getBoolean(FOUND_ZAL);
    }

    private SectorEntityToken site(GAAtTheGates mission, AcademyContactRaid objective) {
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(objective.variation);
        if (market == null || !objective.validTarget(sector, market.getPrimaryEntity())) return null;
        var data = mission.getData(objective == KANTA_ZAL ? Stage.TALK_TO_KANTA : Stage.FINDING_LOKE);
        return data != null && data.important.stream().anyMatch(marker -> marker.market == market) ? market.getPrimaryEntity() : null;
    }

    private Map<String, String> orders() { return CareerBoard.table(sector.getPersistentData(), "academyGateRaids"); }
}

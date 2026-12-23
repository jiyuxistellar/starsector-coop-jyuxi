package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Choices that resolve a native VIP interception while keeping the passenger aboard. */
final class CoopAcademyVipParley {
    static final String STORY = "gaVIP_pirateBluff";
    private static final String PREFIX = "VIP_KEEP_PASSENGER:";
    private static final String INFORM = PREFIX + "KANTA_INFO.";
    private static final String JOURNAL = "vipKeepPassenger";
    private static final String DEPARTURE = "$coopVipParleyDeparture";

    private enum Branch {
        PIRATE_REFUSE("$gaVIP_pirate", "拒绝海盗的要求，保留贵宾"),
        PIRATE_BLUFF("$gaVIP_pirate", "冒称受坎塔指派，让海盗撤离（消耗 1 剧情点）"),
        MERC_REFUSE("$gaVIP_merc", "拒绝交出贵宾，让佣兵撤离"),
        MERC_FIGHT("$gaVIP_merc", "质问佣兵的授权，保留贵宾并准备迎战");

        final String flag, label;
        Branch(String flag, String label) { this.flag = flag; this.label = label; }
        boolean withdraws() { return this == PIRATE_BLUFF || this == MERC_REFUSE; }
    }

    private enum Step { PAYMENT, READY, DEPARTING, REFUND, DONE, REVIEW }

    private record Offer(Branch branch, CampaignFleetAPI target, String actor, long version, String sponsor) {
        String choice() {
            return PREFIX + branch.name() + "." + CareerBoard.hash(json(List.of(target.getId(), actor, version, sponsor)));
        }
    }

    private record Decision(String token, Branch branch, String target, String actor, String sponsor, Step step) {
        Decision at(Step next) { return new Decision(token, branch, target, actor, sponsor, next); }
        String wire() { return json(List.of(token, branch.name(), target, actor, sponsor, step.name())); }
        static Decision read(String raw) {
            if (raw == null) return null;
            var row = (List<?>) CoopJson.parse(raw);
            return new Decision((String) row.get(0), Branch.valueOf((String) row.get(1)), (String) row.get(2),
                    (String) row.get(3), (String) row.get(4), Step.valueOf((String) row.get(5)));
        }
        CareerTransfers.Effect fee() {
            return new CareerTransfers.Effect("vipPirateParley." + token + ".story", actor, NativeStoryPointReceipt.KIND, STORY, target, -1);
        }
    }

    private CoopAcademyVipParley() {}

    private static Map<String, String> journal(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), JOURNAL);
    }

    static boolean handles(String choice) { return choice.startsWith(PREFIX); }
    static boolean informsKanta(String choice) { return choice.startsWith(INFORM); }
    static boolean chosen(SectorAPI sector, String id) { return journal(sector).containsKey(id); }
    static boolean pending(SectorAPI sector, String id) {
        var decision = Decision.read(journal(sector).get(id));
        return decision != null && decision.step != Step.DONE;
    }

    static String note(SectorAPI sector, String id, String actor) {
        var decision = Decision.read(journal(sector).get(id));
        if (decision == null || !actor.equals(decision.actor)) return "";
        return switch (decision.step) {
            case PAYMENT -> "等待本人剧情点回执";
            case REFUND -> "等待本人剧情点退回";
            case READY, DEPARTING, REVIEW -> "贵宾伏击交涉待核对";
            case DONE -> "原生拦截已处理";
        };
    }

    static boolean reviewable(SectorAPI sector, String id, String actor) {
        var decision = Decision.read(journal(sector).get(id));
        return decision != null && actor.equals(decision.actor)
                && List.of(Step.PAYMENT, Step.REFUND, Step.REVIEW).contains(decision.step);
    }

    static void recheck(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var saved = journal(sector);
        var decision = Decision.read(saved.get(id));
        if (decision == null) return;
        switch (decision.step) {
            case PAYMENT -> transfers.recheck(decision.fee());
            case REFUND -> transfers.recheck(NativeStoryPointReceipt.refund(decision.fee()));
            case REVIEW -> keep(saved, id, decision.at(Step.DEPARTING));
            default -> { return; }
        }
        advance(sector, mission, id, custody, transfers);
    }

    private static List<Offer> offers(SectorAPI sector, GADeliverVIP mission, String id, String player,
                                      CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (chosen(sector, id) || !CoopAcademyVipSurrender.carrierCanAct(sector, mission, id, player, actor, custody))
            return List.of();
        var offers = new ArrayList<Offer>(4);
        for (var branch : Branch.values()) {
            var fleet = original(mission, branch.flag, player, null);
            if (fleet == null || !CoopAcademyVipSurrender.isReadyIntercept(fleet, actor, player, branch.flag)) continue;
            String sponsor = branch.flag.equals("$gaVIP_merc") ? sponsor(mission) : "";
            if (sponsor != null) offers.add(new Offer(branch, fleet, player, custody.version(), sponsor));
        }
        return offers;
    }

    private static String sponsor(GADeliverVIP mission) {
        if (Global.getFactory() == null) return null;
        var data = Global.getFactory().createMemory();
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, data));
        return "KANTA".equals(data.get("$gaVIP_variation")) && data.get("$gaVIP_mercFactionId") instanceof String id
                && GADeliverVIP.MERC_FACTIONS.contains(id) ? id : null;
    }

    private static CampaignFleetAPI original(GADeliverVIP mission, String flag, String player, String expectedId) {
        CampaignFleetAPI found = null;
        for (var mark : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (!(mark.entity instanceof CampaignFleetAPI fleet) || expectedId != null && !expectedId.equals(fleet.getId())) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || mark.memory != memory || !memory.getBoolean(flag)
                    || !player.equals(memory.get(CoopAcademyVipAmbush.OWNER))) continue;
            if (found != null && found != fleet) return null;
            found = fleet;
        }
        return found;
    }

    static void addChoices(SectorAPI sector, GADeliverVIP mission, String id, String player, CampaignFleetAPI actor,
                           ResearchCustody.Entry custody, List<CareerBoard.Choice> choices) {
        for (var offer : offers(sector, mission, id, player, actor, custody))
            choices.add(new CareerBoard.Choice(offer.choice(), offer.branch.label));
    }

    static void addKantaChoices(SectorAPI sector, GADeliverVIP mission, String id, String player, CampaignFleetAPI actor,
                                ResearchCustody.Entry custody, List<CareerBoard.Choice> choices) {
        for (var pirate : kantaPirates(sector, mission, id, player, actor, custody))
            choices.add(new CareerBoard.Choice(kantaChoice(id, player, custody, pirate),
                    "向" + pirate.getName() + "出示坎塔的委托"));
    }

    private static String kantaChoice(String id, String player, ResearchCustody.Entry custody, CampaignFleetAPI pirate) {
        return INFORM + CareerBoard.hash(json(List.of(id, player, custody.version(), pirate.getId())));
    }

    private static List<CampaignFleetAPI> kantaPirates(SectorAPI sector, GADeliverVIP mission, String id, String player,
                                                       CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (!CoopAcademyVipSurrender.carrierCanAct(sector, mission, id, player, actor, custody)
                || !sector.getMemoryWithoutUpdate().getBoolean("$gaVIP_workingForKanta")
                || actor.getContainingLocation() == null || actor.getBattle() != null) return List.of();
        return actor.getContainingLocation().getFleets().stream().filter(fleet ->
                fleet != actor && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                        && fleet.getId() != null && fleet.getName() != null && fleet.getMarket() == null
                        && fleet.getFaction() != null && Factions.PIRATES.equals(fleet.getFaction().getId())
                        && fleet.getMemoryWithoutUpdate() != null && fleet.isHostileTo(actor)
                        && !Misc.flagHasReason(fleet.getMemoryWithoutUpdate(), MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaVIP")
                        && NativeCareerMissions.near(actor, fleet)).toList();
    }

    static boolean inform(SectorAPI sector, GADeliverVIP mission, String id, String player, String choice,
                          CampaignFleetAPI actor, ResearchCustody custody) {
        var carrier = custody.get(id);
        var matches = kantaPirates(sector, mission, id, player, actor, carrier).stream()
                .filter(pirate -> choice.equals(kantaChoice(id, player, carrier, pirate))).limit(2).toList();
        if (matches.size() != 1) return false;
        var pirate = matches.get(0);
        var bridge = CoopBattleBridge.active();
        if (bridge != null && bridge.blocksPostBattleOverlap(pirate)) return false;
        pirate.getMemoryWithoutUpdate().set(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY, true);
        CoopAcademyVipSurrender.makeNonHostile(pirate);
        return true;
    }

    static boolean begin(SectorAPI sector, GADeliverVIP mission, String id, String player, String choice,
                         CampaignFleetAPI actor, ResearchCustody custody, CareerTransfers transfers) {
        var offer = offers(sector, mission, id, player, actor, custody.get(id)).stream()
                .filter(candidate -> choice.equals(candidate.choice())).findFirst().orElse(null);
        if (offer == null || !custody.beginDelivery(id, player)) return false;
        var decision = new Decision(UUID.randomUUID().toString(), offer.branch, offer.target.getId(), player, offer.sponsor,
                offer.branch == Branch.PIRATE_BLUFF ? Step.PAYMENT : Step.READY);
        journal(sector).put(id, decision.wire());
        advance(sector, mission, id, custody, transfers);
        return true;
    }

    static void advance(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var saved = journal(sector);
        var row = Decision.read(saved.get(id));
        if (row == null || row.step == Step.REVIEW) return;
        if (row.step == Step.REFUND) {
            var refund = NativeStoryPointReceipt.refund(row.fee());
            transfers.queue(refund);
            if ("APPLIED".equals(transfers.status(refund.id()))) {
                custody.rejectDelivery(id, row.actor);
                saved.remove(id);
            }
            return;
        }
        if (row.step == Step.PAYMENT) {
            transfers.queue(row.fee());
            String status = transfers.status(row.fee().id());
            if ("REFUSED".equals(status)) {
                custody.rejectDelivery(id, row.actor);
                saved.remove(id);
                return;
            }
            if (!"APPLIED".equals(status)) return;
            row = keep(saved, id, row.at(Step.READY));
        }
        if (row.step != Step.DONE) {
            var target = original(mission, row.branch.flag, row.actor, row.target);
            var memory = target == null ? null : target.getMemoryWithoutUpdate();
            boolean completedDeparture = memory != null && row.token.equals(memory.get(DEPARTURE))
                    && memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN);
            if (!completedDeparture) {
                var carrier = custody.get(id);
                if (!CoopAcademyVipDelivery.carrying(sector, mission) || carrier == null || !carrier.deliveryPending()
                        || !row.actor.equals(carrier.executor()) || target == null || !target.isAlive()
                        || target.getContainingLocation() == null || memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) {
                    if (row.step == Step.DEPARTING) keep(saved, id, row.at(Step.REVIEW));
                    else if (row.branch == Branch.PIRATE_BLUFF) {
                        keep(saved, id, row.at(Step.REFUND));
                        transfers.queue(NativeStoryPointReceipt.refund(row.fee()));
                    } else {
                        custody.rejectDelivery(id, row.actor);
                        saved.remove(id);
                    }
                    return;
                }
                var bridge = CoopBattleBridge.active();
                if (target.getBattle() != null || bridge != null && bridge.blocksPostBattleOverlap(target)) return;
                memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
                if (row.branch == Branch.MERC_FIGHT)
                    Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_NO_REP_IMPACT, "generic", true, 0f);
                if (row.branch.withdraws()) {
                    row = keep(saved, id, row.at(Step.DEPARTING));
                    memory.set(DEPARTURE, row.token);
                    if (row.branch == Branch.PIRATE_BLUFF) memory.set(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY, true);
                    CoopAcademyVipSurrender.prepareDeparture(target);
                    if (!memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) return;
                }
            }
            row = keep(saved, id, row.at(Step.DONE));
        }
        custody.rejectDelivery(id, row.actor);
        if (row.branch == Branch.PIRATE_BLUFF)
            transfers.queue(new CareerTransfers.Effect(row.token + ".kantaBluff", row.actor,
                    AcademyArtifactNegotiation.BLUFF_COUNT, "", "", 1));
        if (row.branch == Branch.MERC_REFUSE)
            PersonalStoryStanding.queue(transfers, row.token, row.actor, null, row.sponsor, -.01f, RepLevel.INHOSPITABLE, 0);
    }

    private static Decision keep(Map<String, String> journal, String id, Decision row) {
        journal.put(id, row.wire());
        return row;
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The original pirate kidnapper's surrender transaction for the guest carrying the native VIP. */
final class CoopAcademyVipSurrender {
    private static final String CHOICE = "VIP_PIRATE_SURRENDER";
    private static final String JOURNAL = "vipPirateSurrenders";
    private static final String PIRATE = "$gaVIP_pirate";
    private static final String FAILED = "$gaVIP_failed";
    private static final String DEPARTURE = "$coopVipPirateHandOver";

    private CoopAcademyVipSurrender() {}

    record Offer(CampaignFleetAPI pirate, PersonAPI client, String carrier, long version, int payment) {
        String choice(boolean paid) {
            return CHOICE + ":" + CareerBoard.hash(json(java.util.List.of(
                    pirate.getId(), carrier, version, paid ? payment : 0)));
        }
    }

    private record Surrender(String player, String fleet, int payment, String state, String token,
                             List<CareerTransfers.Effect> standing) {
        Surrender with(String next) { return new Surrender(player, fleet, payment, next, token, standing); }
        String wire() {
            return json(Map.of("player", player, "fleet", fleet, "payment", payment, "state", state, "token", token,
                    "standing", standing.stream().map(CareerTransfers.Effect::wire).toList()));
        }
        static Surrender from(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            var standing = row.get("standing") instanceof List<?> entries
                    ? entries.stream().map(item -> CareerTransfers.Effect.parse(CoopNexCommandLedger.map(item))).toList()
                    : List.<CareerTransfers.Effect>of();
            return new Surrender((String) row.get("player"), (String) row.get("fleet"),
                    ((Number) row.get("payment")).intValue(), (String) row.get("state"),
                    (String) row.getOrDefault("token", ""), standing);
        }
    }

    private static Map<String, String> ledger(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), JOURNAL);
    }

    static boolean isChoice(String choice) {
        return choice.startsWith(CHOICE + ":");
    }

    static Offer offer(SectorAPI sector, GADeliverVIP mission, String id, String player,
                       CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (!carrierCanAct(sector, mission, id, player, actor, custody)) return null;

        var journal = ledger(sector);
        if (journal.containsKey(id)) return null;
        CampaignFleetAPI pirate = null;
        for (var entry : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (!(entry.entity instanceof CampaignFleetAPI fleet) || !isReadyIntercept(fleet, actor, player, PIRATE)) continue;
            if (pirate != null && pirate != fleet) return null;
            pirate = fleet;
        }
        if (pirate == null) return null;
        var offerData = Global.getFactory().createMemory();
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, offerData));
        if (!(offerData.get("$gaVIP_VIP") instanceof PersonAPI person)
                || person.getFaction() == null || person.getFaction().getId() == null
                || person.getFaction().getId().isBlank()) return null;
        return new Offer(pirate, person, player, custody.version(), price(offerData.get("$gaVIP_piratePayment")));
    }

    static boolean carrierCanAct(SectorAPI sector, GADeliverVIP mission, String id, String player,
                                 CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        return actor != null && actor.isAlive() && actor != sector.getPlayerFleet() && custody != null
                && "DELIVER_VIP".equals(custody.stage()) && "HELD".equals(custody.state())
                && !custody.deliveryPending() && custody.absent() == 0
                && player.equals(custody.holder()) && player.equals(custody.executor())
                && id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                && CoopAcademyVipDelivery.carrying(sector, mission);
    }

    static boolean isReadyIntercept(CampaignFleetAPI fleet, CampaignFleetAPI actor, String player, String tag) {
        if (!fleet.isAlive() || fleet.getId() == null || fleet.getId().isBlank() || fleet.getBattle() != null
                || !NativeCareerMissions.near(actor, fleet)) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        var location = fleet.getContainingLocation();
        if (memory == null || !memory.getBoolean(tag) || memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)
                || !player.equals(memory.get(CoopAcademyVipAmbush.OWNER))
                || location.getFleets().stream().noneMatch(current -> current == fleet)) return false;
        var active = CoopBattleBridge.active();
        return active == null || !active.blocksPostBattleOverlap(fleet);
    }

    private static int price(Object original) {
        if (!(original instanceof String text) || text.length() > 12) return 0;
        int value = 0;
        for (int i = 0; i < text.length(); i++) {
            int digit = Character.digit(text.charAt(i), 10);
            if (digit < 0) continue;
            value = value * 10 + digit;
            if (value > 60_000) return 0;
        }
        return value >= 40_000 && Misc.getWithDGS(value).equals(text) ? value : 0;
    }

    static String execute(SectorAPI sector, GADeliverVIP mission, String id, String player, String choice,
                          CampaignFleetAPI actor, ResearchCustody custody, CareerTransfers transfers) {
        var offer = offer(sector, mission, id, player, actor, custody.get(id));
        if (offer == null) return "贵宾持有人或海盗舰队已变化";
        boolean paid = offer.payment() > 0 && offer.choice(true).equals(choice);
        if (!paid && !offer.choice(false).equals(choice)) return "海盗交接条件已变化";
        String token = UUID.randomUUID().toString();
        String faction = offer.client().getFaction().getId();
        var standing = new ArrayList<CareerTransfers.Effect>(2);
        if (!CoopAcademyVipDelivery.addStanding(standing, token, player, offer.client(), faction, -.25f, RepLevel.VENGEFUL)
                || !CoopAcademyVipDelivery.addStanding(standing, token, player, null, faction, -.10f, RepLevel.VENGEFUL))
            return "无法核对原接待人的声望";
        var receipt = new Surrender(player, offer.pirate().getId(), paid ? offer.payment() : 0, "DEPARTING", token, standing);
        var journal = ledger(sector);
        journal.put(id, receipt.wire());
        if (!custody.beginDelivery(id, player)) {
            journal.remove(id);
            return "贵宾持有状态已变化";
        }

        advance(sector, mission, id, custody, transfers);
        if (!journal.containsKey(id)) return "委托已结束，未确认海盗交接";
        if (pending(sector, id)) return "海盗交接已提交，等待原生回执核对";
        return paid ? "贵宾已交给海盗，款项发给原交接人" : "贵宾已交给海盗，研究委托已失败";
    }

    static void prepareDeparture(CampaignFleetAPI fleet) {
        makeNonHostile(fleet);
        if (fleet.getAI() != null) fleet.getAI().setActionTextOverride(null);
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
    }

    static void makeNonHostile(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaVIP", false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, "gaVIP", false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaVIP", true, -1f);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
    }

    private static CampaignFleetAPI originalPirate(GADeliverVIP mission, Surrender receipt) {
        CampaignFleetAPI original = null;
        for (var entry : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (!(entry.entity instanceof CampaignFleetAPI fleet) || !receipt.fleet().equals(fleet.getId())) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || !memory.getBoolean(PIRATE)
                    || !receipt.player().equals(memory.get(CoopAcademyVipAmbush.OWNER))) continue;
            if (original != null && original != fleet) return null;
            original = fleet;
        }
        return original;
    }

    static void advance(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var journal = ledger(sector);
        var receipt = Surrender.from(journal.get(id));
        if (receipt == null || "COMMITTING".equals(receipt.state())) return;
        if ("DEPARTING".equals(receipt.state())) {
            if (!CoopAcademyVipDelivery.carrying(sector, mission)) {
                var terminal = custody.confirmNativeVipFailure(id, mission);
                if (terminal != null && "FAILED".equals(terminal.state())) journal.remove(id);
                return;
            }
            var entry = custody.get(id);
            var pirate = originalPirate(mission, receipt);
            if (entry == null || !entry.deliveryPending() || !receipt.player().equals(entry.executor())
                    || pirate == null || !pirate.isAlive() || pirate.getContainingLocation() == null || pirate.getBattle() != null) return;
            var memory = pirate.getMemoryWithoutUpdate();
            if (!memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) {
                var bridge = CoopBattleBridge.active();
                if (bridge != null && bridge.blocksPostBattleOverlap(pirate)) return;
                memory.set(DEPARTURE, receipt.token());
                prepareDeparture(pirate);
            }
            if (!receipt.token().equals(memory.getString(DEPARTURE)) || !memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) return;
            receipt = receipt.with("NATIVE_FAILURE");
            journal.put(id, receipt.wire());
        }
        if ("NATIVE_FAILURE".equals(receipt.state())) {
            var global = sector.getMemoryWithoutUpdate();
            if (mission.getCurrentStage() == GADeliverVIP.Stage.DELIVER_VIP && !mission.isEnding() && !mission.isEnded()) {
                if (global.get(CoopAcademyVipDelivery.REFERENCE) != mission
                        || !global.getBoolean(FAILED) && !CoopAcademyVipDelivery.carrying(sector, mission)) return;
                global.set(FAILED, true);
                mission.checkStageChangesAndTriggers(null, null);
            }
            var entry = custody.confirmNativeVipFailure(id, mission);
            if (entry == null || !"FAILED".equals(entry.state())) return;
            if (mission.getCurrentStage() != GADeliverVIP.Stage.FAILED || !global.getBoolean(FAILED)
                    || !receipt.player().equals(entry.executor())) {
                journal.remove(id);
                return;
            }
            receipt = receipt.with("COMMITTED");
            journal.put(id, receipt.wire());
        }
        if (!"COMMITTED".equals(receipt.state())) return;
        receipt.standing().forEach(transfers::queue);
        if (receipt.payment() > 0)
            transfers.queue(new CareerTransfers.Effect(id + ".vipPirate", receipt.player(), "CREDITS", "", "", receipt.payment()));
    }

    static boolean pending(SectorAPI sector, String id) {
        var receipt = Surrender.from(ledger(sector).get(id));
        return receipt != null && List.of("DEPARTING", "NATIVE_FAILURE").contains(receipt.state());
    }

    static String note(SectorAPI sector, String id, String player) {
        var receipt = Surrender.from(ledger(sector).get(id));
        return receipt != null && player.equals(receipt.player()) && !"COMMITTED".equals(receipt.state())
                ? "海盗交接待核对" : "";
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** The original Kanta mercenary transfer, with its retaliation installed before losing the passenger. */
final class CoopAcademyVipMercSurrender {
    static final String REPUTATION = "VIP_KANTA_MERC_REPUTATION";
    private static final String REPUTATION_SUFFIX = ".vipMercReputation";
    private static final String CHOICE = "VIP_MERC_SURRENDER:";
    private static final String MERC = "$gaVIP_merc";
    private static final String FAILED = "$gaVIP_failed";

    private enum Phase { SCHEDULE, DEPARTURE, PERSON, FACTION, PENALTIES, DONE, REVIEW }
    private enum ActorPhase { PERSON, FACTION, APPLIED, REVIEW }

    record Offer(CampaignFleetAPI mercenary, PersonAPI kanta, String owner, long version, int payment) {
        String choice(boolean paid) {
            return CHOICE + CareerBoard.hash(json(List.of(mercenary.getId(), kanta.getId(), owner, version, paid ? payment : 0)));
        }
    }

    private record Deal(String owner, String mercenary, int payment, Phase phase, Float before) {
        Deal next(Phase next) { return new Deal(owner, mercenary, payment, next, null); }

        String wire() {
            return json(Map.of("owner", owner, "mercenary", mercenary, "payment", payment,
                    "phase", phase.name(), "before", before == null ? "" : Float.toString(before)));
        }

        static Deal read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            String before = (String) row.get("before");
            return new Deal((String) row.get("owner"), (String) row.get("mercenary"),
                    Math.toIntExact(((Number) row.get("payment")).longValue()), Phase.valueOf((String) row.get("phase")),
                    before.isEmpty() ? null : Float.parseFloat(before));
        }
    }

    private record ActorReceipt(String hash, ActorPhase phase, Float before) {
        ActorReceipt next(ActorPhase next) { return new ActorReceipt(hash, next, null); }
        String wire() {
            return json(Map.of("hash", hash, "phase", phase.name(), "before", before == null ? "" : Float.toString(before)));
        }

        static ActorReceipt read(String raw) {
            var row = CoopJson.parseObject(raw);
            String before = (String) row.get("before");
            return new ActorReceipt((String) row.get("hash"), ActorPhase.valueOf((String) row.get("phase")),
                    before.isEmpty() ? null : Float.parseFloat(before));
        }
    }

    private static Map<String, String> deals(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "vipMercSurrenders"); }

    static boolean isChoice(String choice) { return choice.startsWith(CHOICE); }

    static boolean validReputation(String id, String item, String payload, int quantity) {
        return id.endsWith(REPUTATION_SUFFIX) && "kanta".equals(item) && Factions.PIRATES.equals(payload) && quantity == 1;
    }

    static Offer offer(SectorAPI sector, GADeliverVIP mission, String id, String player,
                       CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (sector.getClock() == null || sector.getScripts() == null || sector.getListenerManager() == null
                || sector.getIntelManager() == null || Global.getFactory() == null
                || !CoopAcademyVipSurrender.carrierCanAct(sector, mission, id, player, actor, custody)
                || deals(sector).containsKey(id)) return null;
        var fleet = mercenary(mission, player, null);
        if (fleet == null || !CoopAcademyVipSurrender.isReadyIntercept(fleet, actor, player, MERC)) return null;
        var kanta = kanta(sector);
        var data = Global.getFactory().createMemory();
        if (kanta == null || data == null) return null;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, data));
        if (data.get("$gaVIP_VIP") != kanta || !"KANTA".equals(data.get("$gaVIP_variation"))
                || !(data.get("$gaVIP_mercFactionId") instanceof String sponsor) || !GADeliverVIP.MERC_FACTIONS.contains(sponsor)) return null;
        int payment = mission.getCreditsReward() / 2;
        if (payment <= 0 || payment > 100_000_000 || !Misc.getWithDGS(payment).equals(data.get("$gaVIP_mercPayment"))) return null;
        return new Offer(fleet, kanta, player, custody.version(), payment);
    }

    private static PersonAPI kanta(SectorAPI sector) {
        if (sector.getImportantPeople() == null) return null;
        var person = sector.getImportantPeople().getPerson("kanta");
        return person != null && "kanta".equals(person.getId()) && person.getFaction() != null
                && Factions.PIRATES.equals(person.getFaction().getId()) ? person : null;
    }

    private static CampaignFleetAPI mercenary(GADeliverVIP mission, String owner, String target) {
        CampaignFleetAPI merc = null;
        for (var marker : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (!(marker.entity instanceof CampaignFleetAPI fleet) || fleet.getFaction() == null
                    || !Factions.INDEPENDENT.equals(fleet.getFaction().getId()) || target != null && !target.equals(fleet.getId())) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || marker.memory != memory || !memory.getBoolean(MERC)
                    || !owner.equals(memory.get(CoopAcademyVipAmbush.OWNER))) continue;
            if (merc != null && merc != fleet) return null;
            merc = fleet;
        }
        return merc;
    }

    static boolean begin(SectorAPI sector, GADeliverVIP mission, String id, String player, String choice,
                         CampaignFleetAPI actor, ResearchCustody custody, CareerTransfers transfers) {
        var quote = offer(sector, mission, id, player, actor, custody.get(id));
        if (quote == null) return false;
        boolean paid = quote.choice(true).equals(choice);
        if (!paid && !quote.choice(false).equals(choice)) return false;
        var entries = deals(sector);
        entries.put(id, new Deal(player, quote.mercenary().getId(), paid ? quote.payment() : 0, Phase.SCHEDULE, null).wire());
        if (!custody.beginDelivery(id, player)) {
            entries.remove(id);
            return false;
        }
        advance(sector, mission, id, custody, transfers);
        return true;
    }

    static String note(SectorAPI sector, String id, String owner) {
        var deal = Deal.read(deals(sector).get(id));
        if (deal == null || !owner.equals(deal.owner())) return "";
        return switch (deal.phase()) {
            case DONE -> "贵宾已交给佣兵，原版后续遭遇已登记";
            case REVIEW -> "佣兵交接或声望回执待核对";
            case PENALTIES -> "贵宾已交接，等待实际执行人的原版声望回执";
            default -> "正在核对佣兵交接与原版后续遭遇";
        };
    }

    static boolean pending(SectorAPI sector, String id) {
        var deal = Deal.read(deals(sector).get(id));
        return deal != null && deal.phase() != Phase.DONE && deal.phase() != Phase.REVIEW;
    }

    static void advance(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var journal = deals(sector);
        var deal = Deal.read(journal.get(id));
        if (deal == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission)) || deal.phase() == Phase.REVIEW) return;
        if (deal.phase() == Phase.SCHEDULE) {
            var entry = custody.get(id);
            var fleet = mercenary(mission, deal.owner(), deal.mercenary());
            if (entry == null || !entry.deliveryPending() || !"HELD".equals(entry.state()) || !deal.owner().equals(entry.holder())
                    || !deal.owner().equals(entry.executor()) || !CoopAcademyVipDelivery.carrying(sector, mission) || fleet == null
                    || !fleet.isAlive()) return;
            if (fleet.getBattle() != null) return;
            if (!NativeKantaRetaliation.ensureScheduled(sector, id, deal.owner(), mission.getGenRandom())) return;
            deal = store(journal, id, deal.next(Phase.DEPARTURE));
        }
        if (deal.phase() == Phase.DEPARTURE) {
            if (mission.getCurrentStage() == GADeliverVIP.Stage.DELIVER_VIP) {
                var fleet = mercenary(mission, deal.owner(), deal.mercenary());
                if (fleet == null || !fleet.isAlive() || fleet.getBattle() != null) return;
                if (!fleet.getMemoryWithoutUpdate().getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN))
                    CoopAcademyVipSurrender.prepareDeparture(fleet);
                sector.getMemoryWithoutUpdate().set(FAILED, true);
                mission.checkStageChangesAndTriggers(null, null);
            }
            var entry = custody.confirmNativeVipFailure(id, mission);
            if (mission.getCurrentStage() != GADeliverVIP.Stage.FAILED || entry == null
                    || !"FAILED".equals(entry.state()) || !deal.owner().equals(entry.holder())) return;
            if (!NativeKantaRetaliation.arm(sector, id, deal.owner())) return;
            deal = store(journal, id, deal.next(Phase.PENALTIES));
        }
        // Older rows could have already written the penalties on the host. Only migrate a
        // PERSON row that has never captured a starting balance.
        if (deal.phase() == Phase.PERSON) {
            deal = store(journal, id, deal.next(deal.before() == null ? Phase.PENALTIES : Phase.REVIEW));
        } else if (deal.phase() == Phase.FACTION) {
            deal = store(journal, id, deal.next(Phase.REVIEW));
        }
        if (deal.phase() == Phase.PENALTIES) {
            var penalty = penalty(id, deal);
            transfers.queue(penalty);
            switch (transfers.status(penalty.id())) {
                case "APPLIED" -> deal = store(journal, id, deal.next(Phase.DONE));
                case "REFUSED", "REVIEW" -> deal = store(journal, id, deal.next(Phase.REVIEW));
                default -> { return; }
            }
        }
        if (deal.phase() == Phase.DONE && deal.payment() > 0) {
            transfers.queue(new CareerTransfers.Effect(id + ".vipMercSurrender", deal.owner(), "CREDITS", "", "", deal.payment()));
        }
    }

    private static CareerTransfers.Effect penalty(String id, Deal deal) {
        return new CareerTransfers.Effect(id + REPUTATION_SUFFIX, deal.owner(), REPUTATION, "kanta", Factions.PIRATES, 1);
    }

    static boolean reviewable(SectorAPI sector, String id, String actor) {
        var row = Deal.read(deals(sector).get(id));
        return row != null && row.phase() == Phase.REVIEW && row.owner().equals(actor);
    }

    static void recheck(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var journal = deals(sector);
        var row = Deal.read(journal.get(id));
        var entry = custody.get(id);
        if (mission.getCurrentStage() != GADeliverVIP.Stage.FAILED || entry == null
                || !"FAILED".equals(entry.state()) || !row.owner().equals(entry.holder())) return;
        var fee = penalty(id, row);
        if ("APPLIED".equals(transfers.status(fee.id())) || transfers.recheck(fee)) {
            store(journal, id, row.next(Phase.PENALTIES));
            advance(sector, mission, id, custody, transfers);
        }
    }

    private static Deal store(Map<String, String> journal, String id, Deal row) {
        journal.put(id, row.wire());
        return row;
    }

    static String applyReputation(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        String id = effect.id();
        var previous = receipts.get(id);
        var row = previous == null ? new ActorReceipt(hash, ActorPhase.PERSON, null) : ActorReceipt.read(previous);
        if (!hash.equals(row.hash())) return "REVIEW";
        if (row.phase() == ActorPhase.APPLIED || row.phase() == ActorPhase.REVIEW) return row.phase().name();
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || !fleet.isAlive() || fleet.getBattle() != null)
            return "WAIT";
        var person = kanta(sector);
        if (person == null || person.getRelToPlayer() == null || sector.getPlayerFaction() == null)
            return "WAIT";
        if (row.before() != null) return write(receipts, id, row.next(ActorPhase.REVIEW)).phase().name();
        if (row.phase() == ActorPhase.PERSON) {
            String state = CoopPersonalReputation.applyPerson(sector, effect.player(), id + ".person", hash,
                    person, -.25f, RepLevel.VENGEFUL);
            if ("WAIT".equals(state)) return state;
            row = write(receipts, id, row.next("APPLIED".equals(state) ? ActorPhase.FACTION : ActorPhase.PERSON));
        }
        if (row.phase() == ActorPhase.FACTION) {
            String state = CoopPersonalReputation.applyFaction(sector, effect.player(), id + ".faction", hash,
                    Factions.PIRATES, -.10f, RepLevel.VENGEFUL);
            if ("WAIT".equals(state)) return state;
            row = write(receipts, id, row.next("APPLIED".equals(state) ? ActorPhase.APPLIED : ActorPhase.FACTION));
        }
        return row.phase() == ActorPhase.APPLIED ? "APPLIED" : "REVIEW";
    }

    private static ActorReceipt write(Map<String, String> journal, String id, ActorReceipt row) {
        journal.put(id, row.wire());
        return row;
    }

    private CoopAcademyVipMercSurrender() {}
}

package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins.Stage;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The original pirate handover and sale, bound to the authentic mission and its spawned fleet. */
final class CoopAcademyRuinsParley {
    static final String FREE = "RUINS_PIRATE_TRANSMIT";
    static final String SELL = "RUINS_PIRATE_SELL";
    static final String BLUFF = "RUINS_PIRATE_BLUFF";
    static final String STORY_FEE = "ACADEMY_RUINS_PIRATE_BLUFF";
    private static final String STOCK_BLUFF = "gaData_bluff";
    private static final String DONE = "$coop_gaData_pirateParley";
    private static final String IGNORE = "$ignorePlayerCommRequests";
    private static final String DATA = "$gaData_gotData";
    private static final String COORDINATES = "$gaData_gaveCoordsToPirates";

    private record Offer(CampaignFleetAPI pirate, boolean data, int price) {}

    private static Map<String, String> journal(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyRuinsParley");
    }

    private static Offer offer(SectorAPI sector, GADataFromRuins mission, String id, String player,
                               CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (!usable(actor) || journal(sector).containsKey(id)) return null;
        var current = source(sector, mission, id, player, custody);
        return current != null && actor != current.pirate && NativeCareerMissions.near(actor, current.pirate) ? current : null;
    }

    private static Offer source(SectorAPI sector, GADataFromRuins mission, String id, String player,
                                ResearchCustody.Entry custody) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(CoopAcademyRuinsMission.REFERENCE) != mission
                || memory.getBoolean(COORDINATES) || mission.isEnded() || mission.isEnding()
                || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || custody == null || CoopAcademyRuinsGroundRaid.pending(sector, id)) return null;
        boolean data = mission.getCurrentStage() == Stage.GET_IN_COMMS_RANGE && memory.getBoolean(DATA);
        if (data) {
            if (!"HELD".equals(custody.state()) || custody.deliveryPending()
                    || !player.equals(custody.holder()) || !player.equals(custody.executor())) return null;
        } else if (mission.getCurrentStage() != Stage.GO_TO_RUINS || memory.getBoolean(DATA)
                || !"BEFORE".equals(custody.state())
                || !player.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id))
                || CoopAcademyRuinsDistraction.pending(sector, id)) return null;
        int price = LegacyRuinsRelay.piratePayment(mission);
        var pirate = CoopAcademyRuinsMission.originalPirate(mission);
        var planet = LegacyRuinsRelay.originalPlanet(mission);
        if (price < 5_000 || price > 15_000 || !usable(pirate)
                || Boolean.TRUE.equals(pirate.isDoNotAdvanceAI()) || Misc.isFleetReturningToDespawn(pirate)
                || pirate.getMemoryWithoutUpdate().getBoolean(IGNORE) || pirate.getMemoryWithoutUpdate().getBoolean(DONE)
                || pirate.getId() == null || sector.getEntityById(pirate.getId()) != pirate
                || planet == null || !planet.isAlive() || sector.getEntityById(planet.getId()) != planet) return null;
        return new Offer(pirate, data, price);
    }

    static List<CareerBoard.Choice> choices(SectorAPI sector, GADataFromRuins mission, String id, String actorId,
                                            CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        var offer = offer(sector, mission, id, actorId, actor, custody);
        if (offer == null) return List.of();
        String subject = offer.data ? "资料副本" : "遗迹坐标并放弃原委托";
        return List.of(new CareerBoard.Choice(FREE, "向海盗发送" + subject),
                new CareerBoard.Choice(SELL, "以 " + offer.price + " 信用点向海盗出售" + subject),
                new CareerBoard.Choice(BLUFF, "虚张声势索取 100 补给和 200 燃料（1 剧情点）"));
    }

    static boolean handles(String choice) { return FREE.equals(choice) || SELL.equals(choice) || BLUFF.equals(choice); }

    static String apply(SectorAPI sector, GADataFromRuins mission, String id, String player,
                        CampaignFleetAPI actor, ResearchCustody.Entry custody, CareerTransfers transfers, String choice) {
        var offer = offer(sector, mission, id, player, actor, custody);
        if (offer == null || !handles(choice)) return "原版海盗会谈或资料归属已变化";
        var entries = journal(sector);
        if (BLUFF.equals(choice)) {
            var row = new Row(player, offer.pirate.getId(), 0, "BLUFF_FEE", "academy-ruins-bluff." + UUID.randomUUID());
            entries.put(id, row.wire());
            transfers.queue(row.fee());
            return "等待本人支付剧情点并核对原版海盗会谈";
        }
        var row = new Row(player, offer.pirate.getId(), SELL.equals(choice) ? offer.price : 0, "APPLYING", "");
        entries.put(id, row.wire());
        closeHail(offer.pirate);
        if (!offer.data) {
            var global = sector.getMemoryWithoutUpdate();
            global.set(COORDINATES, true);
            mission.checkStageChangesAndTriggers(null, null);
            if (mission.getCurrentStage() != Stage.FAILED || !global.getBoolean(COORDINATES)) return "原生任务结束待核对";
        }
        settleFleet(offer.pirate, mission, !offer.data);
        row = row.with("DONE");
        entries.put(id, row.wire());
        if (row.price > 0) transfers.queue(row.effect(id));
        if (row.price > 0) return "原版海盗报价已接受，个人信用点已登记";
        return offer.data ? "已向原版海盗发送资料副本" : "已发送坐标，学院原委托已结束";
    }

    private static void closeHail(CampaignFleetAPI pirate) {
        pirate.getMemoryWithoutUpdate().set(IGNORE, true);
        Misc.makeUnimportant(pirate, "gaData");
    }

    private static void settleFleet(CampaignFleetAPI pirate, GADataFromRuins mission, boolean coordinates) {
        makeNonHostile(pirate);
        if (coordinates) {
            var planet = LegacyRuinsRelay.originalPlanet(mission);
            pirate.clearAssignments();
            pirate.addAssignment(FleetAssignment.GO_TO_LOCATION, planet, 1000f);
            pirate.addAssignment(FleetAssignment.ORBIT_PASSIVE, planet, 2f, "retrieving data from the ruins");
        } else if (pirate.getAI() != null) {
            pirate.getAI().setActionTextOverride(null);
        }
        reconsider(pirate);
        Misc.giveStandardReturnToSourceAssignments(pirate, !coordinates);
        pirate.getMemoryWithoutUpdate().set(DONE, true);
    }

    static void reconcile(SectorAPI sector, GADataFromRuins mission, String id,
                          ResearchCustody.Entry custody, CareerTransfers transfers) {
        var entries = journal(sector);
        String saved = entries.get(id);
        if (saved == null) return;
        var row = Row.read(saved);
        if (row.state.equals("DONE") && row.price > 0) transfers.queue(row.effect(id));
        if (row.state.equals("BLUFF_FEE")) {
            switch (transfers.status(row.fee().id())) {
                case "PENDING" -> { transfers.queue(row.fee()); return; }
                case "REFUSED" -> { entries.remove(id); return; }
                case "APPLIED" -> {
                    var original = source(sector, mission, id, row.player, custody);
                    if (original == null || !row.pirate.equals(original.pirate.getId())) {
                        entries.put(id, row.with("BLUFF_REVIEW").wire());
                        return;
                    }
                    entries.put(id, row.with("BLUFF_APPLYING").wire());
                    closeHail(original.pirate);
                    settleFleet(original.pirate, mission, false);
                    row = row.with("BLUFF_DONE");
                    entries.put(id, row.wire());
                }
                default -> { entries.put(id, row.with("BLUFF_REVIEW").wire()); return; }
            }
        }
        if (row.state.equals("BLUFF_APPLYING")) {
            var fleet = sector.getEntityById(row.pirate);
            if (!(fleet instanceof CampaignFleetAPI pirate) || CoopAcademyRuinsMission.originalPirate(mission) != pirate
                    || !pirate.getMemoryWithoutUpdate().getBoolean(DONE)) {
                entries.put(id, row.with("BLUFF_REVIEW").wire());
                return;
            }
            row = row.with("BLUFF_DONE");
            entries.put(id, row.wire());
        }
        if (row.state.equals("BLUFF_DONE")) {
            transfers.queue(row.reward(Commodities.SUPPLIES, 100));
            transfers.queue(row.reward(Commodities.FUEL, 200));
        }
    }

    static boolean reviewable(SectorAPI sector, String id, String actor) {
        String saved = journal(sector).get(id);
        if (saved == null) return false;
        var row = Row.read(saved);
        return row.player.equals(actor) && ("BLUFF_REVIEW".equals(row.state) || "APPLYING".equals(row.state));
    }

    static void recheck(SectorAPI sector, GADataFromRuins mission, String id, ResearchCustody.Entry custody, CareerTransfers transfers) {
        var entries = journal(sector);
        var row = Row.read(entries.get(id));
        var pirate = CoopAcademyRuinsMission.originalPirate(mission);
        boolean exact = pirate != null && row.pirate.equals(pirate.getId())
                && pirate.getMemoryWithoutUpdate() != null;
        if ("BLUFF_REVIEW".equals(row.state)) {
            if ("APPLIED".equals(transfers.status(row.fee().id())) && exact && pirate.getMemoryWithoutUpdate().getBoolean(DONE))
                entries.put(id, row.with("BLUFF_DONE").wire());
            else if ("APPLIED".equals(transfers.status(row.fee().id())) && source(sector, mission, id, row.player, custody) != null
                    || transfers.recheck(row.fee()))
                entries.put(id, row.with("BLUFF_FEE").wire());
        } else if ("APPLYING".equals(row.state) && exact && pirate.getMemoryWithoutUpdate().getBoolean(DONE)) {
            entries.put(id, row.with("DONE").wire());
        }
        reconcile(sector, mission, id, custody, transfers);
    }

    static boolean pending(SectorAPI sector, String id) {
        String saved = journal(sector).get(id);
        return saved != null && List.of("APPLYING", "BLUFF_FEE", "BLUFF_APPLYING").contains(Row.read(saved).state);
    }

    static boolean validFee(String item, String target, int quantity) {
        return STOCK_BLUFF.equals(item) && target != null && !target.isBlank() && target.length() <= 160 && quantity == -1;
    }

    static String applyFee(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor, Map<String, String> receipts) {
        return CoopZigguratBlackmail.spendStockStoryPoint(effect, hash, actor, receipts,
                fleet -> CoopAcademyProbeEarly.localContact(fleet, effect.payload()), "骗过海盗并索取补给与燃料");
    }

    private static boolean usable(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null;
    }

    private static void makeNonHostile(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaData", false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, "gaData", false, -1f);
        if (Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaData", true, -1f)) reconsider(fleet);
    }

    private static void reconsider(CampaignFleetAPI fleet) {
        if (fleet.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null) ai.getTacticalModule().forceTargetReEval();
    }

    private record Row(String player, String pirate, int price, String state, String token) {
        Row with(String next) { return new Row(player, pirate, price, next, token); }

        CareerTransfers.Effect fee() {
            return new CareerTransfers.Effect(token + ".fee", player, STORY_FEE, STOCK_BLUFF, pirate, -1);
        }

        CareerTransfers.Effect reward(String commodity, int amount) {
            return new CareerTransfers.Effect(token + "." + commodity, player, "COMMODITY", commodity, pirate, amount);
        }

        CareerTransfers.Effect effect(String id) {
            return new CareerTransfers.Effect("academy-ruins-parley." + CareerBoard.hash(id), player, "CREDITS", "", pirate, price);
        }

        String wire() { return json(Map.of("player", player, "pirate", pirate, "price", price, "state", state, "token", token)); }

        static Row read(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Row((String) row.get("player"), (String) row.get("pirate"),
                    ((Number) row.get("price")).intValue(), (String) row.get("state"), (String) row.getOrDefault("token", ""));
        }
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** Personal audience and gift from the original owner of the recovered Hamatsu. */
final class HamatsuKanta {
    static final String DEN = "kantas_den";
    static final String CARD = "hamatsuKanta.";
    static final String KIND = "HAMATSU_KANTA";
    private static final int PRICE = 10_000;
    private static final float AUDIENCE_DAYS = 3f;
    private static final String GAVE = "$gaveHamatsuToKanta";

    private enum Phase { ASK, QUOTED, PAYING, AUDIENCE, MEETING, MET, HOLD, RETURN, GIFT, RELEASE, ACCEPTED, PROTECTING }

    private record Audience(String actor, String tx, Phase phase, long paidAt) {
        Audience step(Phase next) { return new Audience(actor, tx, next, paidAt); }
        String encode() { return json(List.of(actor, tx, phase.name(), paidAt)); }
        static Audience read(String encoded) {
            var fields = (List<?>) CoopJson.parse(encoded);
            return new Audience((String) fields.get(0), (String) fields.get(1),
                    Phase.valueOf((String) fields.get(2)), ((Number) fields.get(3)).longValue());
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final BiPredicate<String, String> docked;
    private final Map<String, String> orders;

    HamatsuKanta(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.transfers = transfers;
        this.docked = docked;
        orders = CareerBoard.table(sector.getPersistentData(), "hamatsuKantaAudiences");
    }

    boolean holdsOriginal(String id) {
        String encoded = orders.get(id);
        if (encoded == null) return false;
        return switch (Audience.read(encoded).phase()) {
            case HOLD, RETURN, GIFT, RELEASE, ACCEPTED, PROTECTING -> true;
            default -> false;
        };
    }

    private static MarketAPI den(SectorAPI sector) {
        var station = sector.getEntityById(DEN);
        var market = station == null ? null : station.getMarket();
        if (market == null || !DEN.equals(market.getId()) || market.getPrimaryEntity() != station || !Factions.PIRATES.equals(market.getFactionId())
                || sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market
                || !market.isInEconomy() || sector.getImportantPeople() == null) return null;
        var kanta = sector.getImportantPeople().getPerson(People.KANTA);
        var cydonia = sector.getImportantPeople().getPerson(People.CYDONIA);
        return kanta != null && cydonia != null && market.getPeopleCopy().contains(kanta)
                && market.getPeopleCopy().contains(cydonia) && Ranks.POST_STATION_COMMANDER.equals(cydonia.getPostId()) ? market : null;
    }

    private boolean atDen(String actor) {
        var fleet = CoopGuestMirrorHandle.current(actor);
        return safeFleet(fleet) && AcademyGateJourney.atPort(sector, docked, actor, fleet, den(sector));
    }

    private static boolean safeFleet(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null;
    }

    private boolean ownsColony(String actor) {
        var economy = sector.getEconomy();
        return economy != null && economy.getMarketsCopy().stream().anyMatch(market -> HamatsuKantaProtection.owns(market, actor));
    }

    private boolean originalAvailable(String actor, GAReturnHamatsu mission) {
        var fleet = CoopGuestMirrorHandle.current(actor);
        return mission != null && mission.getCurrentStage() == GAReturnHamatsu.Stage.RETURN_HAMATSU
                && sector.getMemoryWithoutUpdate().get("$gaRH_ref") == mission
                && !mission.isEnding() && !mission.isEnded()
                && !sector.getMemoryWithoutUpdate().getBoolean("$gaRH_completed")
                && !sector.getMemoryWithoutUpdate().getBoolean("$gaRH_failed")
                && HamatsuReturn.member(sector.getPlayerFleet(), false) == null
                && HamatsuReturn.member(fleet, true) != null;
    }

    private boolean expired(Audience row) {
        return sector.getClock() == null || sector.getClock().getElapsedDaysSince(row.paidAt()) >= AUDIENCE_DAYS;
    }

    CareerBoard.Card card(String id, GAReturnHamatsu mission, String owner, String actor, boolean callistoPending) {
        String encoded = orders.get(id);
        var row = encoded == null ? null : Audience.read(encoded);
        if (!actor.equals(owner) || row != null && !actor.equals(row.actor()) || den(sector) == null) return null;
        Phase phase = row == null ? Phase.ASK : row.phase();
        boolean visiting = atDen(actor);
        if (phase == Phase.ASK || phase == Phase.QUOTED || phase == Phase.AUDIENCE || phase == Phase.MET) {
            if (!visiting || callistoPending || !originalAvailable(actor, mission) || !ownsColony(actor)
                    || HamatsuKantaProtection.granted(sector, actor) || sector.getClock() == null) return null;
        }
        var effect = pendingEffect(row);
        var choice = effect != null && "REVIEW".equals(transfers.status(effect.id()))
                ? new CareerBoard.Choice("RECHECK", "复核本人面谈或原舰回执") : switch (phase) {
            case ASK -> new CareerBoard.Choice("ASK", "向西多尼亚预约坎塔面谈");
            case QUOTED -> new CareerBoard.Choice("PAY", "支付 10,000 信用点面谈费");
            case AUDIENCE -> expired(row) ? null : new CareerBoard.Choice("MEET", "搭乘穿梭机，亲自面见坎塔");
            case MET -> expired(row) || !HamatsuReturn.canSurrender(CoopGuestMirrorHandle.current(actor))
                    ? null : new CareerBoard.Choice("GIVE", "把本人持有的原舰 ISS Hamatsu 赠给坎塔");
            case ACCEPTED -> visiting ? new CareerBoard.Choice("PROTECT", "接受坎塔的保护") : null;
            default -> null;
        };
        String status = switch (phase) {
            case ASK -> "可预约";
            case QUOTED -> "等待本人确认费用";
            case PAYING -> "核对面谈费";
            case AUDIENCE -> "面谈许可有效三天";
            case MEETING -> "核对本人面谈";
            case MET -> "已面见坎塔，可选择赠舰";
            case HOLD, GIFT, RELEASE -> "核对原舰交割";
            case RETURN -> "等待原舰退回本人舰队";
            case ACCEPTED -> "礼物已收下，请本人确认保护";
            case PROTECTING -> "核对本人及本人殖民地的保护";
        };
        return CareerBoard.Card.of(CARD + id, 2, "坎塔面谈 · ISS Hamatsu", status, actor,
                DEN, status, (encoded == null ? "" : encoded) + phase, choice == null ? List.of() : List.of(choice));
    }

    String choose(String id, GAReturnHamatsu mission, String owner, String actor, boolean callistoPending,
                  CareerBoard.Card submitted, String choice) {
        var current = card(id, mission, owner, actor, callistoPending);
        if (current == null || !current.equals(submitted) || current.choices().stream().noneMatch(c -> choice.equals(c.id())))
            return "面谈阶段、靠泊或原舰归属已变化";
        var row = "ASK".equals(choice) ? new Audience(actor, UUID.randomUUID().toString(), Phase.ASK, 0)
                : Audience.read(orders.get(id));
        if ("RECHECK".equals(choice)) {
            var pending = pendingEffect(row);
            return pending != null && transfers.recheck(pending) ? "已提交本人回执复核" : "回执已变化";
        }
        Phase next = switch (choice) {
            case "ASK" -> Phase.QUOTED;
            case "PAY" -> Phase.PAYING;
            case "MEET" -> Phase.MEETING;
            case "GIVE" -> Phase.HOLD;
            case "PROTECT" -> Phase.PROTECTING;
            default -> throw new IllegalArgumentException("Unknown audience choice");
        };
        orders.put(id, row.step(next).encode());
        return switch (next) {
            case QUOTED -> "西多尼亚报出 10,000 信用点的面谈费";
            case PAYING -> "已提交本人付款，到账后保留三天面谈许可";
            case MEETING -> "已提交本人面见坎塔的请求";
            case HOLD -> "等待你的舰队交出原舰";
            case PROTECTING -> "正在核对你与本人殖民地的坎塔保护";
            default -> throw new IllegalStateException("Unexpected audience transition");
        };
    }

    private void advance(String id, GAReturnHamatsu mission, String owner) {
        String encoded = orders.get(id);
        if (encoded == null) return;
        var row = Audience.read(encoded);
        switch (row.phase()) {
            case QUOTED -> { if (!row.actor().equals(owner) || mission == null || mission.isEnding()) orders.remove(id); }
            case PAYING -> pay(id, row);
            case AUDIENCE, MET -> { if (expired(row) || mission == null || mission.isEnding()) orders.remove(id); }
            case MEETING -> meet(id, row);
            case HOLD -> hold(id, row, mission, owner);
            case RETURN -> {
                if ("APPLIED".equals(send(escrow(row, "return")))) {
                    if (expired(row)) orders.remove(id);
                    else orders.put(id, new Audience(row.actor(), UUID.randomUUID().toString(), Phase.MET, row.paidAt()).encode());
                }
            }
            case GIFT -> commitGift(id, row, mission);
            case RELEASE -> {
                if ("APPLIED".equals(send(escrow(row, "commit")))) orders.put(id, row.step(Phase.ACCEPTED).encode());
            }
            case PROTECTING -> {
                if ("APPLIED".equals(send(effect(row, "protection")))) {
                    HamatsuKantaProtection.grant(sector, row.actor(), row.tx());
                    orders.remove(id);
                }
            }
            default -> { }
        }
    }

    void advance(Map<String, IntelInfoPlugin> missions, Map<String, String> owners) {
        for (String id : List.copyOf(orders.keySet()))
            advance(id, missions.get(id) instanceof GAReturnHamatsu mission ? mission : null, owners.get(id));
    }

    private void meet(String id, Audience row) {
        var meeting = effect(row, "meet");
        if (!transfers.isQueued(meeting.id()) && (expired(row) || !atDen(row.actor()))) {
            orders.put(id, row.step(Phase.AUDIENCE).encode());
            return;
        }
        String result = send(meeting);
        if ("APPLIED".equals(result)) orders.put(id, row.step(Phase.MET).encode());
        else if ("REFUSED".equals(result))
            orders.put(id, new Audience(row.actor(), UUID.randomUUID().toString(), Phase.AUDIENCE, row.paidAt()).encode());
    }

    private void pay(String id, Audience row) {
        var payment = effect(row, "fee");
        if (!transfers.isQueued(payment.id()) && (!atDen(row.actor()) || !ownsColony(row.actor()))) {
            orders.put(id, row.step(Phase.QUOTED).encode());
            return;
        }
        String result = send(payment);
        if ("APPLIED".equals(result) && sector.getClock() != null) {
            orders.put(id, new Audience(row.actor(), row.tx(), Phase.AUDIENCE, sector.getClock().getTimestamp()).encode());
        } else if ("REFUSED".equals(result)) {
            orders.put(id, new Audience(row.actor(), UUID.randomUUID().toString(), Phase.QUOTED, 0).encode());
        }
    }

    private void hold(String id, Audience row, GAReturnHamatsu mission, String owner) {
        var hold = escrow(row, "hold");
        boolean present = row.actor().equals(owner) && !expired(row) && atDen(row.actor());
        if (!transfers.isQueued(hold.id()) && (!present || !originalAvailable(row.actor(), mission))) {
            orders.put(id, row.step(Phase.MET).encode());
            return;
        }
        String result = send(hold);
        if ("REFUSED".equals(result)) {
            orders.put(id, new Audience(row.actor(), UUID.randomUUID().toString(), Phase.MET, row.paidAt()).encode());
        } else if ("APPLIED".equals(result)) {
            boolean deliver = present && mission != null && mission.getCurrentStage() == GAReturnHamatsu.Stage.RETURN_HAMATSU
                    && sector.getMemoryWithoutUpdate().get("$gaRH_ref") == mission && HamatsuReturn.member(sector.getPlayerFleet(), false) == null;
            orders.put(id, row.step(deliver ? Phase.GIFT : Phase.RETURN).encode());
        }
    }

    private void commitGift(String id, Audience row, GAReturnHamatsu mission) {
        if (!"APPLIED".equals(send(effect(row, "gift")))) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (mission != null && mission.getCurrentStage() == GAReturnHamatsu.Stage.RETURN_HAMATSU
                && memory.get("$gaRH_ref") == mission) {
            // End the now-impossible return without calling the stock refusal/mercenary branch.
            memory.set("$gaRH_failed", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission != null && mission.getCurrentStage() == GAReturnHamatsu.Stage.FAILED)
            orders.put(id, row.step(Phase.RELEASE).encode());
    }

    private String send(CareerTransfers.Effect effect) {
        transfers.queue(effect);
        return transfers.status(effect.id());
    }

    private static CareerTransfers.Effect escrow(Audience row, String operation) {
        return HamatsuReturn.effect(row.actor(), row.tx(), DEN, operation);
    }

    private static CareerTransfers.Effect effect(Audience row, String operation) {
        return new CareerTransfers.Effect("kanta." + row.tx() + "." + operation, row.actor(), KIND, DEN, operation, 1);
    }

    private static CareerTransfers.Effect pendingEffect(Audience row) {
        if (row == null) return null;
        return switch (row.phase()) {
            case PAYING -> effect(row, "fee");
            case MEETING -> effect(row, "meet");
            case HOLD -> escrow(row, "hold");
            case RETURN -> escrow(row, "return");
            case GIFT -> effect(row, "gift");
            case RELEASE -> escrow(row, "commit");
            case PROTECTING -> effect(row, "protection");
            default -> null;
        };
    }

    static boolean valid(String id, String item, String operation, int quantity) {
        if (quantity != 1 || !DEN.equals(item) || !List.of("fee", "meet", "gift", "protection").contains(operation)) return false;
        return id.matches("kanta\\.[a-f0-9-]{36}\\." + operation);
    }

    static String apply(CareerTransfers transfers, CareerTransfers.Effect effect, String hash,
                        CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || sector.getCharacterData() == null) return "WAIT";
        var player = sector.getCharacterData().getMemoryWithoutUpdate();
        if (player == null || sector.getMemoryWithoutUpdate() == null) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) {
            var receipt = CoopJson.parseObject(previous);
            if (!hash.equals(receipt.get("hash"))) return "REVIEW";
            if ("APPLIED".equals(receipt.get("state"))) return "APPLIED";
        }
        if ("fee".equals(effect.payload())) {
            String debit = effect.id() + ".credits";
            if (!transfers.hasLocalReceipt(debit)) {
                var market = den(sector);
                if (!safeFleet(fleet) || market == null || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())
                        || player.getBoolean(KantaCMD.KANTA_PROTECTION) || player.getBoolean(KantaCMD.EVER_HAD_KANTA_PROTECTION)) return "REFUSED";
            }
            return transfers.apply(effect.player(), new CareerTransfers.Effect(debit, effect.player(), "CREDITS", "", "", -PRICE), fleet);
        }
        String tx = effect.id().split("\\.")[1];
        if ("meet".equals(effect.payload())) {
            var market = den(sector);
            if (!safeFleet(fleet) || market == null || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())) return "REFUSED";
            player.set("$metKanta", true);
            sector.getMemoryWithoutUpdate().set("$didKantasDenIntro", true);
        } else if ("gift".equals(effect.payload())) {
            if (!HamatsuReturn.hasEscrow(sector, effect.player(), tx)) return "REVIEW";
            var contact = sector.getImportantPeople() == null ? null : sector.getImportantPeople().getPerson(People.IBRAHIM);
            if (contact == null || sector.getIntelManager() == null) return "WAIT";
            var result = CoopPersonalReputation.applyPerson(sector, effect.player(), effect.id(), hash, contact, -2f, null);
            if (!"APPLIED".equals(result)) return result;
            var intel = ContactIntel.getContactIntel(contact);
            if (intel != null && intel.getState() != ContactIntel.ContactState.LOST_CONTACT) intel.loseContact(null);
            sector.getMemoryWithoutUpdate().set(GAVE, true);
        } else {
            var gift = receipts.get("kanta." + tx + ".gift");
            if (gift == null || !"APPLIED".equals(CoopJson.parseObject(gift).get("state"))) return "REVIEW";
            player.set(KantaCMD.KANTA_PROTECTION, true);
            player.set(KantaCMD.EVER_HAD_KANTA_PROTECTION, true);
        }
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}

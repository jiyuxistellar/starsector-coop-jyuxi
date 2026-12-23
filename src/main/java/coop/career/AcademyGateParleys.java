package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Resolves the original blockading fleets with the acting player's commission or payment. */
final class AcademyGateParleys {
    static final String CARD = AcademyGateSurvey.CARD + "parley.";
    static final String SEND = "gaATG_hegFleetScanTransmit3";
    static final String COMMISSION = "ACADEMY_GATE_COMMISSION";
    private static final String SEND_FLAG = "$GAATGhegSendScan";
    private static final VarHandle PIRATE_PRICE = AcademyGateSurvey.field("pirateScanCost", int.class);

    enum Decision {
        HEG_COMMISSION("gaATG_hegFleetCom6", "出示本人霸主委任状，代为扫描"),
        HEG_STORY("gaATG_hegFleetStory6", "说服霸主扫描队 · 1 故事点"),
        PIRATE_CREDITS("gaATG_pirateScanPay", "支付海盗原报价"),
        PIRATE_STORY("gaATG_pirateScanReason6", "说服海盗放行 · 1 故事点");

        final String id;
        final String label;

        Decision(String id, String label) {
            this.id = id;
            this.label = label;
        }

        static Decision forChoice(String id) {
            for (var decision : values()) if (decision.id.equals(id)) return decision;
            return null;
        }
    }

    enum Patrol {
        HEG(Factions.HEGEMONY, "$GAATGhegemonyScanFleet", "$gaATG_hegScanFleet", "encounterGateHegemony", "encounterHegemonyFleet", "clearedHegemonyGate"),
        PIRATE(Factions.PIRATES, "$GAATGpirateScanGate", "$gaATG_pirateScanFleet", "encounterGatePirate", "encounterPirateFleet", "clearedPirateGate"),
        TT(Factions.TRITACHYON, "$GAATGttScanGate", "$gaATG_ttScanFleet", "encounterGateTT", "encounterTTFleet", "clearedTTGate");

        final String faction;
        final String gateFlag;
        final String fleetFlag;
        final String clear;
        final VarHandle gate;
        final VarHandle fleet;

        Patrol(String faction, String gateFlag, String fleetFlag, String gateField, String fleetField, String clear) {
            this.faction = faction;
            this.gateFlag = gateFlag;
            this.fleetFlag = fleetFlag;
            this.clear = clear;
            gate = AcademyGateSurvey.field(gateField, SectorEntityToken.class);
            fleet = AcademyGateSurvey.field(fleetField, CampaignFleetAPI.class);
        }

        CampaignFleetAPI fleetAt(GAAtTheGates mission, SectorEntityToken site) {
            if (mission == null || site == null || gate == null || fleet == null || gate.get(mission) != site) return null;
            var nativeFleet = (CampaignFleetAPI) fleet.get(mission);
            return nativeFleet != null && nativeFleet.getFaction() != null && faction.equals(nativeFleet.getFaction().getId())
                    && nativeFleet.getId() != null && nativeFleet.getMemoryWithoutUpdate() != null ? nativeFleet : null;
        }
    }

    private record Offer(Patrol patrol, CampaignFleetAPI fleet, int price, String standing) { }
    private enum Phase { PAYMENT, RETREAT, REFUND }

    private record Order(String id, String actor, String gate, String fleet, Patrol patrol, Decision decision,
                         int price, String standing, Phase phase) {
        static Order read(String raw) {
            var row = (List<?>) CoopJson.parse(raw);
            return new Order((String) row.get(0), (String) row.get(1), (String) row.get(2), (String) row.get(3),
                    Patrol.valueOf((String) row.get(4)), Decision.valueOf((String) row.get(5)),
                    ((Number) row.get(6)).intValue(), (String) row.get(7), Phase.valueOf((String) row.get(8)));
        }

        String wire() { return json(List.of(id, actor, gate, fleet, patrol.name(), decision.name(), price, standing, phase.name())); }
        Order at(Phase next) { return new Order(id, actor, gate, fleet, patrol, decision, price, standing, next); }

        CareerTransfers.Effect payment() {
            return switch (decision) {
                case HEG_COMMISSION -> new CareerTransfers.Effect(id + ".surveyCommission", actor, COMMISSION, "", "", 1);
                case PIRATE_CREDITS -> new CareerTransfers.Effect(id + ".surveyBribe", actor, "CREDITS", "", "", -price);
                case HEG_STORY, PIRATE_STORY -> new CareerTransfers.Effect(id + ".surveyStory", actor, "STORY", "", "星门放行交涉", -1);
            };
        }

        CareerTransfers.Effect refund() {
            return new CareerTransfers.Effect(id + ".surveyRefund", actor, decision == Decision.PIRATE_CREDITS ? "CREDITS" : "STORY", "", "",
                    decision == Decision.PIRATE_CREDITS ? price : 1);
        }
    }

    private record Transmission(String actor, String fleet) {
        static Transmission read(String raw) {
            var row = (List<?>) CoopJson.parse(raw);
            return new Transmission((String) row.get(0), (String) row.get(1));
        }
        String wire() { return json(List.of(actor, fleet)); }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> orders;
    private final Map<String, String> transmissions;

    AcademyGateParleys(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        var save = sector.getPersistentData();
        orders = CareerBoard.table(save, "academyGateParleys");
        transmissions = CareerBoard.table(save, "academyGateTransmission");
    }

    private static Offer offer(GAAtTheGates mission, SectorEntityToken gate) {
        if (gate == null || gate.getMemoryWithoutUpdate() == null || GateEntityPlugin.isScanned(gate)) return null;
        for (var patrol : List.of(Patrol.HEG, Patrol.PIRATE)) {
            if (!gate.getMemoryWithoutUpdate().getBoolean(patrol.gateFlag)) continue;
            var fleet = patrol.fleetAt(mission, gate);
            if (!AcademyGateSurvey.safeFleet(fleet) || fleet.getContainingLocation() != gate.getContainingLocation()
                    || !fleet.getMemoryWithoutUpdate().getBoolean(patrol.fleetFlag) || AcademyGateBlockadeCombat.challenged(fleet)
                    || fleet.getCommander() == null) continue;
            int price = patrol == Patrol.PIRATE && PIRATE_PRICE != null ? (int) PIRATE_PRICE.get(mission) : 0;
            String standing = PersonalStoryStanding.payload(fleet.getCommander(), patrol.faction,
                    patrol == Patrol.HEG ? .10f : .05f, RepLevel.COOPERATIVE);
            if (standing != null && price >= 0 && price <= 1_000_000) return new Offer(patrol, fleet, price, standing);
        }
        return null;
    }

    CareerBoard.Card card(String actor, CampaignFleetAPI pilot, GAAtTheGates mission, SectorEntityToken gate) {
        var offer = offer(mission, gate);
        if (offer == null || !NativeCareerMissions.near(pilot, offer.fleet())) return null;
        var choices = new ArrayList<CareerBoard.Choice>();
        String pending = orders.get(gate.getId());
        if (pending == null) {
            if (offer.patrol() == Patrol.HEG) {
                choices.add(choice(Decision.HEG_COMMISSION));
                choices.add(choice(Decision.HEG_STORY));
            } else {
                if (offer.price() > 0) choices.add(new CareerBoard.Choice(Decision.PIRATE_CREDITS.id,
                        Decision.PIRATE_CREDITS.label + " · " + offer.price() + " 信用点"));
                choices.add(choice(Decision.PIRATE_STORY));
            }
        } else {
            var order = Order.read(pending);
            if (actor.equals(order.actor()) && "REVIEW".equals(transfers.status(order.payment().id())))
                choices.add(new CareerBoard.Choice("RECHECK", "复核本人的交涉凭据"));
        }
        var title = offer.patrol() == Patrol.HEG ? "霸主星门扫描队" : "海盗星门封锁";
        return CareerBoard.Card.of(CARD + gate.getId(), 1, title, "与原舰队交涉，让出扫描位置", actor,
                offer.fleet().getId(), pending == null ? "可以交涉" : "正在核对交涉",
                pending == null ? json(List.of(offer.price(), offer.standing())) : pending, choices);
    }

    private static CareerBoard.Choice choice(Decision decision) { return new CareerBoard.Choice(decision.id, decision.label); }

    CareerBoard.Card transmissionCard(String actor, CampaignFleetAPI pilot, SectorEntityToken gate) {
        String encoded = transmissions.get(gate.getId());
        if (encoded == null || !GateEntityPlugin.isScanned(gate) || !gate.getMemoryWithoutUpdate().getBoolean(SEND_FLAG)
                || !Transmission.read(encoded).actor().equals(actor) || !NativeCareerMissions.near(pilot, gate)) return null;
        return CareerBoard.Card.of(CARD + gate.getId(), 1, "给霸主发回扫描结果", "星门扫描数据已就绪。", actor,
                gate.getId(), "等待发回", encoded, List.of(new CareerBoard.Choice(SEND, "回传星门扫描数据")));
    }

    String choose(String actor, CampaignFleetAPI pilot, GAAtTheGates mission, CareerBoard.Card card, String action) {
        String gateId = card.id().substring(CARD.length());
        var gate = sector.getEntityById(gateId);
        if (SEND.equals(action)) return send(mission, gate);
        var offer = offer(mission, gate);
        if (offer == null || !NativeCareerMissions.near(pilot, offer.fleet()) || !offer.fleet().getId().equals(card.target()))
            return "原星门、舰队或交涉条件已变化";
        if ("RECHECK".equals(action)) return transfers.recheck(Order.read(orders.get(gateId)).payment())
                ? "已提交本人凭据复核" : "本人回执已更新";
        var decision = Decision.forChoice(action);
        if (decision == null) return "原交涉选项已变化";
        var order = new Order(UUID.randomUUID().toString(), actor, gateId, offer.fleet().getId(), offer.patrol(), decision,
                offer.price(), offer.standing(), Phase.PAYMENT);
        orders.put(gateId, order.wire());
        transfers.queue(order.payment());
        return "已登记本人交涉，等待凭据";
    }

    private String send(GAAtTheGates mission, SectorEntityToken gate) {
        var promise = Transmission.read(transmissions.get(gate.getId()));
        var fleet = Patrol.HEG.fleetAt(mission, gate);
        if (fleet == null || !promise.fleet().equals(fleet.getId()) || !NativeIndependentStory.call(mission, "sentHegemonyScan"))
            return "等待原霸主舰队接收扫描结果";
        gate.getMemoryWithoutUpdate().unset(SEND_FLAG);
        transmissions.remove(gate.getId());
        return "已把这一扇星门的扫描结果发给原霸主舰队";
    }

    void advance(GAAtTheGates mission, boolean scanning) {
        for (String raw : List.copyOf(orders.values())) {
            var row = Order.read(raw);
            switch (row.phase()) {
                case PAYMENT -> receive(row, scanning ? mission : null);
                case RETREAT -> settle(row, mission);
                case REFUND -> {
                    if ("APPLIED".equals(transfers.status(row.refund().id()))) orders.remove(row.gate());
                    else transfers.queue(row.refund());
                }
            }
        }
    }

    private void receive(Order row, GAAtTheGates mission) {
        String status = transfers.status(row.payment().id());
        if ("PENDING".equals(status)) transfers.queue(row.payment());
        if ("REFUSED".equals(status)) orders.remove(row.gate());
        if (!"APPLIED".equals(status)) return;
        var offer = offer(mission, sector.getEntityById(row.gate()));
        if (offer == null || offer.patrol() != row.patrol() || !row.fleet().equals(offer.fleet().getId())
                || row.price() != offer.price() || !row.standing().equals(offer.standing())) {
            if (row.decision() == Decision.HEG_COMMISSION) orders.remove(row.gate());
            else {
                orders.put(row.gate(), row.at(Phase.REFUND).wire());
                transfers.queue(row.refund());
            }
            return;
        }
        var authorized = row.at(Phase.RETREAT);
        orders.put(row.gate(), authorized.wire());
        settle(authorized, mission);
    }

    private void settle(Order row, GAAtTheGates mission) {
        var gate = sector.getEntityById(row.gate());
        var fleet = row.patrol().fleetAt(mission, gate);
        if (fleet == null || !row.fleet().equals(fleet.getId())) return;
        var memory = fleet.getMemoryWithoutUpdate();
        if (row.patrol() == Patrol.HEG) {
            if (!NativeIndependentStory.call(mission, "clearedHegemonyGateSendScans")) return;
            transmissions.put(row.gate(), new Transmission(row.actor(), row.fleet()).wire());
        } else {
            if (!NativeIndependentStory.call(mission, "clearedPirateGate")) return;
            if (row.decision() == Decision.PIRATE_CREDITS) memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
            else {
                Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaATG", false, -1f);
                Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, "gaATG", false, -1f);
                Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaATG", true, -1f);
            }
        }
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
        transfers.queue(new CareerTransfers.Effect(row.id() + ".storyrep.0", row.actor(), PersonalStoryStanding.KIND, "", row.standing(), 1));
        orders.remove(row.gate());
    }

    static boolean validCommission(String id, String item, String payload, int count) {
        return id.matches("[a-f0-9-]{36}\\.surveyCommission") && item.isEmpty() && payload.isEmpty() && count == 1;
    }

    static String confirmCommission(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || sector.getCharacterData() == null
                || sector.getCharacterData().getMemoryWithoutUpdate() == null) return "WAIT";
        String saved = receipts.get(effect.id());
        if (saved != null) return hash.equals(CoopJson.parseObject(saved).get("hash")) ? "APPLIED" : "REVIEW";
        if (!Factions.HEGEMONY.equals(Misc.getCommissionFactionId())) return "REFUSED";
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}

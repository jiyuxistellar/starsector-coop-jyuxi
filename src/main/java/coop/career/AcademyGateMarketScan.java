package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Handles the price, scan and departure for the original Tri-Tachyon survey fleet. */
final class AcademyGateMarketScan {
    static final String CARD = AcademyGateSurvey.CARD + "tritach.";
    static final String BUY = "gaATG_ttScanFleet2accept";
    private static final String GATE_FLAG = "$GAATGttScanGate";
    private static final String FLEET_FLAG = "$gaATG_ttScanFleet";
    private static final VarHandle PRICE = AcademyGateSurvey.field("ttScanCost", int.class);

    private enum Phase { PAYMENT, SCAN, REFUND }

    private record Quote(CampaignFleetAPI fleet, int price, String standing) { }

    private record Purchase(String id, String buyer, String gate, String fleet, int price, String standing, Phase phase) {
        static Purchase read(String raw) {
            var row = (List<?>) CoopJson.parse(raw);
            return new Purchase((String) row.get(0), (String) row.get(1), (String) row.get(2), (String) row.get(3),
                    ((Number) row.get(4)).intValue(), (String) row.get(5), Phase.valueOf((String) row.get(6)));
        }

        String save() { return json(List.of(id, buyer, gate, fleet, price, standing, phase.name())); }
        Purchase at(Phase next) { return new Purchase(id, buyer, gate, fleet, price, standing, next); }

        CareerTransfers.Effect payment() {
            return new CareerTransfers.Effect(id + ".gateSurveyPrice", buyer, "CREDITS", "", "", -price);
        }

        CareerTransfers.Effect refund() {
            return new CareerTransfers.Effect(id + ".gateSurveyRefund", buyer, "CREDITS", "", "", price);
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> orders;

    AcademyGateMarketScan(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        orders = CareerBoard.table(sector.getPersistentData(), "academyNativeScanPurchases");
    }

    private static CampaignFleetAPI fleet(GAAtTheGates mission, SectorEntityToken gate) {
        var fleet = AcademyGateParleys.Patrol.TT.fleetAt(mission, gate);
        return fleet != null && fleet.getContainingLocation() == gate.getContainingLocation() ? fleet : null;
    }

    private static Quote quote(GAAtTheGates mission, SectorEntityToken gate) {
        if (PRICE == null || gate == null || gate.getMemoryWithoutUpdate() == null || GateEntityPlugin.isScanned(gate)
                || !gate.getMemoryWithoutUpdate().getBoolean(GATE_FLAG)) return null;
        var fleet = fleet(mission, gate);
        if (!AcademyGateSurvey.safeFleet(fleet) || !fleet.getMemoryWithoutUpdate().getBoolean(FLEET_FLAG)
                || AcademyGateBlockadeCombat.challenged(fleet) || fleet.getCommander() == null) return null;
        int price = (int) PRICE.get(mission);
        String standing = PersonalStoryStanding.payload(fleet.getCommander(), Factions.TRITACHYON, .1f, RepLevel.COOPERATIVE);
        return price > 0 && price <= 1_000_000 && standing != null ? new Quote(fleet, price, standing) : null;
    }

    CareerBoard.Card card(String actor, CampaignFleetAPI visitor, GAAtTheGates mission, SectorEntityToken gate) {
        var offer = quote(mission, gate);
        if (offer == null || !NativeCareerMissions.near(visitor, offer.fleet())) return null;
        String raw = orders.get(gate.getId());
        String price = offer.price() + " 信用点";
        var phase = raw == null ? "等待购买" : "已保留调查结果";
        List<CareerBoard.Choice> choices = List.of();
        if (raw == null) choices = List.of(new CareerBoard.Choice(BUY, "购买扫描数据 · " + price));
        else {
            var order = Purchase.read(raw);
            if (actor.equals(order.buyer()) && "REVIEW".equals(transfers.status(order.payment().id())))
                choices = List.of(new CareerBoard.Choice("RECHECK", "复核本人付款"));
        }
        return CareerBoard.Card.of(CARD + gate.getId(), 1, "速子科技星门数据", price, actor, offer.fleet().getId(), phase,
                raw == null ? offer.standing() : raw, choices);
    }

    String choose(String actor, CampaignFleetAPI visitor, GAAtTheGates mission, CareerBoard.Card card, String action) {
        String gateId = card.id().substring(CARD.length());
        var gate = sector.getEntityById(gateId);
        var offer = quote(mission, gate);
        if (offer == null || !NativeCareerMissions.near(visitor, offer.fleet()) || !offer.fleet().getId().equals(card.target()))
            return "原调查舰队或报价已变化";
        if ("RECHECK".equals(action)) {
            var order = Purchase.read(orders.get(gateId));
            return transfers.recheck(order.payment()) ? "已提交本人付款复核" : "本人付款已经更新";
        }
        var order = new Purchase(UUID.randomUUID().toString(), actor, gateId, offer.fleet().getId(),
                offer.price(), offer.standing(), Phase.PAYMENT);
        orders.put(gateId, order.save());
        transfers.queue(order.payment());
        return "已保留原调查结果，正在核对本人货款";
    }

    void advance(GAAtTheGates mission, boolean scanning) {
        for (String raw : List.copyOf(orders.values())) {
            var row = Purchase.read(raw);
            switch (row.phase()) {
                case PAYMENT -> receive(row, scanning ? mission : null);
                case SCAN -> settle(row, mission);
                case REFUND -> {
                    if ("APPLIED".equals(transfers.status(row.refund().id()))) orders.remove(row.gate());
                    else transfers.queue(row.refund());
                }
            }
        }
    }

    private void receive(Purchase row, GAAtTheGates mission) {
        String status = transfers.status(row.payment().id());
        if ("PENDING".equals(status)) transfers.queue(row.payment());
        if ("REFUSED".equals(status)) orders.remove(row.gate());
        if (!"APPLIED".equals(status)) return;
        var gate = sector.getEntityById(row.gate());
        var offer = quote(mission, gate);
        if (offer == null || !row.fleet().equals(offer.fleet().getId()) || row.price() != offer.price()
                || !row.standing().equals(offer.standing())) {
            orders.put(row.gate(), row.at(Phase.REFUND).save());
            transfers.queue(row.refund());
            return;
        }
        var accepted = row.at(Phase.SCAN);
        orders.put(row.gate(), accepted.save());
        settle(accepted, mission);
    }

    private void settle(Purchase row, GAAtTheGates mission) {
        var gate = sector.getEntityById(row.gate());
        var fleet = fleet(mission, gate);
        if (fleet == null || !row.fleet().equals(fleet.getId())) return;
        if (!GateEntityPlugin.isScanned(gate)) {
            if (!NativeIndependentStory.call(mission, "clearedTTGate")) return;
            gate.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
            GateEntityPlugin.addGateScanned();
        }
        GateCMD.notifyScanned(gate);
        fleet.getMemoryWithoutUpdate().unset(FLEET_FLAG);
        fleet.getMemoryWithoutUpdate().set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
        transfers.queue(new CareerTransfers.Effect(row.id() + ".storyrep.0", row.buyer(), PersonalStoryStanding.KIND, "", row.standing(), 1));
        orders.remove(row.gate());
        AcademyGateSurvey.afterSharedScan(sector, gate);
    }
}

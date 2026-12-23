package coop.career;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel.MissionResult;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel.MissionState;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BaseGetCommodityBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.util.CoopLog;

/** An accepted stock freight contract with a physically funded, sealed cargo manifest. */
public final class NativeLegacyFreight {
    private static final String OFFER = "FREIGHT_OFFER_HANDOFF";
    private static final String TAKE = "FREIGHT_TAKE_HANDOFF";
    private static final String RETURN = "FREIGHT_RETURN_HANDOFF";
    private static final String DELIVER = "FREIGHT_DELIVER_HANDOFF";
    private static final String RECLAIM = "FREIGHT_RECLAIM_OFFLINE";
    private static final String RECEIPT = "coop.freight.delivery/";
    private static final int MAX = 100_000_000;
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Predicate<String> connected;
    private final LongSupplier now;
    private final LongSupplier grace;
    private final Map<String, String> rows;

    private enum Phase { LOCAL, FUNDING, OFFERED, HELD, COMMITTING, COMPLETE, REFUNDING, REVIEW }

    private record Quote(String origin, String destination, String issuer, String commodity, int quantity,
                         int reward, int deposit, String deadline) { }

    private record Assignment(Quote quote, String payer, String holder, Phase phase, String version, String operation,
                              long absentSince) {
        Assignment with(String holder, Phase phase) {
            return new Assignment(quote, payer, holder, phase, UUID.randomUUID().toString(), operation, 0);
        }

        String encode() {
            return CoopNexCommandLedger.json(Map.ofEntries(Map.entry("origin", quote.origin()),
                    Map.entry("destination", quote.destination()), Map.entry("issuer", quote.issuer()),
                    Map.entry("commodity", quote.commodity()), Map.entry("quantity", quote.quantity()),
                    Map.entry("reward", quote.reward()), Map.entry("deposit", quote.deposit()),
                    Map.entry("deadline", quote.deadline()), Map.entry("payer", payer), Map.entry("holder", holder),
                    Map.entry("phase", phase.name()), Map.entry("version", version), Map.entry("operation", operation),
                    Map.entry("absentSince", absentSince)));
        }

        static Assignment read(String json) {
            var r = CoopJson.parseObject(json);
            var quote = new Quote((String) r.get("origin"), (String) r.get("destination"), (String) r.get("issuer"),
                    (String) r.get("commodity"), ((Number) r.get("quantity")).intValue(), ((Number) r.get("reward")).intValue(),
                    ((Number) r.get("deposit")).intValue(), (String) r.get("deadline"));
            return new Assignment(quote, (String) r.get("payer"), (String) r.get("holder"),
                    Phase.valueOf((String) r.get("phase")), (String) r.get("version"), (String) r.get("operation"),
                    ((Number) r.get("absentSince")).longValue());
        }

        CareerTransfers.Effect funding() {
            return new CareerTransfers.Effect(operation + ".fund", payer, NativeProcurementHandoff.DEBIT,
                    quote.commodity(), quote.origin(), -quote.quantity());
        }

        CareerTransfers.Effect refund() {
            return new CareerTransfers.Effect(operation + ".goods", payer, "COMMODITY", quote.commodity(), "", quote.quantity());
        }

        CareerTransfers.Effect reward() {
            return new CareerTransfers.Effect(operation + ".reward", holder, "CREDITS", "", "", quote.reward());
        }

        CareerTransfers.Effect deposit() {
            return new CareerTransfers.Effect(operation + ".deposit", payer, "CREDITS", "", "", quote.deposit());
        }
    }

    NativeLegacyFreight(SectorAPI sector, String host, CareerTransfers transfers, Predicate<String> connected,
                        LongSupplier now, LongSupplier grace) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.connected = connected;
        this.now = now;
        this.grace = grace;
        rows = rows(sector);
    }

    private static Map<String, String> rows(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "nativeLegacyFreight");
    }

    private static Assignment get(Map<String, String> rows, String id) {
        var raw = id == null ? null : rows.get(id);
        return raw == null ? null : Assignment.read(raw);
    }

    private void store(String id, Assignment assignment) { rows.put(id, assignment.encode()); }

    static boolean exact(Object intel) { return intel != null && intel.getClass() == DeliveryMissionIntel.class; }

    private static Quote quote(DeliveryMissionIntel mission) {
        var event = mission.getEvent();
        if (event == null || event.getClass() != DeliveryBarEvent.class || event.getDestination() == null
                || event.getMarket() == null || event.getPerson() == null || event.getPerson().getId() == null
                || event.getPerson().getId().isBlank() || event.getDestination().getId() == null
                || event.getDestination().getId().isBlank() || event.getReward() < 1 || event.getEscrow() < 0
                || (long) event.getReward() + event.getEscrow() > MAX) return null;
        var duration = mission.getDuration();
        String commodity = StockFreight.commodity(event);
        if (duration == null || !Float.isFinite(duration) || duration <= 0 || duration != event.getDuration()
                || !NativeProcurementHandoff.validDebit(commodity, event.getMarket().getId(), -event.getQuantity()))
            return null;
        return new Quote(event.getMarket().getId(), event.getDestination().getId(), event.getPerson().getId(),
                commodity, event.getQuantity(), event.getReward(), event.getEscrow(), Float.toHexString(duration));
    }

    private boolean live(DeliveryMissionIntel mission, Quote quote) {
        if (quote == null || sector.getIntelManager() == null || !sector.getIntelManager().hasIntel(mission)
                || !mission.isAccepted() || mission.isEnding() || mission.isEnded() || mission.getMissionResult() != null)
            return false;
        float elapsed = mission.getElapsedDays();
        var destination = mission.getEvent().getDestination();
        return Float.isFinite(elapsed) && elapsed >= 0 && elapsed < Float.valueOf(quote.deadline())
                && originalMarket(destination);
    }

    private boolean originalMarket(MarketAPI market) {
        return market != null && market.isInEconomy() && !market.isHidden() && market.getPrimaryEntity() != null
                && sector.getEconomy() != null && sector.getEconomy().getMarket(market.getId()) == market;
    }

    private boolean at(CampaignFleetAPI fleet, Predicate<String> docked, MarketAPI market) {
        return fleet != null && fleet.isAlive() && fleet.getBattle() == null && originalMarket(market)
                && docked.test(market.getId()) && NativeCareerMissions.near(fleet, market.getPrimaryEntity());
    }

    List<CareerBoard.Choice> choices(DeliveryMissionIntel mission, String id, String actor, CampaignFleetAPI fleet,
                                     Predicate<String> docked) {
        var quote = quote(mission);
        if (!live(mission, quote)) return List.of();
        var row = get(rows, id);
        if (row != null && !quote.equals(row.quote())) return List.of();
        var origin = mission.getEvent().getMarket();
        if (row == null || row.phase() == Phase.LOCAL) {
            if (!host.equals(actor) || fleet != sector.getPlayerFleet() || !at(fleet, docked, origin)) return List.of();
            var cargo = fleet.getCargo();
            float actual = cargo == null ? Float.NaN : cargo.getCommodityQuantity(quote.commodity());
            return Float.isFinite(actual) && actual >= quote.quantity()
                    ? List.of(new CareerBoard.Choice(OFFER, "在发运港封存本人舰队货物并开放转交")) : List.of();
        }
        if (row.phase() == Phase.OFFERED) {
            if (row.payer().equals(actor)) return List.of(new CareerBoard.Choice(RETURN, "撤回转交并取回封存货物"));
            if (at(fleet, docked, origin)) return List.of(new CareerBoard.Choice(TAKE, "在发运港接手封存货物"));
        }
        if (row.phase() == Phase.HELD) {
            var destination = mission.getEvent().getDestination();
            if (row.holder().equals(actor) && at(fleet, docked, destination))
                return List.of(new CareerBoard.Choice(DELIVER, "交付封存货物"));
            if (row.holder().equals(actor) && at(fleet, docked, origin))
                return List.of(new CareerBoard.Choice(RETURN, "在发运港交回封存货物"));
            if (!row.holder().equals(actor) && !connected.test(row.holder())
                    && ResearchCustody.graceElapsed(row.absentSince(), now.getAsLong(), grace.getAsLong())
                    && at(fleet, docked, destination))
                return List.of(new CareerBoard.Choice(RECLAIM, "接手离线玩家的封存货物"));
        }
        return List.of();
    }

    String owner(String id) {
        var row = get(rows, id);
        return row == null ? host : row.holder();
    }

    String version(String id) {
        var row = get(rows, id);
        return row == null ? "" : row.version();
    }

    String note(String id) {
        var row = get(rows, id);
        if (row == null || row.phase() == Phase.LOCAL) return "";
        var quote = row.quote();
        return switch (row.phase()) {
            case LOCAL -> "";
            case FUNDING -> "正在核对发运港扣货";
            case OFFERED, HELD -> "已封存 " + quote.quantity() + " " + quote.commodity()
                    + " · 完成后退还原出资者 " + quote.deposit() + " 押金";
            case COMMITTING -> "正在核对原生交付";
            case COMPLETE -> "APPLIED".equals(transfers.status(row.reward().id()))
                    && (quote.deposit() == 0 || "APPLIED".equals(transfers.status(row.deposit().id())))
                    ? "货运报酬与原押金已结算" : "已交付，等待货运报酬或原押金回执";
            case REFUNDING -> "正在返还未交付货物";
            case REVIEW -> "封存货物待核对";
        };
    }

    boolean pending(String id) {
        var row = get(rows, id);
        return row != null && row.phase() != Phase.LOCAL && row.phase() != Phase.COMPLETE;
    }

    boolean handles(String choice) { return List.of(OFFER, TAKE, RETURN, DELIVER, RECLAIM).contains(choice); }

    String act(DeliveryMissionIntel mission, String id, String actor, CampaignFleetAPI fleet,
               Predicate<String> docked, String choice) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || choices(mission, id, actor, fleet, docked).stream().noneMatch(option -> choice.equals(option.id())))
            return "货运合同、归属或停靠状态已变化";
        var row = get(rows, id);
        switch (choice) {
            case OFFER -> {
                row = new Assignment(quote(mission), host, host, Phase.FUNDING,
                        UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0);
                store(id, row);
                transfers.queue(row.funding());
            }
            case TAKE, RECLAIM -> store(id, row.with(actor, Phase.HELD));
            case RETURN -> {
                store(id, row.with(row.payer(), Phase.REFUNDING));
                advance(mission, id);
            }
            case DELIVER -> {
                store(id, row.with(actor, Phase.COMMITTING));
                advance(mission, id);
            }
            default -> throw new IllegalArgumentException("Unknown freight operation");
        }
        return "已登记原生货运操作";
    }

    void advance(DeliveryMissionIntel mission, String id) {
        var row = get(rows, id);
        if (row == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        boolean live = row.quote().equals(quote(mission)) && live(mission, row.quote());
        switch (row.phase()) {
            case FUNDING -> {
                boolean available = live && originalMarket(mission.getEvent().getMarket());
                if (!transfers.isQueued(row.funding().id())) {
                    if (!available) { store(id, row.with(row.payer(), Phase.LOCAL)); return; }
                    transfers.queue(row.funding());
                }
                String status = transfers.status(row.funding().id());
                if ("PENDING".equals(status)) return;
                Phase next = switch (status) {
                    case "APPLIED" -> available ? Phase.OFFERED : Phase.REFUNDING;
                    case "REFUSED" -> Phase.LOCAL;
                    default -> Phase.REVIEW;
                };
                store(id, row.with(row.payer(), next));
            }
            case OFFERED, HELD -> {
                if (!live) store(id, row.with(row.payer(), Phase.REFUNDING));
                else if (row.phase() == Phase.HELD) {
                    long absent = ResearchCustody.absentSince(row.absentSince(), connected.test(row.holder()), now.getAsLong());
                    if (absent != row.absentSince()) store(id, new Assignment(row.quote(), row.payer(), row.holder(),
                            row.phase(), UUID.randomUUID().toString(), row.operation(), absent));
                }
            }
            case COMMITTING -> commit(mission, id, row, live);
            case REVIEW -> {
                if (recorded(mission, id, row)) commit(mission, id, row, false);
            }
            case REFUNDING -> {
                var refund = row.refund();
                transfers.queue(refund);
                switch (transfers.status(refund.id())) {
                    case "APPLIED" -> store(id, row.with(row.payer(), Phase.LOCAL));
                    case "REVIEW", "REFUSED" -> store(id, row.with(row.payer(), Phase.REVIEW));
                    default -> { }
                }
            }
            default -> { }
        }
    }

    private void commit(DeliveryMissionIntel mission, String id, Assignment row, boolean live) {
        if (!recorded(mission, id, row)) {
            if (!live) { store(id, row.with(row.payer(), Phase.REFUNDING)); return; }
            try {
                finishNative(mission, id, row.quote());
            } catch (RuntimeException | LinkageError ex) {
                if (!recorded(mission, id, row)) {
                    store(id, row.with(row.holder(), Phase.REVIEW));
                    CoopLog.warn(getClass(), "Native freight delivery requires reconciliation", ex);
                    return;
                }
                CoopLog.warn(getClass(), "Native freight completed before its final callback failed", ex);
            }
        }
        transfers.queue(row.reward());
        if (row.quote().deposit() > 0) transfers.queue(row.deposit());
        store(id, row.with(row.holder(), Phase.COMPLETE));
    }

    private void finishNative(DeliveryMissionIntel mission, String id, Quote quote) {
        StockFreight.applyTrade(mission, quote.reward());
        float rep = Math.min(0.05f, Math.max(0.01f, 0.01f * quote.reward() / 10000f));
        var terms = new MissionCompletionRep(rep, RepLevel.COOPERATIVE, -rep, RepLevel.INHOSPITABLE);
        var adjustment = sector.adjustPlayerReputation(new RepActionEnvelope(RepActions.MISSION_SUCCESS, terms,
                null, null, true, false), mission.getFactionForUIColors().getId());
        var result = new MissionResult(quote.reward() + quote.deposit(), adjustment, null);
        result.custom = RECEIPT + id;
        mission.setMissionResult(result);
        mission.setMissionState(MissionState.COMPLETED);
        mission.endMission();
        ContactIntel.addPotentialContact(mission.getEvent().getPerson(), mission.getEvent().getMarket(), null);
    }

    private static boolean recorded(DeliveryMissionIntel mission, String id, Assignment assignment) {
        var result = mission.getMissionResult();
        return mission.isCompleted() && result != null && (RECEIPT + id).equals(result.custom)
                && result.payment == assignment.quote().reward() + assignment.quote().deposit();
    }

    public static boolean blocksStock(SectorAPI sector, DeliveryMissionIntel mission) {
        if (!exact(mission) || sector == null || sector.getPersistentData() == null) return false;
        var row = get(rows(sector), NativeCareerMissions.savedIdentity(sector, mission));
        return row != null && row.phase() != Phase.LOCAL;
    }

    public static boolean routedPayout(SectorAPI sector, DeliveryMissionIntel mission) {
        if (!exact(mission) || sector == null || sector.getPersistentData() == null) return false;
        var result = mission.getMissionResult();
        if (result == null || !(result.custom instanceof String marker) || !marker.startsWith(RECEIPT)) return false;
        var id = marker.substring(RECEIPT.length());
        var row = get(rows(sector), id);
        return row != null && (row.phase() == Phase.COMMITTING || row.phase() == Phase.COMPLETE || row.phase() == Phase.REVIEW)
                && recorded(mission, id, row);
    }

    private static final class StockFreight {
        private static final MethodHandle APPLY = tradeMethod();
        private static final MethodHandle COMMODITY = cargoField();

        private static MethodHandle tradeMethod() {
            try {
                var type = DeliveryMissionIntel.class;
                return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVirtual(type,
                        "applyTradeValueImpact", MethodType.methodType(void.class, float.class));
            } catch (ReflectiveOperationException ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }

        private static MethodHandle cargoField() {
            try {
                var type = BaseGetCommodityBarEvent.class;
                return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findGetter(type, "commodity", String.class);
            } catch (ReflectiveOperationException ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }

        private static String commodity(DeliveryBarEvent event) {
            try {
                return (String) COMMODITY.invokeExact((BaseGetCommodityBarEvent) event);
            } catch (RuntimeException | Error ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new IllegalStateException("Cannot read stock shipment commodity", ex);
            }
        }

        private static void applyTrade(DeliveryMissionIntel mission, float reward) {
            try {
                APPLY.invokeExact(mission, reward);
            } catch (RuntimeException | Error ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new IllegalStateException("Cannot apply stock freight trade impact", ex);
            }
        }
    }
}

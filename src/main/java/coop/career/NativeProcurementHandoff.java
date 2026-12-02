package coop.career;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopProcurementDeliveryGuard.NativeTerms;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

/** Host-canonical fungible procurement at the delivery contact selected by the stock mission. */
public final class NativeProcurementHandoff {
    static final String DEBIT = "NATIVE_PROCUREMENT_DEBIT";
    private static final String OFFER = "PROCUREMENT_OFFER_HANDOFF";
    private static final String TAKE = "PROCUREMENT_TAKE_HANDOFF";
    private static final String RETURN = "PROCUREMENT_RETURN_HANDOFF";
    private static final String DELIVER = "PROCUREMENT_DELIVER_HANDOFF";
    private static final String RECEIPT = "coop.procurement.delivery/";
    private static final String NEEDS = "$proCom_needsCommodity";
    private static final String COMPLETED = "$proCom_completed";
    private static final String MISSION_REF = "$proCom_ref";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Predicate<String> connected;
    private final LongSupplier now;
    private final LongSupplier grace;
    private final Map<String, String> rows;

    NativeProcurementHandoff(SectorAPI sector, String host, CareerTransfers transfers, Predicate<String> connected,
                             LongSupplier now, LongSupplier grace) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.connected = connected;
        this.now = now;
        this.grace = grace;
        rows = table(sector);
    }

    private enum Phase { LOCAL, OFFERED, HELD, DEBITING, COMMITTING, REFUNDING, COMPLETE, CLOSED, REVIEW }

    private record Quote(String market, String contact, String giver, boolean bar, String commodity, int quantity,
                         int payment, String deadline) { }

    private record Assignment(String actor, Phase phase, Quote quote, String version, String operation, long absentSince) {
        Assignment with(String actor, Phase phase, String operation) {
            return new Assignment(actor, phase, quote, UUID.randomUUID().toString(), operation, 0);
        }
        Assignment withAbsence(long absence) {
            return new Assignment(actor, phase, quote, UUID.randomUUID().toString(), operation, absence);
        }
        CareerTransfers.Effect effect(String purpose) {
            return switch (purpose) {
                case "debit" -> new CareerTransfers.Effect(operation + ".debit", actor, DEBIT, quote.commodity(), quote.market(), -quote.quantity());
                case "refund" -> new CareerTransfers.Effect(operation + ".refund", actor, "COMMODITY", quote.commodity(), "", quote.quantity());
                case "payout" -> new CareerTransfers.Effect(operation + ".payout", actor, "CREDITS", "", "", quote.payment());
                default -> throw new IllegalArgumentException("Unknown procurement operation");
            };
        }
        String encode() {
            return CoopNexCommandLedger.json(Map.ofEntries(Map.entry("actor", actor), Map.entry("phase", phase.name()),
                    Map.entry("market", quote.market()), Map.entry("contact", quote.contact()), Map.entry("giver", quote.giver()),
                    Map.entry("bar", Boolean.toString(quote.bar())), Map.entry("commodity", quote.commodity()),
                    Map.entry("quantity", quote.quantity()), Map.entry("payment", quote.payment()), Map.entry("deadline", quote.deadline()),
                    Map.entry("version", version), Map.entry("operation", operation), Map.entry("absentSince", absentSince)));
        }
        static Assignment parse(String raw) {
            var r = CoopJson.parseObject(raw);
            var contact = (String) r.get("contact");
            return new Assignment((String) r.get("actor"), Phase.valueOf((String) r.get("phase")),
                    new Quote((String) r.get("market"), contact, (String) r.getOrDefault("giver", contact),
                            Boolean.parseBoolean((String) r.get("bar")), (String) r.get("commodity"),
                            ((Number) r.get("quantity")).intValue(), ((Number) r.get("payment")).intValue(), (String) r.get("deadline")),
                    (String) r.get("version"), (String) r.get("operation"), ((Number) r.getOrDefault("absentSince", 0)).longValue());
        }
    }

    private static Map<String, String> table(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "nativeProcurementHandoffs");
    }
    private static Assignment get(Map<String, String> table, String id) {
        var raw = id == null ? null : table.get(id);
        return raw == null ? null : Assignment.parse(raw);
    }
    private Assignment get(String id) { return get(rows, id); }
    private void put(String id, Assignment assignment) { rows.put(id, assignment.encode()); }

    static boolean exact(Object task) {
        return task != null && task.getClass() == ProcurementMission.class;
    }

    private static Quote quote(ProcurementMission mission, NativeTerms terms) {
        if (!exact(mission) || !"proCom".equals(mission.getMissionId())
                || mission.getCreditsReward() != 0 || mission.getXPReward() != 0) return null;
        var giver = mission.getPerson();
        if (giver == null || !id(giver.getId()) || terms.market() == null || terms.contact() == null
                || terms.contact().getMarket() != terms.market() || !id(terms.contact().getId()) || !id(terms.market().getId())
                || !validDebit(terms.commodity(), terms.market().getId(), -terms.quantity())
                || terms.payment() <= 0 || terms.payment() > 100_000_000
                || !Float.isFinite(terms.timeLimitDays()) || terms.timeLimitDays() <= 0) return null;
        return new Quote(terms.market().getId(), terms.contact().getId(), giver.getId(), mission.isBarEvent(),
                terms.commodity(), terms.quantity(), terms.payment(), Float.toHexString(terms.timeLimitDays()));
    }

    private static boolean ready(ProcurementMission mission, Quote quote, NativeTerms terms) {
        return bound(mission, quote, terms) && !terms.contact().getMemoryWithoutUpdate().getBoolean(COMPLETED);
    }

    private static boolean bound(ProcurementMission mission, Quote quote, NativeTerms terms) {
        if (quote == null || mission.getCurrentStage() != ProcurementMission.Stage.TALK_TO_PERSON
                || mission.isEnding() || mission.isEnded()) return false;
        float elapsed = mission.getElapsedInCurrentStage();
        if (!Float.isFinite(elapsed) || elapsed < 0 || elapsed > Float.valueOf(quote.deadline())) return false;
        var contact = terms.contact();
        var market = terms.market();
        var giverMemory = mission.getPerson().getMemoryWithoutUpdate();
        var directory = market.getCommDirectory();
        var entry = directory == null ? null : directory.getEntryForPerson(contact);
        if (!market.isInEconomy() || market.isHidden() || market.getPrimaryEntity() == null
                || entry == null || entry.isHidden()) return false;
        var memory = contact.getMemoryWithoutUpdate();
        return giverMemory != null && giverMemory.get(MISSION_REF) == mission
                && memory != null && memory.get(MISSION_REF) == mission && memory.getBoolean(NEEDS);
    }

    List<CareerBoard.Choice> choices(ProcurementMission mission, String id, String actor, CampaignFleetAPI fleet, Predicate<String> docked) {
        var terms = NativeTerms.read(mission);
        var current = quote(mission, terms);
        if (!registered(mission) || !ready(mission, current, terms)) return List.of();
        var assignment = get(id);
        if (assignment == null || assignment.phase() == Phase.LOCAL)
            return host.equals(actor) ? List.of(new CareerBoard.Choice(OFFER, "开放转交采购委托")) : List.of();
        if (!current.equals(assignment.quote())) return List.of();
        if (assignment.phase() == Phase.OFFERED) {
            if (host.equals(actor)) return List.of(new CareerBoard.Choice(RETURN, "撤回采购转交"));
            return fleet != null && fleet.isAlive() ? List.of(new CareerBoard.Choice(TAKE, "接手采购委托")) : List.of();
        }
        if (assignment.phase() != Phase.HELD) return List.of();
        if (!actor.equals(assignment.actor())) {
            return !host.equals(actor) && fleet != null && fleet.isAlive() && !connected.test(assignment.actor())
                    && ResearchCustody.graceElapsed(assignment.absentSince(), now.getAsLong(), grace.getAsLong())
                    ? List.of(new CareerBoard.Choice(TAKE, "接手离线玩家的采购委托")) : List.of();
        }
        var release = new CareerBoard.Choice(RETURN, "交回原接取人");
        if (fleet == null || !fleet.isAlive() || fleet.getBattle() != null || !docked.test(current.market())
                || !NativeCareerMissions.near(fleet, terms.market().getPrimaryEntity())) return List.of(release);
        return List.of(new CareerBoard.Choice(DELIVER, "交付本人舰队的采购货物"), release);
    }

    String owner(String id) {
        var assignment = get(id);
        return assignment == null ? host : assignment.actor();
    }

    String version(String id) {
        var assignment = get(id);
        return assignment == null ? "" : assignment.version();
    }

    String note(String id) {
        var assignment = get(id);
        if (assignment == null) return "";
        return switch (assignment.phase()) {
            case LOCAL, CLOSED -> "";
            case OFFERED -> "原接取人已开放采购转交";
            case HELD -> "接手人须提供 " + assignment.quote().quantity() + " " + assignment.quote().commodity();
            case DEBITING -> "正在核对接手人的实物扣除";
            case COMMITTING -> "正在核对原版交付";
            case REFUNDING -> "委托未完成，等待退还货物";
            case COMPLETE -> "APPLIED".equals(transfers.status(assignment.effect("payout").id())) ? "采购报酬已到账" : "已完成，等待接手人报酬回执";
            case REVIEW -> "采购交付待核对";
        };
    }

    boolean pending(String id) {
        var assignment = get(id);
        return assignment != null && switch (assignment.phase()) {
            case DEBITING, COMMITTING, REFUNDING, REVIEW -> true;
            default -> false;
        };
    }

    boolean handles(String choice) { return List.of(OFFER, TAKE, RETURN, DELIVER).contains(choice); }

    String act(ProcurementMission mission, String id, String actor, CampaignFleetAPI fleet, Predicate<String> docked, String choice) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || choices(mission, id, actor, fleet, docked).stream().noneMatch(option -> choice.equals(option.id())))
            return "采购委托归属、期限或停靠状态已变化";
        var assignment = get(id);
        switch (choice) {
            case OFFER -> put(id, new Assignment(host, Phase.OFFERED, quote(mission, NativeTerms.read(mission)),
                    UUID.randomUUID().toString(), "", 0));
            case TAKE -> put(id, assignment.with(actor, Phase.HELD, ""));
            case RETURN -> put(id, assignment.with(host, Phase.LOCAL, ""));
            case DELIVER -> {
                put(id, assignment.with(actor, Phase.DEBITING, UUID.randomUUID().toString()));
                advance(mission, id);
            }
            default -> throw new IllegalArgumentException("Unknown procurement choice");
        }
        return "已登记原生采购操作";
    }

    void advance(ProcurementMission mission, String id) {
        var row = get(id);
        if (row == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        boolean registered = registered(mission);
        if (row.phase() == Phase.OFFERED || row.phase() == Phase.HELD) {
            if (!registered || mission.getCurrentStage() != ProcurementMission.Stage.TALK_TO_PERSON
                    || mission.isEnding() || mission.isEnded()
                    || mission.getElapsedInCurrentStage() > Float.valueOf(row.quote().deadline())) {
                put(id, row.with(row.actor(), Phase.CLOSED, ""));
            } else if (row.phase() == Phase.HELD) {
                long absent = ResearchCustody.absentSince(row.absentSince(), connected.test(row.actor()), now.getAsLong());
                if (absent != row.absentSince()) put(id, row.withAbsence(absent));
            }
            return;
        }
        if (row.phase() == Phase.DEBITING) {
            var debit = row.effect("debit");
            var terms = NativeTerms.read(mission);
            boolean live = registered && row.quote().equals(quote(mission, terms)) && ready(mission, row.quote(), terms);
            if (!transfers.isQueued(debit.id())) {
                if (live) transfers.queue(debit);
                else put(id, row.with(row.actor(), Phase.CLOSED, row.operation()));
                return;
            }
            switch (transfers.status(debit.id())) {
                case "PENDING" -> { return; }
                case "REFUSED" -> { put(id, row.with(row.actor(), live ? Phase.HELD : Phase.CLOSED, "")); return; }
                case "APPLIED" -> row = row.with(row.actor(), live ? Phase.COMMITTING : Phase.REFUNDING, row.operation());
                default -> { put(id, row.with(row.actor(), Phase.REVIEW, row.operation())); return; }
            }
            put(id, row);
        }
        if (row.phase() == Phase.COMMITTING) {
            var terms = NativeTerms.read(mission);
            boolean stillBound = registered && row.quote().equals(quote(mission, terms)) && bound(mission, row.quote(), terms);
            if (stillBound) {
                terms.contact().getMemoryWithoutUpdate().set(COMPLETED, true);
                mission.checkStageChangesAndTriggers(null, null);
            }
            var result = mission.getResult();
            if (mission.getCurrentStage() == ProcurementMission.Stage.COMPLETED && result != null && result.success
                    && result.reward == 0 && (mission.isEnding() || mission.isEnded())) {
                result.custom = RECEIPT + id;
                transfers.queue(row.effect("payout"));
                put(id, row.with(row.actor(), Phase.COMPLETE, row.operation()));
                return;
            }
            if (!stillBound && mission.getCurrentStage() != ProcurementMission.Stage.COMPLETED) {
                row = row.with(row.actor(), Phase.REFUNDING, row.operation());
                put(id, row);
            }
        }
        if (row.phase() == Phase.REFUNDING) {
            var refund = row.effect("refund");
            transfers.queue(refund);
            if ("APPLIED".equals(transfers.status(refund.id()))) put(id, row.with(row.actor(), Phase.CLOSED, row.operation()));
            if ("REVIEW".equals(transfers.status(refund.id())) || "REFUSED".equals(transfers.status(refund.id())))
                put(id, row.with(row.actor(), Phase.REVIEW, row.operation()));
        }
    }

    private boolean registered(ProcurementMission mission) {
        var manager = sector.getIntelManager();
        return manager != null && manager.hasIntel(mission);
    }

    public static boolean blocksStock(SectorAPI sector, ProcurementMission mission) {
        if (sector == null || sector.getPersistentData() == null) return false;
        var assignment = get(table(sector), NativeCareerMissions.savedIdentity(sector, mission));
        return assignment != null && assignment.phase() != Phase.LOCAL && assignment.phase() != Phase.OFFERED;
    }

    public static boolean routedPayout(SectorAPI sector, ProcurementMission mission) {
        if (!exact(mission) || sector == null || sector.getPersistentData() == null
                || mission.getCurrentStage() != ProcurementMission.Stage.COMPLETED) return false;
        var result = mission.getResult();
        if (result == null || !result.success) return false;
        String id = result.custom instanceof String marker && marker.startsWith(RECEIPT)
                ? marker.substring(RECEIPT.length()) : NativeCareerMissions.savedIdentity(sector, mission);
        var assignment = get(table(sector), id);
        if (assignment == null || (assignment.phase() != Phase.COMMITTING && assignment.phase() != Phase.COMPLETE)) return false;
        var nativeTerms = NativeTerms.read(mission);
        var expected = assignment.quote();
        // A newly generated remote contact can be removed from its market by the native success cleanup.
        return nativeTerms.market() != null && nativeTerms.contact() != null && mission.getPerson() != null
                && expected.market().equals(nativeTerms.market().getId()) && expected.contact().equals(nativeTerms.contact().getId())
                && expected.giver().equals(mission.getPerson().getId()) && expected.bar() == mission.isBarEvent()
                && expected.commodity().equals(nativeTerms.commodity()) && expected.quantity() == nativeTerms.quantity()
                && expected.payment() == nativeTerms.payment();
    }

    private static boolean id(String value) { return value != null && value.matches("[a-zA-Z0-9_.-]{1,150}"); }

    static boolean validDebit(String commodity, String market, int quantity) {
        return id(commodity) && id(market) && quantity < 0 && quantity >= -100_000_000;
    }

    static boolean localDebitAvailable(CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet != sector.getPlayerFleet()) return false;
        var dock = CoopAcademyVipDelivery.localDock(sector);
        return dock != null && effect.payload().equals(dock.market());
    }
}

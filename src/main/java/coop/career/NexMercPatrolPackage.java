package coop.career;

import coop.time.CoopCampaignStamp;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import coop.colony.CoopColonyEarnings;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import exerelin.campaign.intel.hostileactivity.MercPackageActivityCause;
import exerelin.campaign.intel.hostileactivity.MercPackageIntel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** D's AIM patrol package modifies the original shared crisis; one authenticated signer pays the fees. */
final class NexMercPatrolPackage {
    static final String CARD = "nex.mercPatrolPackage";
    static final String CONFIRM = "nex_mercPatrolPackageConfirm";
    static final String RETAINER = "NEX_AIM_PATROL_RETAINER";
    static final String DUES = "NEX_AIM_PATROL_DUES";
    static final String STATE = "NEX_AIM_PATROL_STATE";
    private static final String COOLDOWN = "$nex_HAmercPackage_onCooldown";
    private static final String OFFER = "aimPatrolOffer";
    private static final String DEBT = "aimPatrolDebt";
    private static final String KEY = "agreement";
    private static final int PRICE = (int)MercPackageActivityCause.MONTHLY_FEE;
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> docked;
    private final Map<String,String> offers = new HashMap<>();

    NexMercPatrolPackage(SectorAPI sector,CareerTransfers transfers,Function<String,CampaignFleetAPI> fleets,
                         BiPredicate<String,String> docked) {
        this.sector = sector;
        this.transfers = transfers;
        this.fleets = fleets;
        this.docked = docked;
    }

    private record Contract(String id,String actor,String market,String phase,long started) {
        Contract at(String phase,long started) { return new Contract(id,actor,market,phase,started); }
        String wire() { return json(List.of(id,actor,market,phase,started)); }
        static Contract read(String raw) {
            if (raw == null) return null;
            var row = (List<?>)CoopJson.parse(raw);
            return new Contract((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3),((Number)row.get(4)).longValue());
        }
        CareerTransfers.Effect retainer(boolean refund) {
            return new CareerTransfers.Effect("aim-patrol." + id + (refund ? ".refund" : ".retainer"),actor,RETAINER,market,"",refund ? PRICE : -PRICE);
        }
    }

    private static Map<String,String> table(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(),"nex.aimPatrol"); }
    private Contract current() { return Contract.read(table(sector).get(KEY)); }
    private static MercPackageIntel nativeIntel(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(MercPackageIntel.MEM_KEY) instanceof MercPackageIntel intel ? intel : null;
    }
    private static boolean active(MercPackageIntel intel) { return intel != null && !intel.isEnding() && !intel.isEnded(); }

    private static boolean representative(PersonAPI person,MarketAPI market) {
        return person != null && market != null && person.getMarket() == market && person.getMemoryWithoutUpdate() != null
                && person.getMemoryWithoutUpdate().getBoolean("$nex_isAIMRep") && "nex_AIM_representative".equals(person.getPostId())
                && market.getCommDirectory() != null && market.getCommDirectory().getEntryForPerson(person.getId()) != null;
    }

    static String localDesk(SectorAPI sector,InteractionDialogAPI dialog) {
        if (sector == null || dialog == null || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || dialog.getInteractionTarget() == null) return "";
        var entity = dialog.getInteractionTarget();
        var market = entity.getMarket();
        return representative(entity.getActivePerson(),market) && market.isInEconomy() && !market.isHidden()
                ? market.getId() : "";
    }

    static void advertise(SectorAPI sector,Map<String,Object> message) {
        var dialog = sector.getCampaignUI() == null ? null : sector.getCampaignUI().getCurrentInteractionDialog();
        String desk = localDesk(sector,dialog);
        if (!desk.isEmpty() && dialog.getOptionPanel() != null && dialog.getOptionPanel().hasOption(CONFIRM)) message.put(OFFER,desk);
        String member = table(sector).get("local");
        if (member == null) return;
        var shared = SharedData.getData();
        var report = shared == null ? null : shared.getPreviousReport();
        Object actor = sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID);
        if (actor instanceof String id && CoopColonyEarnings.waitingOnAllocation(sector,report,id)) return;
        if (report != null && report.getDebt() > 0 && CoopCampaignStamp.seen(sector.getClock(),report.getTimestamp()))
            message.put(DEBT,List.of(member,report.getTimestamp(),report.getDebt()));
    }

    void observe(String actor,Map<String,Object> message) {
        if (message.get(OFFER) instanceof String port && address(port)) offers.put(actor,port);
        else offers.remove(actor);
        var contract = current();
        var intel = nativeIntel(sector);
        if (contract == null || !"OPEN".equals(contract.phase()) || !actor.equals(contract.actor())
                || !(intel instanceof PayerPatrol patrol) || !contract.id().equals(patrol.id) || !active(patrol)
                || !(message.get(DEBT) instanceof List<?> debt) || debt.size() != 3 || !contract.id().equals(debt.get(0))
                || !(debt.get(1) instanceof Number report) || !(debt.get(2) instanceof Number amount) || amount.longValue() <= 0
                || !CoopCampaignStamp.integral(report) || !CoopCampaignStamp.seen(sector.getClock(),report.longValue())
                || !(amount instanceof Integer || amount instanceof Long) || amount.longValue() > Integer.MAX_VALUE) return;
        float liveDays = sector.getClock().getElapsedDaysSince(contract.started());
        float reportAge = sector.getClock().getElapsedDaysSince(report.longValue());
        if (Float.isFinite(liveDays) && Float.isFinite(reportAge) && reportAge >= 0 && reportAge < 32f
                && liveDays - reportAge > 45f) patrol.end(MercPackageIntel.OUTCOME_DEBT);
    }

    List<CareerBoard.Card> cards(String actor) {
        var contract = current();
        if (contract != null) {
            if (!actor.equals(contract.actor())) return List.of();
            if ("OPEN".equals(contract.phase()) && active(nativeIntel(sector)))
                return List.of(CareerBoard.Card.of(CARD,8,"AIM 反海盗巡逻合约","本人承担原每月巡逻费",
                        actor,contract.market(),"已生效",contract.wire(),List.of(new CareerBoard.Choice("cancel","提前结束本人的巡逻合同"))));
            return List.of();
        }
        String market = offers.get(actor);
        if (!signingAvailable() || !atDesk(actor,market)) return List.of();
        return List.of(CareerBoard.Card.of(CARD,8,"申请 AIM 反海盗巡逻","有效期 90 天。订金和每月费用各为 100,000 信用点",
                actor,market,"等待确认",market,List.of(new CareerBoard.Choice("hire","本人支付订金并签署合同"))));
    }

    private boolean signingAvailable() {
        return sector.getClock() != null && sector.getListenerManager() != null && sector.getIntelManager() != null
                && !active(nativeIntel(sector)) && !sector.getMemoryWithoutUpdate().getBoolean(COOLDOWN)
                && HostileActivityEventIntel.get() != null;
    }

    private MarketAPI port(String id) { return address(id) && sector.getEconomy() != null ? sector.getEconomy().getMarket(id) : null; }

    private boolean offeredAt(String id) {
        var market = port(id);
        return market != null && market.isInEconomy() && !market.isHidden() && market.getPeopleCopy() != null
                && market.getPeopleCopy().stream().anyMatch(person -> representative(person,market));
    }

    private boolean atDesk(String actor,String id) {
        if (!offeredAt(id) || !docked.test(actor,id)) return false;
        var pilot = fleets.apply(actor);
        return pilot != null && pilot.isAlive() && !pilot.isDespawning() && pilot.getBattle() == null
                && !pilot.isInHyperspaceTransition() && NativeCareerMissions.near(pilot,port(id).getPrimaryEntity());
    }

    String execute(String actor,CareerBoard.Card card,String decision) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(option -> decision.equals(option.id()))) return "原协会联系人、合同或签署条件已变化";
        if ("cancel".equals(decision)) {
            var contract = current();
            if (!(nativeIntel(sector) instanceof PayerPatrol patrol) || !contract.id().equals(patrol.id)) return "原生佣兵合约尚待核对";
            patrol.end(MercPackageIntel.OUTCOME_TERMINATED);
            return "已结束本人的反海盗巡逻合约";
        }
        var contract = new Contract(UUID.randomUUID().toString(),actor,card.target(),"PAY",0);
        table(sector).put(KEY,contract.wire());
        transfers.queue(contract.retainer(false));
        return "已登记订金，等待本人舰队的付款回执";
    }

    void advance() {
        var contract = current();
        if (contract == null) return;
        var intel = nativeIntel(sector);
        if ("OPEN".equals(contract.phase())) {
            if (intel instanceof PayerPatrol patrol && contract.id().equals(patrol.id) && active(patrol)) return;
            table(sector).remove(KEY);
            return;
        }
        if ("REFUND".equals(contract.phase())) {
            var refund = contract.retainer(true);
            transfers.queue(refund);
            if ("APPLIED".equals(transfers.status(refund.id()))) table(sector).remove(KEY);
            return;
        }
        if (intel instanceof PayerPatrol patrol && contract.id().equals(patrol.id) && active(patrol)) {
            var clock = sector.getClock();
            if (clock == null) return;
            float remaining = 270 - clock.getElapsedDaysSince(patrol.since());
            if (remaining > 0f && remaining <= 270f) sector.getMemoryWithoutUpdate().set(COOLDOWN,true,remaining);
            table(sector).put(KEY,contract.at("OPEN",patrol.since()).wire());
            return;
        }
        var debit = contract.retainer(false);
        transfers.queue(debit);
        String result = transfers.status(debit.id());
        if ("REFUSED".equals(result)) { table(sector).remove(KEY); return; }
        if (!"APPLIED".equals(result)) return;
        if (!signingAvailable() || !offeredAt(contract.market())) {
            table(sector).put(KEY,contract.at("REFUND",0).wire());
            return;
        }
        var patron = new PayerPatrol(contract.id(),contract.actor());
        patron.init(null);
        sector.getMemoryWithoutUpdate().set(COOLDOWN,true,270);
        table(sector).put(KEY,contract.at("OPEN",sector.getClock().getTimestamp()).wire());
    }

    boolean reserved() { return current() != null; }

    Map<String,Object> status(String currentPlayer) {
        var contract = current();
        return Map.of("own",contract != null && currentPlayer.equals(contract.actor()) && "OPEN".equals(contract.phase()) ? contract.id() : "");
    }

    static void mirror(SectorAPI sector,Map<String,Object> state) {
        if (!(state.get("own") instanceof String id)) return;
        if (id.isEmpty()) table(sector).remove("local");
        else if (id.matches("[a-f0-9-]{36}")) table(sector).put("local",id);
    }

    private static final class PayerPatrol extends MercPackageIntel {
        private final String id, actor;
        PayerPatrol(String id,String actor) { this.id = id; this.actor = actor; }
        long since() { return startTimestamp == null ? 0L : startTimestamp; }

        @Override public void reportEconomyTick(int index) {
            if (isEnding() || isEnded() || index < 0 || index > 999) return;
            var current = Global.getSector();
            var clock = current.getClock();
            float iterations = Global.getSettings().getFloat("economyIterPerMonth");
            if (clock == null || clock.getCycle() <= 0 || clock.getMonth() < 1 || clock.getMonth() > 12
                    || !Float.isFinite(iterations) || iterations < 1) return;
            String row = "aim-patrol." + id + ".dues." + clock.getCycle() + "-" + clock.getMonth() + "-" + index;
            String amount = table(current).computeIfAbsent(row,key -> Float.toHexString(PRICE / iterations));
            CareerTransfers.queue(current.getPersistentData(),new CareerTransfers.Effect(row,actor,DUES,"",amount,1));
        }

        @Override public void reportEconomyMonthEnd() { }
    }

    static boolean address(String value) { return value != null && !value.isBlank() && value.length() <= 180; }

    static boolean valid(String kind,String id,String market,String payload,int amount) {
        String prefix = "aim-patrol\\.[a-f0-9-]{36}\\.";
        if (RETAINER.equals(kind)) return payload.isEmpty() && address(market)
                && (amount == -PRICE && id.matches(prefix + "retainer") || amount == PRICE && id.matches(prefix + "refund"));
        if (amount != 1 || !market.isEmpty() || !id.matches(prefix + "dues\\.[0-9]{1,8}-(?:[1-9]|1[0-2])-[0-9]{1,3}")) return false;
        try { float due = Float.parseFloat(payload); return Float.isFinite(due) && due > 0 && due <= PRICE; }
        catch (NumberFormatException invalid) { return false; }
    }

    static String apply(CareerTransfers owner,CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet()) return "WAIT";
        if (RETAINER.equals(effect.kind())) {
            String cash = effect.id() + ".cash";
            if (effect.quantity() < 0 && !owner.hasLocalReceipt(cash)) {
                var dock = CoopAcademyVipDelivery.localDock(sector);
                if (dock == null || !effect.item().equals(dock.market()) || fleet.getBattle() != null) return "REFUSED";
            }
            if (effect.quantity() > 0) {
                String debitId = effect.id().substring(0,effect.id().length() - ".refund".length()) + ".retainer.cash";
                if (!owner.hasLocalReceipt(debitId) || !"APPLIED".equals(owner.apply(effect.player(),
                        new CareerTransfers.Effect(debitId,effect.player(),"CREDITS","","",-PRICE),fleet))) return "REVIEW";
            }
            return owner.apply(effect.player(),new CareerTransfers.Effect(cash,effect.player(),"CREDITS","","",effect.quantity()),fleet);
        }
        var shared = SharedData.getData();
        var report = shared == null ? null : shared.getCurrentReport();
        if (report == null) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) return hash.equals(previous) ? "APPLIED" : "REVIEW";
        var node = report.getNode(MonthlyReport.OUTPOSTS,effect.id());
        var clock = sector.getClock();
        String period = effect.id().substring(effect.id().lastIndexOf('.') + 1);
        boolean currentPeriod = clock == null || period.startsWith(clock.getCycle() + "-" + clock.getMonth() + "-");
        node.name = currentPeriod ? "AIM 反海盗巡逻费" : "补缴 AIM 反海盗巡逻费";
        node.upkeep = Float.parseFloat(effect.payload());
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }
}

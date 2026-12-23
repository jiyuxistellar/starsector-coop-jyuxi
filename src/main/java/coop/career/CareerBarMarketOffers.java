package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithBarEvent;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.campaign.CoopBarSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

/** A temporary native bar mission is reserved by its event seed, never by its regenerated person ID. */
final class CareerBarMarketOffers {
    static final String PREFIX = CareerContactHulls.PREFIX + "bar.";
    private static final String AD = "careerBarStock";
    private static final String PINS = "coop.careerBarStock.v1";
    private static final Set<String> IDS = Set.of("hmdf", "sShip", "hijack", "cpc", "nex_sShipRem", "nex_cpcRem", "cheapCom", "psb", "nex_msb", "ssat", "lpt", "avipt");
    private static final Set<String> TERMINALS = Set.of("contact_acceptBar", "contact_acceptBarNoText",
            "hijack_op1", "hijack_op2", "hijack_op3");
    private static final VarHandle WRAPPER_MISSION = missionField();

    record Report(String market, String spec, long seed, String quote) {
        String id() { return PREFIX + CareerBoard.hash(market+"|"+spec+"|"+seed); }
        List<String> wire() { return List.of(spec, Long.toString(seed), quote); }
        boolean production() { return spec.equals("cpc") || spec.equals("nex_cpcRem"); }
        boolean commodities() { return spec.equals("cheapCom"); }
        CareerContactMissions contactMission() { return CareerContactMissions.bySpec(spec); }
        CheapCommodityTrade.RemoteQuote remoteCommodity() {
            if (!commodities()) return null;
            try {
                return CheapCommodityTrade.RemoteQuote.read(quote);
            } catch (IllegalArgumentException | ClassCastException malformed) {
                return null;
            }
        }
    }

    record Stock(HubMissionBarEventWrapper event, BaseHubMission mission, boolean generated) {
        void abortIfGenerated() {
            if (generated && event.getMission() == mission) event.abortMission();
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final BiPredicate<String, String> docked;
    private final Map<String, Report> visits = new HashMap<>();

    CareerBarMarketOffers(SectorAPI sector, String host, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.host = host;
        this.docked = docked;
    }

    private static VarHandle missionField() {
        try {
            return MethodHandles.privateLookupIn(HubMissionBarEventWrapper.class, MethodHandles.lookup())
                    .findVarHandle(HubMissionBarEventWrapper.class, "mission", HubMissionWithBarEvent.class);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    static BaseHubMission selected(InteractionDialogAPI dialog, String spec) {
        var wrapper = localWrapper(dialog, spec);
        return wrapper == null ? null : (BaseHubMission) wrapper.getMission();
    }

    static boolean checkout(String option) { return option != null && TERMINALS.contains(option); }

    private static HubMissionBarEventWrapper localWrapper(InteractionDialogAPI dialog, String spec) {
        if (WRAPPER_MISSION == null || spec == null || !IDS.contains(spec) || dialog == null) return null;
        var site = dialog.getInteractionTarget();
        if (site == null || site.getMarket() == null || site.getActivePerson() == null || site.getMemoryWithoutUpdate() == null
                || !(site.getMemoryWithoutUpdate().get("$BarCMD") instanceof BarCMD bar)) return null;
        var original = bar.getWrapperFor(spec);
        return original != null && original.getClass() == HubMissionBarEventWrapper.class && spec.equals(original.getSpecId())
                && original.getMission() instanceof BaseHubMission mission && mission.getPerson() == site.getActivePerson()
                && offered(mission, site.getMarket(), spec) ? original : null;
    }

    private static boolean offered(BaseHubMission mission, MarketAPI market, String spec) {
        return (CareerContactHulls.supported(mission) || CheapCommodityTrade.localQuote(mission) != null
                || CheapCommodityTrade.remoteQuote(mission) != null)
                && mission.isBarEvent() && spec.equals(mission.getMissionId())
                && mission.getCurrentStage() == null && !mission.isMissionCreationAborted()
                && mission.getPerson() != null && mission.getPerson().getMarket() == market
                && CareerContactHulls.saleStillAllowed(mission,market);
    }

    private static String quote(BaseHubMission mission) {
        var type=CareerContactMissions.of(mission);
        if (type!=null) return type.proof(mission);
        if (mission instanceof ContactProduction.Stock stock && stock.selected() != null) return stock.selected().wire();
        var commodity = CheapCommodityTrade.localQuote(mission);
        if (commodity != null) return commodity.wire();
        var remote = CheapCommodityTrade.remoteQuote(mission);
        return remote == null ? CareerContactHulls.barQuote(mission) : remote.wire();
    }

    private static Report local(InteractionDialogAPI dialog) {
        if (dialog == null || dialog.getPlugin() == null || dialog.getPlugin().getMemoryMap() == null) return null;
        var memory = dialog.getPlugin().getMemoryMap().get(MemKeys.LOCAL);
        if (memory == null) return null;
        String id = memory.getString("$missionId");
        var bar = localWrapper(dialog, id);
        if (bar == null) return null;
        var mission = (BaseHubMission) bar.getMission();
        String quote = quote(mission);
        var seed = CoopBarSync.readEventSeed(bar);
        return quote == null || seed == null ? null : new Report(dialog.getInteractionTarget().getMarket().getId(), id, seed, quote);
    }

    static void advertise(SectorAPI sector, Map<String, Object> message) {
        var ui = sector.getCampaignUI();
        var report = local(ui == null ? null : ui.getCurrentInteractionDialog());
        if (report != null) message.put(AD, report.wire());
    }

    void observe(String actor, Map<String, Object> message) {
        visits.remove(actor);
        if (!(message.get("dockMarket") instanceof String market) || market.isBlank() || market.length() > 160
                || !(message.get(AD) instanceof List<?> row) || row.size() != 3
                || !(row.get(0) instanceof String spec) || !IDS.contains(spec)
                || !(row.get(1) instanceof String seed) || seed.length() > 20
                || !(row.get(2) instanceof String quote) || quote.isEmpty() || quote.length() > 23000) return;
        try {
            var report = new Report(market, spec, Long.parseLong(seed), quote);
            if (basis(report) != null) visits.put(actor, report);
        } catch (RuntimeException malformed) { /* Malformed board previews are not offers. */ }
    }

    Report report(String actor) {
        var ui = sector.getCampaignUI();
        return host.equals(actor) ? local(ui == null ? null : ui.getCurrentInteractionDialog()) : visits.get(actor);
    }

    static String basis(Report report) {
        if (report.contactMission()!=null) return report.quote().matches("[a-f0-9-]{36}") ? "核对当前酒馆报价后接取" : null;
        if (report.production()) {
            var plan = ContactProduction.Selection.parse(report.quote);
            return plan == null ? null : plan.products().size() + " 种货物 · " + plan.price() + " 信用点";
        }
        try {
            if (report.commodities()) {
                var remote = report.remoteCommodity();
                return remote == null ? CheapCommodityTrade.Quote.read(report.quote).terms()
                        : remote.goods().terms() + " · 前往 " + remote.destination();
            }
            var row = CoopJson.parseObject(report.quote);
            if (!(row.get("hull") instanceof String hull) || hull.isBlank() || hull.length() > 120
                    || !(row.get("cost") instanceof Long cost) || cost < 1 || cost > 100_000_000
                    || !(row.get("marines") instanceof Long marines) || marines < 0 || marines > 100_000
                    || !(row.get("fit") instanceof String fit) || !fit.matches("[a-f0-9-]{36}")) return null;
            return hull + " · " + cost + " 信用点" + (marines == 0 ? "" : " · 至少 " + marines + " 名陆战队员");
        } catch (RuntimeException malformed) { return null; }
    }

    private MarketAPI port(String actor, Report report) {
        if (report == null || sector.getEconomy() == null || !docked.test(actor, report.market)) return null;
        var port = sector.getEconomy().getMarket(report.market);
        if (port == null || !port.isInEconomy() || port.getPrimaryEntity() == null) return null;
        var fleet = host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor);
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && !fleet.isInHyperspaceTransition() && NativeCareerMissions.near(fleet, port.getPrimaryEntity()) ? port : null;
    }

    private HubMissionBarEventWrapper event(Report report, MarketAPI market) {
        var data = PortsideBarData.getInstance();
        if (data == null) return null;
        var available = data.getEvents().stream().filter(e -> e != null && e.getClass() == HubMissionBarEventWrapper.class)
                .map(HubMissionBarEventWrapper.class::cast).filter(e -> report.spec.equals(e.getSpecId())
                        && Objects.equals(report.seed, CoopBarSync.readEventSeed(e))
                        && (e.getShownAt() == null || e.getShownAt() == market) && !e.shouldRemoveEvent()).limit(2).toList();
        if (available.size() != 1) return null;
        var bar = available.get(0);
        return pins(sector).containsValue(bar) ? null : bar;
    }

    boolean available(String actor, Report report) {
        var market = port(actor, report);
        return market != null && event(report, market) != null && basis(report) != null;
    }

    Stock resolve(String actor, Report report) {
        var market = port(actor, report);
        var bar = market == null ? null : event(report, market);
        if (bar == null) return null;
        if (host.equals(actor)) {
            var ui = sector.getCampaignUI();
            var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
            if (localWrapper(dialog, report.spec) != bar) return null;
            return new Stock(bar, (BaseHubMission) bar.getMission(), false);
        }
        if (bar.getMission() != null) {
            if (!report.production() && bar.getMission() instanceof BaseHubMission mission
                    && offered(mission, market, report.spec) && report.quote.equals(quote(mission)))
                return new Stock(bar, mission, false);
            return null;
        }
        boolean keep = false;
        try {
            if (!bar.shouldShowAtMarket(market) || !(bar.getMission() instanceof BaseHubMission nativeMission)) return null;
            nativeMission.createAndAbortIfFailed(market, true);
            if (!offered(nativeMission, market, report.spec)) return null;
            if (report.production()) {
                if (!(nativeMission instanceof ContactProduction.Stock)) return null;
            } else if (!report.quote.equals(quote(nativeMission))) return null;
            keep = true;
            return new Stock(bar, nativeMission, true);
        } finally {
            if (!keep) bar.abortMission();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, HubMissionBarEventWrapper> pins(SectorAPI sector) {
        return (Map<String, HubMissionBarEventWrapper>) sector.getPersistentData()
                .computeIfAbsent(PINS, ignored -> new LinkedHashMap<>());
    }

    static HubMissionBarEventWrapper reserved(SectorAPI sector, String order) { return pins(sector).get(order); }

    static void hold(SectorAPI sector, String order, Stock stock) {
        if (WRAPPER_MISSION == null || stock.event.getMission() != stock.mission || pins(sector).containsValue(stock.event))
            throw new IllegalStateException("stock bar mission changed");
        // Leaving the bar runs abortMissions(). The exact mission now belongs to the persisted order.
        pins(sector).put(order, stock.event);
        WRAPPER_MISSION.set(stock.event, null);
    }

    static boolean stillOpen(HubMissionBarEventWrapper bar, BaseHubMission mission, MarketAPI market) {
        var data = PortsideBarData.getInstance();
        return data != null && data.getEvents().contains(bar) && !bar.shouldRemoveEvent()
                && (bar.getShownAt() == null || bar.getShownAt() == market) && offered(mission, market, bar.getSpecId());
    }

    static void finish(HubMissionBarEventWrapper bar) {
        var data = PortsideBarData.getInstance();
        if (data != null && data.getEvents().contains(bar)) {
            if (bar.getMission() != null) bar.abortMission();
            BarEventManager.getInstance().notifyWasInteractedWith(bar);
        }
    }

    static void finishContactMission(Stock stock) {
        // The accepted mission still owns its native market markers and registered listener.
        BarEventManager.getInstance().notifyWasInteractedWith(stock.event());
    }

    static void release(SectorAPI sector, String order) { pins(sector).remove(order); }
}

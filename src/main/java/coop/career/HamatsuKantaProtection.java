package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.BaseMarketConditionPlugin;
import com.fs.starfarer.api.impl.campaign.econ.PiracyRespite;
import com.fs.starfarer.api.impl.campaign.fleets.BaseRouteFleetManager;
import com.fs.starfarer.api.impl.campaign.fleets.EconomyFleetAssignmentAI.EconomyRouteData;
import com.fs.starfarer.api.impl.campaign.fleets.EconomyFleetRouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.KantasProtectionOneTimeFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.KantasWrathPirateActivityCause2;
import com.fs.starfarer.api.impl.campaign.intel.events.PirateBasePirateActivityCause2;
import com.fs.starfarer.api.impl.campaign.intel.events.PirateHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.StandardPirateActivityCause2;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.TimeoutTracker;
import coop.colony.CoopColonyProvenance;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;

/** Applies the stock piracy protections to the gifting player's markets in the authoritative economy. */
public final class HamatsuKantaProtection implements EveryFrameScript {
    static final String CONDITION = "coop_kanta_protection";
    private static final String GRANTS = "coop.career.hamatsuKantaProtection.v1";
    private static final String FAVORS = "kantaFavorProtection";
    private static final String ROUTE_MARK = "$coopKantaProtectedTrade";
    private final IntervalUtil check = new IntervalUtil(.18f, .22f);

    private HamatsuKantaProtection() { }

    static boolean owns(MarketAPI market, String actor) {
        return liveColony(market) && actor.equals(CoopColonyProvenance.owner(market));
    }

    private static boolean liveColony(MarketAPI market) {
        return market != null && market.isInEconomy() && market.isPlayerOwned() && !market.isPlanetConditionMarketOnly();
    }

    static boolean granted(SectorAPI sector, String actor) {
        return sector.getPersistentData().get(GRANTS) instanceof Map<?, ?> grants && grants.containsKey(actor);
    }

    static boolean protects(SectorAPI sector, MarketAPI market) {
        if (!liveColony(market)) return false;
        var owner = CoopColonyProvenance.owner(market);
        return owner != null && (granted(sector, owner) || favorGranted(sector, owner));
    }

    static void grant(SectorAPI sector, String actor, String tx) {
        CareerBoard.table(sector.getPersistentData(), "hamatsuKantaProtection").putIfAbsent(actor, tx);
        applyProtection(sector);
    }

    static boolean favorGranted(SectorAPI sector, String actor) {
        return sector.getPersistentData().get("coop.career." + FAVORS + ".v1") instanceof Map<?, ?> grants && grants.containsKey(actor);
    }

    static void grantFavor(SectorAPI sector, String actor, String tx) {
        CareerBoard.table(sector.getPersistentData(), FAVORS).putIfAbsent(actor, tx);
        applyProtection(sector);
    }

    static void revokeFavor(SectorAPI sector, String actor) {
        if (favorGranted(sector, actor) && CareerBoard.table(sector.getPersistentData(), FAVORS).remove(actor) != null)
            reconcile(sector);
    }

    private static void applyProtection(SectorAPI sector) {
        if (!sector.hasScript(HamatsuKantaProtection.class)) sector.addScript(new HamatsuKantaProtection());
        reconcile(sector);
        var event = HostileActivityEventIntel.get();
        // The stock progress counter is room-wide. Apply the one-time reduction when every colony gets respite.
        if (event != null && hasOnlyProtectedColonies(sector) && event.getFactors().stream().noneMatch(KantasProtectionOneTimeFactor.class::isInstance))
            event.addFactor(new KantasProtectionOneTimeFactor(-Global.getSettings().getInt("HA_kantaProtection")), null);
    }

    static void revoke(SectorAPI sector, String actor) {
        if (CareerBoard.table(sector.getPersistentData(), "hamatsuKantaProtection").remove(actor) != null && sector.getEconomy() != null)
            reconcile(sector);
    }

    private static boolean hasOnlyProtectedColonies(SectorAPI sector) {
        var markets = sector.getEconomy().getMarketsCopy().stream().filter(HamatsuKantaProtection::liveColony).toList();
        return !markets.isEmpty() && markets.stream().allMatch(market -> protects(sector, market));
    }

    @Override public boolean isDone() { return false; }
    @Override public boolean runWhilePaused() { return false; }

    @Override public void advance(float amount) {
        var sector = Global.getSector();
        if (sector == null || sector.getClock() == null || sector.getEconomy() == null) return;
        check.advance(sector.getClock().convertToDays(amount));
        if (check.intervalElapsed()) reconcile(sector);
    }

    static void reconcile(SectorAPI sector) {
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (protects(sector, market)) {
                if (!market.hasCondition(CONDITION)) market.addCondition(CONDITION);
                if (market.hasCondition(Conditions.PIRATE_ACTIVITY)) market.removeCondition(Conditions.PIRATE_ACTIVITY);
            } else if (market.hasCondition(CONDITION)) market.removeCondition(CONDITION);
        }

        var event = HostileActivityEventIntel.get();
        if (event != null && event.getActivityOfClass(PirateHostileActivityFactor.class) instanceof PirateHostileActivityFactor pirate) {
            var causes = pirate.getCauses();
            for (int i = 0; i < causes.size(); i++) {
                var cause = causes.get(i);
                if (cause.getClass() == StandardPirateActivityCause2.class) causes.set(i, new ColonyPresence(event));
                if (cause.getClass() == PirateBasePirateActivityCause2.class) causes.set(i, new PirateBasePressure(event));
                if (cause.getClass() == KantasWrathPirateActivityCause2.class) causes.set(i, new KantaWrath(event));
            }
            if (hasOnlyProtectedColonies(sector)) event.resetHA_EVENTIfFromFactor(pirate);
        }
        for (String key : List.of(PirateHostileActivityFactor.RAID_KEY, PirateHostileActivityFactor.SMALL_RAID_KEY)) {
            var raid = GenericRaidFGI.get(key);
            if (raid != null && !raid.isEnding() && !raid.isEnded()) {
                var targets = raid.getParams().raidParams.allowedTargets;
                if (restrictRaid(sector, targets)) raid.finish(false);
            }
        }

        TradeRoutes.install(sector);
        if (sector.getMemoryWithoutUpdate().contains(RouteManager.KEY)) {
            for (var route : RouteManager.getInstance().getRoutesForSource(EconomyFleetRouteManager.SOURCE_ID)) {
                if (route.getCustom() instanceof EconomyRouteData data && route.getActiveFleet() != null)
                    updateTradeFleet(route.getActiveFleet(), protectsTrade(sector, data));
            }
        }
    }

    static boolean restrictRaid(SectorAPI sector, List<MarketAPI> targets) {
        boolean removed = targets.removeIf(market -> protects(sector, market));
        return removed && targets.stream().noneMatch(HamatsuKantaProtection::liveColony);
    }

    static boolean protectsTrade(SectorAPI sector, EconomyRouteData route) {
        return protects(sector, route.from) || protects(sector, route.to);
    }

    static void updateTradeFleet(CampaignFleetAPI fleet, boolean protectedRoute) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null) return;
        if (protectedRoute && !memory.contains(MemFlags.FLEET_IGNORED_BY_FACTION)) {
            memory.set(MemFlags.FLEET_IGNORED_BY_FACTION, Factions.PIRATES);
            memory.set(ROUTE_MARK, true);
        } else if (!protectedRoute && memory.getBoolean(ROUTE_MARK)) {
            if (Factions.PIRATES.equals(memory.getString(MemFlags.FLEET_IGNORED_BY_FACTION)))
                memory.unset(MemFlags.FLEET_IGNORED_BY_FACTION);
            memory.unset(ROUTE_MARK);
        }
    }

    private static final class ColonyPresence extends StandardPirateActivityCause2 {
        private ColonyPresence(HostileActivityEventIntel event) { super(event); }

        @Override public MarketAPI getBiggestColony() {
            MarketAPI largest = null;
            for (var market : Misc.getPlayerMarkets(false)) {
                if (protects(Global.getSector(), market)) continue;
                if (largest == null || market.getSize() > largest.getSize()
                        || market.getSize() == largest.getSize() && market.getStabilityValue() <= largest.getStabilityValue()) largest = market;
            }
            return largest;
        }

        @Override public float getMagnitudeContribution(StarSystemAPI system) {
            if (EconomyFleetRouteManager.ENEMY_STRENGTH_CHECK_EXCLUDE_PIRATES || getProgress() <= 0) return 0f;
            var colonies = Misc.getMarketsInLocation(system, Factions.PLAYER);
            if (colonies.stream().noneMatch(market -> protects(Global.getSector(), market))) return super.getMagnitudeContribution(system);
            return (float) colonies.stream().filter(market -> !protects(Global.getSector(), market))
                    .mapToDouble(market -> Math.round(Math.max(.1f, getMagForMarket(market)) * 100f) / 100f).max().orElse(0f);
        }
    }

    private static final class PirateBasePressure extends PirateBasePirateActivityCause2 {
        private PirateBasePressure(HostileActivityEventIntel event) { super(event); }

        @Override public float getMagnitudeContribution(StarSystemAPI system) {
            var colonies = Misc.getMarketsInLocation(system, Factions.PLAYER);
            int largest = colonies.stream().mapToInt(MarketAPI::getSize).max().orElse(0);
            int vulnerable = colonies.stream().filter(market -> !protects(Global.getSector(), market))
                    .mapToInt(MarketAPI::getSize).max().orElse(0);
            if (vulnerable == 0) return 0f;
            return Math.round(super.getMagnitudeContribution(system) * vulnerable / largest * 100f) / 100f;
        }
    }

    private static final class KantaWrath extends KantasWrathPirateActivityCause2 {
        private KantaWrath(HostileActivityEventIntel event) { super(event); }

        @Override public float getMagnitudeContribution(StarSystemAPI system) {
            var sector = Global.getSector();
            if (system == null ? hasOnlyProtectedColonies(sector) : Misc.getMarketsInLocation(system, Factions.PLAYER).stream()
                    .noneMatch(market -> liveColony(market) && !protects(sector, market))) return 0f;
            return super.getMagnitudeContribution(system);
        }
    }

    /** Keep native trade route setup, loss rolls, cargo and cooldowns while scoping the pirate exception. */
    private static final class TradeRoutes extends EconomyFleetRouteManager {
        private static final VarHandle INTERVAL = field(BaseRouteFleetManager.class, "interval", IntervalUtil.class);
        private static final VarHandle COOLDOWNS = field(EconomyFleetRouteManager.class, "recentlySentTradeFleet", TimeoutTracker.class);

        static void install(SectorAPI sector) {
            if (sector.getScripts() == null || INTERVAL == null || COOLDOWNS == null) return;
            for (var script : List.copyOf(sector.getScripts())) {
                if (script.getClass() != EconomyFleetRouteManager.class) continue;
                var routes = new TradeRoutes();
                INTERVAL.set(routes, INTERVAL.get(script));
                COOLDOWNS.set(routes, COOLDOWNS.get(script));
                sector.removeScript(script);
                sector.addScript(routes);
            }
        }

        private static VarHandle field(Class<?> type, String name, Class<?> value) {
            try { return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVarHandle(type, name, value); }
            catch (ReflectiveOperationException unavailable) { return null; }
        }

        @Override protected void addRouteFleetIfPossible() {
            boolean previous = ENEMY_STRENGTH_CHECK_EXCLUDE_PIRATES;
            try { super.addRouteFleetIfPossible(); }
            finally { ENEMY_STRENGTH_CHECK_EXCLUDE_PIRATES = previous; }
        }

        @Override public MarketAPI pickDestMarket(MarketAPI from) {
            var destination = super.pickDestMarket(from);
            if (destination != null && (protects(Global.getSector(), from) || protects(Global.getSector(), destination)))
                ENEMY_STRENGTH_CHECK_EXCLUDE_PIRATES = true;
            return destination;
        }

        @Override public CampaignFleetAPI spawnFleet(RouteManager.RouteData route) {
            var fleet = super.spawnFleet(route);
            if (fleet != null && route.getCustom() instanceof EconomyRouteData data)
                updateTradeFleet(fleet, protectsTrade(Global.getSector(), data));
            return fleet;
        }
    }

    public static final class Condition extends BaseMarketConditionPlugin {
        @Override public void apply(String id) {
            if (!PiracyRespite.NEW_MODE) market.getAccessibilityMod().modifyFlat(id,
                    PiracyRespite.ACCESSIBILITY_BONUS + PiracyRespite.ACCESSIBILITY_BONUS_KANTA, getName());
        }

        @Override public void unapply(String id) { market.getAccessibilityMod().unmodifyFlat(id); }

        @Override public boolean hasCustomTooltip() { return true; }

        @Override public void createTooltipAfterDescription(TooltipMakerAPI tooltip, boolean expanded) {
            tooltip.addPara("海盗会避开为这座殖民地服务的商队。", 10f);
        }
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent;
import com.fs.starfarer.api.impl.campaign.missions.MercsOnTheRun;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopBarSync;
import coop.fleet.CoopGuestMirrorHandle;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

public final class GuestMercenaryPatrolReport {
    static final String REPORT = "MERCENARY_PATROL_REPORT";
    static final String ACK = "MERCENARY_PATROL_ACK";
    private static final String SUSPICION = "$coopMercenarySuspicion.";

    private GuestMercenaryPatrolReport() {}

    public record Purchase(String market, long seed, int fee, int count) {
        public Purchase {
            CareerBoard.word(market,160);
            if (fee <= 0 || count <= 0 || count > 100_000) throw new IllegalArgumentException("native mercenary terms");
        }

        String id() { return CareerBoard.hash(json(List.of(market,Long.toString(seed)))); }

        Map<String,Object> wire() {
            return Map.of("market",market,"seed",Long.toString(seed),"fee",fee,"count",count,"id",id());
        }

        static Purchase read(Map<String,Object> row) {
            var purchase = new Purchase((String)row.get("market"),Long.parseLong((String)row.get("seed")),
                    Math.toIntExact(((Number)row.get("fee")).longValue()),Math.toIntExact(((Number)row.get("count")).longValue()));
            if (!purchase.id().equals(row.get("id"))) throw new IllegalArgumentException("native mercenary receipt");
            return purchase;
        }
    }

    public static Purchase purchase(InteractionDialogAPI dialog, Map<String,MemoryAPI> scopes) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var local = scopes == null ? null : scopes.get(MemKeys.LOCAL);
        if (target == null || target.getMarket() == null || local == null || !"motr".equals(local.getString("$missionId"))
                || target.getMemoryWithoutUpdate() == null || !(target.getMemoryWithoutUpdate().get("$BarCMD") instanceof BarCMD bar)) return null;
        var wrapper = bar.getWrapperFor("motr");
        if (wrapper == null || !(wrapper.getMission() instanceof MercsOnTheRun mission)
                || mission.getClass() != MercsOnTheRun.class || mission.getCurrentStage() != null
                || mission.getPerson() == null || mission.getPerson() != target.getActivePerson() || mission.getPerson().getMarket() != target.getMarket()) return null;
        Long seed = CoopBarSync.readEventSeed(wrapper);
        int fee = local.getInt("$motr_price"), count = local.getInt("$motr_numberOfMarines");
        return seed == null || fee <= 0 || count <= 0 || count > 100_000 ? null : new Purchase(target.getMarket().getId(),seed,fee,count);
    }

    public static boolean wins(CampaignFleetAPI fleet, Purchase purchase, float beforeCredits, int beforeMarines) {
        return fleet != null && fleet.getCargo() != null && fleet.getCargo().getMarines() == beforeMarines + purchase.count()
                && Float.compare(fleet.getCargo().getCredits().get(),beforeCredits-purchase.fee()) == 0;
    }

    public static void recordBarClaim(SectorAPI sector, PortsideBarEvent event, String actor) {
        Long seed = mercenarySeed(event);
        if (sector != null && seed != null)
            CareerBoard.table(sector.getPersistentData(),"mercenaryPatrolBarClaims").putIfAbsent(seed.toString(),actor);
    }

    private static Long mercenarySeed(PortsideBarEvent event) {
        return event instanceof HubMissionBarEventWrapper wrapper && event.getClass() == HubMissionBarEventWrapper.class
                && "motr".equals(wrapper.getSpecId()) ? CoopBarSync.readEventSeed(wrapper) : null;
    }

    static boolean apply(SectorAPI sector, String actor, Purchase purchase, BiPredicate<String,String> docked) {
        var rows = CareerBoard.table(sector.getPersistentData(),"mercenaryPatrolReceipts");
        String previous = rows.get(purchase.id());
        if (previous != null) return previous.equals(actor);
        var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(purchase.market());
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (market == null || !market.isInEconomy() || market.getPrimaryEntity() == null
                || !docked.test(actor,market.getId()) && !NativeCareerMissions.near(fleet,market.getPrimaryEntity())) return false;
        var claims = CareerBoard.table(sector.getPersistentData(),"mercenaryPatrolBarClaims");
        String seed = Long.toString(purchase.seed());
        String claimant = claims.get(seed);
        if (claimant != null && !claimant.equals(actor)) return false;
        if (claimant == null) {
            var bar = PortsideBarData.getInstance();
            if (bar == null || bar.getEvents().stream().noneMatch(event -> Objects.equals(mercenarySeed(event),purchase.seed())))
                return false;
        }
        if (market.getContainingLocation() == null || market.getContainingLocation().getFleets() == null) return false;
        String key = suspicionKey(actor);
        for (var patrol : market.getContainingLocation().getFleets()) {
            if (!patrol.getFaction().isPlayerFaction() && Misc.isPatrol(patrol))
                patrol.getMemoryWithoutUpdate().set(key,true);
        }
        claims.putIfAbsent(seed,actor);
        rows.put(purchase.id(),actor);
        return true;
    }

    public static MarketAPI inspectionMarket(CampaignFleetAPI patrol, CampaignFleetAPI buyer, String actor,
                                             boolean transponderOn, boolean pursuing) {
        var memory = patrol.getMemoryWithoutUpdate();
        if (memory == null || actor.isBlank() || !memory.getBoolean(suspicionKey(actor))
                || !memory.getBoolean(MemFlags.MEMORY_KEY_PATROL_FLEET)
                || memory.getBoolean(MemFlags.MEMORY_KEY_PATROL_ALLOW_TOFF)
                || patrol.isStationMode() || buyer.isInHyperspace() || patrol.isHostileTo(buyer)
                || patrol.getContainingLocation() != buyer.getContainingLocation()) return null;
        MarketAPI source = Misc.getSourceMarket(patrol);
        if (source == null || !source.isInEconomy() || source.hasCondition(Conditions.FREE_PORT)
                || source.getFaction() != patrol.getFaction()
                || (!transponderOn && !source.getFaction().getCustomBoolean(Factions.CUSTOM_ALLOWS_TRANSPONDER_OFF_TRADE)))
            return null;
        if (pursuing) return source;
        if (patrol.getInteractionTarget() instanceof CampaignFleetAPI
                || (patrol.getAI() instanceof ModularFleetAIAPI ai && ai.isFleeing())
                || Misc.getDistance(buyer,patrol) > 2000f) return null;
        return Misc.findNearestLocalMarket(buyer,5000f,candidate -> !candidate.hasCondition(Conditions.FREE_PORT)
                && !candidate.getMemoryWithoutUpdate().getBoolean(suspicionKey(actor))) == source ? source : null;
    }

    public static void noteInspection(MarketAPI market, String actor, float delayDays) {
        market.getMemoryWithoutUpdate().set(suspicionKey(actor),true,delayDays);
    }

    private static String suspicionKey(String actor) {
        return SUSPICION + actor;
    }
}

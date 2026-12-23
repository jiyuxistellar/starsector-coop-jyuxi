package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel.BountyResult;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel.BountyResultType;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel.BaseBountyData;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopMarketIds;
import coop.combat.CoopStationFleetIdentity;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** The original RC8 Pather station bounty, paid after an authenticated guest victory returns. */
public final class CoopPatherBaseBounty {
    private static final String KEY = "coop.career.patherStationBountyRounds.v1";
    private static final VarHandle BOUNTY = field("bountyData", BaseBountyData.class);
    private static final VarHandle RESULT = field("result", BountyResult.class);
    private static final VarHandle ANNOUNCED = field("sentBountyUpdate", boolean.class);

    private CoopPatherBaseBounty() { }

    private static VarHandle field(String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(LuddicPathBaseIntel.class, MethodHandles.lookup())
                .findVarHandle(LuddicPathBaseIntel.class, name, type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    private static boolean active(BaseBountyData quote) {
        return quote != null && quote.bountyFaction != null && quote.bountyFaction.getId() != null
                && !quote.bountyFaction.getId().isBlank() && quote.bountyFaction.getId().length() <= 100
                && Float.isFinite(quote.baseBounty) && quote.baseBounty >= 1f && quote.baseBounty <= 100_000_000f
                && Float.isFinite(quote.repChange) && quote.repChange > 0f && quote.repChange <= 1f
                && Float.isFinite(quote.bountyDuration) && quote.bountyDuration > 0f
                && Float.isFinite(quote.bountyElapsedDays) && quote.bountyElapsedDays >= 0f
                && quote.bountyElapsedDays <= quote.bountyDuration;
    }

    private static BaseBountyData quote(LuddicPathBaseIntel intel) {
        return BOUNTY == null ? null : (BaseBountyData) BOUNTY.get(intel);
    }

    private static boolean original(SectorAPI sector, LuddicPathBaseIntel intel) {
        var base = intel.getEntity();
        return intel.getClass() == LuddicPathBaseIntel.class && intel.getMarket() != null
                && base != null && base.isAlive() && base.getId() != null && sector.getEntityById(base.getId()) == base;
    }

    static CoopRegionalBountyIntel.Offer describe(SectorAPI sector, LuddicPathBaseIntel intel) {
        if (ANNOUNCED == null || !(boolean) ANNOUNCED.get(intel) || !intel.isPlayerVisible()
                || intel.isEnded() || intel.isEnding() || !original(sector, intel)) return null;
        var quote = quote(intel);
        if (!active(quote)) return null;
        var site = intel.getEntity();
        String address = CoopMarketIds.address(intel.getMarket());
        return new CoopRegionalBountyIntel.Offer(operation(intel), CoopRegionalBountyIntel.Kind.PATHER_BASE,
                "左径基地悬赏 · " + site.getName(), quote.bountyFaction.getId(), address, quote.baseBounty,
                quote.bountyDuration - quote.bountyElapsedDays);
    }

    private static String operation(LuddicPathBaseIntel intel) {
        return CareerBoard.hash(json(List.of("patherBaseBounty", intel.getEntity().getId(), intel.getMarket().getId())));
    }

    public static void bind(SectorAPI sector, String host, String round, String actor, String target, CampaignFleetAPI station) {
        if (sector == null || host.equals(actor) || station == null || !station.isStationMode()
                || sector.getPersistentData() == null || sector.getIntelManager() == null
                || !(target.equals(CoopStationFleetIdentity.id(station)) || target.equals(station.getId()))) return;
        var save = sector.getPersistentData();
        var originalRound = CoopEncounterRounds.get(save, round);
        if (originalRound == null || !actor.equals(originalRound.authority()) || !originalRound.targets().contains(target)) return;
        var market = Misc.getStationMarket(station);
        if (market == null || !market.isInEconomy()) return;
        var intel = sector.getIntelManager().getIntel(LuddicPathBaseIntel.class);
        if (intel == null) return;
        for (var item : intel) {
            if (!(item instanceof LuddicPathBaseIntel base) || base.getMarket() != market
                    || base.isEnded() || base.isEnding() || !original(sector, base)) continue;
            if (Misc.getStationFleet(base.getEntity()) != station || !active(quote(base))) continue;
            var rows = rows(save, true);
            if (rows.size() < 512) rows.putIfAbsent(round, new LinkedHashMap<>(Map.of(
                    "host", host, "actor", actor, "target", target, "base", base, "quote", quote(base), "station", station)));
            return;
        }
    }

    public static void witness(SectorAPI sector, String host, String round, String actor, String target) {
        if (sector == null || sector.getPersistentData() == null || host.equals(actor)) return;
        var save = sector.getPersistentData();
        var rows = rows(save, false);
        var entry = rows.get(round);
        if (entry == null || entry.containsKey("proofTime") || !host.equals(entry.get("host")) || !actor.equals(entry.get("actor"))
                || !target.equals(entry.get("target")) || !(entry.get("base") instanceof LuddicPathBaseIntel base)
                || !(entry.get("quote") instanceof BaseBountyData original) || !active(original) || quote(base) != original) return;
        var site = base.getEntity();
        if (site == null) return;
        var liveStation = Misc.getStationFleet(site);
        if (liveStation != null && liveStation != entry.get("station")) return;
        var proof = CoopEncounterRounds.defeat(save, round, target);
        if (proof == null || !actor.equals(proof.authority())) return;
        if (RESULT != null && RESULT.get(base) instanceof BountyResult award && award.type == BountyResultType.END_PLAYER_BOUNTY) return;
        entry.putAll(Map.of("proofTime", proof.campaignTimestamp(), "standing", Math.max(.01f, original.repChange),
                "credits", (int) original.baseBounty, "issuer", original.bountyFaction.getId(), "operation", operation(base)));
    }

    static void advance(SectorAPI sector, String host) {
        if (sector == null || sector.getPersistentData() == null) return;
        var save = sector.getPersistentData();
        var rows = rows(save, false);
        for (var entry : List.copyOf(rows.entrySet())) {
            var row = entry.getValue();
            if (!host.equals(row.get("host"))) continue;
            String round = entry.getKey();
            if (CoopEncounterRounds.returnedDefeated(save, round)) {
                rows.remove(round);
                continue;
            }
            if (!row.containsKey("proofTime")) {
                if (row.get("base") instanceof LuddicPathBaseIntel base && (quote(base) != row.get("quote") || !active(quote(base))))
                    rows.remove(round);
                continue;
            }
            if (!CoopEncounterRounds.returnedVictorious(save, round)) continue;
            String actor = (String) row.get("actor"), target = (String) row.get("target");
            var proof = CoopEncounterRounds.defeat(save, round, target);
            if (proof == null || !proof.returnSettled() || !actor.equals(proof.authority())
                    || proof.campaignTimestamp() != ((Number) row.get("proofTime")).longValue()) continue;
            var transfers = new CareerTransfers(save, host);
            String operation = (String) row.get("operation");
            var credits = new CareerTransfers.Effect(operation + ".patherBounty", actor, "CREDITS", "", "", (int) row.get("credits"));
            var standing = PersonalStoryStanding.payload(null, (String) row.get("issuer"), (float) row.get("standing"), null);
            var reputation = new CareerTransfers.Effect(operation + ".storyrep.0", actor, PersonalStoryStanding.KIND, "", standing, 1);
            if (transfers.canQueue(credits) && transfers.canQueue(reputation)) {
                transfers.queue(credits);
                transfers.queue(reputation);
            }
            rows.remove(round);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> rows(Map<String, Object> save, boolean create) {
        if (!create && !save.containsKey(KEY)) return Map.of();
        return (Map<String, Map<String, Object>>) save.computeIfAbsent(KEY, key -> new LinkedHashMap<String, Map<String, Object>>());
    }
}

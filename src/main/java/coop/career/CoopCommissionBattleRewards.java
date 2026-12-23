package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleEntityId;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;

/** Independent guest commission credits from proven kills in a committed engagement. */
public final class CoopCommissionBattleRewards {
    private static final String TABLE = "commissionBattleKills";

    private CoopCommissionBattleRewards() {}

    /** The room host freezes native victim prices before delegated combat can alter the roster. */
    public record DelegatedTarget(String faction, Map<String, HullSize> members) {
        public DelegatedTarget {
            members = Map.copyOf(members);
        }
    }

    /** Optional issuer prices belong to the same roster snapshot as the commission prices. */
    public static final class DelegatedRewards {
        final DelegatedTarget commission;
        final Map<String, CoopRegionalBounties.Loss> victims;
        final List<CoopRegionalBounties.Quote> regional;
        final CoopCommerceRetaliation.Kind commerce;

        DelegatedRewards(DelegatedTarget commission, Map<String, CoopRegionalBounties.Loss> victims,
                                 List<CoopRegionalBounties.Quote> regional, CoopCommerceRetaliation.Kind commerce) {
            this.commission = commission;
            this.victims = victims;
            this.regional = regional;
            this.commerce = commerce;
        }
    }

    public static DelegatedRewards snapshot(SectorAPI sector, CampaignFleetAPI enemy, CampaignFleetAPI initiator) {
        var commission = snapshot(enemy);
        if (commission == null) return null;
        var members = CoopRegionalBounties.losses(enemy.getFleetData().getMembersListCopy());
        return new DelegatedRewards(commission, members, CoopRegionalBounties.quotes(sector, enemy, initiator),
                CoopCommerceRetaliation.kind(sector, enemy));
    }

    public static DelegatedTarget snapshot(CampaignFleetAPI enemy) {
        if (enemy == null || enemy.getFaction() == null || enemy.getFaction().isPlayerFaction()
                || enemy.getFleetData() == null) return null;
        String faction = enemy.getFaction().getId();
        if (faction == null || faction.isBlank()) return null;
        return new DelegatedTarget(faction, sizes(enemy.getFleetData().getMembersListCopy()));
    }

    public static void record(SectorAPI sector, CoopEncounterRounds.Casualties confirmation,
                              CampaignFleetAPI enemy, Map<FleetMemberAPI, CoopBattleEntityId> observations) {
        try {
            var settings = Global.getSettings();
            if (sector == null || settings == null || enemy == null || enemy.getFleetData() == null) return;
            float base = settings.getFloat("factionCommissionBounty");
            record(sector.getPersistentData(), confirmation, enemy.getFaction(), enemy.getFleetData().getMembersListCopy(),
                    observations, sector::getFaction, size -> base * Misc.getSizeNum(size));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCommissionBattleRewards.class, "Coop could not capture a personal commission kill receipt", ex);
        }
    }

    public static void recordRegional(SectorAPI sector, CoopEncounterRounds.Casualties confirmation,
                                      CampaignFleetAPI enemy, com.fs.starfarer.api.campaign.BattleAPI battle,
                                      Map<FleetMemberAPI, CoopBattleEntityId> observations) {
        try {
            if (sector == null || confirmation == null || enemy == null || enemy.getFleetData() == null) return;
            var quotes = CoopRegionalBounties.quotes(sector, enemy, battle.getPrimary(battle.getPlayerSideSnapshot()));
            if (quotes.isEmpty()) return;
            var originals = enemy.getFleetData().getMembersListCopy();
            if (originals == null) return;
            var exact = new TreeMap<String, CoopBattleEntityId>();
            for (var victim : originals) {
                if (victim == null || victim.getId() == null) continue;
                var player = observations.get(victim);
                if (player != null) exact.put(victim.getId(), player);
            }
            CoopRegionalBountySettlement.reserve(sector,battle,confirmation,enemy,quotes,CoopRegionalBounties.losses(originals),exact);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCommissionBattleRewards.class,"Coop could not capture the regional bounty receipt",ex);
        }
    }

    public static void observeRegionalBattle(com.fs.starfarer.api.campaign.BattleAPI battle) {
        CoopRegionalBountySettlement.observe(battle);
    }

    public static void withNativeRegionalAwards(SectorAPI sector,com.fs.starfarer.api.campaign.BattleAPI battle,Runnable nativeAction) {
        CoopRegionalBountySettlement.run(sector,battle,nativeAction);
    }

    static void record(Map<String, Object> save, CoopEncounterRounds.Casualties confirmation, FactionAPI enemy,
                       List<FleetMemberAPI> originalMembers, Map<FleetMemberAPI, CoopBattleEntityId> observations,
                       Function<String, FactionAPI> factionResolver, Function<HullSize, Float> nativeRate) {
        if (confirmation == null || originalMembers == null || observations.isEmpty()) return;
        var sizes = sizes(originalMembers);
        var exact = new TreeMap<String, CoopBattleEntityId>();
        for (var member : originalMembers) {
            if (member != null && sizes.containsKey(member.getId())) {
                var source = observations.get(member);
                if (source != null) exact.put(member.getId(), source);
            }
        }
        recordConfirmed(save, confirmation, enemy, sizes, exact, confirmation.authority(), factionResolver, nativeRate);
    }

    public static void recordDelegated(SectorAPI sector, String round, String target, DelegatedTarget enemy,
                                       String roomHost, Map<String, CoopBattleEntityId> proof) {
        try {
            var settings = Global.getSettings();
            if (sector == null || enemy == null || settings == null || proof.isEmpty()) return;
            var save = sector.getPersistentData();
            var confirmation = CoopEncounterRounds.casualties(save, round, target);
            float base = settings.getFloat("factionCommissionBounty");
            recordConfirmed(save, confirmation, sector.getFaction(enemy.faction()), enemy.members(), proof, roomHost,
                    sector::getFaction, size -> base * Misc.getSizeNum(size));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopCommissionBattleRewards.class, "Coop could not capture delegated commission kill evidence", ex);
        }
    }

    public static void recordDelegated(SectorAPI sector, String round, String target, DelegatedRewards frozen,
                                       String roomHost, Map<String,CoopBattleEntityId> proof) {
        if (sector == null || frozen == null || proof.isEmpty()) return;
        recordDelegated(sector, round, target, frozen.commission, roomHost, proof);
        var save = sector.getPersistentData();
        var confirmed = CoopEncounterRounds.casualties(save, round, target);
        CoopRegionalBounties.record(save, confirmed, CoopRegionalBounties.stillActive(sector, frozen.regional),
                frozen.victims, proof, "");
        CoopCommerceRetaliation.record(sector, confirmed, frozen.commerce, roomHost, frozen.victims, proof);
    }

    private static Map<String, HullSize> sizes(List<FleetMemberAPI> originalMembers) {
        Map<String, HullSize> result = new HashMap<>();
        var seen = new HashSet<String>();
        var repeated = new HashSet<String>();
        if (originalMembers == null) return result;
        for (var member : originalMembers) {
            if (member == null || member.getId() == null || member.getId().isBlank()) continue;
            if (!seen.add(member.getId())) repeated.add(member.getId());
            if (member.getHullSpec() == null) continue;
            var hull = member.getHullSpec().getHullSize();
            result.putIfAbsent(member.getId(), hull == null ? HullSize.DEFAULT : hull);
        }
        repeated.forEach(result::remove);
        return result;
    }

    static void recordConfirmed(Map<String, Object> save, CoopEncounterRounds.Casualties confirmation,
                                FactionAPI enemy, Map<String, HullSize> sizes, Map<String, CoopBattleEntityId> observations,
                                String roomHost, Function<String, FactionAPI> factionResolver, Function<HullSize, Float> nativeRate) {
        if (save == null || confirmation == null || enemy == null || enemy.isPlayerFaction() || observations.isEmpty()) return;
        recordEligible(save,confirmation,sizes,observations,roomHost,faction->{
            var commissioner=factionResolver.apply(faction);
            return commissioner!=null && commissioner.isHostileTo(enemy);
        },nativeRate);
    }

    static void recordEligible(Map<String,Object> save,CoopEncounterRounds.Casualties confirmation,
                               Map<String,HullSize> sizes,Map<String,CoopBattleEntityId> observations,
                               String roomHost,java.util.function.Predicate<String> hostile,Function<HullSize,Float> nativeRate) {
        var round = CoopEncounterRounds.get(save, confirmation.round());
        var frozen = CoopRoundCommissionEligibility.atVictory(save, confirmation.round(), confirmation.target());
        if (round == null || frozen == null || !round.authority().equals(confirmation.authority())
                || !frozen.authority().equals(confirmation.authority()) || frozen.timestamp() != confirmation.campaignTimestamp()
                || !Objects.equals(confirmation, CoopEncounterRounds.casualties(save, round.id(), confirmation.target()))) return;

        String key = key(confirmation);
        var journal = CareerBoard.table(save, TABLE);
        if (!journal.containsKey(key)) {
            // Hostiles and the original native hull price are read only on the world authority.
            var amounts = new TreeMap<String, Float>();
            var proven = new ArrayList<Map<String, String>>();
            for (var observation : observations.entrySet()) {
                var member = observation.getKey();
                var source = observation.getValue();
                var size = sizes.get(member);
                if (source == null || size == null || !confirmation.memberIds().contains(member)
                        || !round.players().contains(source.playerId()) || source.playerId().equals(roomHost)
                        || source.localEntityId().isBlank() || source.localEntityId().length() > 256) continue;
                proven.add(Map.of("lost", member, "player", source.playerId(), "source", source.localEntityId()));
                var contract = frozen.contracts().get(source.playerId());
                if (contract == null) continue;
                if (!hostile.test(contract.faction())) continue;
                float rate = nativeRate.apply(size);
                if (Float.isFinite(rate) && rate > 0f) amounts.merge(source.playerId(), rate, Float::sum);
            }
            if (proven.isEmpty()) return;
            var grants = new ArrayList<Map<String, Object>>();
            for (var amount : amounts.entrySet()) {
                int credits = (int) amount.getValue().floatValue();
                if (credits > 0 && credits <= 100_000_000) {
                    var contract = frozen.contracts().get(amount.getKey());
                    grants.add(Map.of("player", amount.getKey(), "contract", contract.id(), "credits", credits));
                }
            }
            journal.put(key, CoopNexCommandLedger.json(Map.of("authority", confirmation.authority(),
                    "timestamp", confirmation.campaignTimestamp(), "proof", proven, "grants", grants)));
        }
        if (confirmation.returnSettled()) queue(save, confirmation);
    }

    static void queue(Map<String, Object> save, CoopEncounterRounds.Casualties confirmation) {
        if (!(save.get("coop.career." + TABLE + ".v1") instanceof Map<?, ?> journal)) return;
        String key = key(confirmation);
        if (!(journal.get(key) instanceof String json)) return;
        try {
            var row = CoopJson.parseObject(json);
            if (!confirmation.authority().equals(row.get("authority"))
                    || ((Number) row.get("timestamp")).longValue() != confirmation.campaignTimestamp()) return;
            for (var grant : (List<?>) row.get("grants")) {
                var entry = CoopNexCommandLedger.map(grant);
                String player = (String) entry.get("player");
                String effect = "commission.kill." + CareerBoard.hash(CoopNexCommandLedger.json(List.of(key, player)));
                CareerTransfers.queue(save, new CareerTransfers.Effect(effect, player, "CREDITS", "", "",
                        ((Number) entry.get("credits")).intValue()));
            }
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopCommissionBattleRewards.class, "Coop could not queue a personal commission credit transfer", ex);
        }
    }

    private static String key(CoopEncounterRounds.Casualties confirmation) {
        return CoopNexCommandLedger.json(List.of(confirmation.round(), confirmation.target()));
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import coop.compat.CoopNexCommandLedger;
import coop.util.CoopLog;
import exerelin.campaign.intel.groundbattle.GroundBattleCampaignListener;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.groundbattle.GroundBattleRoundResolve;
import exerelin.campaign.intel.groundbattle.GroundUnit;
import exerelin.campaign.intel.invasion.InvasionIntel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/** Optional Nex 0.12.2d listener, installed only after the native compatibility check. */
final class NexGroundTurnListener implements GroundBattleCampaignListener {
    private final NexGroundDeployment deployment;
    private final java.util.Map<GroundBattleIntel,ReadyLoot> ready=new java.util.IdentityHashMap<>();

    private record ReadyLoot(GroundBattleIntel battle, int turn, MarketAPI market, String id,
                             List<NexGroundLoot.Contribution> units, List<NexGroundLoot.Spoil> cargo) { }
    private record Commodity(String id, float price) { }

    private NexGroundTurnListener(NexGroundDeployment deployment) {
        this.deployment = deployment;
    }

    static Object create(NexGroundDeployment deployment) {
        return new NexGroundTurnListener(deployment);
    }

    @Override public void reportBattleBeforeTurn(GroundBattleIntel battle, int turn) {
        deployment.observeTurn(battle, turn, true);
        observeConquest(battle);
    }

    @Override public void reportBattleAfterTurn(GroundBattleIntel battle, int turn) {
        deployment.observeTurn(battle, turn, false);
        observeConquest(battle);
        ready.remove(battle);
        if (battle.getOutcome() != null || battle.hasAnyDeployedUnits(false)) return;
        try {
            var candidate=prepare(battle,turn);
            if (candidate!=null) ready.put(battle,candidate);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not confirm guest contributors to the native ground battle", ex);
        }
    }

    private void observeConquest(GroundBattleIntel battle) {
        if (battle instanceof NexDirectConquest.Battle owned) {
            try { owned.observe(deployment.deployedLootSources(battle)); }
            catch (ReflectiveOperationException | RuntimeException ex) { CoopLog.warn(getClass(), "Cannot confirm the conquest initiator's deployed units", ex); }
        }
    }

    @Override public void reportBattleStarted(GroundBattleIntel battle) { }
    @Override public void reportPlayerJoinedBattle(GroundBattleIntel battle) { }
    @Override public void reportBattleEnded(GroundBattleIntel battle) {
        var candidate=ready.remove(battle);
        if (battle.getOutcome()==GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY) {
            try { deployment.awardAttackingPlayers(battle); }
            catch (ReflectiveOperationException | RuntimeException ex) { CoopLog.warn(getClass(),"Cannot confirm an attacking player",ex); }
        }
        if (candidate==null) return;
        if (candidate.turn() != battle.getTurnNum() || candidate.market() != battle.getMarket()
                || battle.getOutcome() != GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY) return;
        try {
            deployment.settleLoot(candidate.id(), candidate.market(), candidate.units(), candidate.cargo());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not issue guest ground battle spoils", ex);
        }
    }

    private ReadyLoot prepare(GroundBattleIntel battle, int turn) throws ReflectiveOperationException {
        var market = battle.getMarket();
        var fielded = deployment.deployedLootSources(battle);
        var sponsored = deployment.sponsoredLootSources(market);
        if (fielded.isEmpty() && sponsored.isEmpty()) return null;
        var units = new ArrayList<NexGroundLoot.Contribution>();
        double total = 0;
        double owned = 0;
        for (GroundUnit unit : battle.getSide(true).getUnits()) {
            if (!unit.isDeployed()) continue;
            double power = unit.getAttackStrength();
            if (!Double.isFinite(power) || power < 0) return null;
            if (power == 0) continue;
            total += power;
            // Stock already awards the host's own troops from its ordinary native loot pool.
            if (unit.isPlayer() || unit.isWithdrawing()) continue;
            NexGroundDeployment.LootSource source = fielded.get(unit);
            if (source == null && !battle.isNoTransfer() && !battle.isPlayerInitiated()) {
                var route = unit.getRoute();
                if (route != null) for (var order : sponsored) {
                    if (order.intel() instanceof InvasionIntel invasion && invasion.getGroundBattle() == battle
                            && invasion.getFaction() == unit.getFaction() && invasion.getTarget() == market
                            && route.getSpawner() == invasion && invasion.getRouteSourceId().equals(route.getSource())) {
                        source = new NexGroundDeployment.LootSource(order.id(), order.actor());
                        break;
                    }
                }
            }
            if (source == null) continue;
            units.add(new NexGroundLoot.Contribution(source.id(), source.actor(), power));
            owned += power;
        }
        if (units.isEmpty() || total <= 0 || !Double.isFinite(total)) return null;
        String id = CareerBoard.hash(CoopNexCommandLedger.json(List.of(market.getId(), turn,
                units.stream().map(NexGroundLoot.Contribution::source).distinct().sorted().toList())));
        return new ReadyLoot(battle, turn, market, id, List.copyOf(units), nativeSpoils(market, owned / total, id));
    }

    static List<NexGroundLoot.Spoil> nativeSpoils(MarketAPI market, double fraction, String identity) {
        var valuables = GroundBattleRoundResolve.computeInvasionValuables(market);
        UUID seed = UUID.fromString(identity);
        var random = new Random(seed.getMostSignificantBits() ^ seed.getLeastSignificantBits());
        var picker = new WeightedRandomPicker<Commodity>(random);
        int candidates = 0;
        for (var entry : valuables.entrySet().stream().sorted(Comparator.comparing(row -> row.getKey().getId())).toList()) {
            var commodity = entry.getKey();
            float price = commodity.getCommodity().getBasePrice();
            if (Float.isFinite(price) && price > 0 && Float.isFinite(entry.getValue()) && entry.getValue() > 0) {
                picker.add(new Commodity(commodity.getId(), price), entry.getValue());
                candidates++;
            }
        }
        double value = GroundBattleRoundResolve.getBaseInvasionValue(market, valuables) * fraction;
        if (!Double.isFinite(value) || value <= 0) return List.of();
        var result = new ArrayList<NexGroundLoot.Spoil>();
        int draws = Math.min(6, candidates);
        for (int i = 0; i < draws; i++) {
            var commodity = picker.pick();
            double amount = value / draws * StarSystemGenerator.getNormalRandom(random, 0.5f, 1.5f) / commodity.price();
            if (amount >= 1) result.add(new NexGroundLoot.Spoil(commodity.id(), Math.toIntExact((long) amount)));
        }
        double credits = value * 0.1 * StarSystemGenerator.getNormalRandom(random, 0.5f, 1.5f);
        if (credits >= 1) result.add(new NexGroundLoot.Spoil("", Math.toIntExact((long) credits)));
        return result;
    }
}

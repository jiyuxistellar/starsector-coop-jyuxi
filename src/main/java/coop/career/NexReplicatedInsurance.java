package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.tutorial.GalatianAcademyStipend;
import coop.combat.CoopAllyBattleOutcome;
import coop.util.CoopLog;
import exerelin.campaign.PlayerFactionStore;
import exerelin.campaign.SectorManager;
import exerelin.campaign.intel.FactionInsuranceIntel;
import exerelin.campaign.intel.InsuranceIntelV2;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsFaction;
import exerelin.utilities.StringHelper;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Apply D's actual policy to losses delivered to the owner's save without a native engagement. */
public final class NexReplicatedInsurance {
    private static final Runnable NO_CLAIMS = () -> { };

    private NexReplicatedInsurance() { }

    public static Runnable beforeLoss(SectorAPI sector, String owner, String ledger, CoopAllyBattleOutcome outcome) {
        if (sector == null || owner == null || !owner.equals(outcome.ownerPlayerId()) || outcome.destroyedMemberIds().isEmpty())
            return NO_CLAIMS;
        try {
            if (!NexInvasionReceipts.enabled(sector) || sector.getPlayerFleet() == null
                    || sector.getPlayerFleet().getBattle() != null || sector.getPlayerFleet().getFleetData() == null
                    || sector.getClock() == null || sector.getPersistentData() == null) return NO_CLAIMS;
            var claims = new Claims(sector, owner, ledger, Set.copyOf(outcome.destroyedMemberIds()),
                    NexConfig.legacyInsurance ? null : InsuranceIntelV2.getInstance(),
                    NexConfig.legacyInsurance ? legacyRate(sector) : 0);
            return () -> {
                try { claims.run(); }
                catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(NexReplicatedInsurance.class, "Unable to complete a personal Nexerelin loss claim", ex);
                }
            };
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(NexReplicatedInsurance.class, "Unable to read personal Nexerelin loss cover", ex);
            return NO_CLAIMS;
        }
    }

    private record Quote(FleetMemberAPI member, InsuranceIntelV2.InsurancePolicy policy, float amount) { }

    static final class Claims implements Runnable {
        private final SectorAPI sector;
        private final String ledger;
        private final Map<String,String> records;
        private final InsuranceIntelV2 insurer;
        private final List<Quote> quotes;

        Claims(SectorAPI sector, String owner, String loss, Set<String> lost, InsuranceIntelV2 insurer, float legacyRate) {
            this.sector = sector;
            ledger = CareerBoard.hash(owner + "\n" + loss);
            records = CareerBoard.table(sector.getPersistentData(), "nexReplicatedInsurance");
            this.insurer = insurer;
            quotes = sector.getPlayerFleet().getFleetData().getMembersListCopy().stream()
                    .filter(member -> member != null && lost.contains(member.getId()) && !member.isAlly() && !member.isFighterWing())
                    .map(member -> quote(member, legacyRate)).filter(q -> q != null && Float.isFinite(q.amount()) && q.amount() > 0).toList();
        }

        private Quote quote(FleetMemberAPI member, float legacyRate) {
            if (insurer != null) {
                var policy = insurer.getPolicies().get(member.getId());
                return policy != null && !policy.isOfficer && member.getId().equals(policy.uuId)
                        && policy.ttl > 0 ? new Quote(member, policy, policy.insuredAmount) : null;
            }
            if (legacyRate <= 0 || member.getRepairTracker() == null) return null;
            var repair = member.getRepairTracker();
            boolean fraud = Global.getSettings().getBoolean("nex_insuranceFraudCheck") && Math.round(repair.getBaseCR()*100) < 20
                    && !repair.isMothballed() && !repair.isCrashMothballed();
            return fraud ? null : new Quote(member, null, (int) member.getBaseValue() * legacyRate);
        }

        @Override public void run() {
            if (Global.getSector() != sector || quotes.isEmpty()) return;
            var fleet = sector.getPlayerFleet();
            var wallet = fleet.getCargo().getCredits();
            var present = fleet.getFleetData().getMembersListCopy();
            for (Quote quote : quotes) {
                String id = quote.member().getId();
                String receipt = ledger + "." + CareerBoard.hash(id);
                if (present.stream().anyMatch(member -> id.equals(member.getId())) || records.containsKey(receipt)) continue;
                if (quote.policy() != null && insurer.getPolicies().get(id) != quote.policy()) continue;
                try {
                    float before = wallet.get(), paid = before + quote.amount();
                    if (!Float.isFinite(before) || !Float.isFinite(paid) || paid <= before) continue;
                    InsuranceIntelV2.InsuranceClaim claim = null;
                    if (quote.policy() != null) {
                        claim = new InsuranceIntelV2.InsuranceClaim(quote.member(), quote.amount(),
                                StringHelper.getString("nex_insurance", "entryDescLost"));
                        claim.premium = quote.policy().premium;
                    }
                    records.put(receipt, "APPLYING");
                    wallet.add(quote.amount());
                    if (claim != null) {
                        insurer.getClaimsHistory().add(claim);
                        insurer.getPolicies().remove(id, quote.policy());
                        insurer.setLifetimeClaims(insurer.getLifetimeClaims() + (long) quote.amount());
                        insurer.setPremiumMultNumerator(insurer.getPremiumMultNumerator() + (long) quote.amount());
                    }
                    records.put(receipt, "APPLIED");
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(NexReplicatedInsurance.class, "Personal Nexerelin insurance receipt " + receipt, ex);
                }
            }
        }
    }

    private static float legacyRate(SectorAPI sector) {
        if (sector.getMemoryWithoutUpdate().contains("$tutStage") || NexConfig.playerInsuranceMult <= 0) return 0;
        var character = sector.getCharacterData();
        var mem = character == null ? null : character.getMemoryWithoutUpdate();
        String faction = mem != null && mem.get(PersonalCommissions.LOCAL) instanceof String personal
                ? (personal.isBlank() ? Factions.PLAYER : personal) : PlayerFactionStore.getPlayerFactionId();
        if (Factions.PLAYER.equals(faction)) {
            if (sector.getListenerManager().getListeners(GalatianAcademyStipend.class).isEmpty()) return 0;
            faction = Factions.INDEPENDENT;
        } else if (faction == null || !NexUtilsFaction.isExiInCorvus(faction) && !SectorManager.isFactionAlive(faction)) return 0;
        var underwriter = sector.getFaction(faction);
        if (underwriter == null || underwriter.isAtBest(Factions.PLAYER, RepLevel.INHOSPITABLE)) return 0;
        return NexConfig.playerInsuranceMult * (SectorManager.getManager().isHardMode() ? FactionInsuranceIntel.HARD_MODE_MULT : 1f);
    }
}

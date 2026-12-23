package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.AFavorForKanta;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;

import java.util.Map;

/** The stock search, patrols, deadline and market-loss stages, scoped to one favor. */
final class GuestKantaFavorMission extends AFavorForKanta {
    private final String pledge;
    private final String owner;
    private String confirmedOutcome;
    private float personReward;
    private float factionReward;

    GuestKantaFavorMission(String pledge, String owner) {
        this.pledge = pledge;
        this.owner = owner;
        setMissionId("affk");
    }

    @Override public boolean setGlobalReference(String reference, String inProgress) {
        return super.setGlobalReference(reference + "." + pledge, inProgress + "." + pledge);
    }

    @Override public void setStageOnMemoryFlag(Object stage, MemoryAPI memory, String flag) {
        super.setStageOnMemoryFlag(stage, memory, flag + "." + pledge);
    }

    @Override public void makeImportant(MarketAPI target, String flag, Enum... stages) {
        super.makeImportant(target, flag + "." + pledge, stages);
    }

    @Override public String getReason() { return super.getReason() + "." + pledge; }

    @Override public void preferMarketFactionNot(String... factions) {
        // The native caller queried the host's commission. The picker below uses the owner's commission.
    }

    @Override public MarketAPI pickMarket() {
        String commission = PersonalCommissions.forPlayer(Global.getSector(), owner);
        if (!commission.isEmpty()) super.preferMarketFactionNot(commission);
        return super.pickMarket();
    }

    @Override public void beginWithinHyperspaceRangeTrigger(SectorEntityToken site, float range, boolean hyperspace, Object... stages) {
        beginCustomTrigger(new OwnerInRange(owner, site, range, hyperspace), stages);
    }

    private static final class OwnerInRange implements ConditionChecker {
        private final String owner;
        private final SectorEntityToken site;
        private final float range;
        private final boolean hyperspace;

        OwnerInRange(String owner, SectorEntityToken site, float range, boolean hyperspace) {
            this.owner = owner;
            this.site = site;
            this.range = range;
            this.hyperspace = hyperspace;
        }

        @Override public boolean conditionsMet() {
            var fleet = CoopGuestMirrorHandle.current(owner);
            return NativeKantaFavor.available(fleet) && (!hyperspace || fleet.isInHyperspace())
                    && fleet.getLocationInHyperspace() != null && site.getLocationInHyperspace() != null
                    && Misc.getDistanceLY(fleet, site) < range;
        }
    }

    @Override protected boolean create(MarketAPI createdAt, boolean barEvent) {
        if (!super.create(createdAt, barEvent)) return false;
        personReward = getRepRewardSuccessPerson();
        factionReward = getRepRewardSuccessFaction();
        setNoRepChanges();
        return true;
    }

    @Override public boolean isHidden() { return true; }

    @Override public void reportTacticalBombardmentFinished(InteractionDialogAPI dialog, MarketAPI target, MarketCMD.TempData data) {
        // The stock listener observes the host's local market dialog. Guest reports arrive through the raid channel.
    }

    @Override protected void endFailureImpl(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        // The favor ledger revokes protection for the assigned captain when the mission times out.
    }

    MarketAPI target() { return market; }
    String confirmedOutcome() { return confirmedOutcome; }
    float personReward() { return personReward; }
    float factionReward() { return factionReward; }

    boolean confirm(String outcome) {
        if (confirmedOutcome == null && getCurrentStage() == Stage.BOMBARD && !isEnding() && !isEnded()) confirmedOutcome = outcome;
        return outcome.equals(confirmedOutcome);
    }

    void resume() {
        if (confirmedOutcome == null || isEnding() || isEnded()) return;
        if (getCurrentStage() == Stage.COMPLETED) {
            endSuccess(null, null);
        } else if (getCurrentStage() == Stage.BOMBARD) {
            market.getMemoryWithoutUpdate().set("$affk_completed." + pledge, true, 0f);
            checkStageChangesAndTriggers(null, null);
        }
    }

    void ensureAccepted(SectorAPI sector) {
        if (getCurrentStage() == null) {
            accept(null, null);
            return;
        }
        if (getCurrentStage() != Stage.BOMBARD || isEnding() || isEnded()) return;
        if (!sector.getIntelManager().getIntel().contains(this)) sector.getIntelManager().addIntel(this, true);
        if (!sector.getScripts().contains(this)) sector.addScript(this);
    }
}

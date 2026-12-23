package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.TriTachLoanBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.TriTachLoanIntel;
import coop.career.CoopCareerIntel;
import coop.seed.CoopSeedSync;

/** A personal copy of the active native loan keeps the stock terms, deadlines and default scripts. */
final class CoopPersonalBarLoan extends TriTachLoanIntel {
    private final String owner;
    private boolean extensionStandingApplied;

    private CoopPersonalBarLoan(TriTachLoanBarEvent event, MarketAPI market, String owner) {
        super(event, market);
        this.owner = owner;
    }

    static void accept(TriTachLoanBarEvent event, MarketAPI port, InteractionDialogAPI dialog, boolean major) {
        var sector = Global.getSector();
        String owner = CoopCareerIntel.activeLocalPlayer(sector);
        if (owner == null || event.getPerson() == null) throw new IllegalStateException("Loan participant changed");
        var loan = new CoopPersonalBarLoan(event, port, owner);
        loan.setMajorLoan(major);
        sector.getIntelManager().addIntel(loan, false, dialog.getTextPanel());
    }

    private boolean ownsLocalLoan() {
        var sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null || sector.getIntelManager() == null
                || sector.getPersistentData() == null || getPerson() == null || getPerson().getFaction() == null
                || !Factions.TRITACHYON.equals(getPerson().getFaction().getId())) return false;
        String local = CoopCareerIntel.activeLocalPlayer(sector);
        if (local == null && sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String saved) local = saved;
        return owner.equals(local) && !isEnding() && !isEnded() && sector.getIntelManager().hasIntel(this);
    }

    private boolean liveAt(InteractionDialogAPI dialog) {
        return dialog != null && dialog.getInteractionTarget() != null && dialog.getInteractionTarget().getActivePerson() == getPerson()
                && getPerson().getMemoryWithoutUpdate().get("$ttli_eventRef") == this && dialog.getInteractionTarget().getMarket() == market
                && daysRemaining > 0 && ownsLocalLoan();
    }

    @Override protected void extendLoan(InteractionDialogAPI dialog) {
        if (!wasExtended && liveAt(dialog)) super.extendLoan(dialog);
    }

    @Override protected void applyExtendLoanRepLoss(InteractionDialogAPI dialog) {
        if (!wasExtended || extensionStandingApplied || !liveAt(dialog)) return;
        extensionStandingApplied = record("extend", true, () -> super.applyExtendLoanRepLoss(dialog));
    }

    @Override protected void endWithPayment(InteractionDialogAPI dialog) {
        if (!liveAt(dialog) || loanRepaid || getEvent().getRepaymentAmount() <= 0
                || Global.getSector().getPlayerFleet().getCargo().getCredits().get() < getEvent().getRepaymentAmount()) return;
        record("repay", true, () -> super.endWithPayment(dialog));
    }

    @Override protected void endNoPayment(InteractionDialogAPI dialog) {
        if (dialog == null ? ownsLocalLoan() && daysRemaining <= 0 : liveAt(dialog))
            record("default", false, () -> super.endNoPayment(dialog));
    }

    private boolean record(String action, boolean person, Runnable original) {
        return CoopPersonalReputation.captureNativePair(Global.getSector(), owner, "loan." + getPerson().getId() + "." + action,
                person ? getPerson() : null, Factions.TRITACHYON, original);
    }
}

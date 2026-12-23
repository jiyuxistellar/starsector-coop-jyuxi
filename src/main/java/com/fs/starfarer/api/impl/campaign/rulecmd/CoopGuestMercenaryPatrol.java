package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import coop.career.CoopCareerIntel;
import coop.career.GuestMercenaryPatrolReport;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public final class CoopGuestMercenaryPatrol extends BaseCommandPlugin {
    private record Before(GuestMercenaryPatrolReport.Purchase purchase, float credits, int marines,
                          List<PatrolSuspicion> patrols) {}
    private record PatrolSuspicion(MemoryAPI memory, Object value, float expires) {
        private void restore() {
            if (value == null) memory.unset(MemFlags.PATROL_EXTRA_SUSPICION);
            else if (expires < 0f) memory.set(MemFlags.PATROL_EXTRA_SUSPICION,value);
            else memory.set(MemFlags.PATROL_EXTRA_SUSPICION,value,expires);
        }
    }
    private static final Map<InteractionDialogAPI,Before> purchases = new WeakHashMap<>();

    @Override public boolean execute(String id, InteractionDialogAPI dialog, List<Token> params, Map<String,MemoryAPI> scopes) {
        if (dialog == null || params.size() != 1) return false;
        String action = params.get(0).getString(scopes);
        if ("matches".equals(action)) return !purchases.containsKey(dialog) && GuestMercenaryPatrolReport.purchase(dialog,scopes) != null;
        var sector = Global.getSector();
        var fleet = sector == null ? null : sector.getPlayerFleet();
        if ("before".equals(action)) {
            var purchase = GuestMercenaryPatrolReport.purchase(dialog,scopes);
            if (purchase == null || fleet == null || fleet.getCargo() == null) return false;
            var patrols = new ArrayList<PatrolSuspicion>();
            var location = dialog.getInteractionTarget().getMarket().getContainingLocation();
            if (location != null && location.getFleets() != null) {
                for (var patrol : location.getFleets()) {
                    if (patrol.getFaction().isPlayerFaction() || !Misc.isPatrol(patrol)) continue;
                    var memory = patrol.getMemoryWithoutUpdate();
                    patrols.add(new PatrolSuspicion(memory,memory.get(MemFlags.PATROL_EXTRA_SUSPICION),
                            memory.getExpire(MemFlags.PATROL_EXTRA_SUSPICION)));
                }
            }
            purchases.put(dialog,new Before(purchase,fleet.getCargo().getCredits().get(),fleet.getCargo().getMarines(),patrols));
            return true;
        }
        if (!"after".equals(action)) return false;
        var before = purchases.remove(dialog);
        if (before == null) return false;
        before.patrols().forEach(PatrolSuspicion::restore);
        if (!GuestMercenaryPatrolReport.wins(fleet,before.purchase(),before.credits(),before.marines())) return false;
        CoopCareerIntel.reportGuestMercenaryPatrol(sector,before.purchase());
        return true;
    }
}

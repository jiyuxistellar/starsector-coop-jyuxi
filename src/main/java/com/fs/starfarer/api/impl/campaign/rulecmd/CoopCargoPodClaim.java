package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.CargoPods;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopWorldEntitySpawn;
import coop.compat.CoopRewardUiGuard;
import coop.net.CoopNetPump;

import java.util.List;
import java.util.Map;

/** Keeps the stock cargo panel closed while authority is deciding a shared pod claim. */
public final class CoopCargoPodClaim extends BaseCommandPlugin {
    @Override public boolean execute(String rule, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> scopes) {
        var sector = Global.getSector();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        if (sector == null || target == null || !Entities.CARGO_PODS.equals(target.getCustomEntityType())
                || target.getMemoryWithoutUpdate() == null
                || !(target.getMemoryWithoutUpdate().get(CoopWorldEntitySpawn.COOP_ENTITY_TAG) instanceof String id)
                || id.isBlank() || sector.getTransientScripts() == null) return false;
        for (var script : sector.getTransientScripts()) {
            if (script instanceof CoopNetPump pump && pump.gameplaySessionActiveForBridge()) {
                String action = params.size() == 1 ? params.get(0).getString(scopes) : "pending";
                return switch (action) {
                    case "managed" -> true;
                    case "open" -> {
                        if (!pump.holdsLocalCargoPodClaim(id)) yield false;
                        var memory = getEntityMemory(scopes);
                        memory.unset("$locked");
                        memory.unset("$trapped");
                        var before = pump.cargoPodContents(target);
                        var watched = CoopRewardUiGuard.afterLoot(dialog,
                                () -> pump.reportCargoPodRemainder(target, id, before));
                        yield new CargoPods().execute(rule, watched, Misc.tokenize("openCargo"), scopes);
                    }
                    case "pending" -> !pump.holdsLocalCargoPodClaim(id);
                    default -> false;
                };
            }
        }
        return false;
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.enc.StrandedGiveTJScript;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.Map;

/** Observes the existing stranded-fleet dialogue and records the local native award. */
public final class CoopStrandedJumpReceipt {
    private static final String TABLE = "strandedJumpReceipt";
    private static final String INITIAL = "StrandedInDeepSpace";
    private static final String FINAL = "DialogOptionSelected";
    private static final String OPTION = "strandedInDeepSpace3c";
    private static final String PENALTY = "$makeTranverseJumpCostMoreCROnce";
    private static final ThreadLocal<Boolean> STOCK = new ThreadLocal<>();

    private enum State { PENDING, APPLYING, APPLIED }

    private record Origin(String owner, String system) {}

    private record Receipt(Origin origin, State state) {
        String wire() {
            return coop.compat.CoopNexCommandLedger.json(Map.of("owner", origin.owner(), "system", origin.system(), "state", state.name()));
        }

        static Receipt read(String raw) {
            if (raw == null) return null;
            var data = CoopJson.parseObject(raw);
            return new Receipt(new Origin((String) data.get("owner"), (String) data.get("system")), State.valueOf((String) data.get("state")));
        }
    }

    private record Local(SectorAPI sector, CampaignFleetAPI fleet, RuleBasedInteractionDialogPluginImpl plugin, String owner) {
        boolean knows() { return sector.getCharacterData().getAbilities().contains(Abilities.TRANSVERSE_JUMP); }
        boolean stockAwardObserved() { return knows() && fleet.getMemoryWithoutUpdate().getBoolean(PENALTY); }
        Map<String, String> receipts() { return CareerBoard.table(sector.getPersistentData(), TABLE); }
        Receipt receipt() { return Receipt.read(receipts().get(Abilities.TRANSVERSE_JUMP)); }
        void store(Origin origin, State state) { receipts().put(Abilities.TRANSVERSE_JUMP, new Receipt(origin, state).wire()); }

        Origin strandedAt() {
            if (!sector.hasScript(StrandedGiveTJScript.class) || !(sector.getCurrentLocation() instanceof StarSystemAPI system)
                    || system != fleet.getContainingLocation() || system.getId() == null || system.getId().isBlank()
                    || system.hasTag(Tags.DO_NOT_SHOW_STRANDED_DIALOG) || system.getJumpPoints() == null) return null;
            for (var entity : system.getJumpPoints()) {
                if (!(entity instanceof JumpPointAPI jump) || jump.getDestinations() == null || !jump.getDestinations().isEmpty()) return null;
            }
            return new Origin(owner, system.getId());
        }
    }

    public static boolean rule(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (Boolean.TRUE.equals(STOCK.get())) return false;
        var option = scopes == null ? null : scopes.get(MemKeys.LOCAL);
        boolean terminal = option != null && OPTION.equals(option.getString("$option")) && !CoopSeedSync.currentLocalPlayerId().isBlank();
        if ("terminal".equals(action)) return terminal;
        var local = ownFleet(dialog, scopes);
        if (local == null) return false;
        if ("initial".equals(action)) return local.plugin().getCustom3() == null && local.strandedAt() != null;
        if ("open".equals(action)) return open(local, dialog, scopes);
        var ui = local.sector().getCampaignUI();
        return "finish".equals(action) && terminal && ui != null && ui.getCurrentInteractionDialog() == dialog && finish(local, dialog, scopes);
    }

    static boolean earned(SectorAPI sector, String owner) {
        var receipt = Receipt.read(CareerBoard.table(sector.getPersistentData(), TABLE).get(Abilities.TRANSVERSE_JUMP));
        return receipt != null && receipt.state() == State.APPLIED && receipt.origin().owner().equals(owner)
                && sector.getCharacterData() != null && sector.getCharacterData().getAbilities().contains(Abilities.TRANSVERSE_JUMP);
    }

    private static Local ownFleet(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var sector = Global.getSector();
        if (sector == null || dialog == null || scopes == null || sector.getCharacterData() == null) return null;
        var fleet = sector.getPlayerFleet();
        var player = sector.getPlayerMemoryWithoutUpdate();
        String owner = CoopSeedSync.currentLocalPlayerId();
        if (owner.isBlank() || fleet == null || fleet != dialog.getInteractionTarget() || !fleet.isAlive()
                || player == null || scopes.get(MemKeys.PLAYER) != player || scopes.get(MemKeys.LOCAL) == null
                || scopes.get(MemKeys.LOCAL) != fleet.getMemoryWithoutUpdate()
                || !(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl plugin) || plugin.getMemoryMap() != scopes
                || plugin.getCustom1() != null) return null;
        return new Local(sector, fleet, plugin, owner);
    }

    private static boolean open(Local local, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var origin = local.strandedAt();
        if (origin == null || local.plugin().getCustom3() != null) return false;
        if (!runStock(local.sector(), dialog, scopes, INITIAL, "StrandedInDeepSpaceStart")) return false;
        var saved = local.receipt();
        if (!local.knows() && !local.fleet().hasAbility(Abilities.TRANSVERSE_JUMP)
                && (saved == null || (saved.state() == State.PENDING && saved.origin().owner().equals(local.owner())))) {
            local.store(origin, State.PENDING);
            local.plugin().setCustom3(origin);
        }
        return true;
    }

    private static boolean finish(Local local, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var saved = local.receipt();
        if (!(local.plugin().getCustom3() instanceof Origin opened) || saved == null
                || !opened.equals(saved.origin()) || !opened.equals(local.strandedAt())) return false;
        if (saved.state() == State.APPLIED) return true;
        if (local.knows() || local.fleet().hasAbility(Abilities.TRANSVERSE_JUMP)) {
            if (saved.state() == State.APPLYING && local.stockAwardObserved()) local.store(opened, State.APPLIED);
            return saved.state() == State.APPLYING && local.stockAwardObserved();
        }
        local.store(opened, State.APPLYING);
        try {
            return runStock(local.sector(), dialog, scopes, FINAL, "StrandedInDeepSpace3c") && local.stockAwardObserved();
        } finally {
            if (local.stockAwardObserved()) local.store(opened, State.APPLIED);
            else if (!local.knows()) local.store(opened, State.PENDING);
        }
    }

    private static boolean runStock(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                    String trigger, String ruleId) {
        var rules = sector.getRules();
        if (rules == null) return false;
        STOCK.set(true);
        try {
            var original = rules.getBestMatching(null, trigger, dialog, scopes);
            return original != null && ruleId.equals(original.getId()) && FireBest.fire(null, dialog, scopes, trigger);
        } finally {
            STOCK.remove();
        }
    }

    private CoopStrandedJumpReceipt() {}
}

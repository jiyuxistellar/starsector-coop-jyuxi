package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.EveryFrameScript;
import java.lang.ref.WeakReference;
import com.fs.starfarer.api.campaign.CargoAPI.CargoItemType;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SpecialItemPlugin.RightClickActionHelper;
import com.fs.starfarer.api.campaign.impl.items.ShroudedHullmodItemPlugin;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.List;
import java.util.Map;

/** Local receipts around the original specimen analysis, which itself stays in the stock cargo dialog. */
public final class CoopDwellerHullmods {
    private static final String TABLE = "dwellerHullmodReceipts";
    private static final String TERMINAL_TRIGGER = "DialogOptionSelected";
    private static final ThreadLocal<Boolean> STOCK = new ThreadLocal<>();

    private record Branch(String id, String terminal, String rule) {}
    private record Origin(String owner, String hullmod) {}
    record Pending(String id, String name) {}
    private static final List<Branch> BRANCHES = List.of(
            new Branch("shrouded_mantle", "ShroudedHMM_talk6", "ShroudedHullmodItemRCMantle6"),
            new Branch("shrouded_thunderhead", "ShroudedHMTH_talk4", "ShroudedHullmodItemRCTH4"),
            new Branch("shrouded_lens", "ShroudedHML_talk5", "ShroudedHullmodItemRCL5"));

    private enum State { PENDING, APPLYING, APPLIED }

    private record Receipt(String owner, State state) {
        String wire() {
            return coop.compat.CoopNexCommandLedger.json(Map.of("owner", owner, "state", state.name()));
        }

        static Receipt read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Receipt((String) row.get("owner"), State.valueOf((String) row.get("state")));
        }
    }

    private record Analysis(SectorAPI sector, Branch branch, String owner, boolean hasSpecimen,
                            RuleBasedInteractionDialogPluginImpl plugin) {
        Map<String, String> receipts() { return CareerBoard.table(sector.getPersistentData(), TABLE); }
        boolean knows() { return CoopDwellerHullmods.knows(sector, branch); }
        Receipt receipt() { return Receipt.read(receipts().get(branch.id())); }
        void store(State state) { receipts().put(branch.id(), new Receipt(owner, state).wire()); }
    }

    public static boolean rule(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (Boolean.TRUE.equals(STOCK.get())) return false;
        var local = scopes == null ? null : scopes.get(MemKeys.LOCAL);
        String option = local == null ? null : local.getString("$option");
        boolean terminal = BRANCHES.stream().anyMatch(branch -> branch.terminal().equals(option))
                && !CoopSeedSync.currentLocalPlayerId().isBlank();
        if ("terminal".equals(action)) return terminal;
        var analysis = fromCargo(dialog, scopes);
        if ("finish".equals(action) && terminal) {
            var sector = Global.getSector();
            var ui = sector == null ? null : sector.getCampaignUI();
            if (dialog == null || ui == null || !(ui.getCurrentInteractionDialog() == dialog || CargoDialog.isOpen(sector, dialog))) return false;
            boolean applied = analysis != null && analysis.branch().terminal().equals(option)
                    && new Origin(analysis.owner(), analysis.branch().id()).equals(analysis.plugin().getCustom3())
                    && finish(analysis, dialog, scopes);
            if (!applied && dialog.getOptionPanel() != null && !dialog.getOptionPanel().hasOption("defaultLeave"))
                dialog.getOptionPanel().addOption("返回货舱", "defaultLeave");
            return applied;
        }
        if (!"begin".equals(action) || analysis == null || !analysis.hasSpecimen()
                || analysis.knows() || analysis.plugin().getCustom3() != null) return false;
        var receipt = analysis.receipt();
        if (receipt != null && !receipt.owner().equals(analysis.owner())) return false;
        if (receipt == null) analysis.store(State.PENDING);
        analysis.plugin().setCustom3(new Origin(analysis.owner(), analysis.branch().id()));
        var ui = analysis.sector().getCampaignUI();
        if (ui != null && ui.getCurrentCoreTab() == CoreUITabId.CARGO) {
            analysis.sector().removeTransientScriptsOfClass(CargoDialog.class);
            analysis.sector().addTransientScript(new CargoDialog(analysis.sector(), dialog));
        }
        return true;
    }

    // RC8's cargo popup is nested under the Cargo tab and is absent from getCurrentInteractionDialog().
    // Keep only the most recent stock analysis in that tab, and never write a UI object to the save.
    private static final class CargoDialog implements EveryFrameScript {
        private final SectorAPI sector;
        private final WeakReference<InteractionDialogAPI> dialog;

        CargoDialog(SectorAPI sector, InteractionDialogAPI dialog) {
            this.sector = sector;
            this.dialog = new WeakReference<>(dialog);
        }

        static boolean isOpen(SectorAPI sector, InteractionDialogAPI dialog) {
            var ui = sector.getCampaignUI();
            // In unpaused co-op both isShowingDialog() and getCurrentInteractionDialog()
            // may be empty while this cargo popup is visibly receiving input.
            if (ui.getCurrentCoreTab() != CoreUITabId.CARGO) return false;
            var transientScripts = sector.getTransientScripts();
            return transientScripts != null && transientScripts.stream().anyMatch(script ->
                    script instanceof CargoDialog current && current.dialog.get() == dialog && !current.isDone());
        }

        public boolean isDone() {
            var ui = sector.getCampaignUI();
            return Global.getSector() != sector || dialog.get() == null || ui == null || ui.getCurrentCoreTab() != CoreUITabId.CARGO;
        }
        public boolean runWhilePaused() { return true; }
        public void advance(float elapsed) {}
    }

    private static Analysis fromCargo(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var sector = Global.getSector();
        if (sector == null || dialog == null || scopes == null || sector.getPlayerFaction() == null || sector.getCharacterData() == null) return null;
        var fleet = sector.getPlayerFleet();
        var player = sector.getPlayerMemoryWithoutUpdate();
        String owner = CoopSeedSync.currentLocalPlayerId();
        if (owner.isEmpty() || fleet == null || fleet != dialog.getInteractionTarget() || fleet.getCargo() == null
                || player == null || scopes.get(MemKeys.PLAYER) != player
                || !(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl plugin) || plugin.getMemoryMap() != scopes
                || !(plugin.getCustom1() instanceof RightClickActionHelper helper)) return null;
        String currentItem = player.getString(ShroudedHullmodItemPlugin.SHROUDED_HULLMOD_ID);
        // Stock sets this key for zero days. The unpaused campaign can expire it while the player reads the dialog.
        String id = currentItem == null && plugin.getCustom3() instanceof Origin opened && owner.equals(opened.owner())
                ? opened.hullmod() : currentItem;
        var branch = BRANCHES.stream().filter(candidate -> candidate.id().equals(id)).findFirst().orElse(null);
        if (branch == null) return null;
        var data = new SpecialItemData(branch.id(), null);
        boolean hasSpecimen = contains(fleet.getCargo(), data)
                && helper.getNumItems(CargoItemType.SPECIAL, data) >= 1f;
        return new Analysis(sector, branch, owner, hasSpecimen, plugin);
    }

    private static boolean contains(CargoAPI cargo, SpecialItemData data) {
        return cargo != null && cargo.getQuantity(CargoItemType.SPECIAL, data) >= 1f;
    }

    static List<Pending> pending(SectorAPI sector) {
        String owner = pendingOwner(sector);
        if (owner.isBlank()) return List.of();
        var receipts = savedReceipts(sector);
        var cargo = sector.getPlayerFleet().getCargo();
        return BRANCHES.stream().filter(branch -> {
            var row = Receipt.read((String) receipts.get(branch.id()));
            return row != null && row.state() != State.APPLIED && owner.equals(row.owner())
                    && !knows(sector, branch) && contains(cargo, new SpecialItemData(branch.id(), null));
        }).map(branch -> {
            var spec = Global.getSettings() == null ? null : Global.getSettings().getHullModSpec(branch.id());
            return new Pending(branch.id(), spec == null ? branch.id() : spec.getDisplayName());
        }).toList();
    }

    static void reconcilePending(SectorAPI sector) {
        String owner = pendingOwner(sector);
        if (owner.isBlank()) return;
        var receipts = savedReceipts(sector);
        for (var branch : BRANCHES) {
            var row = Receipt.read((String) receipts.get(branch.id()));
            if (row != null && row.state() == State.APPLYING && owner.equals(row.owner()) && knows(sector, branch)) {
                CareerBoard.table(sector.getPersistentData(), TABLE).put(branch.id(), new Receipt(owner, State.APPLIED).wire());
            }
        }
    }

    private static String pendingOwner(SectorAPI sector) {
        if (sector == null || Global.getSector() != sector || sector.getPlayerFleet() == null
                || sector.getPlayerFaction() == null || sector.getCharacterData() == null) return "";
        return CoopSeedSync.currentLocalPlayerId();
    }

    private static Map<?, ?> savedReceipts(SectorAPI sector) {
        var saved = sector.getPersistentData().get("coop.career." + TABLE + ".v1");
        if (saved == null) return Map.of();
        if (saved instanceof Map<?, ?> receipts) return receipts;
        throw new IllegalStateException("invalid career save");
    }

    private static boolean knows(SectorAPI sector, Branch branch) {
        return sector.getPlayerFaction().knowsHullMod(branch.id()) || sector.getCharacterData().knowsHullMod(branch.id());
    }

    static List<String> analyzed(SectorAPI sector, String owner) {
        if (owner == null || owner.isBlank() || sector.getPlayerFaction() == null || sector.getCharacterData() == null)
            return List.of();
        var receipts = CareerBoard.table(sector.getPersistentData(), TABLE);
        return BRANCHES.stream().filter(branch -> {
            var row = Receipt.read(receipts.get(branch.id()));
            return row != null && row.owner().equals(owner) && row.state() == State.APPLIED
                    && (sector.getPlayerFaction().knowsHullMod(branch.id()) || sector.getCharacterData().knowsHullMod(branch.id()));
        }).map(Branch::id).toList();
    }

    static boolean openCargo(SectorAPI sector, String id) {
        if (pending(sector).stream().noneMatch(row -> row.id().equals(id)) || sector.getCampaignUI() == null) return false;
        sector.getCampaignUI().showCoreUITab(CoreUITabId.CARGO);
        return true;
    }

    private static boolean finish(Analysis analysis, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var receipt = analysis.receipt();
        if (receipt != null && !receipt.owner().equals(analysis.owner())) return false;
        if (receipt != null && receipt.state() == State.APPLIED) return true;
        if (analysis.knows()) {
            if (receipt != null && receipt.state() == State.APPLYING) analysis.store(State.APPLIED);
            return true;
        }
        if (!analysis.hasSpecimen()) return false;
        var rules = analysis.sector().getRules();
        if (rules == null) return false;
        STOCK.set(true);
        try {
            var nativeRule = rules.getBestMatching(null, TERMINAL_TRIGGER, dialog, scopes);
            if (nativeRule == null || !analysis.branch().rule().equals(nativeRule.getId())) return false;
            analysis.store(State.APPLYING);
            var player = analysis.sector().getPlayerMemoryWithoutUpdate();
            String nativeKey = ShroudedHullmodItemPlugin.SHROUDED_HULLMOD_ID;
            boolean restore = player.getString(nativeKey) == null;
            if (restore) player.set(nativeKey, analysis.branch().id(), 0f);
            try {
                return FireBest.fire(null, dialog, scopes, TERMINAL_TRIGGER) && analysis.knows();
            } finally {
                if (restore && analysis.branch().id().equals(player.getString(nativeKey))) player.unset(nativeKey);
            }
        } finally {
            STOCK.remove();
            var observed = analysis.receipt();
            if (observed != null && observed.state() == State.APPLYING && observed.owner().equals(analysis.owner()) && analysis.knows()) {
                analysis.store(State.APPLIED);
            }
        }
    }

    private CoopDwellerHullmods() {}
}

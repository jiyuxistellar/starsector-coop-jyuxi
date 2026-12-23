package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BaseCustomProductionPickerDelegateImpl;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.FactionProductionAPI;
import com.fs.starfarer.api.campaign.FactionProductionAPI.ProductionItemType;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SpecialItemPlugin.RightClickActionHelper;
import com.fs.starfarer.api.campaign.impl.items.ShroudedSubstratePlugin;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.DwellerCMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import coop.seed.CoopSeedSync;
import coop.util.CoopLog;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static com.fs.starfarer.api.campaign.CargoAPI.CargoItemType.SPECIAL;
import static com.fs.starfarer.api.campaign.CargoAPI.CargoItemType.WEAPONS;

/** The native cargo grid is the source of both the material and the resulting weapons. */
public final class CoopSubstrateAssembly {
    private static final String OPEN = "ShroudedSubstrateRightClick";
    private static final String SELECT = "DialogOptionSelected";
    private static final String AVAIL = ShroudedSubstratePlugin.SHROUDED_SUBSTRATE_AVAILABLE;
    private static final String KNOWS = ShroudedSubstratePlugin.PLAYER_CAN_MAKE_WEAPONS;
    private static final SpecialItemData SUBSTRATE = new SpecialItemData(Items.SHROUDED_SUBSTRATE, null);
    private static final ThreadLocal<Boolean> STOCK = new ThreadLocal<>();

    public static boolean rule(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (Boolean.TRUE.equals(STOCK.get())) return false;
        var sector = Global.getSector();
        String owner = CoopSeedSync.currentLocalPlayerId();
        if (sector == null || owner.isBlank() || scopes == null || dialog == null) return false;
        if ("enabled".equals(action)) return true;
        if (!(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl plugin) || plugin.getMemoryMap() != scopes)
            return false;
        if ("open".equals(action)) return open(sector, owner, dialog, scopes, plugin);
        if (!(plugin.getCustom3() instanceof Popup popup)) return false;
        if ("inPopup".equals(action)) return popup.current(dialog);
        if ("close".equals(action)) {
            popup.closed = true;
            return stock(sector, dialog, scopes, SELECT, null);
        }
        if (!popup.current(dialog) || popup.quantity() < 1f) {
            unavailable(dialog);
            return false;
        }
        popup.refresh();
        if ("analyze".equals(action)) {
            var local = scopes.get(MemKeys.LOCAL);
            if (local == null || !local.getBoolean("$saidWeaponized")) return false;
            if (popup.player.getBoolean(KNOWS)) return FireBest.fire(null, dialog, scopes, "SubstrateWeaponsPicked");
            return stock(sector, dialog, scopes, SELECT, "shroudedSubstrateOptSelF");
        }
        if ("picker".equals(action) && popup.player.getBoolean(KNOWS)) {
            var picker = new Picker(popup);
            popup.picker = picker;
            dialog.showCustomProductionPicker(picker);
            return true;
        }
        return false;
    }

    private static boolean open(SectorAPI sector, String owner, InteractionDialogAPI dialog,
                                Map<String, MemoryAPI> scopes, RuleBasedInteractionDialogPluginImpl plugin) {
        var fleet = sector.getPlayerFleet();
        var player = sector.getPlayerMemoryWithoutUpdate();
        if (fleet == null || dialog.getInteractionTarget() != fleet || player == null || scopes.get(MemKeys.PLAYER) != player
                || !(plugin.getCustom1() instanceof RightClickActionHelper helper) || sector.getCampaignUI() == null)
            return false;
        var popup = new Popup(sector, owner, fleet, player, dialog, helper);
        if (!popup.isShown() || popup.quantity() < 1f) {
            unavailable(dialog);
            return false;
        }
        plugin.setCustom3(popup);
        sector.removeTransientScriptsOfClass(Popup.class);
        sector.addTransientScript(popup);
        popup.refresh();
        return stock(sector, dialog, scopes, OPEN, player.getBoolean(KNOWS)
                ? "shroudedSubstrateWasAnalyzed" : "shroudedSubstrateBegin");
    }

    private static boolean stock(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                 String trigger, String expected) {
        STOCK.set(true);
        try {
            if (expected != null) {
                var rule = sector.getRules().getBestMatching(null, trigger, dialog, scopes);
                if (rule == null || !expected.equals(rule.getId())) return false;
            }
            return FireBest.fire(null, dialog, scopes, trigger);
        } finally {
            STOCK.remove();
        }
    }

    private static void unavailable(InteractionDialogAPI dialog) {
        dialog.getTextPanel().addPara("本次渊幕基质操作已失效。请从当前货舱重新打开。");
        if (!dialog.getOptionPanel().hasOption("defaultLeave"))
            dialog.getOptionPanel().addOption("返回货舱", "defaultLeave");
    }

    private static final class Popup implements EveryFrameScript {
        final SectorAPI sector;
        final String owner;
        final CampaignFleetAPI fleet;
        final MemoryAPI player;
        final RightClickActionHelper cargo;
        final CoreUITabId tab;
        final WeakReference<InteractionDialogAPI> dialog;
        final WeakReference<InteractionDialogAPI> parent;
        final boolean hadParent;
        Picker picker;
        boolean closed;

        Popup(SectorAPI sector, String owner, CampaignFleetAPI fleet, MemoryAPI player,
              InteractionDialogAPI dialog, RightClickActionHelper cargo) {
            this.sector = sector;
            this.owner = owner;
            this.fleet = fleet;
            this.player = player;
            this.dialog = new WeakReference<>(dialog);
            this.cargo = cargo;
            var ui = sector.getCampaignUI();
            tab = ui.getCurrentCoreTab();
            var outer = ui.getCurrentInteractionDialog();
            parent = new WeakReference<>(outer);
            hadParent = outer != null;
        }

        // Supply the quantity from the actual stock grid. A paid storage grid is player-owned too.
        float quantity() { return cargo.getNumItems(SPECIAL, SUBSTRATE); }
        void refresh() { player.set(AVAIL, (int) quantity(), 0f); }
        boolean isShown() {
            var ui = sector.getCampaignUI();
            var current = dialog.get();
            if (ui == null || current == null || closed) return false;
            var outer = ui.getCurrentInteractionDialog();
            return outer == current || outer == parent.get() && ui.getCurrentCoreTab() == tab
                    && (hadParent ? outer != null : tab == CoreUITabId.CARGO);
        }

        boolean current(InteractionDialogAPI view) {
            var scripts = sector.getTransientScripts();
            return view == dialog.get() && !isDone() && scripts != null && scripts.contains(this)
                    && view.getInteractionTarget() == fleet && view.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl plugin
                    && plugin.getCustom1() == cargo && plugin.getCustom3() == this;
        }

        @Override public boolean isDone() {
            return Global.getSector() != sector || sector.getPlayerFleet() != fleet
                    || sector.getPlayerMemoryWithoutUpdate() != player || !owner.equals(CoopSeedSync.currentLocalPlayerId()) || !isShown();
        }
        @Override public boolean runWhilePaused() { return true; }
        @Override public void advance(float amount) {}
    }

    private static final class Picker extends BaseCustomProductionPickerDelegateImpl {
        private final Popup popup;
        private final int available;
        private final Map<String, Integer> recipes = new LinkedHashMap<>();
        private boolean submitted;

        Picker(Popup popup) {
            this.popup = popup;
            available = (int) popup.quantity();
            for (var spec : Global.getSettings().getAllWeaponSpecs()) {
                int cost = DwellerCMD.getSubstrateCost(spec);
                if (cost > 0 && cost <= available) recipes.put(spec.getWeaponId(), cost);
            }
        }

        @Override public Set<String> getAvailableFighters() { return Set.of(); }
        @Override public Set<String> getAvailableShipHulls() { return Set.of(); }
        @Override public Set<String> getAvailableWeapons() { return new LinkedHashSet<>(recipes.keySet()); }
        @Override public float getMaximumValue() { return available; }
        @Override public boolean withQuantityLimits() { return false; }
        @Override public boolean isUseCreditSign() { return false; }
        @Override public String getWeaponColumnNameOverride() { return "Weapon"; }
        @Override public String getNoMatchingBlueprintsLabelOverride() { return "No matching weapons"; }
        @Override public String getMaximumOrderValueLabelOverride() { return "Shrouded Substrate available"; }
        @Override public String getCurrentOrderValueLabelOverride() { return "Shrouded Substrate required"; }
        @Override public String getItemGoesOverMaxValueStringOverride() { return "Not enough Shrouded Substrate"; }
        @Override public String getCustomOrderLabelOverride() { return "Weapon assembly"; }
        @Override public String getNoProductionOrdersLabelOverride() { return "No assembly orders"; }
        @Override public int getCostOverride(Object item) {
            return item instanceof WeaponSpecAPI spec ? DwellerCMD.getSubstrateCost(spec) : -1;
        }

        @Override public void notifyProductionSelected(FactionProductionAPI production) {
            var dialog = popup.dialog.get();
            if (submitted || popup.picker != this || dialog == null || !popup.current(dialog)
                    || !popup.player.getBoolean(KNOWS)) return;
            submitted = true;
            if (production == null || production.getCurrent() == null) return;
            var order = new LinkedHashMap<String, Integer>();
            long cost = 0;
            for (var item : production.getCurrent()) {
                if (item == null || item.getType() != ProductionItemType.WEAPON || item.getQuantity() <= 0) return;
                var price = recipes.get(item.getSpecId());
                if (price == null) return;
                cost += (long) price * item.getQuantity();
                if (cost > available || cost > popup.quantity()) {
                    unavailable(dialog);
                    return;
                }
                order.merge(item.getSpecId(), item.getQuantity(), Integer::sum);
            }
            if (cost == 0 || cost != production.getTotalCurrentCost()) return;
            if (!transact(popup.cargo, popup.quantity(), (int) cost, order)) {
                unavailable(dialog);
                return;
            }
            popup.refresh();
            order.forEach((id, quantity) -> AddRemoveCommodity.addWeaponGainText(id, quantity, dialog.getTextPanel()));
            var plugin = (RuleBasedInteractionDialogPluginImpl) dialog.getPlugin();
            FireBest.fire(null, dialog, plugin.getMemoryMap(), "SubstrateWeaponsPicked");
            Global.getSoundPlayer().playUISound("ui_cargo_machinery_drop", 1f, 1f);
        }
    }

    private static boolean transact(RightClickActionHelper cargo, float before, int cost, Map<String, Integer> weapons) {
        var original = new LinkedHashMap<String, Float>();
        weapons.keySet().forEach(id -> original.put(id, cargo.getNumItems(WEAPONS, id)));
        try {
            cargo.removeFromClickedStackFirst(cost);
            if (cargo.getNumItems(SPECIAL, SUBSTRATE) != before - cost)
                throw new IllegalStateException("Substrate debit did not match the order");
            weapons.forEach((id, units) -> {
                cargo.addItems(WEAPONS, id, units);
                if (cargo.getNumItems(WEAPONS, id) != original.get(id) + units)
                    throw new IllegalStateException("Weapon delivery did not match the order");
            });
            return true;
        } catch (RuntimeException failure) {
            original.forEach((id, amount) -> {
                float added = cargo.getNumItems(WEAPONS, id) - amount;
                if (added > 0) cargo.removeFromAnyStack(WEAPONS, id, (int) added);
            });
            float spent = before - cargo.getNumItems(SPECIAL, SUBSTRATE);
            if (spent > 0) cargo.addItems(SPECIAL, SUBSTRATE, spent);
            CoopLog.warn(CoopSubstrateAssembly.class, "Could not assemble the stock cargo order", failure);
            return false;
        }
    }

    private CoopSubstrateAssembly() {}
}

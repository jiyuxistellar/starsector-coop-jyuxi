package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import coop.campaign.CoopPersonalReputation;
import coop.campaign.CoopStoryChainGate;
import coop.career.CareerTradeReceipts;
import coop.seed.CoopSeedSync;
import coop.util.CoopLog;

import java.util.TreeMap;
import java.util.UUID;

/** Observes the native picker commit in the acting player's campaign. */
public final class CoopAICoreTurnInDialog {
    private CoopAICoreTurnInDialog() {}

    public static InteractionDialogAPI wrap(InteractionDialogAPI dialog) {
        var sector = Global.getSector();
        String player = CoopSeedSync.currentLocalPlayerId();
        if (player.isEmpty() || sector == null || sector.getPlayerFleet() == null) return dialog;
        var entity = dialog.getInteractionTarget();
        var person = entity == null ? null : entity.getActivePerson();
        var faction = person == null ? null : person.getFaction();
        if (faction == null) return dialog;
        var wallet = sector.getPlayerFleet().getCargo();
        return new CoopRewardDialog(dialog) {
            @Override
            public void showCargoPickerDialog(String title, String ok, String cancel, boolean exit, float width,
                                              CargoAPI initial, CargoPickerListener callback) {
                super.showCargoPickerDialog(title, ok, cancel, exit, width, initial,
                        receiptObserver(sector, player, dialog, entity, person, faction, wallet, callback));
            }
        };
    }

    private static CargoPickerListener receiptObserver(SectorAPI sector, String player, InteractionDialogAPI dialog,
            SectorEntityToken target, PersonAPI officer, FactionAPI payor, CargoAPI wallet, CargoPickerListener nativePicker) {
        return new CargoPickerListener() {
            private final String receipt = UUID.randomUUID().toString();
            private boolean completed;

            @Override public void pickedCargo(CargoAPI selected) {
                if (completed) return;
                completed = true;
                var ui = sector.getCampaignUI();
                if (Global.getSector() != sector || !player.equals(CoopSeedSync.currentLocalPlayerId())
                        || sector.getPlayerFleet() == null || sector.getPlayerFleet().getCargo() != wallet
                        || ui == null || !CoopFleetInteractionDialogWrapper.matchesNativeCallback(ui.getCurrentInteractionDialog(), dialog)
                        || dialog.getInteractionTarget() != target || target.getActivePerson() != officer || officer.getFaction() != payor
                        || !validSelection(selected)) return;
                var amounts = CareerTradeReceipts.selectedCores(selected);
                var before = new TreeMap<String, Float>();
                amounts.forEach((id, quantity) -> before.put(id, wallet.getCommodityQuantity(id)));
                float balance = wallet.getCredits().get();
                if (amounts.entrySet().stream().anyMatch(item -> {
                    float stock = before.get(item.getKey());
                    return !Float.isFinite(stock) || stock < item.getValue() || stock - item.getValue() == stock;
                })) return;
                // Exact native rate. The observed credit and commodity delta is still the receipt.
                float expectedCredits = Math.max(0f, expectedCredits(selected, payor));
                if (!Float.isFinite(expectedCredits) || !Float.isFinite(balance + expectedCredits)) return;
                try {
                    var memory = sector.getMemoryWithoutUpdate();
                    if (memory != null && memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) {
                        CoopPersonalReputation.captureNativeCoreTurnIn(sector, player, officer, () -> nativePicker.pickedCargo(selected));
                    } else nativePicker.pickedCargo(selected);
                } finally {
                    try {
                        boolean debited = amounts.entrySet().stream().allMatch(item -> Float.compare(
                                wallet.getCommodityQuantity(item.getKey()),
                                before.get(item.getKey()) - item.getValue()) == 0);
                        float actualBalance = wallet.getCredits().get();
                        if (debited && Float.compare(actualBalance, balance + expectedCredits) == 0) {
                            CareerTradeReceipts.coreTurnIn(sector, player, receipt, payor.getId(), amounts,
                                    actualBalance - balance);
                        }
                    } catch (RuntimeException | LinkageError error) {
                        CoopLog.warn(CoopAICoreTurnInDialog.class, "Could not record native AI core receipt", error);
                    }
                }
            }

            @Override public void cancelledCargoSelection() {
                if (completed) return;
                completed = true;
                nativePicker.cancelledCargoSelection();
            }

            @Override public void recreateTextPanel(TooltipMakerAPI panel, CargoAPI selected,
                    CargoStackAPI picked, boolean from, CargoAPI combined) {
                nativePicker.recreateTextPanel(panel, selected, picked, from, combined);
            }
        };
    }

    private static boolean validSelection(CargoAPI selected) {
        return selected != null && !selected.isEmpty() && selected.getStacksCopy().stream().allMatch(stack -> {
            var spec = stack.getResourceIfResource();
            return stack.isCommodityStack() && spec != null && Commodities.AI_CORES.equals(spec.getDemandClass())
                    && spec.getId().equals(stack.getData()) && Float.isFinite(stack.getSize()) && stack.getSize() > 0f;
        });
    }

    private static float expectedCredits(CargoAPI selected, FactionAPI payor) {
        float credits = 0;
        for (var stack : selected.getStacksCopy()) {
            CommoditySpecAPI spec = stack.getResourceIfResource();
            if (spec != null && Commodities.AI_CORES.equals(spec.getDemandClass())) {
                credits += spec.getBasePrice() * stack.getSize();
            }
        }
        return credits * payor.getCustomFloat("AICoreValueMult");
    }
}

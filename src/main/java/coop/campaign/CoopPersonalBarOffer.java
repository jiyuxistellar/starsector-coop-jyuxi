package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BaseGetCommodityBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.CorruptPLClerkSuppliesBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DiktatLobsterBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.LuddicCraftBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.LuddicFarmerBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.PlanetaryShieldBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.QuartermasterCargoSwapBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.ScientistAICoreBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.ScientistAICoreIntel;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.TriTachLoanBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.TriTachMajorLoanBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.historian.DonationOffer;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.historian.HistorianBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.historian.HistorianData;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.career.CoopCareerIntel;
import coop.career.WreckLootReceipts;
import coop.compat.CoopRewardUiGuard;
import coop.handshake.CoopChecksum;
import coop.seed.CoopSeedSync;
import coop.util.CoopLog;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static com.fs.starfarer.api.impl.campaign.intel.bar.events.BaseGetCommodityBarEvent.OPTION_CONFIRM;

/** One acceptance of a replenishable native bar offer per seat and host offer seed. */
public final class CoopPersonalBarOffer {
    private static final String KEY = "coop.barPersonalAcceptances.v1";
    private static final String CACHE_OWNER = "$coopScientistCacheOwner";
    private static final String CACHE_CAMPAIGN = "$coopScientistCacheCampaign";
    private static final String CACHE_SEED = "$coopScientistCacheSeed";
    private static final Set<String> KINDS = Set.of("CorruptPLClerkSuppliesBarEvent", "DiktatLobsterBarEvent",
            "LuddicCraftBarEvent", "LuddicFarmerBarEvent", "QuartermasterCargoSwapBarEvent",
            "TriTachLoanBarEvent", "TriTachMajorLoanBarEvent", "ScientistAICoreBarEvent",
            "PlanetaryShieldBarEvent", "HistorianBarEvent");

    private CoopPersonalBarOffer() { }

    static PortsideBarEvent create(CoopMissionBoardSync.Entry entry) {
        if (!entry.missionId().equals(entry.eventKind()) || entry.contentSeed() == 0L) return null;
        return switch (entry.eventKind()) {
            case "CorruptPLClerkSuppliesBarEvent" -> new Clerk();
            case "DiktatLobsterBarEvent" -> new Lobster();
            case "LuddicCraftBarEvent" -> new Craft();
            case "LuddicFarmerBarEvent" -> new Farmer();
            case "QuartermasterCargoSwapBarEvent" -> new Quartermaster();
            case "TriTachLoanBarEvent" -> new Loan();
            case "TriTachMajorLoanBarEvent" -> new MajorLoan();
            case "ScientistAICoreBarEvent" -> new Scientist();
            case "PlanetaryShieldBarEvent" -> new ShieldTip();
            case "HistorianBarEvent" -> new Historian();
            default -> null;
        };
    }

    private interface Personal { }

    // Bar watchers can be defined by a different engine script loader.
    // Only expose read-only classifications across that boundary.
    public static boolean isPersonal(PortsideBarEvent event) { return event instanceof Personal; }
    public static boolean isKind(String id) { return id != null && KINDS.contains(id); }

    private static void confirm(BaseGetCommodityBarEvent event, InteractionDialogAPI dialog, BooleanSupplier canPay,
                                Runnable nativeConfirm) {
        confirm(event, event.getMarket(), dialog, canPay, nativeConfirm);
    }

    private static boolean atOffer(PortsideBarEvent event, MarketAPI market, InteractionDialogAPI dialog) {
        var sector = Global.getSector();
        if (sector == null || dialog == null || dialog.getTextPanel() == null || market == null
                || !market.isInEconomy() || dialog.getInteractionTarget() == null || dialog.getInteractionTarget().getMarket() != market
                || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != dialog) return false;
        var pool = PortsideBarData.getInstance();
        return pool != null && pool.getEvents().stream().anyMatch(candidate -> candidate == event);
    }

    private static void confirm(PortsideBarEvent event, MarketAPI market, InteractionDialogAPI dialog, BooleanSupplier eligible,
                                Runnable nativeConfirm) {
        var sector = Global.getSector();
        Long seed = CoopBarSync.readEventSeed(event);
        String actor = CoopCareerIntel.activeLocalPlayer(sector);
        String campaign = CoopSeedSync.currentCampaignId();
        if (dialog == null || dialog.getTextPanel() == null) return;
        if (actor == null || campaign.isBlank() || seed == null || seed == 0L || !atOffer(event, market, dialog)) {
            dialog.getTextPanel().addPara("酒馆报价已变化，请返回酒馆重新选择。");
            return;
        }
        if (!eligible.getAsBoolean()) {
            dialog.getTextPanel().addPara("本人的货物、余额或接受条件已变化。");
            return;
        }
        if (!once(sector.getPersistentData(), campaign, actor, event.getBarEventId(), seed, nativeConfirm))
            dialog.getTextPanel().addPara("这份报价已经处理或正在核对，请返回酒馆。");
    }

    @SuppressWarnings("unchecked")
    static boolean once(Map<String, Object> save, String campaign, String owner, String offer, long seed, Runnable nativeConfirm) {
        String key = receiptKey(campaign, owner, offer, seed);
        var receipts = (Map<String, String>) save.computeIfAbsent(KEY, ignored -> new LinkedHashMap<String, String>());
        if (receipts.containsKey(key) || receipts.size() >= 16384) return false;
        receipts.put(key, "STARTED");
        nativeConfirm.run();
        receipts.put(key, "DONE");
        return true;
    }

    static boolean consumed(Map<String, Object> save, String campaign, String owner, String offer, long seed) {
        String key = receiptKey(campaign, owner, offer, seed);
        return save.get(KEY) instanceof Map<?, ?> receipts && receipts.containsKey(key);
    }

    private static String receiptKey(String campaign, String owner, String offer, long seed) {
        return CoopChecksum.sha256Text(campaign + "\n" + owner + "\n" + offer + "\n" + seed);
    }

    public static boolean salvageScientistCache(InteractionDialogAPI dialog, Map<String, MemoryAPI> memories, boolean keepCore) {
        var sector = Global.getSector();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        String owner = CoopCareerIntel.activeLocalPlayer(sector);
        if (owner == null || target == null || target.getMemoryWithoutUpdate() == null || !target.isAlive()
                || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || sector.getPlayerFleet() == null || target.getContainingLocation() == null
                || target.getContainingLocation() != sector.getPlayerFleet().getContainingLocation()) return false;
        String campaign = CoopSeedSync.currentCampaignId();
        var memory = target.getMemoryWithoutUpdate();
        long seed = memory.getLong(CACHE_SEED);
        if (campaign.isBlank() || !campaign.equals(memory.getString(CACHE_CAMPAIGN))
                || !owner.equals(memory.getString(CACHE_OWNER)) || seed == 0L
                || !(memory.get("$saic_eventRef") instanceof ScientistAICoreIntel intel)
                || intel.isEnding() || intel.isEnded() || intel.getMapLocation(null) != target
                || !consumed(sector.getPersistentData(), campaign, owner, "ScientistAICoreBarEvent", seed)) return false;
        return settleScientistCache(sector, dialog, memories, intel, campaign, owner, seed, keepCore);
    }

    static boolean settleScientistCache(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> memories,
                                        ScientistAICoreIntel intel, String campaign, String owner, long seed,
                                        boolean keepCore) {
        String offer = "ScientistAICoreCache";
        String key = receiptKey(campaign, owner, offer, seed);
        String site = "scientist-cache-" + key;
        String nonce = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        if (WreckLootReceipts.captured(sector, owner, site, nonce)) return false;

        var close = new ArrayList<Runnable>(1);
        var wrapped = CoopRewardUiGuard.escrowLoot(dialog, null,
                cargo -> cargo != null && (cargo.isEmpty() || WreckLootReceipts.capture(sector, owner, site, nonce, cargo)),
                close::add);
        try {
            if (!once(sector.getPersistentData(), campaign, owner, offer, seed, () -> {
                try {
                    intel.callEvent("coopScientistCache", wrapped,
                            List.of(new Token(keepCore ? "genLootWithCore" : "genLootNoCore", TokenType.LITERAL)), memories);
                } catch (RuntimeException | LinkageError interrupted) {
                    if (close.isEmpty()) throw interrupted;
                    CoopLog.warn(CoopPersonalBarOffer.class, "Native scientist aftermath interrupted after salvage", interrupted);
                }
            })) return false;
        } catch (RuntimeException | LinkageError interrupted) {
            CoopLog.warn(CoopPersonalBarOffer.class, "Native scientist salvage requires readback", interrupted);
            return false;
        }
        // The stock no-core branch can use the cache location after showing its loot.
        for (var finish : close) {
            try {
                finish.run();
            } catch (RuntimeException | LinkageError interrupted) {
                CoopLog.warn(CoopPersonalBarOffer.class, "Native scientist salvage panel interrupted after capture", interrupted);
                Misc.fadeAndExpire(dialog.getInteractionTarget());
                if (!intel.isEnding() && !intel.isEnded()) {
                    sector.addScript(intel);
                    intel.endAfterDelay();
                }
            }
        }
        if (!close.isEmpty() && WreckLootReceipts.captured(sector, owner, site, nonce))
            sector.getCampaignUI().addMessage("科研打捞物资已保存，可在联机生涯情报领取。");
        return true;
    }

    private static final class Clerk extends CorruptPLClerkSuppliesBarEvent implements Personal {
        @Override public String getBarEventId() { return "CorruptPLClerkSuppliesBarEvent"; }
        @Override public void optionSelected(String text, Object option) {
            if (!OPTION_CONFIRM.equals(option)) super.optionSelected(text, option);
            else confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
        }
    }

    private static final class Lobster extends DiktatLobsterBarEvent implements Personal {
        @Override public String getBarEventId() { return "DiktatLobsterBarEvent"; }
        @Override public void optionSelected(String text, Object option) {
            if (!OPTION_CONFIRM.equals(option)) super.optionSelected(text, option);
            else confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
        }
    }

    private static final class Craft extends LuddicCraftBarEvent implements Personal {
        @Override public String getBarEventId() { return "LuddicCraftBarEvent"; }
        @Override public void optionSelected(String text, Object option) {
            if (!OPTION_CONFIRM.equals(option)) super.optionSelected(text, option);
            else confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
        }
    }

    private static final class Farmer extends LuddicFarmerBarEvent implements Personal {
        @Override public String getBarEventId() { return "LuddicFarmerBarEvent"; }
        @Override public void optionSelected(String text, Object option) {
            if (!OPTION_CONFIRM.equals(option)) super.optionSelected(text, option);
            else confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
        }
    }

    private static final class Quartermaster extends QuartermasterCargoSwapBarEvent implements Personal {
        @Override public String getBarEventId() { return "QuartermasterCargoSwapBarEvent"; }
        @Override protected boolean canAccept() {
            var fleet = Global.getSector().getPlayerFleet();
            return super.canAccept() && fleet != null && playerGiveCommodity != null && playerGiveQuantity > 0
                    && fleet.getCargo().getCommodityQuantity(playerGiveCommodity) >= playerGiveQuantity;
        }
        @Override public void optionSelected(String text, Object option) {
            if (!OPTION_CONFIRM.equals(option)) super.optionSelected(text, option);
            else confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
        }
    }

    private static final class Loan extends TriTachLoanBarEvent implements Personal {
        @Override public String getBarEventId() { return "TriTachLoanBarEvent"; }
        @Override protected void createIntel() { CoopPersonalBarLoan.accept(this, market, dialog, false); }
        @Override public void optionSelected(String text, Object option) {
            if (OPTION_CONFIRM.equals(option)) confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
            else super.optionSelected(text, option);
        }
    }

    private static final class MajorLoan extends TriTachMajorLoanBarEvent implements Personal {
        @Override public String getBarEventId() { return "TriTachMajorLoanBarEvent"; }
        @Override protected void createIntel() { CoopPersonalBarLoan.accept(this, market, dialog, true); }
        @Override public void optionSelected(String text, Object option) {
            if (OPTION_CONFIRM.equals(option)) confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
            else super.optionSelected(text, option);
        }
    }

    private static final class Scientist extends ScientistAICoreBarEvent implements Personal {
        @Override public String getBarEventId() { return "ScientistAICoreBarEvent"; }

        @Override public void optionSelected(String text, Object option) {
            if (!OPTION_CONFIRM.equals(option)) super.optionSelected(text, option);
            else confirm(this, dialog, this::canAccept, () -> super.optionSelected(text, OPTION_CONFIRM));
        }

        @Override protected void doConfirmActionsPreAcceptText() {
            var sector = Global.getSector();
            var manager = sector.getIntelManager();
            var prior = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            prior.addAll(manager.getIntel(ScientistAICoreIntel.class));
            super.doConfirmActionsPreAcceptText();
            for (var added : manager.getIntel(ScientistAICoreIntel.class)) {
                if (prior.contains(added) || !(added instanceof ScientistAICoreIntel intel)) continue;
                var cache = intel.getMapLocation(null);
                if (cache == null || cache.getMemoryWithoutUpdate().get("$saic_eventRef") != intel) continue;
                var memory = cache.getMemoryWithoutUpdate();
                memory.set(CACHE_OWNER, CoopCareerIntel.activeLocalPlayer(sector));
                memory.set(CACHE_CAMPAIGN, CoopSeedSync.currentCampaignId());
                memory.set(CACHE_SEED, CoopBarSync.readEventSeed(this));
            }
        }
    }

    private static final class ShieldTip extends PlanetaryShieldBarEvent implements Personal {
        @Override public String getBarEventId() { return "PlanetaryShieldBarEvent"; }
        @Override public void optionSelected(String text, Object option) {
            if (option != OptionId.CONTINUE_3) super.optionSelected(text, option);
            else confirm(this, getMarket(), dialog, () -> shouldShowAtMarket(getMarket())
                    && pilotMarket != null && pilotMarket.isInEconomy(), () -> super.optionSelected(text, option));
        }
    }

    private static final class Historian extends HistorianBarEvent implements Personal {
        private transient int offeredDonationTier = -1;

        @Override public String getBarEventId() { return "HistorianBarEvent"; }

        @Override public void optionSelected(String text, Object option) {
            if ((option instanceof HistorianData.HistorianOffer || option == DonationOffer.OptionId.DONATE)
                    && (CoopCareerIntel.activeLocalPlayer(Global.getSector()) == null || !atOffer(this, market, dialog))) {
                if (dialog != null) dialog.getTextPanel().addPara("历史学家的线索已变化，请返回酒馆重新查看。");
                return;
            }
            if (option instanceof HistorianData.HistorianOffer offer && (offers == null || !offers.contains(offer))) return;
            if (option instanceof DonationOffer) offeredDonationTier = HistorianData.getInstance().getTier();
            if (option == DonationOffer.OptionId.DONATE) {
                var sector = Global.getSector();
                var data = HistorianData.getInstance();
                var fleet = sector.getPlayerFleet();
                int cost = switch (data.getTier()) {
                    case 0 -> 20000;
                    case 1 -> 50000;
                    default -> 0;
                };
                if (!(currentOffer instanceof DonationOffer) || data.isRecentlyDonated() || offeredDonationTier != data.getTier()
                        || cost == 0 || fleet == null || fleet.getCargo().getCredits().get() < cost) {
                    dialog.getTextPanel().addPara("本人的捐助金额或资格已变化，请重新查看报价。");
                    return;
                }
            }
            super.optionSelected(text, option);
        }
    }
}

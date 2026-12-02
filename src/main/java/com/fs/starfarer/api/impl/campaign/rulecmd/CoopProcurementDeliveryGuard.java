package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopNetPump;
import coop.career.NativeProcurementHandoff;
import coop.presence.CoopMissionResultAccess;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.List;
import java.util.Map;

/** Rechecks the stock delivery at selection time, while allowing the native rule to settle a valid delivery. */
public final class CoopProcurementDeliveryGuard extends BaseCommandPlugin {
    private static final String DELIVER = "proCom_deliver";
    private static final ProcurementMission.Stage ACTIVE = ProcurementMission.Stage.TALK_TO_PERSON;

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (!multiplayer(sector)) return false;
        try {
            if (prepare(sector, dialog, memoryMap)) return false;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(getClass(), "Coop could not recheck the native procurement delivery", failure);
        }
        if (dialog != null && dialog.getOptionPanel() != null) dialog.getOptionPanel().removeOption(DELIVER);
        return true;
    }

    private static boolean multiplayer(SectorAPI sector) {
        var scripts = sector == null ? null : sector.getTransientScripts();
        if (scripts == null) return false;
        for (var script : scripts) {
            if (script instanceof CoopNetPump pump && pump.gameplaySessionActiveForBridge()) return true;
        }
        return false;
    }

    private static boolean prepare(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> memories) {
        var ui = sector.getCampaignUI();
        if (ui == null || dialog == null || ui.getCurrentInteractionDialog() != dialog || memories == null
                || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin())
                || dialog.getPlugin().getMemoryMap() != memories || dialog.getOptionPanel() == null
                || !dialog.getOptionPanel().hasOption(DELIVER)) return false;
        var target = dialog.getInteractionTarget();
        if (!CoopMarketTradePolicy.isMarket(target)) return false;
        var market = target.getMarket();
        var person = target.getActivePerson();
        var local = memories.get(MemKeys.LOCAL);
        if (person == null || local == null || local != person.getMemoryWithoutUpdate()
                || memories.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()
                || memories.get(MemKeys.MARKET) != market.getMemoryWithoutUpdate()
                || market.isPlanetConditionMarketOnly() || !local.getBoolean("$proCom_needsCommodity")
                || local.getBoolean("$proCom_completed")
                || !(local.get("$proCom_ref") instanceof ProcurementMission mission)
                || mission.getClass() != ProcurementMission.class || !"proCom".equals(mission.getMissionId())
                || mission.getCurrentStage() != ACTIVE || mission.isEnding() || mission.isEnded()
                || NativeProcurementHandoff.blocksStock(sector, mission)) return false;

        var terms = NativeTerms.read(mission);
        float elapsed = mission.getElapsedInCurrentStage();
        if (terms.market() != market || terms.contact() != person || terms.commodity() == null
                || terms.commodity().isBlank() || terms.quantity() <= 0 || terms.payment() <= 0
                || !Float.isFinite(terms.timeLimitDays()) || !Float.isFinite(elapsed)
                || elapsed < 0 || elapsed > terms.timeLimitDays()) return false;

        var manager = sector.getIntelManager();
        if (manager == null || manager.getIntel(ProcurementMission.class).stream().noneMatch(intel -> intel == mission))
            return false;
        var fleet = sector.getPlayerFleet();
        var cargo = fleet == null ? null : fleet.getCargo();
        if (cargo == null) return false;
        float carried = cargo.getCommodityQuantity(terms.commodity());
        if (!Float.isFinite(carried) || carried < terms.quantity()) return false;

        // These are the same local tokens the stock greeting generates; the campaign clock may
        // have expired them before the player selects the still-displayed option.
        mission.updateInteractionData(dialog, memories);
        return local.getBoolean("$proCom_playerHasEnough")
                && terms.commodity().equals(local.getString("$proCom_commodityId"));
    }

    public record NativeTerms(MarketAPI market, PersonAPI contact, String commodity, int quantity,
                               int payment, float timeLimitDays) {
        private static final MethodHandle MARKET = getter(ProcurementMission.class, "deliveryMarket", MarketAPI.class);
        private static final MethodHandle CONTACT = getter(ProcurementMission.class, "deliveryContact", PersonAPI.class);
        private static final MethodHandle COMMODITY = getter(ProcurementMission.class, "commodityId", String.class);
        private static final MethodHandle QUANTITY = getter(ProcurementMission.class, "quantity", int.class);
        private static final MethodHandle TIME_LIMIT = getter(BaseHubMission.class, "timeLimit", BaseHubMission.TimeLimitData.class);

        public static NativeTerms read(ProcurementMission mission) {
            try {
                var timeLimit = (BaseHubMission.TimeLimitData) TIME_LIMIT.invokeExact((BaseHubMission) mission);
                return new NativeTerms((MarketAPI) MARKET.invokeExact(mission), (PersonAPI) CONTACT.invokeExact(mission),
                        (String) COMMODITY.invokeExact(mission), (int) QUANTITY.invokeExact(mission),
                        CoopMissionResultAccess.procurementContractPayment(mission),
                        timeLimit == null ? Float.NaN : timeLimit.days);
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new IllegalStateException("Cannot read native procurement delivery terms", failure);
            }
        }

        private static MethodHandle getter(Class<?> owner, String name, Class<?> type) {
            try {
                return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findGetter(owner, name, type);
            } catch (ReflectiveOperationException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_MercHire;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import exerelin.campaign.intel.merc.MercContractIntel;
import exerelin.campaign.intel.merc.MercDataManager;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;

/** A native company and its return statement belong to the player using the local fleet. */
public final class NexPersonalMercenaries {
    private static final String PIN = "$coop_personalMercenaryQuote";
    private static final String RETURNING = "coop.career.personalMercenaryReturns.v1";
    private static final String COMPANY = "$nex_mercCompanyId";
    private static final String REF = "$nex_mercContract_ref";
    private static final String NET = "$nex_mercNetPaymentVal";

    private NexPersonalMercenaries() { }

    private record LeaseQuote(String owner, MarketAPI market, MercContractIntel contract, int fee) { }

    public static boolean dialog(SectorAPI sector, String owner, InteractionDialogAPI dialog,
                                 Map<String, MemoryAPI> scopes, String action) {
        var target = dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        var fleet = sector.getPlayerFleet();
        var local = scopes == null ? null : scopes.get(MemKeys.LOCAL);
        var player = scopes == null ? null : scopes.get(MemKeys.PLAYER);
        if ("explainOffer".equals(action)) {
            Object why = local == null ? null : local.get(REASON);
            dialog.getTextPanel().addPara(why instanceof String reason ? reason : "港口对话已失效，请重新入港。");
            return true;
        }
        String problem = null;
        if (market == null || !market.isInEconomy() || market.isHidden()
                || sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market)
            problem = "市场资料已更换，请退出港口并重新接洽。";
        else if (market.getPrimaryEntity() != target &&
                (market.getConnectedEntities() == null || !market.getConnectedEntities().contains(target)))
            problem = "交互目标不属于当前港口，请从港口重新进入。";
        else if (local == null || player == null) problem = "当前对话缺少个人合同记录，请重新入港。";
        else if (fleet == null || !fleet.isAlive() || fleet.getCargo() == null || fleet.getBattle() != null)
            problem = "舰队尚未脱离战斗或货舱暂不可用，请返回战役后重试。";
        else if (!NativeCareerMissions.near(fleet, target))
            problem = "舰队与港口距离未通过核对，请退出港口，手动贴近后重新接洽。";

        if ("quote".equals(action) || "invalidOffer".equals(action) || "invalidHire".equals(action)) {
            var check = problem == null ? hireQuote(sector, owner, market, local, player) : new Check(problem);
            if ("quote".equals(action)) {
                if (check.offer != null) local.set(PIN, check.offer, 0);
                return check.offer != null;
            }
            String reason = check.problem;
            if (reason == null && "invalidHire".equals(action) && !sameQuote(local.get(PIN), check.offer))
                reason = "本人、港口、小队或原报价已变化，请重新查看并确认。";
            if (reason == null) return false;
            if (local != null) local.set(REASON, reason, 0);
            coop.util.CoopLog.info(NexPersonalMercenaries.class, "Coop merc " + action + " " + reason);
            return true;
        }
        if (problem != null) return action.startsWith("invalid");
        return switch (action) {
            case "active" -> true;
            case "invalidDebt" -> {
                long debt = player.getLong(Nex_MercHire.MEM_KEY_UNPAID);
                float credits = fleet.getCargo().getCredits().get();
                yield debt <= 0 || !Float.isFinite(credits) || credits < debt;
            }
            case "invalidReturn", "invalidRefusal", "invalidInsult" -> {
                long net = returnQuote(sector, owner, market, local);
                yield net == Long.MIN_VALUE || ("invalidRefusal".equals(action) && net >= 0)
                        || ("invalidInsult".equals(action) && net < 0);
            }
            case "canRenew" -> renewable(sector,owner,market,local,player)!=null;
            case "renew" -> {
                var contract=renewable(sector,owner,market,local,player);
                yield contract!=null && coop.save.NexMercenaryArchive.renewExpired(sector,contract);
            }
            case "reserveReturn" -> {
                long net = returnQuote(sector, owner, market, local);
                if (net != Long.MIN_VALUE) returns(sector).put((MercContractIntel) local.get(REF), owner);
                yield net != Long.MIN_VALUE;
            }
            case "confirmReturn" -> {
                if (local.get(REF) instanceof MercContractIntel contract && (contract.isEnding() || contract.isEnded()))
                    returns(sector).remove(contract, owner);
                yield true;
            }
            default -> false;
        };
    }

    private static final String REASON = "$coop_mercDeclined";
    private record Check(LeaseQuote offer, String problem) {
        Check(String problem) { this(null, problem); }
    }

    private static Check hireQuote(SectorAPI sector, String owner, MarketAPI market, MemoryAPI local, MemoryAPI player) {
        String company = local.getString(COMPANY);
        if (company == null || company.isBlank() || company.length() > 160)
            return new Check("未取得有效的小队编号，请重新选择小队。");
        if (!local.getBoolean("$nex_isAIMRep")) return new Check("请重新联系当前港口的佣兵代理。");
        if (player.getLong(Nex_MercHire.MEM_KEY_UNPAID) > 0) return new Check("请先结清本人的佣兵欠款。");
        if (player.getBoolean(Nex_MercHire.MEM_KEY_PREFIX_INSULT + company))
            return new Check("该小队拒绝本人的雇用，请选择其他小队。");
        if (MercContractIntel.getOngoing() != null) return new Check("本人已有生效的合同，请先处理现有合同。");
        if (!(market.getMemoryWithoutUpdate().get(Nex_MercHire.MEM_KEY_HIRES) instanceof List<?> offers))
            return new Check("当前港口没有有效的佣兵名单，请重新接洽。");
        var match = offers.stream().filter(raw -> raw instanceof MercContractIntel candidate && candidate.getClass() == MercContractIntel.class
                && candidate.getDef() != null && company.equals(candidate.getDef().id)).toList();
        if (match.size() != 1) return new Check(match.isEmpty() ? "原小队已离开名单，请重新选择。" : "同一小队有多份报价，请重新接洽。");
        var contract = (MercContractIntel) match.get(0);
        var offered = contract.getOfferedFleet();
        if (offered == null || offered.getFleetData() == null || offered.getFleetData().getMembersListCopy().isEmpty())
            return new Check("小队未提供可用舰船，请重新查看名单。");
        int fee = contract.getModifiedFeeUpfront();
        float credits = sector.getPlayerFleet().getCargo().getCredits().get();
        if (!Float.isFinite(credits) || fee < 0) return new Check("余额或报价无法核实，请重新接洽。");
        if (fee > credits) return new Check("本人信用点不足，需预付 " + fee + " 信用点。");
        return new Check(new LeaseQuote(owner, market, contract, fee), null);
    }

    private static boolean sameQuote(Object saved, LeaseQuote current) {
        return saved instanceof LeaseQuote before && before.equals(current);
    }

    @SuppressWarnings("unchecked")
    private static Map<MercContractIntel, String> returns(SectorAPI sector) {
        return (Map<MercContractIntel, String>) sector.getPersistentData().computeIfAbsent(RETURNING,
                key -> new LinkedHashMap<MercContractIntel, String>());
    }

    private static long returnQuote(SectorAPI sector, String owner, MarketAPI market, MemoryAPI local) {
        if (market.getSize() <= 3 || !(local.get(REF) instanceof MercContractIntel contract)
                || contract.getClass() != MercContractIntel.class || contract != MercContractIntel.getOngoing()
                || returns(sector).containsKey(contract) || !local.contains(NET)
                || !coop.save.NexMercenaryArchive.resolveStorage(sector,owner)) return Long.MIN_VALUE;
        var prior = SharedData.getData().getPreviousReport();
        if (!contract.isContractOver() && (prior.getDebt() <= 0
                || contract.getDaysRemaining() >= Global.getSettings().getFloat("nex_merc_company_contract_period") - 45)) return Long.MIN_VALUE;
        long net = netPayment(contract.getModifiedFeeUpfront(), contract.getShipValueDiff(),
                MercDataManager.feeUpfrontRefundMult, MercDataManager.valueDifferencePaymentMult);
        return net == local.getLong(NET) ? net : Long.MIN_VALUE;
    }

    private static MercContractIntel renewable(SectorAPI sector,String owner,MarketAPI market,MemoryAPI local,MemoryAPI player) {
        if (player.getLong(Nex_MercHire.MEM_KEY_UNPAID)>0 || SharedData.getData().getPreviousReport().getDebt()>0
                || !(local.get(REF) instanceof MercContractIntel contract) || !contract.isContractOver()
                || returnQuote(sector,owner,market,local)==Long.MIN_VALUE) return null;
        return contract;
    }

    static long netPayment(int upfront, long shipValueLost, float refundFraction, float lossFraction) {
        return (long) Math.round(upfront * refundFraction) - Math.max(0, Math.round(shipValueLost * lossFraction));
    }
}

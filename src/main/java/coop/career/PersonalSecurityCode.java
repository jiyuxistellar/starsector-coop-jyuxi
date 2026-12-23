package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.impl.campaign.graid.GroundRaidObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.missions.SecurityCodes;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.TempData;
import com.fs.starfarer.api.util.Misc;
import coop.seed.CoopSeedSync;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;

/** Runs RC8's one-use code on the buyer's own raid. The original mission still owns its timer and patrol roll. */
public final class PersonalSecurityCode implements MarineLossesStatModifier, ColonyPlayerHostileActListener {
    private static final String KEY = "coop.career.securityCodes.v1";
    private static final VarHandle PRICE = field("price", int.class);
    private static final VarHandle DAYS = field("days", int.class);
    private static final VarHandle FACTION = field("faction", FactionAPI.class);
    private final SecurityCodes mission;
    private String buyer;
    private final FactionAPI faction;
    private final int price;
    private final int days;
    private boolean paid;
    private boolean used;

    private static VarHandle field(String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(SecurityCodes.class, MethodHandles.lookup()).findVarHandle(SecurityCodes.class, name, type);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    private PersonalSecurityCode(SecurityCodes mission, String buyer, FactionAPI faction, int price, int days) {
        this.mission = mission;
        this.buyer = buyer;
        this.faction = faction;
        this.price = price;
        this.days = days;
    }

    @SuppressWarnings("unchecked")
    private static Map<SecurityCodes, PersonalSecurityCode> saved(SectorAPI sector) {
        return (Map<SecurityCodes, PersonalSecurityCode>) sector.getPersistentData().computeIfAbsent(KEY, k -> new LinkedHashMap<>());
    }

    private static boolean active(SecurityCodes m) {
        return m != null && m.getCurrentStage() == SecurityCodes.Stage.ACTIVE && !m.isEnding() && !m.isEnded();
    }

    private static SecurityCodes offer(InteractionDialogAPI dialog, MemoryAPI local) {
        if (dialog == null || PRICE == null || DAYS == null || FACTION == null) return null;
        var target = dialog.getInteractionTarget();
        var seller = target == null ? null : target.getActivePerson();
        Object ref = local.get("$seco_ref");
        if (ref == null && seller != null) ref = seller.getMemoryWithoutUpdate().get("$seco_ref");
        if (!(ref instanceof SecurityCodes m) || m.getClass() != SecurityCodes.class || !"seco".equals(m.getMissionId())
                || m.getPerson() == null || m.getPerson().getMarket() == null || target == null
                || m.getPerson().getMarket() != target.getMarket() || seller != null && seller != m.getPerson()) return null;
        return m;
    }

    public static boolean checkout(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, boolean matchOnly) {
        var sector = Global.getSector();
        var buyer = CoopCareerIntel.activeLocalPlayer(sector);
        var local = scopes == null ? null : scopes.get(MemKeys.LOCAL);
        // Stock ContactPostAccept can run after the original offer disappeared. Claim that rule
        // even when the current reference cannot be bought, to avoid its unconditional debit.
        if (buyer == null || local == null || !"seco".equals(local.getString("$missionId"))) return false;
        if (matchOnly) return true;
        var m = offer(dialog, local);
        if (active(m) && !saved(sector).containsKey(m)) {
            var code = terms(m, buyer);
            if (code != null && m.getElapsedInCurrentStage() < code.days) capture(sector, code, dialog, scopes);
        }
        return true;
    }

    static PersonalSecurityCode terms(SecurityCodes m, String buyer) {
        if (m == null || buyer == null || PRICE == null || FACTION == null || DAYS == null) return null;
        FactionAPI faction = (FactionAPI) FACTION.get(m);
        int price = (int) PRICE.get(m), days = (int) DAYS.get(m);
        if (faction == null || price <= 0 || days <= 0 || faction.getMemoryWithoutUpdate().get("$seco_ref") != m) return null;
        return new PersonalSecurityCode(m, buyer, faction, price, days);
    }

    static void capture(SectorAPI sector, PersonalSecurityCode code, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (saved(sector).putIfAbsent(code.mission, code) != null) return;
        var listeners = sector.getListenerManager();
        listeners.removeListener(code.mission);
        var wallet = sector.getPlayerFleet().getCargo().getCredits();
        if (wallet.get() < code.price) {
            code.mission.endAfterDelay();
            if (dialog != null && dialog.getTextPanel() != null) dialog.getTextPanel().addPara("余额不足，本次安全代码未购买。");
            return;
        }
        wallet.subtract(code.price);
        code.paid = true;
        listeners.addListener(code);
        if (dialog != null && dialog.getTextPanel() != null) AddRemoveCommodity.addCreditsLossText(code.price, dialog.getTextPanel());
        code.mission.callEvent("secoPostAccept", dialog, Misc.tokenize("repSuccess"), scopes);
        code.mission.callEvent("secoPostAccept", dialog, Misc.tokenize("addContacts"), scopes);
    }

    static void refresh(SectorAPI sector, String player, boolean host) {
        var listeners = sector.getListenerManager();
        if (listeners == null || player == null) return;
        var nativeListeners = listeners.getListeners(SecurityCodes.class);
        if (nativeListeners == null) return;
        var owned = saved(sector);
        for (SecurityCodes m : List.copyOf(nativeListeners)) {
            if (m.getClass() != SecurityCodes.class || owned.containsKey(m) || !active(m)) continue;
            String id = NativeCareerMissions.savedIdentity(sector, m);
            String recorded = id == null ? null : CareerBoard.table(sector.getPersistentData(), "owners").get(id);
            // An old, unmarked copy in a guest sector cannot prove that this character bought it.
            String owner = recorded != null && !recorded.isBlank() ? recorded : host ? player : "";
            var code = terms(m, owner);
            if (code == null) continue;
            code.paid = !owner.isEmpty();
            owned.put(m, code);
        }
        for (var it = owned.values().iterator(); it.hasNext();) {
            var code = it.next();
            if (code.buyer.isEmpty()) {
                String id = NativeCareerMissions.savedIdentity(sector, code.mission);
                String owner = id == null ? null : CareerBoard.table(sector.getPersistentData(), "owners").get(id);
                if (owner != null && !owner.isBlank()) {
                    code.buyer = owner;
                    code.paid = true;
                }
            }
            if (listeners.hasListener(code.mission)) listeners.removeListener(code.mission);
            boolean live = active(code.mission) && !code.used && code.paid && code.mission.getElapsedInCurrentStage() < code.days;
            if (live && !listeners.hasListener(code)) listeners.addListener(code);
            if (!live && listeners.hasListener(code)) listeners.removeListener(code);
            if (code.mission.isEnded()) it.remove();
        }
    }

    boolean usable(String id, MarketAPI market) {
        return paid && !used && buyer.equals(id) && active(mission) && market != null && market.getFaction() == faction
                && mission.getElapsedInCurrentStage() < days;
    }
    private String local() {
        var sector = Global.getSector();
        if (sector == null) return null;
        String player = CoopCareerIntel.activeLocalPlayer(sector);
        if (player != null) return player;
        Object id = sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID);
        return id instanceof String s ? s : null;
    }

    @Override public void modifyMarineLossesStatPreRaid(MarketAPI market, List<GroundRaidObjectivePlugin> objectives, MutableStat stat) {
        if (usable(local(), market)) mission.modifyMarineLossesStatPreRaid(market, objectives, stat);
    }
    private boolean consume(MarketAPI market) {
        if (!usable(local(), market)) return false;
        used = true;
        Global.getSector().getListenerManager().removeListener(this);
        return true;
    }
    @Override public void reportRaidToDisruptFinished(InteractionDialogAPI dialog, MarketAPI market, TempData data, Industry industry) {
        if (consume(market)) mission.reportRaidToDisruptFinished(dialog, market, data, industry);
    }
    @Override public void reportRaidForValuablesFinishedBeforeCargoShown(InteractionDialogAPI dialog, MarketAPI market, TempData data, CargoAPI cargo) {
        if (consume(market)) mission.reportRaidForValuablesFinishedBeforeCargoShown(dialog, market, data, cargo);
    }
    @Override public void reportTacticalBombardmentFinished(InteractionDialogAPI dialog, MarketAPI market, TempData data) {}
    @Override public void reportSaturationBombardmentFinished(InteractionDialogAPI dialog, MarketAPI market, TempData data) {}
}

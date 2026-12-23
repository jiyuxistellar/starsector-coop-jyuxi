package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.GroundRaidObjectivesListener;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.graid.BaseGroundRaidObjectivePluginImpl;
import com.fs.starfarer.api.impl.campaign.graid.GroundRaidObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjective;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidDangerLevel;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidType;
import coop.campaign.CoopStoryChainGate;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.*;

import static coop.compat.CoopNexCommandLedger.json;

/** Adds only the assigned target to the ordinary RC8 raid picker. Native MarketCMD still resolves the raid. */
final class MarketRaidObjective implements GroundRaidObjectivesListener {
    static final String GRANT = "CONTRACT_MARKET_RAID", WITHDRAW = "CONTRACT_MARKET_RAID_END";
    final CareerTransfers.Effect permit;
    final Terms terms;

    record Terms(String market, String faction, RaidDangerLevel danger, int xp) {
        String wire() { return json(List.of(market, faction, danger.name(), xp)); }
        static Terms read(String raw) {
            var data = CoopJson.parseObject("{\"v\":" + raw + "}");
            if (!(data.get("v") instanceof List<?> a) || a.size() != 4) throw new IllegalArgumentException("raid terms");
            String port = (String) a.get(0), faction = (String) a.get(1);
            int xp = Math.toIntExact((Long) a.get(3));
            if (port.isBlank() || port.length() > 160 || faction.isBlank() || faction.length() > 160) throw new IllegalArgumentException("raid target");
            return new Terms(port, faction, RaidDangerLevel.valueOf((String) a.get(2)), xp);
        }
    }

    static boolean valid(String kind, String id, String item, String raw, int n) {
        if (n != 1 || !(GRANT.equals(kind) || WITHDRAW.equals(kind)) || !id.matches(WITHDRAW.equals(kind) ?
                "port[.]raid[.][a-f0-9-]{36}[.]end" : "port[.]raid[.][a-f0-9-]{36}")) return false;
        try {
            var terms = Terms.read(raw);
            return switch (item) {
                case "dcom" -> terms.danger == RaidDangerLevel.MEDIUM && terms.xp == 5000;
                case "jabr" -> terms.xp == 3000;
                case "extr" -> terms.xp == 3000 || terms.xp == 5000;
                case "nex_remM1" -> terms.danger == RaidDangerLevel.HIGH && terms.xp == 3000;
                default -> false;
            };
        } catch (RuntimeException invalid) { return false; }
    }

    static CareerTransfers.Effect withdrawal(CareerTransfers.Effect e) {
        return new CareerTransfers.Effect(e.id()+".end",e.player(),WITHDRAW,e.item(),e.payload(),1);
    }
    private static Map<String,String> local(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(),"marketRaidPermissions");
    }
    private static boolean owner(SectorAPI sector, String actor) {
        return sector != null && sector.getMemoryWithoutUpdate() != null
                && sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                && actor.equals(sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
    }

    static String apply(CareerTransfers.Effect event, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (!owner(sector,event.player()) || fleet == null || fleet != sector.getPlayerFleet() || sector.getListenerManager() == null) return "WAIT";
        boolean end = WITHDRAW.equals(event.kind());
        var grant = end ? new CareerTransfers.Effect(event.id().substring(0,event.id().length()-4),event.player(),
                GRANT,event.item(),event.payload(),1) : event;
        var journal = local(sector);
        String key = CareerBoard.hash(json(grant.wire()));
        String state = journal.get(grant.id());
        if (state != null && !state.startsWith(key+".")) return "REVIEW";
        if (end) {
            if (!(key+".DONE").equals(state)) journal.put(grant.id(),key+".END");
            for (var listener : List.copyOf(sector.getListenerManager().getListeners(MarketRaidObjective.class)))
                if (listener.permit.id().equals(grant.id())) sector.getListenerManager().removeListener(listener);
            return "APPLIED";
        }
        if ((key+".DONE").equals(state)) return "APPLIED";
        if ((key+".END").equals(state)) return "REFUSED";
        if (state == null) journal.put(grant.id(),key+".OPEN");
        var manager = sector.getListenerManager();
        if (manager.getListeners(MarketRaidObjective.class).stream().noneMatch(l->l.permit.id().equals(grant.id())))
            manager.addListener(new MarketRaidObjective(grant),true);
        return "WAIT";
    }

    private MarketRaidObjective(CareerTransfers.Effect grant) { permit=grant; terms=Terms.read(grant.payload()); }

    private boolean atSite(MarketAPI market, SectorEntityToken entity) {
        var sector = Global.getSector();
        if (!owner(sector,permit.player()) || market == null || entity == null || !market.isInEconomy() || sector.getEconomy() == null
                || entity != market.getPrimaryEntity() || sector.getEconomy().getMarket(terms.market) != market
                || !terms.faction.equals(market.getFactionId()) || sector.getPlayerFleet() == null || sector.getPlayerFleet().getBattle() != null) return false;
        String key = CareerBoard.hash(json(permit.wire()));
        return (key+".OPEN").equals(local(sector).get(permit.id())) && NativeCareerMissions.near(sector.getPlayerFleet(),entity);
    }
    private String originalTrigger() {
        return switch (permit.item()) {
            case "dcom" -> "DCOMRaidFinished";
            case "jabr" -> "JABRRaidFinished";
            case "nex_remM1" -> "nex_remM1RaidFinished";
            default -> "extrRaidFinished";
        };
    }
    private String label() {
        return switch (permit.item()) {
            case "dcom" -> "破坏指定仓库";
            case "jabr" -> "营救指定囚犯";
            case "nex_remM1" -> "提取原委托的两台贝塔核心";
            default -> "接出目标人物";
        };
    }

    @Override public void modifyRaidObjectives(MarketAPI market, SectorEntityToken entity, List<GroundRaidObjectivePlugin> objectives,
                                               RaidType type, int marines, int priority) {
        if (priority != 9 || type != RaidType.VALUABLE || !atSite(market,entity)) return;
        // A local copy of the same mission may already have offered this objective in pass zero.
        objectives.removeIf(o -> o instanceof CustomRaidObjective stock && stock.adder != null && stock.adder.market == market
                && originalTrigger().equals(stock.adder.trigger));
        if (objectives.stream().noneMatch(o -> o instanceof Goal goal && goal.token.equals(permit.id())))
            objectives.add(new Goal(market,permit.id(),label(),terms));
    }

    @Override public void reportRaidObjectivesAchieved(RaidResultData data, InteractionDialogAPI dialog, Map<String,MemoryAPI> memory) {
        var sector = Global.getSector();
        if (data == null || data.type != RaidType.VALUABLE || dialog == null || !atSite(data.market,data.entity)
                || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || dialog.getInteractionTarget() != data.entity || data.xpGained < terms.xp || data.marinesLost < 0 || data.objectives == null) return;
        for (var objective : data.objectives) {
            if (!(objective instanceof Goal goal) || !permit.id().equals(goal.token) || goal.getMarket()!=data.market
                    || !goal.performed || goal.getMarinesAssigned() < goal.getMarinesRequired()) continue;
            String key=CareerBoard.hash(json(permit.wire()));
            local(sector).put(permit.id(),key+".DONE");
            sector.getListenerManager().removeListener(this);
            if (dialog.getTextPanel()!=null) dialog.getTextPanel().addPara(label()+"已完成，已登记本人回执。");
            return;
        }
    }

    /** Receipts depend on MarketCMD actually having called performRaid on the selected objective. */
    static final class Goal extends BaseGroundRaidObjectivePluginImpl {
        private final String token, title;
        private final int xp;
        private final RaidDangerLevel danger;
        private boolean performed;
        Goal(MarketAPI market, String token, String title, Terms terms) {
            super(market,token); this.token=token; this.title=title; this.xp=terms.xp; this.danger=terms.danger;
            setMarinesRequired(danger.marineTokens);
        }
        @Override public int performRaid(CargoAPI loot, Random random, float multiplier, TextPanelAPI text) {
            performed=getMarinesAssigned() >= getMarinesRequired() && loot!=null;
            return performed ? xp : 0;
        }
        @Override public boolean withContinueBeforeResult(){return true;}
        @Override public String getName(){return title;}
        @Override public String getIconName(){return Global.getSettings().getSpriteName("raidObjectives","genericIcon");}
        @Override public RaidDangerLevel getDangerLevel(){return danger;}
        @Override public String getQuantityString(int marines){return "";}
        @Override public String getValueString(int marines){return "";}
        @Override public float getQuantitySortValue(){return QUANTITY_SORT_TIER_0+title.hashCode();}
        @Override public int getValue(int marines){return 0;}
        @Override public float getQuantity(int marines){return 0;}
        @Override public int getProjectedCreditsValue(){return 0;}
    }
}

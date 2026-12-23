package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.deciv.DecivTracker;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.ui.IntelUIAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.seed.CoopWorldIdentityRegistry;
import exerelin.campaign.intel.PlayerOutpostIntel;

import java.util.List;

/** An actual D outpost with a single payer and a separate, non-billing client copy. */
public final class NexLinkedOutpostIntel extends PlayerOutpostIntel {
    private static final String OPEN_MANAGEMENT = "coop-outpost-management";
    private final String order;
    private final String owner;
    private final boolean replica;

    NexLinkedOutpostIntel(String order,String owner,boolean replica) {
        this.order = order;
        this.owner = owner;
        this.replica = replica;
    }

    String order() { return order; }
    String owner() { return owner; }
    boolean replica() { return replica; }

    static NexLinkedOutpostIntel at(SectorEntityToken token) {
        var market = token == null ? null : token.getMarket();
        return market != null && market.getMemoryWithoutUpdate().get(MARKET_MEMORY_FLAG) instanceof NexLinkedOutpostIntel linked
                && linked.outpost == token ? linked : null;
    }

    static String replicaId(String order) { return "coop_nex_outpost_" + order; }

    List<Object> snapshot() {
        if (!isAlive() || outpost.getOrbit() == null || outpost.getOrbitFocus() == null) return List.of();
        var focus = outpost.getOrbitFocus();
        var key = CoopWorldIdentityRegistry.entityKey(focus);
        if (key == null || key.isBlank()) return List.of();
        int construction = (market.getIndustry(Industries.SPACEPORT).isBuilding() ? 1 : 0)
                | (market.getIndustry(Industries.WAYSTATION).isBuilding() ? 2 : 0);
        return List.of(order,outpost.getName(),outpost.getCustomEntityType(),key,
                Math.round((Misc.getAngleInDegrees(outpost.getLocation(),focus.getLocation()) - 180) * 100f),
                Math.round(Misc.getDistance(outpost.getLocation(),focus.getLocation()) * 100f),
                Math.round(outpost.getOrbit().getOrbitalPeriod() * 100f),construction);
    }

    static void mirror(SectorAPI sector,String owner,List<?> row) {
        if (row.size() != 8 || !(row.get(0) instanceof String order) || !NexPersonalOutposts.orderId(order)
                || !(row.get(1) instanceof String name) || name.isBlank() || name.length() > 220
                || !(row.get(2) instanceof String type) || !STATION_IMAGES.contains(type)
                || !(row.get(3) instanceof String address) || address.isBlank() || address.length() > 160
                || !(row.get(4) instanceof Number angle) || angle.longValue() < -36000 || angle.longValue() > 36000
                || !(row.get(5) instanceof Number radius) || radius.longValue() < 0 || radius.longValue() > 10_000_000
                || !(row.get(6) instanceof Number period) || period.longValue() <= 0 || period.longValue() > 10_000_000
                || !(row.get(7) instanceof Number construction) || construction.intValue() < 0 || construction.intValue() > 3) return;
        if (owner.equals(CareerBoard.table(sector.getPersistentData(),"nexOutpostReplicaRetired").get(order))) return;
        var key = replicaId(order);
        var existing = sector.getEntityById(key);
        if (existing != null) {
            var station = at(existing);
            if (station != null && station.replica && owner.equals(station.owner)) station.finishConstruction(construction.intValue());
            return;
        }
        var focus = CoopWorldIdentityRegistry.resolveEntity(sector,address);
        if (focus == null || focus.getContainingLocation() == null || sector.getEconomy().getMarket(key) != null) return;
        var station = new NexLinkedOutpostIntel(order,owner,true);
        station.createReplica(sector,key,name,type,focus,angle.intValue()/100f,radius.intValue()/100f,period.intValue()/100f,construction.intValue());
    }

    private void createReplica(SectorAPI sector,String id,String name,String type,SectorEntityToken focus,
                               float angle,float radius,float period,int construction) {
        outpost = focus.getContainingLocation().addCustomEntity(id,name,type,Factions.PLAYER);
        outpost.setCircularOrbitPointingDown(focus,angle,radius,period);
        outpost.addTag(ENTITY_TAG);
        outpost.setInteractionImage("illustrations",INTERACTION_IMAGES.get(0));
        outpost.setCustomDescriptionId("nex_playerOutpost");
        market = Global.getFactory().createMarket(id,name,2);
        market.setFactionId(Factions.PLAYER);
        market.setPrimaryEntity(outpost);
        market.addCondition(Conditions.ABANDONED_STATION);
        market.addIndustry(Industries.POPULATION);
        market.addIndustry(Industries.SPACEPORT);
        market.addIndustry(Industries.WAYSTATION);
        if ((construction & 1) != 0) market.getIndustry(Industries.SPACEPORT).startBuilding();
        if ((construction & 2) != 0) market.getIndustry(Industries.WAYSTATION).startBuilding();
        market.setHidden(true);
        market.setPlanetConditionMarketOnly(false);
        market.setEconGroup(id);
        market.getMemoryWithoutUpdate().set(DecivTracker.NO_DECIV_KEY,true);
        market.getMemoryWithoutUpdate().set(MARKET_MEMORY_FLAG,this);
        market.setSurveyLevel(MarketAPI.SurveyLevel.FULL);
        market.addSubmarket(Submarkets.LOCAL_RESOURCES);
        market.addSubmarket(Submarkets.SUBMARKET_STORAGE);
        ((StoragePlugin) market.getSubmarket(Submarkets.SUBMARKET_STORAGE).getPlugin()).setPlayerPaidToUnlock(true);
        market.setInvalidMissionTarget(true);
        market.addTag(Tags.MARKET_NO_OFFICER_SPAWN);
        CoopColonyProvenance.record(market,owner);
        outpost.setMarket(market);
        timestamp = sector.getClock().getTimestamp();
        sector.getEconomy().addMarket(market,false);
        sector.getEconomy().addUpdateListener(this);
        sector.getListenerManager().addListener(this);
        registerOutpost(this);
        sector.getIntelManager().addIntel(this,true);
    }

    private void finishConstruction(int pending) {
        if ((pending & 1) == 0 && market.getIndustry(Industries.SPACEPORT).isBuilding())
            market.getIndustry(Industries.SPACEPORT).finishBuildingOrUpgrading();
        if ((pending & 2) == 0 && market.getIndustry(Industries.WAYSTATION).isBuilding())
            market.getIndustry(Industries.WAYSTATION).finishBuildingOrUpgrading();
    }

    @Override public void reportEconomyTick(int iteration) {
        if (market.getFaction().isNeutralFaction()) {
            if (!isEnding() && !isEnded()) endEvent();
            return;
        }
        if (replica || !isAlive()) return;
        var sector = Global.getSector();
        var clock = sector.getClock();
        int count = Math.round(Global.getSettings().getFloat("economyIterPerMonth"));
        int amount = installment(getUpkeep(),iteration,count);
        if (amount <= 0 || clock.getCycle() <= 0 || clock.getMonth() < 1 || clock.getMonth() > 12) return;
        String id = "outpost." + order + ".upkeep." + clock.getCycle() + "-" + clock.getMonth() + "-" + iteration;
        CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(id,owner,NexPersonalOutposts.UPKEEP,"","",amount));
    }

    static int installment(int monthly,int at,int count) {
        if (monthly <= 0 || count <= 0 || at < 0 || at >= count) return 0;
        return (int) (Math.round((double) monthly * (at + 1) / count) - Math.round((double) monthly * at / count));
    }

    static boolean chargeReport(String id,int amount) {
        var data = SharedData.getData();
        if (data == null || data.getCurrentReport() == null) return false;
        var report = data.getCurrentReport();
        var node = report.getNode(report.getColoniesNode(),id);
        node.name = getString("outposts",true);
        node.upkeep = amount;
        node.icon = "graphics/stations/station_side03.png";
        node.tooltipCreator = OUTPOST_NODE_TOOLTIP;
        return true;
    }

    @Override public void endEvent() {
        if (!replica) CareerBoard.table(Global.getSector().getPersistentData(),"nexPersonalOutpostsEnded").put(order,owner);
        super.endEvent();
    }

    @Override public void createSmallDescription(TooltipMakerAPI info,float width,float height) {
        if (!isAlive()) {
            info.addPara(getString("intelDescLost"),8f);
            return;
        }
        info.addImage(outpost.getCustomEntitySpec().getSpriteName(),width,96f,8f);
        info.addPara(outpost.getName(),8f);
        if (replica) {
            var faction = getFactionForUIColors();
            info.addButton("在生涯情报中管理前哨站",OPEN_MANAGEMENT,width,24f,8f);
            Misc.addStorageInfo(info,faction.getBaseUIColor(),faction.getDarkUIColor(),market,true,false);
        }
    }

    @Override public boolean doesButtonHaveConfirmDialog(Object button) { return false; }

    @Override public void buttonPressConfirmed(Object button,IntelUIAPI ui) {
        if (!OPEN_MANAGEMENT.equals(button) || ui == null) return;
        for (var intel : Global.getSector().getIntelManager().getIntel(CoopCareerIntel.class)) {
            ui.selectItem(intel);
            break;
        }
    }
}

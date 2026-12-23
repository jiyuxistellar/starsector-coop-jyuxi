package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import exerelin.campaign.intel.groundbattle.*;

/** The native resolver supplies the recovery fraction when it destroys or routs a field unit. */
public final class NexOwnedGroundUnit extends GroundUnit {
    private final String orderId;
    private final String ownerId;
    private NexOwnedGroundUnit(GroundBattleIntel battle,String kind,int size,int index,String order,String owner) {
        super(battle,kind,size,index);orderId=order;ownerId=owner;
    }
    public static GroundUnit create(GroundBattleIntel battle,String kind,FactionAPI faction,boolean attacker,int size,CampaignFleetAPI fleet,String order,String owner) {
        var side=battle.getSide(attacker);
        var unit=new NexOwnedGroundUnit(battle,kind,size,side.getUnits().size(),order,owner);
        unit.setFaction(faction);unit.setAttacker(attacker);unit.setFleet(fleet);unit.setStartingMorale();
        battle.reportUnitCreated(unit);side.getUnits().add(unit);
        return unit;
    }

    public static NexGroundFormation.Layout formation(Object first, Object second, String action, String player, int formations) {
        if (!(first instanceof NexOwnedGroundUnit unit) || !unit.ready(player)) return null;
        NexOwnedGroundUnit other = second instanceof NexOwnedGroundUnit found ? found : null;
        if (NexGroundFormation.SPLIT.equals(action)) {
            if (other != null || formations >= GroundBattleIntel.MAX_PLAYER_UNITS) return null;
        } else if (other == null || other == unit || !other.ready(player) || unit.getIntel() != other.getIntel()
                || unit.getLocation() != other.getLocation() || unit.isAttacker() != other.isAttacker()
                || unit.getFaction() != other.getFaction() || !unit.getUnitDefId().equals(other.getUnitDefId())) {
            return null;
        }
        var def = unit.getUnitDef();
        var sizes = unit.getIntel().getUnitSize();
        if (def.personnel == null || !Commodities.MARINES.equals(def.personnel.commodityId)
                || def.equipment != null && !Commodities.HAND_WEAPONS.equals(def.equipment.commodityId)) return null;
        return NexGroundFormation.plan(action, unit.contents(), other == null ? null : other.contents(),
                sizes.getMinSizeForType(def.id), sizes.getMaxSizeForType(def.id), def.personnel.mult,
                def.equipment == null ? 0 : def.equipment.mult);
    }

    public static Object applyFormation(Object first, Object second, String action, String player, int formations,
                                        String childOrder, NexGroundFormation.Layout expected) {
        var planned = formation(first, second, action, player, formations);
        if (planned == null || !planned.equals(expected)) return null;
        var unit = (NexOwnedGroundUnit) first;
        var prior = unit.contents();
        var other = (NexOwnedGroundUnit) second;
        if (NexGroundFormation.SPLIT.equals(action)) {
            var battle = unit.getIntel();
            var side = battle.getSide(unit.isAttacker());
            var added = new NexOwnedGroundUnit(battle, unit.getUnitDefId(), 0, side.getUnits().size(), childOrder, player);
            added.setAttacker(unit.isAttacker());
            added.setFaction(unit.getFaction());
            added.setFleet(unit.getFleet());
            added.setMorale(unit.getMorale());
            try {
                unit.replace(planned.first());
                added.replace(planned.second());
                side.getUnits().add(added);
                added.setLocation(unit.getLocation());
                battle.reportUnitCreated(added);
                return added;
            } catch (RuntimeException | LinkageError ex) {
                unit.replace(prior);
                if (side.getUnits().contains(added)) added.removeUnit(false);
                throw ex;
            }
        }
        var secondPrior = other.contents();
        float firstMorale = unit.getMorale(), secondMorale = other.getMorale();
        if (NexGroundFormation.MERGE.equals(action)) {
            var originalSite = other.getLocation();
            var side = other.getIntel().getSide(other.isAttacker());
            int sizeA = unit.getSize(), sizeB = other.getSize();
            unit.replace(planned.first());
            unit.setMorale((firstMorale * sizeA + secondMorale * sizeB) / (sizeA + sizeB));
            try {
                other.removeUnit(false);
            } catch (RuntimeException | LinkageError ex) {
                if (side.getUnits().contains(other)) {
                    unit.replace(prior);
                    unit.setMorale(firstMorale);
                    other.setLocation(originalSite);
                    throw ex;
                }
                // Native removal was already committed before the late callback failed.
                coop.util.CoopLog.warn(NexOwnedGroundUnit.class, "Ground unit removed before its native callback failed", ex);
            }
        } else {
            unit.replace(planned.first());
            other.replace(planned.second());
            int change = planned.first().marines() - prior.marines();
            if (change > 0) unit.setMorale((firstMorale * prior.marines() + secondMorale * change) / planned.first().marines());
            if (change < 0) other.setMorale((secondMorale * secondPrior.marines() - firstMorale * change) / planned.second().marines());
        }
        return unit;
    }


    private boolean ready(String player) {
        return player.equals(ownerId) && !isPlayer() && getLocation() != null && getDestination() == null
                && !isWithdrawing() && !isReorganizing() && getIntel().getSide(isAttacker()).getUnits().contains(this)
                && getPersonnelMap().keySet().stream().allMatch(Commodities.MARINES::equals)
                && getEquipmentMap().keySet().stream().allMatch(Commodities.HAND_WEAPONS::equals);
    }

    private NexGroundFormation.Stock contents() {
        return new NexGroundFormation.Stock(getPersonnelMap().getOrDefault(Commodities.MARINES, 0),
                getEquipmentMap().getOrDefault(Commodities.HAND_WEAPONS, 0));
    }

    private void replace(NexGroundFormation.Stock stock) {
        getPersonnelMap().put(Commodities.MARINES, stock.marines());
        if (getUnitDef().equipment != null) getEquipmentMap().put(Commodities.HAND_WEAPONS, stock.weapons());
    }

    @Override public void executeMove(boolean silent) {
        if (!isWithdrawing()) {
            super.executeMove(silent);
            return;
        }
        var battle = getIntel();
        if (!Integer.valueOf(battle.getTurnNum()).equals(data.get(NexGroundDeployment.PREPARED_RETREAT))
                || !ownerCanRecover(Global.getSector())) return;
        var previous = getLocation();
        if (previous == null) return;
        setLocation(null);
        currAction = null;
        if (!silent) {
            var log = new GroundBattleLog(battle, GroundBattleLog.TYPE_UNIT_MOVED);
            log.params.put("unit", this);
            log.params.put("previous", previous);
            log.params.put("location", null);
            battle.addLogEvent(log);
        }
        for (var plugin : battle.getPlugins()) plugin.reportUnitMoved(this, previous);
    }

    private boolean ownerCanRecover(SectorAPI sector) {
        if (ownerId == null || sector == null) return false;
        var current = NexGroundDeployment.recoveryFleet(sector, ownerId);
        return current != null && current == getFleet() && NexGroundDeployment.sameUnitSource(data, ownerId, current)
                && getIntel().isFleetInRange(current);
    }

    @Override public void destroyUnit(float proportion) {
        if(orderId!=null && ownerId!=null && !isPlayer() && getIntel().getSide(isAttacker()).getUnits().contains(this)){
            var sector=Global.getSector();
            int marines=getPersonnelMap().getOrDefault(Commodities.MARINES,0),arms=getEquipmentMap().getOrDefault(Commodities.HAND_WEAPONS,0);
            var manifest=NexGroundDeployment.casualty(orderId,ownerId,id,marines,arms,proportion,ownerCanRecover(sector));
            if(sector!=null && manifest!=null)CareerBoard.table(sector.getPersistentData(),"groundDestroyedUnits").putIfAbsent(orderId,manifest);
        }
        super.destroyUnit(proportion);
    }
}

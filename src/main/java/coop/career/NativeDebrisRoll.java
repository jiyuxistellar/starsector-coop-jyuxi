package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RepairGantry;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageEntityGeneratorOld;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import coop.save.CoopDebrisArchive.Materials;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;
import java.util.function.BiFunction;

import static coop.career.SharedDebrisSalvage.Cursor;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * RC8 computation only. Do not call execute/performSalvage here: those bind the global player's
 * hold and consume the terrain before showLoot. No live UI, player, or terrain write is permitted.
 */
final class NativeDebrisRoll extends SalvageEntity {
    record Output(Materials requested, Materials charged, Cursor after, String batch) {}

    private static final class Boundary extends RuntimeException {
        private Boundary() { super(null, null, false, false); }
    }

    private final Map<String,Float> requests = new LinkedHashMap<>();

    private void accident(long seed, DebrisFieldTerrainPlugin terrain, Materials stock) {
        var readOnly = new DebrisViews.CargoAPI(){
            @Override public int getCrew(){return (int)stock.crew();}
            @Override public float getCommodityQuantity(String id){
                if(!Commodities.HEAVY_MACHINERY.equals(id))throw new IllegalStateException("unexpected commodity");
                return stock.machinery();
            }
        };
        var stats=playerFleet.getStats();
        playerFleet=new DebrisViews.CampaignFleetAPI(){
            @Override public CargoAPI getCargo(){return readOnly;}
            @Override public com.fs.starfarer.api.fleet.MutableFleetStatsAPI getStats(){return stats;}
        };
        // The real native calculation may request only these two stacks from detached inventory.
        cargo=new DebrisViews.CargoAPI(){
            @Override public void removeCommodity(String id,float n){
                if(!Set.of(Commodities.CREW,Commodities.HEAVY_MACHINERY).contains(id)||!Float.isFinite(n)||n<=0)
                    throw new IllegalStateException("unknown RC8 accident write");
                requests.merge(id,n,Float::sum);
            }
        };
        var complete = new Boundary();
        memory=new DebrisViews.MemoryAPI(){
            @Override public long getLong(String id){
                if(!MemFlags.SALVAGE_SEED.equals(id))throw new IllegalStateException("unexpected seed");
                return seed;
            }
            @Override public void set(String key,Object value){
                if("$option".equals(key)&&"salPerform".equals(value)&&requests.isEmpty())throw complete;
                throw new IllegalStateException("unexpected accident write");
            }
        };
        text=new DebrisViews.TextPanelAPI(){
            @Override public void setFontInsignia(){
                if(!requests.isEmpty())throw complete;
                throw new IllegalStateException("unexpected accident presentation");
            }
        };
        try {
            var lookup = MethodHandles.privateLookupIn(SalvageEntity.class,MethodHandles.lookup());
            lookup.findVarHandle(SalvageEntity.class,"debris",DebrisFieldTerrainPlugin.class).set(this,terrain);
            lookup.findVirtual(SalvageEntity.class,"checkAccidents",MethodType.methodType(void.class))
                    .invokeExact((SalvageEntity)this);
            throw new IllegalStateException("RC8 accident boundary not reached");
        } catch (Boundary end) {
            if (end != complete) throw end;
        } catch (RuntimeException | Error failure) { throw failure; }
        catch (Throwable unavailable) { throw new IllegalStateException("RC8 accident adapter unavailable",unavailable); }
    }

    private static List<DropData> copied(List<DropData> standard,List<DropData> specific) {
        var copy = new ArrayList<DropData>();
        for (var source : List.of(standard,specific)) for (var data : source) copy.add(data.clone());
        return copy;
    }

    static Materials held(CampaignFleetAPI fleet) {
        return new Materials(fleet.getCargo().getCommodityQuantity(Commodities.CREW),
                fleet.getCargo().getCommodityQuantity(Commodities.HEAVY_MACHINERY));
    }

    // RC8 getValueRecoveryStat adds one rounded global bonus as its last
    // percentage line. Verify identity and value before replacing that line.
    static float forApplicant(com.fs.starfarer.api.combat.MutableStat stat,float global,float applicant) {
        if (!Float.isFinite(global) || !Float.isFinite(applicant))
            throw new IllegalArgumentException("non-finite recovery modifier");
        if (Math.round(global*100f)!=Math.round(applicant*100f)) {
            var rows=stat.getPercentMods().values().stream()
                    .filter(m->"Fleetwide salvaging capability".equals(m.getDesc())).toList();
            if(rows.size()!=1 || rows.get(0).value!=Math.round(global*100f))
                throw new IllegalStateException("RC8 recovery bonus not independently identifiable");
            var line=rows.get(0);
            stat.modifyPercentAlways(line.getSource(),Math.round(applicant*100f),line.getDesc());
            if(stat.getPercentStatMod(line.getSource()).value!=Math.round(applicant*100f))
                throw new IllegalStateException("recovery bonus did not apply");
        }
        float value=stat.getModifiedValue();
        if(!Float.isFinite(value) || value<0)throw new IllegalStateException("invalid recovery stat");
        return value;
    }

    Output compute(CampaignFleetAPI fleet, SectorEntityToken target, DebrisFieldTerrainPlugin field,
                   Cursor start, Materials stock, String owner, String site, String operation, boolean terrain) {
        if (entity != null || !stock.equals(held(fleet)) || stock.crew() != fleet.getCargo().getCrew()
                || !Entities.DEBRIS_FIELD_SHARED.equals(target.getCustomEntityType())
                || target.getMemoryWithoutUpdate().get(MemFlags.SALVAGE_DEBRIS_FIELD) != field
                || target.getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SPEC_ID_OVERRIDE))
            throw new IllegalArgumentException("unverified debris inputs");
        entity = target;
        playerFleet = fleet;
        playerFaction = Global.getSector().getPlayerFaction();
        spec = Objects.requireNonNull(SalvageEntityGeneratorOld.getSalvageSpec(Entities.DEBRIS_FIELD_SHARED));
        float applicant=RepairGantry.getAdjustedGantryModifier(fleet,null,0);
        accident(start.seed(),field,stock);
        playerFleet = fleet;
        var requested = new Materials(requests.getOrDefault(Commodities.CREW,0f),
                requests.getOrDefault(Commodities.HEAVY_MACHINERY,0f));
        // RC8 may request more than a stack contains. Never turn an unverified clamp into a debit.
        Materials remaining = stock.minus(requested);
        cargo = Global.getFactory().createCargo(true);
        if (!cargo.isEmpty() || cargo == fleet.getCargo() || cargo == Global.getSector().getPlayerFleet().getCargo())
            throw new IllegalStateException("detached cargo required");
        if (remaining.crew() > 0) cargo.addCommodity(Commodities.CREW,remaining.crew());
        if (remaining.machinery() > 0) cargo.addCommodity(Commodities.HEAVY_MACHINERY,remaining.machinery());
        var stats = fleet.getStats().getDynamic();
        var rng = Misc.getRandom(start.seed(),100);
        float fraction = computeOverallMultForDebrisField();
        var loot = generateSalvage(rng,forApplicant(getValueRecoveryStat(true),getPlayerShipsSalvageModUncapped(),applicant),
                stats.getValue(Stats.SALVAGE_VALUE_MULT_FLEET_INCLUDES_RARE),fraction,
                stats.getValue(Stats.FUEL_SALVAGE_VALUE_MULT_FLEET),
                copied(terrain?List.of():spec.getDropValue(),target.getDropValue()),
                copied(terrain?List.of():spec.getDropRandom(),target.getDropRandom()));
        loot.addAll(BaseSalvageSpecial.getCombinedExtraSalvage(target));
        var effects = SalvageAssets.manifest(loot,"wreck-loot:" + operation + ":",owner);
        var after = new Cursor(Math.max(0f,start.density()-fraction),rng.nextLong(),true);
        if (!stock.equals(held(fleet)) || !start.equals(SharedDebrisSalvage.cursor(field,false))
                || start.seed() == after.seed() || !SharedDebrisSalvage.matchesDepletion(start,after,field.getParams().baseDensity))
            throw new IllegalStateException("debris source changed during calculation");
        return new Output(requested,requested,after,json(Map.of("site",site,
                "assets",effects.stream().map(CareerTransfers.Effect::wire).toList())));
    }
}

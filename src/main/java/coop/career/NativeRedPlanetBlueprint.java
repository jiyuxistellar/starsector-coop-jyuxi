package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.PlanetaryShield;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.PlanetaryShieldIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.RedPlanet;
import com.fs.starfarer.api.util.Misc;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.Map;
import static com.fs.starfarer.api.impl.campaign.procgen.themes.MiscellaneousThemeGenerator.PLANETARY_SHIELD_PLANET;
import static com.fs.starfarer.api.impl.campaign.procgen.themes.MiscellaneousThemeGenerator.PLANETARY_SHIELD_PLANET_KEY;

/** The native red planet generates its one shield blueprint in the winning player's loot panel. */
final class NativeRedPlanetBlueprint {
    static final String PICK="psi_salvage", RETRY="coopRedPlanetRetry", CANCEL="coopRedPlanetCancel";

    private NativeRedPlanetBlueprint() {}

    static String key(SectorAPI sector,SectorEntityToken target) {
        if(sector==null || !(target instanceof PlanetAPI) || !target.isAlive() || target.getMemoryWithoutUpdate()==null)return null;
        try {
            String key=CoopWorldIdentityRegistry.entityKey(target);
            return key!=null && !key.isBlank() && key.length()<=200 && CoopWorldIdentityRegistry.resolveEntity(sector,key)==target?key:null;
        } catch(IllegalArgumentException unavailable) {return null;}
    }

    static boolean available(SectorAPI sector,SectorEntityToken target) {
        if(key(sector,target)==null || sector.getMemoryWithoutUpdate().get(PLANETARY_SHIELD_PLANET_KEY)!=target)return false;
        var memory=target.getMemoryWithoutUpdate();
        return memory.getBoolean(PLANETARY_SHIELD_PLANET) && memory.getBoolean("$defenderFleetDefeated") && memory.getFleet("$defenderFleet")==null;
    }

    static boolean claimed(SectorAPI sector,SectorEntityToken target) {
        return key(sector,target)!=null && sector.getMemoryWithoutUpdate().get(PLANETARY_SHIELD_PLANET_KEY)!=target
                && !target.getMemoryWithoutUpdate().getBoolean(PLANETARY_SHIELD_PLANET);
    }

    static boolean openLoot(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes) {
        var planet=dialog.getInteractionTarget();
        return available(sector,planet) && new RedPlanet().execute("coopRedPlanetLoot",dialog,Misc.tokenize("genLoot"),scopes)
                && claimed(sector,planet);
    }

    static void finishReplica(SectorAPI sector,String key) {
        var target=CoopWorldIdentityRegistry.resolveEntity(sector,key);
        if(!(target instanceof PlanetAPI planet) || sector.getMemoryWithoutUpdate().get(PLANETARY_SHIELD_PLANET_KEY)!=planet
                || !planet.getMemoryWithoutUpdate().getBoolean(PLANETARY_SHIELD_PLANET))return;
        var market=planet.getMarket();
        if(market==null || !market.hasIndustry(Industries.PLANETARYSHIELD))PlanetaryShield.unapplyVisuals(planet);
        planet.getMemoryWithoutUpdate().unset(PLANETARY_SHIELD_PLANET);
        sector.getMemoryWithoutUpdate().unset(PLANETARY_SHIELD_PLANET_KEY);
        var manager=sector.getIntelManager();
        var jobs=manager==null?null:manager.getIntel(PlanetaryShieldIntel.class);
        if(jobs!=null)for(var visible:jobs) {
            if(visible instanceof PlanetaryShieldIntel intel && intel.getMapLocation(null)==planet && !intel.isEnding() && !intel.isEnded())
                intel.endAfterDelay();
        }
    }
}

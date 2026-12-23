package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.seed.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopColdTransmitter789Test {
    static class Field extends DebrisFieldTerrainPlugin {
        Field(CampaignTerrainAPI token) { entity=token; params=new DebrisFieldParams(750f,.75f,30f,4f); }
    }
    @Test void roomCutSurvivesIndexTeardownButRejectsChangedTrapOrWorld() {
        var prior=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(whiteSettings());
            var flags=memory(new HashMap<>());
            flags.set(MemFlags.SALVAGE_SEED,41L);
            var t=new TransmitterTrapSpecialData();
            t.prob=.5f;t.nearbyFleetFaction="remnant";t.useAllFleetsInRange=true;
            t.minRange=2500;t.maxRange=5000;t.params=new FleetParamsV3();
            t.params.combatPts=40;t.params.factionId="remnant";t.params.fleetType="patrolSmall";
            flags.set(MemFlags.SALVAGE_SPECIAL_DATA,t);
            var point=new Vector2f(50f,40f);
            var tokens=new ArrayList<CampaignTerrainAPI>();
            var system=proxy(StarSystemAPI.class,(n,a)->switch(n){
                case "getId"->"system";
                case "getTerrainCopy"->List.copyOf(tokens);
                case "getPlanets","getEntitiesWithTag","getAllEntities","getCustomEntities"->List.of();
                case "getLocation"->point;
                default->null;
            });
            var fs=new Field[1];
            var token=proxy(CampaignTerrainAPI.class,(n,a)->switch(n) {
                case "getId"->"field";
                case "getContainingLocation"->system;
                case "isAlive"->true;
                case "getPlugin"->fs[0];
                case "getMemoryWithoutUpdate"->flags;
                default->null;
            });
            fs[0]=new Field(token);tokens.add(token);
            var player=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"player":null);
            var econ=proxy(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,(n,a)->n.equals("getMarketsCopy")?List.of():null);
            var db=new HashMap<String,Object>();
            var s=proxy(SectorAPI.class,(n,a)->switch(n){
                case "getAllLocations","getStarSystems"->List.of(system);
                case "getPersistentData"->db;
                case "getPlayerFaction"->player;
                case "getAllFactions"->List.of(player);
                case "getEconomy"->econ;
                default->null;
            });
            Global.setSector(s);
            var ix=CoopWorldIdentity.capture(s);
            assertNotEquals(system.getId(),ix.locationKey(system));
            CoopWorldIdentityRegistry.install(s,ix);
            var cut=CoopAppliedWorld.capture(s,()->"empty/0");
            assertTrue(CoopAppliedWorld.matchesLoaded(s,cut));
            CoopWorldIdentityRegistry.invalidate();
            assertTrue(CoopAppliedWorld.matchesLoaded(s,cut),"same trap after cold restart");
            assertNull(CoopWorldIdentityRegistry.currentOrNull(s));
            t.params.combatPts++;
            assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
            t.params.combatPts--;
            flags.set(MemFlags.SALVAGE_SEED,42L);
            assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
            flags.set(MemFlags.SALVAGE_SEED,41L);
            point.x++;
            assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
            point.x--;
            assertTrue(CoopAppliedWorld.matchesLoaded(s,cut));
            flags.unset(MemFlags.SALVAGE_SPECIAL_DATA);
            assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
            assertTrue(db.isEmpty());
        } finally {
            CoopWorldIdentityRegistry.invalidate();
            Global.setSector(prior);Global.setSettings(settings);
        }
    }
}

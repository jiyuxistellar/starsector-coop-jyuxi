package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.seed.*;
import coop.career.SignalFixture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.*;
import static org.junit.jupiter.api.Assertions.*;

class AppliedSignal70Test {
    static class Field extends DebrisFieldTerrainPlugin {
        Field(CampaignTerrainAPI token) { entity=token; params=new DebrisFieldParams(750f,.75f,30f,4f); }
    }
    @Test void alreadyFiredNeverDispatchesAgain() { run(true); }
    @Test void inertIsAlsoConsumedExactlyOnce() { run(false); }
    void run(boolean trigger) {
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
            var before=CoopAppliedWorld.capture(s,()->"empty/0");
            var q=SignalFixture.request(fs[0]);
            String key=SignalFixture.key(q);
            var calls=new AtomicInteger();
            var record=SignalFixture.record(s,q,trigger,"guest-A",calls);
            assertTrue(record.contains(trigger?"SIGNAL":"INERT"));
            assertEquals(trigger ? 1 : 0,calls.get());
            // Persistence of both the armed native trap and completed receipt must conflict.
            assertEquals("B16 transmitter evidence mismatch",assertThrows(IllegalStateException.class,()->CoopAppliedWorld.matchesLoaded(s,before)).getMessage());
            SignalFixture.apply(s,record);
            assertEquals(key,flags.get("$coopTransmitter033"));
            assertFalse(flags.contains(MemFlags.SALVAGE_SPECIAL_DATA));
            assertFalse(CoopAppliedWorld.matchesLoaded(s,before));
            var cut=CoopAppliedWorld.capture(s,()->"empty/0");
            var saved=new LinkedHashMap<>(SignalFixture.rows(s));
            assertEquals(Map.of(key,record),saved);
            for(int pass=0;pass<2;pass++){
                CoopWorldIdentityRegistry.invalidate();
                db.put("coop.career.debrisTransmitters.v1",new LinkedHashMap<>(saved));
                assertTrue(CoopAppliedWorld.matchesLoaded(s,cut));
                assertNull(CoopWorldIdentityRegistry.currentOrNull(s));
                var r=SignalFixture.rows(s);
                r.clear();
                assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
                r.put(key,record.replace("guest-A","guest-B"));
                assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
                r.put(key,"DISPATCHING");
                assertEquals("B16 transmitter evidence mismatch",assertThrows(IllegalStateException.class,()->CoopAppliedWorld.matchesLoaded(s,cut)).getMessage());
                r.put(key,record);
                assertTrue(CoopAppliedWorld.matchesLoaded(s,cut));
                CoopWorldIdentityRegistry.install(s,CoopWorldIdentity.capture(s));
                assertEquals(record,SignalFixture.record(s,q,!trigger,"guest-B",calls));
                SignalFixture.apply(s,record);
                assertThrows(IllegalStateException.class,()->SignalFixture.apply(s,record.replace("guest-A","guest-B")));
                assertEquals(saved,r);
                assertEquals(trigger?1:0,calls.get());
                assertTrue(CoopAppliedWorld.matchesLoaded(s,cut));
            }
        } finally {
            CoopWorldIdentityRegistry.invalidate();
            Global.setSector(prior);Global.setSettings(settings);
        }
    }
}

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
    @Test void matchingN13SeedDoesNotProveASharedArmedTrap() {
        var prior=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(whiteSettings());
            var h=signalWorld(-359216493168868283L,true);
            var a=signalWorld(-359216493168868283L,false);
            var g=signalWorld(-359216493168868283L,true);
            var wrong=signalWorld(-359216493168868282L,true);
            var stamps=new ArrayList<String>();
            for(var w:List.of(h,a,g,wrong)){
                Global.setSector(w);
                CoopWorldIdentityRegistry.install(w,CoopWorldIdentity.capture(w));
                var captured=coop.career.DebrisTransmitter.stamp(w,"N13");
                CoopWorldIdentityRegistry.invalidate();
                assertEquals(captured,coop.career.DebrisTransmitter.stamp(w));
                assertTrue(w.getPersistentData().isEmpty(),"save probe cannot activate a trap");
                stamps.add(captured);
            }
            assertNotEquals(stamps.get(0),stamps.get(1));
            assertEquals(stamps.get(0),stamps.get(2));
            assertNotEquals(stamps.get(0),stamps.get(3));
        } finally {
            CoopWorldIdentityRegistry.invalidate();
            Global.setSector(prior);Global.setSettings(settings);
        }
    }
    static SectorAPI signalWorld(long seed,boolean armed){
        var flags=memory(new HashMap<>());
        flags.set(MemFlags.SALVAGE_SEED,seed);
        var t=new TransmitterTrapSpecialData();
        t.prob=.5f;t.nearbyFleetFaction="remnant";t.useAllFleetsInRange=true;
        t.minRange=2500;t.maxRange=5000;t.params=new FleetParamsV3();
        t.params.combatPts=40;t.params.factionId="remnant";t.params.fleetType="patrolSmall";
        if(armed)flags.set(MemFlags.SALVAGE_SPECIAL_DATA,t);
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
            case "getId"->"1270";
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
        return proxy(SectorAPI.class,(n,a)->switch(n){
            case "getAllLocations","getStarSystems"->List.of(system);
            case "getPersistentData"->db;
            case "getPlayerFaction"->player;
            case "getAllFactions"->List.of(player);
            case "getEconomy"->econ;
            default->null;
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"blank-owner","unknown-state","wrong-marker","normal"})
    void n13ArmedAndCompletedRecordsMustBelongToOneSite(String mode) {
        var prior=Global.getSector();var settings=Global.getSettings();
        try {
            Global.setSettings(whiteSettings());
            var h=signalWorld(-359216493168868283L,true);
            var a=signalWorld(-359216493168868283L,true);
            var b=signalWorld(-359216493168868283L,false);
            Global.setSector(h); CoopWorldIdentityRegistry.install(h,CoopWorldIdentity.capture(h));
            var t=h.getAllLocations().get(0).getTerrainCopy().get(0);
            var q=SignalFixture.request((Field)t.getPlugin());
            var calls=new AtomicInteger();var record=SignalFixture.record(h,q,true,"actor",calls);
            SignalFixture.apply(h,record);var cut=coop.career.DebrisTransmitter.stamp(h);
            Global.setSector(b);CoopWorldIdentityRegistry.install(b,CoopWorldIdentity.capture(b));
            assertThrows(RuntimeException.class,()->SignalFixture.apply(b,record));
            assertTrue(SignalFixture.rows(b).isEmpty());
            Global.setSector(a);CoopWorldIdentityRegistry.install(a,CoopWorldIdentity.capture(a));
            var flags=a.getAllLocations().get(0).getTerrainCopy().get(0).getMemoryWithoutUpdate();
            if(mode.equals("wrong-marker"))flags.set("$coopTransmitter033","other-site");
            if(mode.equals("unknown-state")){
                SignalFixture.rows(a).put(SignalFixture.key(q),record.replace("SIGNAL","UNKNOWN"));
                flags.unset(MemFlags.SALVAGE_SPECIAL_DATA);
                assertThrows(IllegalStateException.class,()->coop.career.DebrisTransmitter.stamp(a));
            }else if(mode.equals("normal")){
                SignalFixture.apply(a,record);
                for(int pass=0;pass<2;pass++){
                    CoopWorldIdentityRegistry.invalidate();
                    assertEquals(cut,coop.career.DebrisTransmitter.stamp(a));
                    CoopWorldIdentityRegistry.install(a,CoopWorldIdentity.capture(a));
                    SignalFixture.apply(a,record);
                }
            }else{
                String invalid=mode.equals("blank-owner")?record.replace("actor",""):record;
                assertThrows(IllegalStateException.class,()->SignalFixture.apply(a,invalid));
                assertTrue(flags.contains(MemFlags.SALVAGE_SPECIAL_DATA));
                assertTrue(SignalFixture.rows(a).isEmpty());
            }
            assertEquals(1,calls.get());
        } finally { CoopWorldIdentityRegistry.invalidate(); Global.setSector(prior);Global.setSettings(settings); }
    }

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
            flags.unset(MemFlags.SALVAGE_SPECIAL_DATA);
            assertFalse(CoopAppliedWorld.matchesLoaded(s,before),"07: same field and same seed cannot replace an armed trap");
            flags.set(MemFlags.SALVAGE_SPECIAL_DATA,t);
            assertTrue(CoopAppliedWorld.matchesLoaded(s,before));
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
                assertThrows(coop.career.DebrisTransmitter.MissingReceipt.class,()->CoopAppliedWorld.capture(s,()->"empty/0"));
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

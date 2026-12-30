package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageSpecialInteraction;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.seed.*;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageSpecialAssigner;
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
        checkWorld(false);
    }
    @Test void coldReadCapturesTheFirstDisappearingTrapWithoutAdoptingTheOtherSeat() {
        var prop=System.getProperty("coop.cutAudit");
        var writer=new java.io.StringWriter();
        var listener=new org.apache.log4j.WriterAppender(new org.apache.log4j.PatternLayout("%m%n"),writer);
        var logger=coop.util.CoopLog.getLogger(coop.career.DebrisTransmitter.class);
        logger.addAppender(listener);
        try {
            System.setProperty("coop.cutAudit","true");
            checkWorld(true);
            String log=writer.toString();
            assertTrue(log.contains("site=1270") && log.contains("ARMED->ABSENT"),log);
            assertTrue(log.contains("site=1270 ARMED->ARMED") && log.contains("params="),log);
            assertEquals(log.indexOf("ARMED->ABSENT"),log.lastIndexOf("ARMED->ABSENT"));
            assertFalse(log.contains("site=1271 ARMED->ABSENT"));
            assertTrue(log.contains("site=1271 UNKNOWN->ARMED"));
            writer.getBuffer().setLength(0);
            System.setProperty("coop.cutAudit","false");
            checkWorld(true);
            assertFalse(writer.toString().contains("Coop transmitter edge"));
        } finally {
            logger.removeAppender(listener);
            listener.close();
            if(prop==null)System.clearProperty("coop.cutAudit");else System.setProperty("coop.cutAudit",prop);
        }
    }
    private void checkWorld(boolean pair) {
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
                case "getId"->pair?"1270":"field";
                case "getContainingLocation"->system;
                case "isAlive"->true;
                case "getPlugin"->fs[0];
                case "getMemoryWithoutUpdate"->flags;
                default->null;
            });
            fs[0]=new Field(token);tokens.add(token);
            if(pair){
                var twin=memory(new HashMap<>());
                twin.set(MemFlags.SALVAGE_SEED,42L);twin.set(MemFlags.SALVAGE_SPECIAL_DATA,t);
                var other=new Field[1];
                var second=proxy(CampaignTerrainAPI.class,(n,a)->switch(n) {
                    case "getId"->"1271";
                    case "getContainingLocation"->system;
                    case "isAlive"->true;
                    case "getPlugin"->other[0];
                    case "getMemoryWithoutUpdate"->twin;
                    default->null;
                });
                other[0]=new Field(second);tokens.add(second);
            }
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
            if(pair)assertFalse(CoopAppliedWorld.matchesLoaded(s,cut));
            assertTrue(db.isEmpty());
        } finally {
            CoopWorldIdentityRegistry.invalidate();
            Global.setSector(prior);Global.setSettings(settings);
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"unassigned","removed","matching","nativeEnd","nativeKeep"})
    void n13OriginalDebrisSeedsDoNotProveNativeSpecialAssignment(String cut) {
        var prior=Global.getSector();var settings=Global.getSettings();
        var audit=System.getProperty("coop.cutAudit");
        var writer=new java.io.StringWriter();
        var listener=new org.apache.log4j.WriterAppender(new org.apache.log4j.PatternLayout("%m%n"),writer);
        var logger=coop.util.CoopLog.getLogger(coop.career.DebrisTransmitter.class);
        logger.addAppender(listener);
        Global.setSettings(whiteSettings());
        var priorRng=StarSystemGenerator.random;
        try {
            System.setProperty("coop.cutAudit","true");
            var point=new Vector2f(-5785,-27532);
            var tokens=new ArrayList<CampaignTerrainAPI>();
            var sys=proxy(StarSystemAPI.class,(n,a)->switch(n){
                case "getId"->"zenerre";
                case "getTerrainCopy"->List.copyOf(tokens);
                case "getPlanets","getEntitiesWithTag","getAllEntities","getCustomEntities"->List.of();
                case "hasTag"->Set.of("theme_remnant","theme_remnant_suppressed").contains(a[0]);
                case "getLocation"->point;
                default->null;
            });
            var econ=proxy(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,(n,a)->n.equals("getMarketsCopy")?List.of():null);
            var db=new HashMap<String,Object>();
            var rules=proxy(RulesAPI.class,(n,a)->null);
            var sector=proxy(SectorAPI.class,(n,a)->switch(n){
                case "getRules"->rules;
                case "getAllLocations","getStarSystems"->List.of(sys);
                case "getPersistentData"->db;
                case "getEconomy"->econ;
                default->null;
            });
            Global.setSector(sector);
            var system=new BaseThemeGenerator.StarSystemData();system.system=sys;
            var context=new SalvageSpecialAssigner.SpecialCreationContext();context.themeId="remnant";
            coop.career.DebrisTransmitter.observe(sector,"BEFORE_PROCGEN");
            var changes=new ArrayList<String>();
            for(int index=0;index<2;index++){
                String id=String.valueOf(1270+index);
                var memory=memory(new HashMap<String,Object>(){
                    void log(String action){
                        var stack=StackWalker.getInstance().walk(path->path.filter(frame->
                                frame.getMethodName().equals("assignSpecials") || frame.getMethodName().equals("setSalvageSpecial")
                                || frame.getMethodName().equals("endSpecial")).map(Object::toString).toList());
                        changes.add(id+action);
                        System.out.println("N13 memory "+cut+" site="+id+action+" source="+stack);
                    }
                    public Object put(String k,Object v) {
                        if(k.equals(MemFlags.SALVAGE_SPECIAL_DATA))log(" SET");
                        return super.put(k,v);
                    }
                    public Object remove(Object k) {
                        if(k.equals(MemFlags.SALVAGE_SPECIAL_DATA))log(" UNSET");
                        return super.remove(k);
                    }
                });
                memory.set(MemFlags.SALVAGE_SEED,index==0?-359216493168868283L:-8087617186189844654L);
                Field[] field=new Field[1];
                var entity=proxy(CampaignTerrainAPI.class,(n,a)->switch(n){
                    case "getId"->id;
                    case "getContainingLocation"->sys;
                    case "isAlive"->true;
                    case "getLocationInHyperspace"->point;
                    case "getPlugin"->field[0];
                    case "getMemoryWithoutUpdate"->memory;
                    default->null;
                });
                field[0]=new Field(entity);tokens.add(entity);
                system.generated.add(new BaseThemeGenerator.AddedEntity(entity,null,"debris_field"));
            }
            coop.career.DebrisTransmitter.observe(sector,"CREATED");
            // Drive the RC8 weighted picker, never install transmitter data from the test.
            boolean skip=cut.equals("unassigned");
            var choices=new ArrayDeque<Float>(skip?List.of(0f,.95f,0f):List.of(.95f,0f,.95f,0f));
            var strengths=new ArrayDeque<Integer>(skip?List.of(20):List.of(4,20));
            StarSystemGenerator.random=new Random(7){
                public float nextFloat(){return choices.remove();}
                public int nextInt(int bound){assertEquals(22,bound);return strengths.remove();}
            };
            SalvageSpecialAssigner.assignSpecials(List.of(system),context);
            assertTrue(choices.isEmpty()&&strengths.isEmpty());
            coop.career.DebrisTransmitter.observe(sector,"ASSIGNED");
            var first=tokens.get(0).getMemoryWithoutUpdate();
            var second=tokens.get(1).getMemoryWithoutUpdate();
            if(skip)assertNull(first.get(MemFlags.SALVAGE_SPECIAL_DATA));
            else assertEquals(40f,((TransmitterTrapSpecialData)first.get(MemFlags.SALVAGE_SPECIAL_DATA)).params.combatPts);
            assertEquals(120f,((TransmitterTrapSpecialData)second.get(MemFlags.SALVAGE_SPECIAL_DATA)).params.combatPts);
            var expected=new ArrayList<>(skip?List.of("1271 SET"):List.of("1270 SET","1271 SET"));
            assertEquals(expected,changes);
            if(cut.equals("removed"))first.unset(MemFlags.SALVAGE_SPECIAL_DATA);
            // Exercise the engine's actual cleanup with only the completion
            // decision supplied by a stub, not the native reinforcement fleet.
            if(cut.startsWith("native")){
                var plugin=proxy(SalvageSpecialInteraction.SalvageSpecialPlugin.class,(n,args)->switch(n){
                    case "isDone"->true;
                    case "shouldShowAgain"->cut.equals("nativeKeep");
                    default->null;
                });
                var dialog=proxy(InteractionDialogAPI.class,(n,args)->null);
                new SalvageSpecialInteraction.SalvageSpecialDialogPlugin(null,plugin,first.get(MemFlags.SALVAGE_SPECIAL_DATA),
                        Map.of(MemKeys.ENTITY,first)).init(dialog);
            }
            boolean vanished=cut.equals("removed")||cut.equals("nativeEnd");
            if(vanished)expected.add("1270 UNSET");
            assertEquals(expected,changes);
            coop.career.DebrisTransmitter.observe(sector,"TIME_PASS");
            assertEquals(-359216493168868283L,first.getLong(MemFlags.SALVAGE_SEED));
            assertEquals(-8087617186189844654L,second.getLong(MemFlags.SALVAGE_SEED));
            assertTrue(db.isEmpty());
            var trace=writer.toString();
            assertTrue(trace.contains("BEFORE_PROCGEN sites=0 complete=true"),trace);
            assertEquals(!skip,trace.contains("site=1270 ABSENT->ARMED"),trace);
            assertTrue(trace.contains("site=1271 ABSENT->ARMED"),trace);
            assertEquals(vanished,trace.contains("site=1270 ARMED->ABSENT"),trace);
            var fingerprint=coop.career.DebrisTransmitter.stamp(sector);
            assertEquals(fingerprint,coop.career.DebrisTransmitter.stamp(sector));
            assertEquals(expected,changes);
            assertTrue(db.isEmpty());
            System.out.println("N13 cold-read "+cut+" stamp="+fingerprint);
            assertFalse(trace.contains("site=1271 ARMED->ABSENT"));
            System.out.println("N13 branch="+cut+" RC8 "+trace);
        } finally{
            StarSystemGenerator.random=priorRng;
            logger.removeAppender(listener);listener.close();
            if(audit==null)System.clearProperty("coop.cutAudit");else System.setProperty("coop.cutAudit",audit);
            Global.setSector(prior);Global.setSettings(settings);
        }
    }
}

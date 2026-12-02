package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.loading.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11AAFeatureTest {
    @org.junit.jupiter.api.BeforeAll static void initializeNativeSettings() throws Exception {
        var old=com.fs.starfarer.api.Global.getSettings();
        try{com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());Class.forName("com.fs.starfarer.api.util.Misc");Class.forName("com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl");}
        finally{com.fs.starfarer.api.Global.setSettings(old);}
    }
    @Test void nativeVentingPresentationStartsAndStopsWithoutIssuingPilotCommands(){
        AtomicBoolean venting=new AtomicBoolean();AtomicInteger starts=new AtomicInteger(),stops=new AtomicInteger(),commands=new AtomicInteger();
        var flux=api(FluxTrackerAPI.class,(m,a)->{if(m.equals("isVenting"))return venting.get();if(m.equals("ventFlux")){venting.set(true);starts.incrementAndGet();}if(m.equals("stopVenting")){venting.set(false);stops.incrementAndGet();}return null;});
        var ship=api(ShipAPI.class,(m,a)->{if(m.equals("getFluxTracker"))return flux;if(m.equals("giveCommand"))commands.incrementAndGet();return null;});
        var d=CoopCombatEngineReplicaTest.frame().shipStates().get(0);var visuals=new CoopCombatShipVisuals();
        for(boolean value:new boolean[]{true,true,false}){
            var v=new CoopCombatAuthorityFrame.VisualState("","IDLE",0,0,1,1,-1,-1,0,0,0,false,value);
            visuals.apply(ship,new CoopCombatAuthorityFrame.ShipState(d.entityId(),d.variantId(),d.hitpoints(),d.currentFlux(),d.hardFlux(),d.combatReadiness(),d.armorWidth(),d.armorHeight(),d.armor(),d.vents(),d.capacitors(),d.hullMods(),d.wings(),false,1,v));
        }
        assertEquals(1,starts.get());assertEquals(1,stops.get());assertEquals(0,commands.get());visuals.cleanup();
    }
    @Test void systemMotePresentationUsesNativeMissileAndCannotResolveDamage(){
        Map<String,Object> writes=new HashMap<>();AtomicInteger spawns=new AtomicInteger();var pos=new Vector2f();var velocity=new Vector2f();
        var damage=api(DamageAPI.class,(m,a)->{if(m.startsWith("set"))writes.put(m,a[0]);return null;});
        var source=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?List.of():null);
        var missile=api(MissileAPI.class,(m,a)->switch(m){case "getLocation"->pos;case "getVelocity"->velocity;case "getDamage"->damage;default->{if(m.startsWith("set"))writes.put(m,a[0]);yield null;}});
        var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("spawnProjectile")){assertNull(a[1]);assertEquals("motelauncher",a[2]);spawns.incrementAndGet();return missile;}if(m.equals("isEntityInPlay"))return true;return null;});
        String id=CoopD11UNativePresentationTest.SHIP;var state=new CoopCombatAuthorityFrame.EntityState("mote","",CoopSharedCombatFrame.EntityKind.MISSILE,CoopSharedCombatFrame.Side.HOSTILE,"mote","",20,30,10,0,45,0,0,0,0,true).withOrigin(id,"","motelauncher");
        var presentation=new CoopCombatNativePresentation(engine,key->id.equals(key)?source:null);presentation.offer(CoopD11UNativePresentationTest.frame(1,List.of(state),List.of(),List.of(),List.of()),1000);presentation.advance(1000);presentation.advance(1010);
        assertEquals(1,spawns.get());assertEquals(CollisionClass.NONE,writes.get("setCollisionClass"));assertEquals(0f,writes.get("setDamageAmount"));assertEquals(0f,writes.get("setDamage"));assertTrue(writes.containsKey("setMissileAI"));assertNull(writes.get("setMissileAI"));
    }
    @Test void alternatingGroupWithoutActiveWeaponStillStartsTheFirstUsableWeapon(){
        AtomicInteger shots=new AtomicInteger();var weapon=api(WeaponAPI.class,(m,a)->{if(m.equals("setForceFireOneFrame")&&Boolean.TRUE.equals(a[0]))shots.incrementAndGet();return null;});
        var group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "getWeaponsCopy"->List.of(weapon);case "getType"->WeaponGroupType.ALTERNATING;default->null;});
        var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation"->new Vector2f();case "getWeaponGroupsCopy"->List.of(group);default->null;});
        var ai=new CoopCombatPilotShipAI(ship,null);ai.setInput(new CoopCombatInputCommand("s","b","guest",1,1,"entity",0,0,0,1,-1,false,false,""));ai.advance(.016f);assertEquals(1,shots.get());
    }
    @Test void ventingRoundTripsAndV8DefaultsToNotVenting(){
        var base=CoopCombatEngineReplicaTest.frame();var d=base.shipStates().get(0);var v=new CoopCombatAuthorityFrame.VisualState("","IDLE",0,0,1,1,-1,-1,0,0,0,false,true);
        var detail=new CoopCombatAuthorityFrame.ShipState(d.entityId(),d.variantId(),d.hitpoints(),d.currentFlux(),d.hardFlux(),d.combatReadiness(),d.armorWidth(),d.armorHeight(),d.armor(),d.vents(),d.capacitors(),d.hullMods(),d.wings(),d.phased(),d.alpha(),v);
        var frame=new CoopCombatAuthorityFrame("s","b","host",1,1,base.entities(),base.weapons(),List.of(),List.of(detail),List.of());
        assertTrue(CoopCombatAuthorityFrame.decodeBody(frame.encodeBody()).shipStates().get(0).visual().venting());
        var rows=new ArrayList<String>();for(String row:frame.encodeBody().replaceFirst("H\\|"+CoopCombatAuthorityFrame.VERSION+"\\|","H|8|").split("\n"))rows.add(row.startsWith("H|")?row.substring(0,row.lastIndexOf('|')):row.startsWith("E|")?String.join("|",Arrays.copyOf(row.split("\\|",-1),25)):row.startsWith("S|")?row.substring(0,row.lastIndexOf('|')):row);
        assertFalse(CoopCombatAuthorityFrame.decodeBody(String.join("\n",rows)).shipStates().get(0).visual().venting());
    }
    @Test void nativeMissileWeaponSpecPreservesSystemMotesWithoutAMountedWeapon(){var spec=api(WeaponSpecAPI.class,(m,a)->m.equals("getWeaponId")?"motelauncher":null);var mote=api(MissileAPI.class,(m,a)->m.equals("getWeaponSpec")?spec:null);assertEquals("motelauncher",CoopCombatAuthorityCapture.nativeWeaponId(mote));assertTrue(CoopCombatNativePresentation.systemWeapon("motelauncher"));assertTrue(CoopCombatNativePresentation.systemWeapon("motelauncher_hf"));assertFalse(CoopCombatNativePresentation.systemWeapon("untrusted_script"));}
    @Test void targetSelectionUsesTheNearestLiveEnemyAndSetsNativeHudTarget(){
        AtomicReference<ShipAPI> target=new AtomicReference<>();var pilot=api(ShipAPI.class,(m,a)->{if(m.equals("getMouseTarget"))return new Vector2f(100,100);if(m.equals("setShipTarget"))target.set((ShipAPI)a[0]);return null;});
        var enemy=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getOwner"->1;case "getLocation"->new Vector2f(105,100);default->null;});
        var ally=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation"->new Vector2f(100,100);default->null;});
        var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.of(ally,enemy,pilot):null);assertSame(enemy,CoopCombatTargeting.select(engine,pilot));assertSame(enemy,target.get());
    }
    @Test void stationUsesMarketIdentityAcrossDifferentNativeFleetIds(){
        AtomicReference<MarketAPI> marketRef=new AtomicReference<>();AtomicReference<CampaignFleetAPI> stationRef=new AtomicReference<>();
        var stationMemory=api(MemoryAPI.class,(m,a)->m.equals("get")&&a[0].equals("$stationMarket")?marketRef.get():null);
        var station=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"local-id-different-on-host";case "isStationMode"->true;case "getMemoryWithoutUpdate"->stationMemory;default->null;});stationRef.set(station);
        var entityMemory=api(MemoryAPI.class,(m,a)->m.equals("get")?stationRef.get():null);
        var entity=api(SectorEntityToken.class,(m,a)->switch(m){case "hasTag"->true;case "getMemoryWithoutUpdate"->entityMemory;default->null;});
        var market=api(MarketAPI.class,(m,a)->switch(m){case "getId"->"jangala";case "getConnectedEntities"->Set.of(entity);default->null;});marketRef.set(market);
        var economy=api(EconomyAPI.class,(m,a)->m.equals("getMarket")?market:null);var sector=api(SectorAPI.class,(m,a)->m.equals("getEconomy")?economy:null);
        assertEquals("station-market:jangala",CoopStationFleetIdentity.id(station));assertSame(station,CoopStationFleetIdentity.resolve(sector,"station-market:jangala"));assertNull(CoopStationFleetIdentity.resolve(sector,"unrelated-id"));
    }
}

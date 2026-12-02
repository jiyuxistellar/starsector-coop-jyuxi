package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual native capture and sender→wire→receiver calls; no native renderer or FPS claim. */
class CoopCombatHostHotPathTest {
    static final class Rig implements AutoCloseable {
        final AtomicInteger weaponReads=new AtomicInteger();
        final AtomicReference<float[][]> grid=new AtomicReference<>(new float[][]{{1,2},{3,4}});
        final AtomicReference<List<WeaponAPI>> guns=new AtomicReference<>();
        final ArmorGridAPI armor=api(ArmorGridAPI.class,(m,a)->m.equals("getGrid")?grid.get():null);
        final ShipHullSpecAPI hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"wolf":null);
        final ShipVariantAPI variant=api(ShipVariantAPI.class,(m,a)->switch(m){
            case "getHullVariantId"->"wolf_Standard";case "getHullMods"->Set.of("hardenedshields");
            case "getWings"->List.of("broadsword_wing");case "getNumFluxVents"->5;case "getNumFluxCapacitors"->3;default->null;
        });
        final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
            case "getFleetMemberId","getId"->"host-hot-path";case "getName"->"Native read budget";
            case "getHullSpec"->hull;case "getVariant"->variant;case "getArmorGrid"->armor;
            case "getAllWeapons"->{weaponReads.incrementAndGet();yield guns.get();}
            case "getLocation","getVelocity"->new Vector2f();case "getHullLevel"->.5f;
            case "getHitpoints"->500f;case "getMaxHitpoints","getMaxFlux"->1000f;
            case "getCurrentCR"->.6f;case "isAlive"->true;default->null;
        });
        final CombatListenerManagerAPI listeners=api(CombatListenerManagerAPI.class,(m,a)->null);
        final ArrayList<ShipAPI> roster=new ArrayList<>();
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->roster;case "getPlayerShip"->ship;case "getListenerManager"->listeners;
            case "getMissiles","getProjectiles","getBeams"->List.of();default->null;
        });
        final CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();
        Rig(){guns.set(List.of(weapon("a")));roster.add(ship);}
        static WeaponAPI weapon(String name){
            var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"slot-"+name:null);
            var spec=api(WeaponSpecAPI.class,(m,a)->m.equals("getWeaponId")?"gun-"+name:null);
            return api(WeaponAPI.class,(m,a)->switch(m){case "getSlot"->slot;case "getSpec"->spec;case "getId"->"gun-"+name;case "getChargeLevel"->.25f;default->null;});
        }
        CoopCombatAuthorityFrame frame(int tick){return capture.capture(engine,"s","b","host",tick,ignored->null,1000+33L*tick);}
        @Override public void close(){capture.cleanup(engine);}
    }

    @Test void eachNativeWeaponRosterIsReadOnceAndSharedByBothResolvedChannels(){
        try(var r=new Rig()){
            var first=r.frame(1);assertEquals(1,r.weaponReads.get());assertEquals("gun-a",first.weapons().get(0).weaponId());
            assertEquals("slot-a",r.capture.nativeStates().values().iterator().next().weapons().get(0).slot());
            r.guns.set(List.of(Rig.weapon("b"),Rig.weapon("c")));
            var next=r.frame(2);assertEquals(2,r.weaponReads.get());assertEquals(2,next.weapons().size());
            assertEquals(Set.of("gun-b","gun-c"),new HashSet<>(next.weapons().stream().map(WeaponState::weaponId).toList()));
            assertEquals(List.of("slot-b","slot-c"),r.capture.nativeStates().values().iterator().next().weapons().stream().map(CoopCombatNativeRuntime.Weapon::slot).toList());
        }
    }

    @Test void unchangedArmorReusesEncodingButDamageRepairAndShapeAreObservedImmediately(){
        try(var r=new Rig()){
            var initial=r.frame(1).shipStates().get(0);String encoded=initial.armor();
            assertSame(encoded,r.frame(2).shipStates().get(0).armor(),"unchanged armor must not allocate a new encoded string");
            r.grid.get()[1][1]=.25f;var damaged=r.frame(3).shipStates().get(0);
            assertNotEquals(encoded,damaged.armor());assertEquals(.25f,ByteBuffer.wrap(Base64.getDecoder().decode(damaged.armor())).getFloat(12));
            r.grid.get()[1][1]=4f;assertEquals(encoded,r.frame(4).shipStates().get(0).armor());
            r.grid.set(new float[][]{{9,8,7}});var resized=r.frame(5).shipStates().get(0);
            assertEquals(1,resized.armorWidth());assertEquals(3,resized.armorHeight());
            assertEquals(7f,ByteBuffer.wrap(Base64.getDecoder().decode(resized.armor())).getFloat(8));
        }
    }

    @Test void malformedArmorCannotPoisonTheLastGoodEncodingAndCleanupReleasesIt(){
        try(var r=new Rig()){
            String good=r.frame(1).shipStates().get(0).armor();
            r.grid.set(new float[][]{{8,9},{10}});assertThrows(IllegalArgumentException.class,()->r.frame(2));
            r.grid.set(new float[][]{{1,2},{3,4}});assertSame(good,r.frame(3).shipStates().get(0).armor());
            r.capture.cleanup(r.engine);String after=r.frame(4).shipStates().get(0).armor();assertEquals(good,after);assertNotSame(good,after);
            var other=r.capture.capture(r.engine,"next-session","next-battle","host",5,ignored->null,1200);
            assertEquals(after,other.shipStates().get(0).armor());assertNotSame(after,other.shipStates().get(0).armor(),"new battle cannot retain old armor storage");
        }
    }

    @Test void armorStorageRemainsBoundedAcrossLargeRotatingRosters()throws Exception{
        try(var r=new Rig()){
            r.roster.clear();
            for(int n=0;n<300;n++){
                final String id="cache-member-"+n;
                r.roster.add((ShipAPI)java.lang.reflect.Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(self,method,args)->{
                    if(method.getDeclaringClass()==Object.class)return switch(method.getName()){case "hashCode"->System.identityHashCode(self);case "equals"->self==args[0];default->id;};
                    if(method.getName().equals("getFleetMemberId")||method.getName().equals("getId"))return id;
                    return method.invoke(r.ship,args);
                }));
            }
            var cache=CoopCombatAuthorityCapture.class.getDeclaredField("armorSnapshots");cache.setAccessible(true);
            var seen=new HashSet<String>();
            for(int tick=1;tick<=8;tick++){
                var frame=r.frame(tick);assertEquals(256,frame.shipStates().size());
                frame.shipStates().forEach(s->{seen.add(s.entityId());assertEquals(2,s.armorWidth());assertEquals(2,s.armorHeight());});
                assertTrue(((Map<?,?>)cache.get(r.capture)).size()<=256,"cached native grids are bounded independently of the full roster");
            }
            assertEquals(300,seen.size());r.capture.cleanup(r.engine);assertTrue(((Map<?,?>)cache.get(r.capture)).isEmpty());
        }
    }

    static EntityState ship(int n,String name){return new EntityState(new CoopBattleEntityId("host","fleet-member:hot-"+n).wireKey(),"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"wolf",name,n,0,0,0,0,0,1,0,0,true);}
    static CoopCombatAuthorityFrame frame(int tick,List<EntityState> entities,List<WeaponState> weapons,List<ShipState> details,List<BeamState> beams){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*33L,entities,weapons,List.of(),details,List.of(),beams,1000+tick*33L);}
    static void deliver(CoopCombatEntityStream.Receiver receiver,List<String> packets,long now){
        for(var packet:packets){var datagram=coop.net.CoopMessages.parseDatagram(packet);for(var section:datagram.sections())receiver.accept("host",section.body(),section.chunk(),section.epoch(),now);}
    }

    @Test void indexedBeamChannelsPreserveEverySourceAndClearStoppedBeams(){
        var a=ship(0,"a");var b=ship(1,"b");
        var a1=new BeamState(1,2,3,4,5,0xffaabbcc,.5f,a.entityId(),"slot-a");
        var a2=new BeamState(5,6,7,8,9,0xffddeeff,.7f,a.entityId(),"slot-b");
        var b1=new BeamState(9,10,11,12,13,0xff112233,.9f,b.entityId(),"slot-c");
        var unrelated=new BeamState(0,0,1,1,1,0xff000000,.1f,"unknown-source","unowned");
        var sender=new CoopCombatEntityStream.Sender("s","b","host");var receiver=new CoopCombatEntityStream.Receiver("s","b","host");
        deliver(receiver,sender.encode(frame(1,List.of(a,b),List.of(),List.of(),List.of(a1,b1,unrelated,a2)),Map.of(),1033),1033);
        assertEquals(Set.of(a1,a2,b1),new HashSet<>(receiver.flush(1033).beams()));
        deliver(receiver,sender.encode(frame(2,List.of(a,b),List.of(),List.of(),List.of(b1)),Map.of(),1066),1066);
        assertEquals(List.of(b1),receiver.flush(1066).beams(),"removing one source's beam still emits its empty channel");
    }

    @Test void staticProfileChangesStillRegenerateWhileDynamicChannelsDoNot(){
        var e=ship(0,"original");var base=CoopCombatEngineReplicaTest.frame().shipStates().get(0);
        var s=new ShipState(e.entityId(),"wolf_Standard",10,2,1,.5f,0,0,"",3,4,"hm","wing",false,1,base.visual());
        var w=new WeaponState(e.entityId(),"slot","laser",0,20,false,false,0);
        var sender=new CoopCombatEntityStream.Sender("s","b","host");
        for(int tick=1;tick<=3;tick++)sender.encode(frame(tick,List.of(e),List.of(w),List.of(s),List.of()),Map.of(),1000+33L*tick);
        long before=sender.definitions;
        var dynamic=new ShipState(e.entityId(),s.variantId(),5,4,2,.4f,0,0,"",3,4,"hm","wing",true,.5f,base.visual());
        sender.encode(frame(4,List.of(e),List.of(new WeaponState(e.entityId(),"slot","laser",20,10,true,true,15)),List.of(dynamic),List.of()),Map.of(),1132);
        assertEquals(before,sender.definitions,"hull, flux, readiness, phase and weapon state are dynamic");
        sender.encode(frame(5,List.of(ship(0,"renamed")),List.of(w),List.of(s),List.of()),Map.of(),1165);assertEquals(before+1,sender.definitions);
        var fit=new ShipState(e.entityId(),"wolf_Custom",10,2,1,.5f,0,0,"",7,8,"hm2","wing2",false,1,base.visual());
        sender.encode(frame(6,List.of(ship(0,"renamed")),List.of(w),List.of(fit),List.of()),Map.of(),1198);assertEquals(before+2,sender.definitions);
        sender.encode(frame(7,List.of(ship(0,"renamed")),List.of(new WeaponState(e.entityId(),"slot","blaster",0,20,false,false,0)),List.of(fit),List.of()),Map.of(),1231);assertEquals(before+3,sender.definitions);
    }
}

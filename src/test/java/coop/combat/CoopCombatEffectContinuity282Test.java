package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import coop.net.CoopMessages;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.function.BiFunction;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static coop.combat.CoopCombatEntityStream.*;

/** External read-only behavioral probe. All implementation classes are loaded from supplied JAR. */
class CoopCombatEffectContinuity282Test {
    static int checks;
    static void check(boolean value,String reason){checks++;if(!value)throw new AssertionError(reason);}
    @SuppressWarnings("unchecked")
    static <T>T api(Class<T> type,BiFunction<String,Object[],Object> answer){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(self,m,args)->{
            if(m.getName().equals("hashCode"))return System.identityHashCode(self);
            if(m.getName().equals("equals"))return self==args[0];
            if(m.getName().equals("toString"))return type.getSimpleName()+"Fixture";
            Object value=answer.apply(m.getName(),args==null?new Object[0]:args);
            if(value!=null||!m.getReturnType().isPrimitive())return value;
            if(m.getReturnType()==boolean.class)return false;
            if(m.getReturnType()==float.class)return 0f;
            if(m.getReturnType()==double.class)return 0d;
            if(m.getReturnType()==long.class)return 0L;
            if(m.getReturnType()==byte.class)return (byte)0;
            if(m.getReturnType()==short.class)return (short)0;
            if(m.getReturnType()==char.class)return (char)0;
            if(m.getReturnType()==void.class)return null;
            return 0;
        });
    }
    static final String A=new CoopBattleEntityId("host","fleet-member:a").wireKey();
    static final String B=new CoopBattleEntityId("host","fleet-member:b").wireKey();
    static final String SLOT="WS0001",GUN="gravitonbeam";
    static EntityState entity(String id){return new EntityState(id,"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"eagle","Eagle",0,0,0,0,0,0,1,0,0,true);}
    static CoopCombatAuthorityFrame frame(long tick,String id){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*33,List.of(entity(id)),List.of(new WeaponState(id,SLOT,GUN,0,-1,true,false,0)),List.of()).withAuthorityMillis(10000+tick*33);}
    static List<byte[]> records(long tick,String id,int key,boolean definition){
        var f=frame(tick,id);var profile=new Profile(1,CoopCombatEntityStream.definition(f,entity(id),null,f.weapons()));
        var result=new ArrayList<byte[]>();if(definition)result.add(profileRecord(key,profile));
        result.add(dynamicRecord(key,profile,null,entity(id),null,f.weapons(),null));
        var beam=new CoopCombatAuthorityFrameBinary.Output();beam.writeByte(BEAMS);beam.count(key);beam.count(1);
        beam.record(new BeamState(0,0,100,0,10,0xffffffff,1,"",SLOT));result.add(beam.finish());return result;
    }
    static final class Rig implements AutoCloseable {
        boolean force,noFire,paused;long serial;
        final CoopCombatSyncClient client=new CoopCombatSyncClient("s","b","host","guest","lease",x->{},false,()->0L);
        final CoopCombatSnapshotBuffer snapshots=new CoopCombatSnapshotBuffer();
        final WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?SLOT:null);
        final WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m){
            case "getId"->GUN;case "getSlot"->slot;case "isBeam"->true;case "getBeams"->List.of();
            case "setForceFireOneFrame"->{force=(boolean)a[0];yield null;}
            case "setForceNoFireOneFrame"->{noFire=(boolean)a[0];yield null;}
            default->null;
        });
        final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getAllWeapons"->List.of(weapon);case "isAlive"->true;case "getLocation","getVelocity"->new Vector2f();default->null;});
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isPaused"->paused;case "getShips"->List.of(ship);case "getProjectiles","getMissiles"->List.of();default->null;});
        final CoopCombatNativePresentation presentation=new CoopCombatNativePresentation(engine,id->B.equals(id)?ship:null);
        Rig(){presentation.nativeWeapons(s->s==ship,s->false,()->0);presentation.setMotionSampler(snapshots::motionSample);}
        CoopCombatSyncClient.Publication deliver(long tick,String id,int key,boolean definition,long received){
            byte[] raw=Sender.batch(frame(tick,id),records(tick,id,key,definition));
            for(String packet:CoopCombatStreamWire.encode(raw,"b","s","host",++serial,received)){
                var section=CoopMessages.parseDatagram(packet).sections().get(0);
                client.accept(section.body(),section.chunk(),section.epoch(),received);
            }
            var publication=client.poll();check(publication!=null,"publication exists");check(!client.holding(),"decoder healthy");return publication;
        }
        void apply(CoopCombatSyncClient.Publication p,long renderNow){
            check(snapshots.offer(p.frame(),p.received(),p.motion()),"real snapshot accepts publication");
            // Exact EngineReplica display/offerWeapons parameters; rendering uses game-thread time.
            presentation.offer(p.frame(),p.received());
            force=false;noFire=false; // native weapon consumes these one-frame flags between frames.
            presentation.advance(renderNow);
        }
        long expired(){String stats=presentation.statistics();return Long.parseLong(stats.split("weaponLeaseExpirations=",2)[1].split(" ",2)[0]);}
        public void close(){presentation.cleanup();client.close();}
    }

    @Test void actualSameTickWireBatchesKeepNativeBeamThroughoutLaterArrival(){
        try(var r=new Rig()){
            r.apply(r.deliver(10,A,1,true,1000),1000);r.apply(r.deliver(10,B,2,true,1000),1000);
            assertTrue(r.force);r.apply(r.deliver(11,A,1,false,1100),1100);assertTrue(r.force);
            var late=r.deliver(11,B,2,false,1110);
            assertEquals(1100,late.received());assertEquals(1110,late.motion().get(B).receivedAt());
            assertTrue(late.frame().weapons().stream().anyMatch(w->w.shipEntityId().equals(B)&&w.firing()));
            assertTrue(late.frame().beams().stream().anyMatch(b->b.sourceEntityId().equals(B)));
            r.apply(late,1110);assertTrue(r.force);assertFalse(r.noFire);assertEquals(0,r.expired());
            for(int n=1;n<=6;n++){r.force=false;r.presentation.advance(1110+n*16);assertTrue(r.force);}
            r.apply(r.deliver(12,A,1,false,1210),1210);assertTrue(r.force);assertEquals(0,r.expired());
        }
    }
    @Test void actualClockRollbackAndExactFiveHundredMillisecondLeaseRemainEnforced(){
        try(var r=new Rig()){
            r.apply(r.deliver(10,B,2,true,1000),1000);
            r.force=false;r.presentation.advance(1500);assertTrue(r.force);assertEquals(0,r.expired());
            r.presentation.advance(1501);assertFalse(r.force);assertTrue(r.noFire);assertEquals(1,r.expired());
            r.apply(r.deliver(11,A,1,true,1502),1502);assertFalse(r.force,"unrelated publication cannot renew old slot");
        }
        try(var r=new Rig()){
            r.apply(r.deliver(10,B,2,true,1000),1000);
            r.apply(r.deliver(11,A,1,true,900),900);assertFalse(r.force);assertTrue(r.noFire);assertEquals(1,r.expired());
        }
    }
    @Test void pausedAdvanceMaintainsLeaseWithoutDrivingEffectsAndBaselineCannotResurrectIt(){
        try(var r=new Rig()){
            r.apply(r.deliver(10,B,2,true,1000),1000);r.paused=true;
            r.presentation.advance(1501);assertFalse(r.force);assertTrue(r.noFire);assertEquals(1,r.expired());
            r.paused=false;r.force=false;r.presentation.advance(1510);assertFalse(r.force);
            r.apply(r.deliver(11,B,2,false,1520),1520);assertTrue(r.force);
            r.presentation.baseline();r.force=false;r.presentation.advance(1530);assertFalse(r.force);
            r.apply(r.deliver(12,B,2,false,1540),1540);assertTrue(r.force);
        }
    }
    @Test void expiredCapacityIsFreedBeforeAdmissionAndStalePageEntryCannotStarveFreshBeam(){
        try(var r=new Rig()){
            String old="old",stale="stale";int[] motionReads={0};
            r.presentation.setMotionSampler(id->{motionReads[0]++;long at=id.equals(old)||id.equals(stale)?1000:id.equals(B)?1501:1100;
                return new CoopCombatSnapshotBuffer.MotionSample(entity(id),id.equals(B)?2:1,0,at);});
            long tick=0;
            for(int start=0;start<8192;start+=256){var weapons=new ArrayList<WeaponState>();
                for(int n=start;n<Math.min(start+256,8192);n++)weapons.add(new WeaponState(n==0?old:A,"slot-"+n,GUN,0,-1,true,false,0));
                r.presentation.offer(new CoopCombatAuthorityFrame("s","b","host",++tick,0,List.of(entity(old),entity(A)),weapons,List.of()),1100);
            }
            r.presentation.advance(1100);assertTrue(r.presentation.statistics().contains("weaponContinuityEntries=8192"));
            var page=List.of(new WeaponState(stale,"old-new",GUN,0,-1,true,false,0),new WeaponState(B,SLOT,GUN,0,-1,true,false,0));
            r.presentation.offer(new CoopCombatAuthorityFrame("s","b","host",++tick,0,List.of(entity(stale),entity(B)),page,List.of()),1501);
            r.presentation.advance(1501);assertTrue(r.force,"fresh entry uses single vacancy instead of stale head repeatedly filling it");
            assertTrue(r.presentation.statistics().contains("weaponContinuityEntries=8192"));
            int reads=motionReads[0];r.presentation.advance(1510);r.presentation.advance(1520);
            assertEquals(reads,motionReads[0],"ordinary render must not re-read every slot's motion sample");
        }
    }
}

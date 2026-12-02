package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.ApplyDamageResultAPI;
import java.util.*;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopHostIdentitySampleTest {
    @Test void observationAndCaptureResolveEachSourceOnceWithinTheirOwnCallback(){
        try(var r=new HostIdentityProbe.Rig(20,10)){
            r.frame(1);r.clearCounters();r.capture.observeProjectiles(r.engine);
            assertEquals(20,r.mapperCalls.get());
            r.clearCounters();var next=r.frame(2);
            assertEquals(20,r.mapperCalls.get());assertEquals(20,next.shipStates().size());assertEquals(220,next.entities().size());
        }
    }
    @Test void absentAndMalformedRemoteOwnershipRemainAuthorityOwnedAndRefreshNextCallback(){
        try(var r=new HostIdentityProbe.Rig(2,2)){
            r.localOnly=true;var local=r.frame(1);
            assertTrue(local.entities().stream().allMatch(s->CoopBattleEntityId.fromWireKey(s.entityId()).playerId().equals("host")));
            assertTrue(local.entities().stream().allMatch(s->s.ownerPlayerId().isEmpty()));
            r.localOnly=false;r.malformedOwner=true;var malformed=r.frame(2);
            assertEquals(local.entities(),malformed.entities());
            r.malformedOwner=false;r.owners.replaceAll((ship,owner)->"new-owner");var refreshed=r.frame(3);
            assertTrue(refreshed.entities().stream().filter(s->s.kind()==CoopSharedCombatFrame.EntityKind.SHIP).allMatch(s->s.ownerPlayerId().equals("new-owner")));
            assertTrue(refreshed.entities().stream().filter(s->s.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE).allMatch(s->CoopBattleEntityId.fromWireKey(s.sourceEntityId()).playerId().equals("new-owner")));
        }
    }
    @Test void failedCaptureDoesNotLeaveStaleOwnershipInLaterDamageCallbacks(){
        try(var r=new HostIdentityProbe.Rig(2,0)){
            r.frame(1);r.failDetails=true;assertThrows(IllegalStateException.class,()->r.frame(2));
            var result=HostIdentityProbe.api(ApplyDamageResultAPI.class,(m,a)->m.equals("getDamageToHull")?1f:null);
            r.owners.replaceAll((ship,owner)->"fresh-owner");
            for(var listener:r.damageListeners)listener.reportDamageApplied(r.ships.get(0),r.ships.get(1),result);
            r.owners.replaceAll((ship,owner)->"latest-owner");
            for(var listener:r.damageListeners)listener.reportDamageApplied(r.ships.get(0),r.ships.get(1),result);
            r.failDetails=false;var next=r.frame(3);assertEquals(2,next.hitEvents().size());
            assertEquals("fresh-owner",CoopBattleEntityId.fromWireKey(next.hitEvents().get(0).sourceEntityId()).playerId());
            assertEquals("latest-owner",CoopBattleEntityId.fromWireKey(next.hitEvents().get(1).sourceEntityId()).playerId());
        }
    }
    @Test void fightersKeepPerEngineIdentityEvenWhenTheMapperClaimsTheirParentMember(){
        try(var r=new HostIdentityProbe.Rig(2,0)){
            for(int i=0;i<r.ships.size();i++){
                var base=r.ships.get(i);final String part="part-"+i;
                var fighter=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class<?>[]{ShipAPI.class},(p,m,a)->{
                    if(m.getName().equals("hashCode"))return System.identityHashCode(p);if(m.getName().equals("equals"))return p==a[0];
                    if(m.getName().equals("isFighter"))return true;if(m.getName().equals("getId"))return part;
                    return m.invoke(base,a);
                });r.owners.put(fighter,"guest");r.ships.set(i,fighter);
            }
            var frame=r.frame(1);assertEquals(2,frame.entities().size());
            for(var state:frame.entities()){
                var id=CoopBattleEntityId.fromWireKey(state.entityId());assertEquals("host",id.playerId());assertTrue(id.localEntityId().startsWith("engine-part:part-"));assertTrue(state.ownerPlayerId().isEmpty());
            }
        }
    }
}

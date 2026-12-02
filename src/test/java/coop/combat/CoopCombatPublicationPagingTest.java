package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

/** Real sender/private-stream/receiver DTOs; native loadout writes use the existing engine fixture. */
class CoopCombatPublicationPagingTest {
    static String id(int n){return new CoopBattleEntityId("host","fleet-member:paging-"+n).wireKey();}
    static CoopCombatAuthorityFrame.EntityState ship(int n,int tick){return new CoopCombatAuthorityFrame.EntityState(
            id(n),"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.HOSTILE,"wolf","ship-"+n,
            n*100+tick*3,0,90,0,0,0,1,0,0,true);}
    static CoopCombatAuthorityFrame frame(int tick,List<CoopCombatAuthorityFrame.EntityState> entities,int slots,boolean details){
        var weapons=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();
        var hulls=new ArrayList<CoopCombatAuthorityFrame.ShipState>();
        var base=CoopCombatEngineReplicaTest.frame().shipStates().get(0);
        for(var e:entities)if(e.kind()==CoopSharedCombatFrame.EntityKind.SHIP){
            for(int slot=0;slot<slots;slot++)weapons.add(new CoopCombatAuthorityFrame.WeaponState(e.entityId(),"slot-"+slot,"gun-"+slot,tick,100-tick,tick%2==0,false,tick));
            if(details)hulls.add(new CoopCombatAuthorityFrame.ShipState(e.entityId(),base.variantId(),base.hitpoints(),base.currentFlux(),base.hardFlux(),base.combatReadiness(),base.armorWidth(),base.armorHeight(),base.armor(),base.vents(),base.capacitors(),base.hullMods(),base.wings(),base.phased(),base.alpha(),base.visual()));
        }
        return new CoopCombatAuthorityFrame("s","b","host",tick,tick*33,entities,weapons,List.of(),hulls,List.of()).withAuthorityMillis(100000+tick*33);
    }
    static final class Rig implements AutoCloseable {
        final CoopCombatEntityStream.Sender sender=new CoopCombatEntityStream.Sender("s","b","host");
        final CoopCombatEntityStream.Sender.Cursor cursor=new CoopCombatEntityStream.Sender.Cursor();
        final CoopCombatEntityStream.Receiver receiver=new CoopCombatEntityStream.Receiver("s","b","host");
        final java.util.zip.Deflater compression=new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
        final int hulls,slots,shots;final boolean details;
        Rig(int hulls,int slots,int shots,boolean details){this.hulls=hulls;this.slots=slots;this.shots=shots;this.details=details;receiver.prefer("guest","");}
        List<String> packets(int tick){
            long now=100000+tick*33L;
            int pageSize=Math.min(256,512/slots);
            for(int first=0;first<hulls;first+=pageSize){
                var page=new ArrayList<CoopCombatAuthorityFrame.EntityState>();for(int n=first;n<Math.min(hulls,first+pageSize);n++)page.add(ship(n,tick));
                sender.encode(frame(tick,page,slots,details),Map.of(),now,null);
            }
            for(int first=0;first<shots;first+=256){
                var page=new ArrayList<CoopCombatAuthorityFrame.EntityState>();for(int n=first;n<Math.min(shots,first+256);n++)page.add(new CoopCombatAuthorityFrame.EntityState("paging-shot-"+n,"",CoopSharedCombatFrame.EntityKind.PROJECTILE,CoopSharedCombatFrame.Side.HOSTILE,"bullet","",n+tick,2000,30,0,0,0,1,0,0,true));
                sender.encode(frame(tick,page,0,false),Map.of(),now,null);
            }
            return sender.emitFor(cursor,now,compression);
        }
        void deliver(List<String> packets,long now){for(var packet:packets){var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())receiver.accept("host",row.body(),row.chunk(),row.epoch(),now);}}
        CoopCombatAuthorityFrame step(int tick){
            long now=100000+tick*33L;
            deliver(packets(tick),now);
            for(int n=0;n<hulls;n++)assertEquals(tick,receiver.stateTick(id(n)),"all hull data actually reached the production decoder");
            var result=receiver.flush(now);assertNotNull(result);assertTrue(result.entities().size()<=256);assertTrue(result.weapons().size()<=512);return result;
        }
        @Override public void close(){compression.end();}
    }
    @Test void hullOverflowKeepsControlledShipAndFairRotationDespiteMixedStateTicks(){
        try(var rig=new Rig(300,1,0,false)){
            rig.receiver.prefer("guest",id(299));rig.step(1);
            var seen=new HashSet<String>();var last=new HashMap<String,Integer>();int maximumGap=0;
            for(int tick=2;tick<=16;tick++){
                long now=100000+tick*33L;var changed=new ArrayList<CoopCombatAuthorityFrame.EntityState>();
                for(int n=0;n<300;n++)if(n%3==tick%3)changed.add(ship(n,tick));
                rig.sender.encode(frame(tick,changed,1,false),Map.of(),now,null);rig.deliver(rig.sender.emitFor(rig.cursor,now,rig.compression),now);
                var frame=rig.receiver.flush(now);assertNotNull(frame);assertEquals(256,frame.entities().size());
                assertTrue(frame.entities().stream().anyMatch(e->e.entityId().equals(id(299))),"controlled hull remains anchored");
                for(var e:frame.entities()){
                    seen.add(e.entityId());var previous=last.put(e.entityId(),tick);if(previous!=null)maximumGap=Math.max(maximumGap,tick-previous);
                    assertEquals(rig.receiver.stateTick(e.entityId()),rig.receiver.motionSamples().get(e.entityId()).tick());
                }
            }
            assertEquals(300,seen.size());assertTrue(maximumGap<=2,"stable overflow lane must visit every hull within two publications");
        }
    }
    @Test void newerProfileAndBaselineReplaceCompleteBlueprintWithoutMutatingOldPublication(){
        try(var rig=new Rig(1,2,0,true)){
            rig.step(1);var old=rig.receiver.completeLoadouts();assertEquals(2,old.get(id(0)).size());
            rig.sender.encode(frame(2,List.of(ship(0,2)),3,true),Map.of(),100066,null);
            rig.deliver(rig.sender.emitFor(rig.cursor,100066,rig.compression),100066);rig.receiver.flush(100066);
            assertEquals(3,rig.receiver.completeLoadouts().get(id(0)).size());assertEquals(2,old.get(id(0)).size());
            var baseline=rig.sender.baseline(new CoopCombatEntityStream.Sender.Cursor(),List.of(new CoopCombatEncodeWorker.Input(frame(3,List.of(ship(0,3)),4,true),Map.of(),100099)),100099);
            var replacement=new CoopCombatEntityStream.Receiver("s","b","host");for(var raw:baseline.batches())replacement.acceptRaw(raw,100099);
            assertTrue(replacement.dependenciesComplete());replacement.flush(100099);assertEquals(4,replacement.completeLoadouts().get(id(0)).size());
            assertEquals(3,rig.receiver.completeLoadouts().get(id(0)).size(),"old receiver cannot mutate replacement baseline metadata");
        }
    }
    @Test void recreatedEngineReplicaReplaysCompleteBlueprintAlongsideCachedFrame()throws Exception{
        try(var rig=new Rig(40,20,0,true)){
            var frame=rig.step(1);String selected=id(30);assertTrue(frame.weapons().stream().noneMatch(w->w.shipEntityId().equals(selected)));
            var session=new coop.session.CoopSessionState();session.startGuest("guest");
            var bridge=new CoopBattleBridge(new coop.testing.RecordingNetService(coop.net.CoopConnectionRole.GUEST),session,()->100033L,new coop.time.CoopSharedPauseCoordinator());
            var fixture=new CoopCombatEngineReplicaTest.Fixture();var added=new LinkedHashMap<String,String>();
            var variant=api(ShipVariantAPI.class,(method,args)->{if(method.equals("addWeapon"))added.put((String)args[0],(String)args[1]);return null;});
            var previous=Global.getSettings();
            try{
                for(var entry:Map.<String,Object>of("latestRemoteAuthorityFrame",frame,"latestRemoteCompleteLoadouts",rig.receiver.completeLoadouts()).entrySet()){var field=CoopBattleBridge.class.getDeclaredField(entry.getKey());field.setAccessible(true);field.set(bridge,entry.getValue());}
                var ensure=CoopBattleBridge.class.getDeclaredMethod("ensureAuthorityEngineReplica",com.fs.starfarer.api.combat.CombatEngineAPI.class,String.class);ensure.setAccessible(true);ensure.invoke(bridge,fixture.engine,"b");
                var field=CoopBattleBridge.class.getDeclaredField("authorityEngineReplica");field.setAccessible(true);var replica=(CoopCombatEngineReplica)field.get(bridge);
                Global.setSettings(api(SettingsAPI.class,(method,args)->method.equals("createEmptyVariant")?variant:null));
                var state=frame.entities().stream().filter(e->e.entityId().equals(selected)).findFirst().orElseThrow();
                assertSame(fixture.ship,replica.spawn(state,frame));assertEquals(20,added.size());replica.cleanup();
            }finally{bridge.close();Global.setSettings(previous);}
        }
    }
    @Test void projectilePagingCannotMakeFreshNpcHullMotionDisappearForSeconds(){
        try(var rig=new Rig(24,12,2048,false)){
            var seen=new HashSet<String>();var last=new HashMap<String,Integer>();int maximumGap=0;
            for(int tick=1;tick<=30;tick++){
                var frame=rig.step(tick);
                for(int n=0;n<24;n++){
                    final int index=n;assertTrue(frame.entities().stream().anyMatch(e->e.entityId().equals(id(index))),"projectile pressure must not omit an ordinary hull");
                    assertEquals(tick,rig.receiver.motionSamples().get(id(n)).tick());
                }
                for(var e:frame.entities())if(e.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE){seen.add(e.entityId());var previous=last.put(e.entityId(),tick);if(previous!=null)maximumGap=Math.max(maximumGap,tick-previous);}
            }
            assertEquals(2048,seen.size(),"the projectile lane remains fair and visible");
            assertTrue(maximumGap<=9,"2048 projectiles / 232 available slots must complete a fair round: "+maximumGap);
        }
    }
    @Test void independentWholeWeaponPagesKeepAllHullMotionAndFairDynamicUpdates(){
        try(var rig=new Rig(40,20,0,false)){
            var seen=new HashSet<String>();var last=new HashMap<String,Integer>();int maximumGap=0;
            for(int tick=1;tick<=12;tick++){
                var frame=rig.step(tick);assertEquals(40,frame.entities().size());
                var counts=new HashMap<String,Integer>();
                for(var w:frame.weapons()){
                    counts.merge(w.shipEntityId(),1,Integer::sum);var key=w.shipEntityId()+"/"+w.slotId();seen.add(key);
                    var previous=last.put(key,tick);if(previous!=null)maximumGap=Math.max(maximumGap,tick-previous);
                    assertEquals(tick,w.cooldownRemainingMillis());assertEquals(100-tick,w.ammoRemaining());
                }
                assertTrue(counts.values().stream().allMatch(count->count==20),"pages contain entire hull weapon states");
                for(int n=0;n<40;n++)assertEquals(tick,rig.receiver.motionSamples().get(id(n)).tick());
            }
            assertEquals(800,seen.size());assertTrue(maximumGap<=2,"weapon budget must rotate rather than starve a hull");
        }
    }
    @Test void uncappedAuthenticatedBlueprintBuildsCompleteShipWhenItsDynamicPageIsAbsent(){
        try(var rig=new Rig(40,20,0,true)){
            var frame=rig.step(1);String selected=id(30);
            assertTrue(frame.weapons().stream().noneMatch(w->w.shipEntityId().equals(selected)));
            var loadouts=rig.receiver.completeLoadouts();assertEquals(40,loadouts.size());assertEquals(20,loadouts.get(selected).size());
            assertThrows(UnsupportedOperationException.class,()->loadouts.clear());
            assertThrows(UnsupportedOperationException.class,()->loadouts.get(selected).clear());
            var fixture=new CoopCombatEngineReplicaTest.Fixture();var added=new LinkedHashMap<String,String>();var groups=new ArrayList<com.fs.starfarer.api.loading.WeaponGroupSpec>();
            ShipVariantAPI variant=api(ShipVariantAPI.class,(method,args)->switch(method){
                case "addWeapon"->{added.put((String)args[0],(String)args[1]);yield null;}
                case "addWeaponGroup"->{groups.add((com.fs.starfarer.api.loading.WeaponGroupSpec)args[0]);yield null;}
                default->null;
            });
            var previous=Global.getSettings();var replica=new CoopCombatEngineReplica(fixture.engine,"guest",r->{});
            try{
                Global.setSettings(api(SettingsAPI.class,(method,args)->method.equals("createEmptyVariant")?variant:null));
                replica.offer(frame);replica.completeLoadouts(Map.of());
                var state=frame.entities().stream().filter(e->e.entityId().equals(selected)).findFirst().orElseThrow();
                assertNull(replica.spawn(state,frame),"missing authenticated blueprint must wait rather than spawn unarmed");assertEquals(0,fixture.creates);
                replica.completeLoadouts(loadouts);assertSame(fixture.ship,replica.spawn(state,frame));
                assertEquals(20,added.size());assertEquals("gun-19",added.get("slot-19"));
                assertEquals(20,groups.get(0).getSlots().size(),"default groups also use the complete catalog");
                assertThrows(IllegalArgumentException.class,()->replica.completeLoadouts(Map.of(selected,loadouts.get(id(0)))));
            }finally{replica.cleanup();Global.setSettings(previous);}
        }
    }
    @Test void syncPublicationCarriesImmutableCompleteProfilesOutsideTheDynamicPage(){
        try(var rig=new Rig(40,20,0,true);var client=new CoopCombatSyncClient("s","b","host","guest","lease",control->{},false,()->0L)){
            for(var packet:rig.packets(1)){var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())client.accept(row.body(),row.chunk(),row.epoch(),100033);}
            CoopCombatSyncClient.Publication last=null;for(int n=0;n<8;n++){var publication=client.poll();if(publication!=null)last=publication;}
            assertNotNull(last);assertEquals(40,last.frame().entities().size());assertEquals(40,last.completeLoadouts().size());assertEquals(20,last.completeLoadouts().get(id(30)).size());assertTrue(last.frame().weapons().size()<=512);
            final var publication=last;assertThrows(UnsupportedOperationException.class,()->publication.completeLoadouts().get(id(30)).clear());
        }
    }
    @Test void deathTombstoneRemovesCatalogAndDelayedStateCannotResurrectIt(){
        try(var rig=new Rig(1,20,0,true)){
            rig.step(1);assertTrue(rig.receiver.completeLoadouts().containsKey(id(0)));
            var dead=new CoopCombatAuthorityFrame("s","b","host",2,66,List.of(),List.of(),List.of(),List.of(),List.of(new CoopCombatAuthorityFrame.Removal(id(0),2,true)));
            rig.receiver.reliable(dead,100066,false);rig.receiver.flush(100066);assertFalse(rig.receiver.completeLoadouts().containsKey(id(0)));
            for(var packet:rig.packets(3)){var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())rig.receiver.accept("host",row.body(),row.chunk(),row.epoch(),100099);}
            var late=rig.receiver.flush(100099);assertNotNull(late);assertTrue(late.entities().isEmpty());assertTrue(rig.receiver.completeLoadouts().isEmpty());
        }
    }
}

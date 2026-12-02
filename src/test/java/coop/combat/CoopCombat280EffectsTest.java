package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.AdvanceableListener;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombat280EffectsTest {
    static CoopCombatNativeRuntime.State thrust(){return new CoopCombatNativeRuntime.State(1,false,"",0,0,0,0,0,List.of(),List.of());}
    static void nativeStep(CoopD11AWWeaponsTest.Rig f,float amount){
        f.force=false;f.noFire=false;
        for(Object listener:List.copyOf(f.listeners))if(listener instanceof AdvanceableListener step)step.advance(amount);
    }
    @Test void productionRemoteBeamIsDrivenOnEachNativeSubstepWithoutRepeatingAmmoOrOuterFire(){
        var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        replica.nativeStates(Map.of(CoopD11AWWeaponsTest.ID,thrust()));
        replica.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);replica.advance(1000);
        assertFalse(f.force,"remote outer callback prepares; native substeps own fire");
        int ammo=f.ammo;
        for(int n=0;n<3;n++){nativeStep(f,.016f);assertTrue(f.force);assertFalse(f.noFire);assertEquals(ammo,f.ammo);}
        assertEquals(.048,replica.nativeStepSeconds(f.ship),.00001);
        replica.baseline(1000,0);assertFalse(f.force);nativeStep(f,.016f);assertFalse(f.force);
        replica.offer(CoopD11AWWeaponsTest.frame(2,false,true),1000);replica.advance(1000);nativeStep(f,.016f);assertTrue(f.force);
        replica.cleanup();nativeStep(f,.016f);assertFalse(f.force);assertTrue(f.listeners.isEmpty());
    }
    @Test void nativeListenerUsesMonotonicElapsedAndOldCallbackCannotOutliveRemoval(){
        var f=new CoopD11AWWeaponsTest.Rig();var clock=new AtomicLong();var times=new ArrayList<Long>();
        var steps=new CoopCombatNativeSteps(f.engine,(ship,now)->times.add(now),clock::get);
        assertTrue(steps.prepare(f.ship,1000));var old=(AdvanceableListener)f.listeners.get(0);
        old.advance(0);assertTrue(times.isEmpty());
        clock.set(600_000_000L);old.advance(.016f);assertEquals(List.of(1600L),times,"stale callback still reaches suppression with its real elapsed age");
        assertEquals(.016,steps.seconds(f.ship),.00001);steps.forget(f.ship);old.advance(.016f);assertEquals(1,times.size());
        assertTrue(steps.prepare(f.ship,2000));steps.cleanup();old.advance(.016f);assertFalse(steps.prepare(f.ship,3000));
    }
    @Test void unrelatedPublicationsDoNotRefreshCachedWeaponsButOmittedPageKeepsFreshBeam(){
        var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;var p=f.presentation();
        var entity=CoopD11AWWeaponsTest.ownedShip();var sample=new CoopCombatSnapshotBuffer.MotionSample(entity,1,100,1000);
        p.setMotionSampler(id->sample);
        p.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);p.advance(1000);assertTrue(f.force);
        var empty=CoopD11UNativePresentationTest.frame(2,List.of(entity),List.of(),List.of(),List.of());
        p.offer(empty,1200);f.force=false;f.noFire=true;p.advance(1200);assertTrue(f.force);assertFalse(f.noFire);
        p.offer(CoopD11UNativePresentationTest.frame(3,List.of(entity),List.of(),List.of(),List.of()),1501);
        f.force=false;f.noFire=true;p.advance(1501);assertFalse(f.force);assertTrue(f.noFire);
        p.cleanup();
    }
    @Test void nullSlotSpawnersRequireExactSpecAndKnownWeaponAndMinesKeepAppearance(){
        for(var pair:Map.of("riftbeam_minelayer_mine","riftbeam_minelayer","riftcascade_minelayer_mine","riftcascade_minelayer","riftlance_minelayer_mine","riftlance_minelayer","rift_lightning_minelayer_mine","rift_lightning_minelayer").entrySet()){
            var r=new CoopS7MinePresentationTest.Rig();r.spec=pair.getKey();r.weaponId=pair.getValue();
            var entity=CoopS7MinePresentationTest.mine(r.spec).withOrigin(CoopS7MinePresentationTest.SOURCE,"",r.weaponId)
                .withPropulsion(new CoopCombatAuthorityFrame.MissileVisual(0,false,false,1.5f,CoopS7MinePresentationTest.primed()));
            assertEquals(r.weaponId,CoopCombatGeneratedVisuals.sourceWeapon(entity));
            var p=r.create();p.offer(CoopS7MinePresentationTest.frame(1,entity),1000);p.advance(1000);
            assertEquals(1,r.spawns);assertEquals(CollisionClass.NONE,r.writes.get("setCollisionClass"));assertEquals(0,r.damages);
            assertEquals(true,r.writes.get("setMinePrimed"));p.cleanup();
            assertNull(CoopCombatGeneratedVisuals.sourceWeapon(entity.withOrigin(CoopS7MinePresentationTest.SOURCE,"","wrong")));
        }
        assertNull(CoopCombatGeneratedVisuals.sourceWeapon(CoopS7MinePresentationTest.mine("unknown_mine")));
        assertNull(CoopCombatGeneratedVisuals.sourceWeapon(CoopS7MinePresentationTest.mine("flare_fighter")),"ambiguous source must not guess between two spawners");
    }
    @Test void gameplayGeneratingSystemsCannotBeForcedWhileAuditedStockVisualScriptsRemain(){
        Map<String,Object> rejected=Map.of("mine_strike",new com.fs.starfarer.api.impl.combat.MineStrikeStats(),
            "mine_strike_station",new com.fs.starfarer.api.impl.combat.MineStrikeStationStats(),
            "nova_burst",new com.fs.starfarer.api.impl.combat.NovaBurstStats(),
            "recalldevice",new com.fs.starfarer.api.impl.combat.RecallDeviceStats(),
            "reservewing",new com.fs.starfarer.api.impl.combat.ReserveWingStats());
        for(var row:rejected.entrySet())assertFalse(CoopCombatSystemPolicy.nativeState(api(ShipSystemAPI.class,(m,a)->m.equals("getId")?row.getKey():m.equals("getScript")?row.getValue():null),false),row.getKey());
        for(String id:List.of("emp","fastmissileracks","forgevats","forgevats_station","displacer"))
            assertFalse(CoopCombatSystemPolicy.nativeState(api(ShipSystemAPI.class,(m,a)->m.equals("getId")?id:null),false));
        assertTrue(CoopCombatSystemPolicy.nativeState(api(ShipSystemAPI.class,(m,a)->m.equals("getId")?"lidararray":m.equals("getScript")?new com.fs.starfarer.api.impl.combat.LidarArrayStats():null),false));
        assertTrue(CoopCombatSystemPolicy.nativeState(api(ShipSystemAPI.class,(m,a)->m.equals("getId")?"phasecloak":m.equals("getScript")?new com.fs.starfarer.api.impl.combat.PhaseCloakStats():null),true));
    }
    @Test void authoritativeEmpFeedbackIsVisualOnlyDeduplicatedAndBoundedByExistingHitFlow(){
        int[] arcs={0},damage={0};var target=api(ShipAPI.class,(m,a)->m.equals("getLocation")?new Vector2f(10,20):null);
        var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("spawnEmpArcVisual"))arcs[0]++;if(m.equals("spawnEmpArc")||m.equals("spawnEmpArcPierceShields")||m.equals("applyDamage"))damage[0]++;return null;});
        var event=new CoopCombatAuthorityFrame.HitEvent("emp-event",1,"source","target","",0,120,false,false,true,15,20);
        var frame=CoopD11UNativePresentationTest.frame(1,List.of(),List.of(),List.of(event),List.of());
        var p=new CoopCombatNativePresentation(engine,id->target);p.offer(frame,1000);p.advance(1000);p.advance(1016);
        assertEquals(1,arcs[0]);assertEquals(0,damage[0]);assertTrue(p.statistics().contains("empFeedback=1"));p.cleanup();
    }
    @Test void eightHundredWeaponsRemainContinuousAcrossActualReceiverPages(){
        try(var wire=new CoopCombatPublicationPagingTest.Rig(40,20,0,false)){
            boolean[] fire=new boolean[800],noFire=new boolean[800];var hulls=new LinkedHashMap<String,ShipAPI>();
            for(int h=0;h<40;h++){var guns=new ArrayList<WeaponAPI>();
                for(int w=0;w<20;w++){final int slot=w,index=h*20+w;
                    var mount=api(com.fs.starfarer.api.loading.WeaponSlotAPI.class,(m,a)->m.equals("getId")?"slot-"+slot:null);
                    guns.add(api(WeaponAPI.class,(m,a)->switch(m){case "getId"->"gun-"+slot;case "getSlot"->mount;case "isBeam"->true;case "getBeams"->List.of();
                        case "setForceFireOneFrame"->{fire[index]=(boolean)a[0];yield null;}case "setForceNoFireOneFrame"->{noFire[index]=(boolean)a[0];yield null;}default->null;}));
                }
                var ship=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?guns:m.equals("isAlive")?true:null);hulls.put(CoopCombatPublicationPagingTest.id(h),ship);
            }
            var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?new ArrayList<>(hulls.values()):null);
            var p=new CoopCombatNativePresentation(engine,hulls::get);p.nativeWeapons(s->true,s->false,()->0);
            p.setMotionSampler(id->wire.receiver.motionSamples().get(id));
            for(int tick:new int[]{2,4,6}){
                var frame=wire.step(tick);assertEquals(40,frame.entities().size());assertEquals(500,frame.weapons().size());
                Arrays.fill(fire,false);Arrays.fill(noFire,true);long now=100000+tick*33L;p.offer(frame,now);p.advance(now);
                if(tick>=4)for(int n=0;n<800;n++){assertTrue(fire[n],"omitted page must keep beam "+n);assertFalse(noFire[n]);}
            }
            Arrays.fill(fire,false);Arrays.fill(noFire,true);p.advance(101000);
            for(int n=0;n<800;n++){assertFalse(fire[n]);assertTrue(noFire[n]);}
            p.cleanup();
        }
    }
    @Test void legacyBeamFallbackAlsoRefreshesEveryNativeStep(){
        String key="coop.combat.nativeWeapons",previous=System.getProperty(key);
        try{System.setProperty(key,"false");var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;
            var p=new CoopCombatEngineReplica(f.engine,"guest",r->{});p.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);p.advance(1000);
            for(int n=0;n<3;n++){nativeStep(f,.016f);assertTrue(f.force);assertFalse(f.noFire);}
            p.cleanup();
        }finally{if(previous==null)System.clearProperty(key);else System.setProperty(key,previous);}
    }
    @Test void partiallyRegisteredNativeHookIsDetachedAndWeaponFallbackStillRuns(){
        var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;f.failNativeListener=true;
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        replica.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);replica.advance(1000);
        assertTrue(f.force,"failed hook must leave working outer fallback");
        assertTrue(f.listeners.stream().noneMatch(x->x instanceof AdvanceableListener));
        replica.advance(1016);assertTrue(f.force);assertTrue(f.listeners.stream().noneMatch(x->x instanceof AdvanceableListener));
        replica.cleanup();assertTrue(f.listeners.isEmpty());
    }
    @Test void pauseAndPausedRemovalRetireNativeDriverAndPendingFireBeforeDeathCanRender(){
        var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        replica.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);replica.advance(1000);nativeStep(f,.016f);assertTrue(f.force);
        var old=f.listeners.stream().filter(x->x instanceof AdvanceableListener).map(x->(AdvanceableListener)x).findFirst().orElseThrow();
        f.paused=true;nativeStep(f,.016f);assertFalse(f.force);assertEquals(.016,replica.nativeStepSeconds(f.ship),.00001);
        f.paused=false;nativeStep(f,.016f);assertTrue(f.force);
        f.paused=true;replica.remove(f.ship,true);assertFalse(f.force);assertTrue(f.noFire);
        f.paused=false;old.advance(.016f);assertFalse(f.force);replica.cleanup();assertTrue(f.listeners.isEmpty());
    }
    @Test void realWeaponObjectReplacementClearsOldFlagsAndCannotApplyWrongSlotWeaponState(){
        var old=new CoopD11AWWeaponsTest.Rig();old.local=false;old.beam=true;
        var replacement=new CoopD11AWWeaponsTest.Rig();replacement.local=false;replacement.beam=true;
        ShipAPI[] binding={old.ship};var p=new CoopCombatNativePresentation(old.engine,id->binding[0]);
        p.nativeWeapons(s->true,s->false,()->0);p.nativeStepDriving(s->true);
        p.prepareNativeShip(old.ship,List.of(old.weapon));p.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);p.advance(1000);
        p.stopNativeStep(old.ship);p.driveNativeStep(old.ship,1000);assertTrue(old.force);
        p.forgetShip(old.ship);assertFalse(old.force);assertTrue(old.noFire);binding[0]=replacement.ship;
        p.prepareNativeShip(replacement.ship,List.of(replacement.weapon));p.advance(1016);p.driveNativeStep(old.ship,1016);p.driveNativeStep(replacement.ship,1016);
        assertFalse(old.force);assertFalse(replacement.force,"old binding cache cannot authorize replacement");
        p.offer(CoopD11AWWeaponsTest.frame(2,false,true),1032);p.advance(1032);p.driveNativeStep(replacement.ship,1032);assertTrue(replacement.force);
        var wrong=new CoopCombatAuthorityFrame.WeaponState(CoopD11AWWeaponsTest.ID,"WS0001","different-gun",0,10,true,false);
        p.offer(CoopD11UNativePresentationTest.frame(3,List.of(CoopD11AWWeaponsTest.ownedShip()),List.of(wrong),List.of(),List.of()),1048);p.advance(1048);
        p.stopNativeStep(replacement.ship);p.driveNativeStep(replacement.ship,1048);assertFalse(replacement.force);assertTrue(replacement.noFire);p.cleanup();
    }
    @Test void sameHullWeaponTopologyReplacementAndUnseenWeaponsAreSafeOnEverySubstep(){
        var old=new CoopD11AWWeaponsTest.Rig();old.local=false;old.beam=true;
        var next=new CoopD11AWWeaponsTest.Rig();next.local=false;next.beam=true;
        List<WeaponAPI>[] roster=new List[]{List.of(old.weapon)};
        var p=new CoopCombatNativePresentation(old.engine,id->old.ship);p.setWeaponRosterSampler(s->roster[0]);
        p.nativeWeapons(s->true,s->false,()->0);p.nativeStepDriving(s->true);
        p.prepareNativeShip(old.ship,roster[0]);p.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);p.advance(1000);
        p.stopNativeStep(old.ship);p.driveNativeStep(old.ship,1000);assertTrue(old.force);
        roster[0]=List.of(next.weapon);p.prepareNativeShip(old.ship,roster[0]);assertFalse(old.force);assertTrue(old.noFire);
        p.advance(1016);p.stopNativeStep(old.ship);p.driveNativeStep(old.ship,1016);assertTrue(next.force);assertFalse(old.force);
        p.forgetShip(old.ship);p.prepareNativeShip(old.ship,roster[0]);
        for(int n=0;n<3;n++){next.force=true;next.noFire=false;p.stopNativeStep(old.ship);p.driveNativeStep(old.ship,1032+n*16);assertFalse(next.force);assertTrue(next.noFire);}
        p.cleanup();
    }
    @Test void forbiddenActiveScriptsKeepTheirResolvedSourceJitterWithoutExecutingGameplay(){
        var calls=new ArrayList<String>();var shieldJitter=new boolean[]{true};
        var ship=api(ShipAPI.class,(m,a)->{
            if(m.equals("setJitter")||m.equals("setJitterUnder")){calls.add(m+":"+a[2]+":"+a[3]+":"+a[5]);return null;}
            if(m.equals("isJitterShields"))return shieldJitter[0];if(m.equals("setJitterShields")){shieldJitter[0]=(boolean)a[0];return null;}
            if(m.equals("getAllWeapons"))return List.of();return null;
        });
        var base=CoopCombatEngineReplicaTest.frame().shipStates().get(0);var visuals=new CoopCombatShipVisuals();
        for(String id:List.of("acausaldisruptor","chiral_figment","energy_lash","extraction_protocol","incursion_mode","fragment_volley")){
            var v=new CoopCombatAuthorityFrame.VisualState(id,"OUT",.5f,0,1,1,-1,-1,0,0,0,false);
            var detail=new CoopCombatAuthorityFrame.ShipState(base.entityId(),base.variantId(),base.hitpoints(),base.currentFlux(),base.hardFlux(),base.combatReadiness(),base.armorWidth(),base.armorHeight(),base.armor(),base.vents(),base.capacitors(),base.hullMods(),base.wings(),false,base.alpha(),v);
            int before=calls.size();visuals.apply(ship,detail,true);assertTrue(calls.size()>before,id+" source jitter retained");
        }
        assertTrue(calls.contains("setJitterUnder:0.25:21:15.5"));assertTrue(calls.contains("setJitter:0.5625:1:4.0"));
        assertFalse(shieldJitter[0]);visuals.cleanup();assertTrue(shieldJitter[0]);
    }
    @Test void specialRiftRendererFailureStillShowsNativeGenericExplosion(){
        int[] simple={0};var engine=api(CombatEngineAPI.class,(m,a)->{
            if(m.equals("addLayeredRenderingPlugin"))throw new IllegalStateException("injected renderer unavailable");
            if(m.equals("spawnExplosion"))simple[0]++;return null;});
        var e=CoopS7MinePresentationTest.mine("riftbeam_minelayer_mine");var explosions=new CoopCombatMissileExplosions();
        explosions.remember(CoopS7MinePresentationTest.frame(1,e),Map.of(),1000);
        var event=new CoopCombatAuthorityFrame.HitEvent(CoopCombatMissileEndCapture.IMPACT+"x",1,"",e.entityId(),e.entityId(),0,0,false,true,true,20,30);
        assertTrue(explosions.event(engine,event));assertEquals(1,simple[0]);assertTrue(explosions.event(engine,event));assertEquals(1,simple[0]);
    }

}

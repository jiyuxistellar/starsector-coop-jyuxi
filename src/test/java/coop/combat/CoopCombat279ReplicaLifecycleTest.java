package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.ValueShifter;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;
import java.awt.Color;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Real production replicas and native shifters, with explicitly simulated vector integration.
 * These are independent API scenes, not game clients, network acceptance or an FPS benchmark. */
class CoopCombat279ReplicaLifecycleTest {
    static final String ENTITY = new CoopBattleEntityId("host", "fleet-member:a").wireKey();

    static final class Scene implements AutoCloseable {
        final Vector2f at = new Vector2f(), velocity = new Vector2f();
        final ValueShifter length = new ValueShifter(0), width = new ValueShifter(0), glow = new ValueShifter(0);
        final ColorShifter tint = new ColorShifter(Color.WHITE);
        final Map<String,MutableStat> stats = new HashMap<>();
        final List<ShipAPI> ships = new ArrayList<>();
        final ShipAIPlugin originalAi = api(ShipAIPlugin.class, (m,a)->null);
        ShipAIPlugin ai = originalAi;
        float hp = 1000, facing, angular, alpha = 1;
        int ammo = 100, healthWrites, ends, acknowledgements;
        boolean paused;
        CollisionClass collision = CollisionClass.SHIP;
        final ShipAPI ship;
        final CoopCombatEngineReplica replica;

        Scene(String localPlayer) {
            var mutable = api(MutableShipStatsAPI.class, (m,a)->stats.computeIfAbsent(m,k->new MutableStat(1)));
            var flux = api(FluxTrackerAPI.class, (m,a)->m.equals("getMaxFlux")?1000f:null);
            var slot = api(WeaponSlotAPI.class, (m,a)->m.equals("getId")?"slot":null);
            var weapon = api(WeaponAPI.class, (m,a)->switch(m) {
                case "getSlot"->slot; case "getId"->"laser"; case "usesAmmo"->true;
                case "getMaxAmmo"->100; case "getAmmo"->ammo; case "getCooldown"->1f;
                case "getBeams"->List.of();
                case "setAmmo"->{ammo=(int)a[0]; yield null;}
                default->null;
            });
            var engines = api(ShipEngineControllerAPI.class, (m,a)->switch(m) {
                case "getExtendLengthFraction"->length; case "getExtendWidthFraction"->width;
                case "getExtendGlowFraction"->glow; case "getFlameColorShifter"->tint;
                case "getShipEngines"->List.of(); default->null;
            });
            ship = api(ShipAPI.class, (m,a)->switch(m) {
                case "getFleetMemberId", "getId"->"a"; case "getOwner", "getOriginalOwner"->1;
                case "getLocation"->at; case "getVelocity"->velocity; case "getFacing"->facing;
                case "setFacing"->{facing=(float)a[0]; yield null;}
                case "getAngularVelocity"->angular; case "setAngularVelocity"->{angular=(float)a[0]; yield null;}
                case "getAllWeapons"->List.of(weapon); case "getFluxTracker"->flux;
                case "getMutableStats"->mutable; case "getEngineController"->engines;
                case "getShipAI"->ai; case "setShipAI"->{ai=(ShipAIPlugin)a[0]; yield null;}
                case "getCollisionClass"->collision; case "setCollisionClass"->{collision=(CollisionClass)a[0]; yield null;}
                case "getAlphaMult", "getExtraAlphaMult", "getExtraAlphaMult2"->alpha;
                case "setAlphaMult"->{alpha=(float)a[0]; yield null;}
                case "getHitpoints"->hp; case "setHitpoints"->{hp=(float)a[0]; healthWrites++; yield null;}
                case "getMaxHitpoints", "getMaxFlux"->1000f; case "isAlive"->hp>0;
                default->null;
            });
            ships.add(ship);
            var engine = api(CombatEngineAPI.class, (m,a)->switch(m) {
                case "getShips"->ships; case "isEntityInPlay"->ships.contains(a[0]);
                case "getProjectiles", "getMissiles"->List.of(); case "isPaused"->paused;
                case "removeEntity"->{ships.remove(a[0]); yield null;}
                case "endCombat"->{ends++; yield null;} default->null;
            });
            replica = new CoopCombatEngineReplica(engine, localPlayer, r->acknowledgements++);
        }
        void integrate(float seconds) {
            if (!paused) { at.translate(velocity.x*seconds, velocity.y*seconds); facing+=angular*seconds; }
        }
        void shifters(float seconds) {
            float dt=paused?0:seconds;
            length.advance(dt); width.advance(dt); glow.advance(dt); tint.advance(dt);
            assertTrue(Float.isFinite(length.getCurr())); assertTrue(Float.isFinite(width.getCurr()));
            assertTrue(Float.isFinite(glow.getCurr()));
        }
        void offer(CoopCombatAuthorityFrame frame, long receivedAt) { replica.offer(frame, receivedAt); }
        @Override public void close() { replica.cleanup(); }
    }

    static CoopCombatAuthorityFrame frame(long tick, long simulation, float x, float hp, int ammo, float flame) {
        var original=CoopCombatEngineReplicaTest.frame();
        var shape=original.entities().get(0);
        var entity=new CoopCombatAuthorityFrame.EntityState(ENTITY,"host",shape.kind(),shape.side(),
                shape.specId(),shape.displayName(),x,2,100,0,0,0,hp/1000,0,0,true);
        var old=original.shipStates().get(0);
        var visual=new CoopCombatAuthorityFrame.VisualState("","IDLE",0,0,1,1,
                Color.WHITE.getRGB(),Color.CYAN.getRGB(),flame,flame*.5f,flame*.75f,false);
        var detail=new CoopCombatAuthorityFrame.ShipState(ENTITY,old.variantId(),hp,old.currentFlux(),
                old.hardFlux(),old.combatReadiness(),old.armorWidth(),old.armorHeight(),old.armor(),
                old.vents(),old.capacitors(),old.hullMods(),old.wings(),false,1,visual);
        var gun=new CoopCombatAuthorityFrame.WeaponState(ENTITY,"slot","laser",0,ammo,false,false);
        return new CoopCombatAuthorityFrame("s","b","host",tick,simulation,List.of(entity),
                List.of(gun),List.of(),List.of(detail),List.of());
    }

    @TestFactory Collection<DynamicTest> independentTwoThreeFourPlayerPresentationLifecycle() {
        var tests=new ArrayList<DynamicTest>();
        for(int players=2;players<=4;players++) {
            int count=players;
            tests.add(DynamicTest.dynamicTest(players+" players: independent replica entry/combat/recovery/return",()->run(count)));
        }
        return tests;
    }

    @Test void unrelatedGlobalPublicationCannotFreshenAReusedEntityClock() {
        var previous=Global.getSector(); Global.setSector(null);
        try(var scene=new Scene("guest")) {
            var first=frame(1,0,0,900,80,.5f);
            var entity=first.entities().get(0);
            var sample=new CoopCombatSnapshotBuffer.MotionSample(entity,1,0,1000);
            scene.replica.offer(first,1000,Map.of(ENTITY,sample)); scene.replica.advance(1000);
            scene.at.x=7;
            // Batch sequence and arrival are new, but this hull's actual sample is unchanged.
            scene.replica.offer(frame(2,33,3.3f,900,80,.5f),1016,Map.of(ENTITY,sample));
            scene.replica.advance(1016);
            assertEquals(7,scene.at.x,.0001,"an unrelated publication must not restart this entity's correction");
            assertEquals(900,scene.hp); assertEquals(80,scene.ammo);
        } finally { Global.setSector(previous); }
    }

    static void run(int players) {
        var previous=Global.getSector(); Global.setSector(null);
        var scenes=new ArrayList<Scene>();
        try {
            for(int i=1;i<players;i++) scenes.add(new Scene("guest-"+i));
            for(var scene:scenes) {
                assertEquals(0,scene.healthWrites); assertSame(scene.originalAi,scene.ai);
                assertEquals(0,scene.at.x); scene.replica.advance(900);
                assertEquals(0,scene.healthWrites,"no authority frame must invent a health update");
                assertEquals(0,scene.at.x,"pre-entry must not invent motion");
                scene.offer(frame(1,0,0,900,80,0),1000); scene.replica.advance(1000); scene.shifters(.016f);
                assertEquals(0,scene.at.x,.001); assertEquals(900,scene.hp); assertEquals(80,scene.ammo);
                assertEquals(0,scene.length.getCurr(),.0001);
            }
            long tick=1; float[] previousX=new float[scenes.size()];
            float[] expectedHp=new float[scenes.size()]; Arrays.fill(expectedHp,900);
            int[] expectedAmmo=new int[scenes.size()]; Arrays.fill(expectedAmmo,80);
            long[] accepted=new long[scenes.size()]; Arrays.fill(accepted,1);
            for(int render=1;render<=180;render++) {
                long now=1000+render*16L;
                boolean publication=render%6==0;
                if(publication) tick++;
                for(int i=0;i<scenes.size();i++) {
                    var scene=scenes.get(i); scene.integrate(.016f);
                    boolean delayed=i==scenes.size()-1&&render>=72&&render<=96;
                    if(publication&&!delayed) {
                        // Deterministic 0/16/32ms packet jitter, without changing source time.
                        long source=Math.max(0,render*16L-(tick%3)*16);
                        float hp=900-tick, flame=tick%2==0?1.5f:.25f; int ammo=80-(int)tick;
                        scene.offer(frame(tick,source,source*.1f,hp,ammo,flame),now);
                        expectedHp[i]=hp; expectedAmmo[i]=ammo; accepted[i]=tick;
                    }
                    scene.replica.advance(now); scene.shifters(.016f);
                    assertTrue(scene.at.x>=previousX[i]-.001,"ordinary correction must not reverse native forward motion, player="+i+" render="+render);
                    assertTrue(scene.at.x-previousX[i]<8,"ordinary source jitter must not teleport, player="+i);
                    assertEquals(expectedHp[i],scene.hp,.001,"authoritative health remains immediate and guest-specific");
                    assertEquals(expectedAmmo[i],scene.ammo,"authoritative ammo remains immediate");
                    assertEquals(0,scene.stats.get("getHullDamageTakenMult").getModifiedValue(),.001);
                    previousX[i]=scene.at.x;
                }
                if(render==90&&scenes.size()>1) {
                    assertTrue(accepted[0]>accepted[scenes.size()-1],"healthy guest keeps accepting while the final guest is delayed");
                    assertNotSame(scenes.get(0).at,scenes.get(scenes.size()-1).at);
                    assertNotSame(scenes.get(0).length,scenes.get(scenes.size()-1).length);
                }
            }

            var delayed=scenes.get(scenes.size()-1);
            float[] healthyX=new float[scenes.size()];
            for(int i=0;i<scenes.size();i++) healthyX[i]=scenes.get(i).at.x;
            // A guest's local baseline must not reset another guest's display or native shifter.
            long now=4000;
            delayed.replica.baseline(now,3000);
            var resumed=frame(++tick,3000,300,700,40,.8f);
            delayed.offer(resumed,now); delayed.replica.advance(now); delayed.shifters(.016f);
            assertEquals(700,delayed.hp); assertEquals(40,delayed.ammo);
            for(int i=0;i<scenes.size()-1;i++) assertEquals(healthyX[i],scenes.get(i).at.x,.0001);

            float held=delayed.length.getCurr(); delayed.paused=true;
            delayed.offer(frame(++tick,3016,301.6f,690,39,2),4016);
            delayed.replica.advance(4016); delayed.shifters(0);
            assertEquals(held,delayed.length.getCurr(),.0001,"paused production flame target must remain finite and held");
            for(int step=1;step<=30;step++) { delayed.replica.advance(4016+step*16L); delayed.shifters(0); }
            assertEquals(held,delayed.length.getCurr(),.0001,"paused wall time must not advance the ramp");
            delayed.paused=false; delayed.replica.advance(4512); delayed.shifters(.016f);
            assertTrue(delayed.length.getCurr()>=held&&delayed.length.getCurr()<2,"resume must ramp toward latest authority output");
            assertEquals(690,delayed.hp); assertEquals(39,delayed.ammo);

            for(var scene:scenes) {
                var removal=new CoopCombatAuthorityFrame.Removal(ENTITY,++tick,false);
                scene.replica.reliableRemovals(List.of(removal)); scene.replica.advance(5000);
                assertTrue(scene.ships.isEmpty(),"reliable authoritative exit removes this guest's native entity");
                scene.offer(frame(++tick,4100,410,500,20,1),5100); scene.replica.advance(5100);
                assertTrue(scene.ships.isEmpty(),"late alive presentation must not resurrect a reliable removal");
                scene.replica.finish("WIN"); assertEquals(1,scene.ends);
                scene.close(); scene.shifters(.016f);
                assertSame(scene.originalAi,scene.ai,"campaign return restores native AI");
                assertEquals(CollisionClass.SHIP,scene.collision);
                assertEquals(0,scene.length.getCurr(),.0001,"cleanup releases only the replica's flame key");
                assertEquals(Color.WHITE,scene.tint.getCurr());
            }
            for(int i=1;i<players;i++) try(var next=new Scene("guest-"+i)) {
                next.offer(frame(1,0,4000,800,70,.6f),6000); next.replica.advance(6000); next.shifters(.016f);
                assertEquals(4000,next.at.x,.001,"new battle first pose must not inherit correction debt");
                assertEquals(.6f,next.length.getCurr(),.0001,"new battle first flame must not inherit ramp history");
                assertEquals(800,next.hp); assertEquals(70,next.ammo);
            }
            System.out.println("COMBAT279_PRESENTATION players="+players+" independentReplicas="+scenes.size()
                    +" renderFrames=180 jitter=0/16/32ms isolatedGuestDelay=384ms pausedFrames=31 entry/recovery/return/nextBattle=passed API-simulation");
        } finally {
            for(var scene:scenes) scene.close();
            Global.setSector(previous);
        }
    }
}

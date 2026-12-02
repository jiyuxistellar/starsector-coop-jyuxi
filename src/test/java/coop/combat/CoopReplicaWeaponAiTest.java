package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponGroupType;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Production replica/group lifecycle fixtures; native dispatcher evidence is separate. */
class CoopReplicaWeaponAiTest {
    static class Group {
        boolean automatic;int on,off,throwsOff,throwsOn;List<WeaponAPI> weapons=List.of();
        Group(boolean initial){automatic=initial;}
        final WeaponGroupAPI api=api(WeaponGroupAPI.class,(m,a)->switch(m){
            case "isAutofiring"->automatic;
            case "toggleOn"->{automatic=true;on++;if(throwsOn-->0)throw new IllegalStateException("after-on");yield null;}
            case "toggleOff"->{automatic=false;off++;if(throwsOff-->0)throw new IllegalStateException("after-off");yield null;}
            case "getWeaponsCopy"->weapons;case "getType"->WeaponGroupType.LINKED;default->null;
        });
    }
    static class Hull {
        String member,entity,owner;boolean fighter,hulk,alive=true;int topologyFailures;
        List<WeaponGroupAPI> groups=new ArrayList<>();final List<WeaponAPI> weapons=new ArrayList<>();final List<Object> listeners=new ArrayList<>();
        void nativeStep(){for(var l:List.copyOf(listeners))if(l instanceof com.fs.starfarer.api.combat.listeners.AdvanceableListener step)step.advance(.016f);}
        final Vector2f location=new Vector2f(),velocity=new Vector2f();
        final Map<String,MutableStat> stats=new HashMap<>();
        final MutableShipStatsAPI mutable=api(MutableShipStatsAPI.class,(m,a)->stats.computeIfAbsent(m,k->new MutableStat(1)));
        final ShipAIPlugin originalAi=api(ShipAIPlugin.class,(m,a)->null);ShipAIPlugin ai=originalAi;
        final FighterWingAPI wing=api(FighterWingAPI.class,(m,a)->null);
        Hull(String namespace,String owner,String member,Group... g){this.member=member;this.owner=owner;entity=new CoopBattleEntityId(namespace,"fleet-member:"+member).wireKey();for(var x:g)groups.add(x.api);}
        final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
            case "addListener"->{listeners.add(a[0]);yield null;}case "removeListener"->{listeners.remove(a[0]);yield null;}
            case "getFleetMemberId"->member;case "getLocation","getMouseTarget"->location;case "getVelocity"->velocity;
            case "getAllWeapons"->weapons;case "getWeaponGroupsCopy"->{if(topologyFailures-->0)throw new IllegalStateException("topology");yield groups;}
            case "isAlive"->alive;case "isHulk"->hulk;case "isFighter"->fighter;case "getWing"->fighter?wing:null;
            case "getOwner","getOriginalOwner"->1;case "getCollisionClass"->CollisionClass.SHIP;
            case "getShipAI"->ai;case "setShipAI"->{ai=(ShipAIPlugin)a[0];yield null;}
            case "getMutableStats"->mutable;case "getMaxHitpoints","getMaxFlux"->1000f;default->null;
        });
        CoopCombatAuthorityFrame.EntityState state(CoopSharedCombatFrame.Side side){return new CoopCombatAuthorityFrame.EntityState(entity,owner,
                fighter?CoopSharedCombatFrame.EntityKind.FIGHTER:CoopSharedCombatFrame.EntityKind.SHIP,side,"wolf","fixture",0,0,0,0,0,0,1,0,0,alive);}
    }
    static class Scene {
        final List<ShipAPI> ships=new ArrayList<>();ShipAPI player;boolean paused;
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->ships;case "getPlayerShip"->player;case "isPaused"->paused;
            case "isEntityInPlay"->ships.contains(a[0]);case "removeEntity"->{ships.remove(a[0]);yield null;}
            case "getProjectiles","getMissiles"->List.of();default->null;
        });
        CoopCombatEngineReplica replica(Hull...hulls){for(var h:hulls)ships.add(h.ship);return new CoopCombatEngineReplica(engine,"guest",x->{},ship->{for(var h:hulls)if(h.ship==ship)return h.entity;return "";});}
    }
    static CoopCombatAuthorityFrame frame(long tick,Hull hull,CoopSharedCombatFrame.Side side){return new CoopCombatAuthorityFrame("s","b","host",tick,tick*16,
            List.of(hull.state(side)),List.of(),List.of(),List.of(),List.of());}
    static void advance(CoopCombatEngineReplica replica,Hull hull,long tick){replica.offer(frame(tick,hull,CoopSharedCombatFrame.Side.FRIENDLY),1000+tick*16);replica.advance(1000+tick*16);}

    @Test void boundRemoteGroupsStopDuplicateAiAndRestoreExactFlags(){
        var on=new Group(true);var off=new Group(false);var h=new Hull("host","host","remote",on,off);var s=new Scene();var r=s.replica(h);
        advance(r,h,1);assertFalse(on.automatic);assertFalse(off.automatic);assertEquals(1,on.off);assertEquals(0,off.off);
        for(int i=2;i<=20;i++)advance(r,h,i);assertEquals(1,on.off,"already-off AI must not get forceOff each frame");
        on.automatic=true;advance(r,h,21);assertEquals(2,on.off,"native/mod re-enable is suppressed again");
        r.cleanup();assertTrue(on.automatic);assertFalse(off.automatic);assertEquals(1,on.on);r.cleanup();assertEquals(1,on.on);
    }
    @Test void allLocalOwnedHullsKeepAutomaticFlagsDuringPauseAndInputGates(){
        var group=new Group(true);var h=new Hull("guest","guest","own",group);var s=new Scene();var r=s.replica(h);
        r.localPilotReady(false,true);advance(r,h,1);s.paused=true;advance(r,h,2);s.paused=false;r.localPilotReady(false,false);advance(r,h,3);
        var input=new CoopCombatPilotInputCollector();input.sampleWeaponGroups(h.ship);assertEquals(1,input.autofireMask());assertTrue(group.automatic);assertEquals(0,group.off);r.cleanup();assertTrue(group.automatic);
    }
    @Test void localCurrentFlagshipRemainsUntouchedEvenWhenAuthorityOwnerIsForeign(){
        var group=new Group(true);var h=new Hull("host","host","current",group);var s=new Scene();s.player=h.ship;var r=s.replica(h);advance(r,h,1);assertTrue(group.automatic);assertEquals(0,group.off);r.cleanup();
    }
    @Test void nativeControlTransferRestoresBeforeInputEvenWhenNewPageOmitsHull(){
        var group=new Group(true);var h=new Hull("host","host","transfer",group);var s=new Scene();var r=s.replica(h);advance(r,h,1);assertFalse(group.automatic);
        s.player=h.ship;r.offer(new CoopCombatAuthorityFrame("s","b","host",2,32,List.of(),List.of(),List.of(),List.of(),List.of()),1032);r.advance(1032);
        var input=new CoopCombatPilotInputCollector();input.sampleWeaponGroups(h.ship);assertEquals(1,input.autofireMask());assertTrue(group.automatic);r.cleanup();
    }
    @Test void hostileNpcNeedsPositiveAuthorityNamespaceAndFriendlyUnknownIsNotSuppressed(){
        var enemyGroup=new Group(true);var enemy=new Hull("host","","enemy",enemyGroup);var s=new Scene();var r=s.replica(enemy);
        r.offer(frame(1,enemy,CoopSharedCombatFrame.Side.HOSTILE),1000);r.advance(1000);assertFalse(enemyGroup.automatic);r.cleanup();assertTrue(enemyGroup.automatic);
        var unknownGroup=new Group(true);var unknown=new Hull("host","","unknown",unknownGroup);s=new Scene();r=s.replica(unknown);advance(r,unknown,1);assertTrue(unknownGroup.automatic);r.cleanup();
    }
    @Test void unboundNativeLeftoverNeverChangesGroups(){
        var group=new Group(true);var h=new Hull("host","host","leftover",group);var s=new Scene();var r=s.replica(h);r.advance(1000);assertTrue(group.automatic);r.cleanup();assertTrue(group.automatic);
    }
    @Test void hostileLegacyOrDifferentReporterCannotProveRemoteNpcOwnership(){
        for(String key:List.of("legacy-enemy",new CoopBattleEntityId("other","fleet-member:enemy").wireKey())){
            var group=new Group(true);var h=new Hull("host","","enemy",group);h.entity=key;var s=new Scene();var r=s.replica(h);
            r.offer(frame(1,h,CoopSharedCombatFrame.Side.HOSTILE),1000);
            if(key.equals("legacy-enemy"))assertThrows(IllegalArgumentException.class,()->r.advance(1000),"existing malformed-key rejection remains intact");
            else r.advance(1000);
            assertTrue(group.automatic);assertEquals(0,group.off);r.cleanup();
        }
    }
    @Test void suppressedRemoteGroupStillGetsAuthoritativeFireBeamAndBurstCommands(){
        var group=new Group(true);var h=new Hull("host","host","guns",group);var s=new Scene();
        boolean[] force=new boolean[3],noFire=new boolean[3],burst={false,false,true};
        for(int i=0;i<3;i++){int n=i;var slot=api(com.fs.starfarer.api.loading.WeaponSlotAPI.class,(m,a)->m.equals("getId")?"s"+n:null);
            var weapon=api(WeaponAPI.class,(m,a)->switch(m){
                case "getSlot"->slot;case "getId"->"gun"+n;case "getShip"->h.ship;case "isBeam"->n==1;case "isInBurst"->burst[n];
                case "getBeams"->List.of();case "getLocation"->new Vector2f();case "setForceFireOneFrame"->{force[n]=(boolean)a[0];yield null;}
                case "setForceNoFireOneFrame"->{noFire[n]=(boolean)a[0];yield null;}default->null;
            });h.weapons.add(weapon);
        }
        group.weapons=h.weapons;var r=s.replica(h);
        var firing=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();for(int i=0;i<3;i++)firing.add(new CoopCombatAuthorityFrame.WeaponState(h.entity,"s"+i,"gun"+i,0,-1,true,false));
        r.offer(new CoopCombatAuthorityFrame("s","b","host",1,16,List.of(h.state(CoopSharedCombatFrame.Side.FRIENDLY)),firing,List.of(),List.of(),List.of()),1000);r.advance(1000);h.nativeStep();
        assertFalse(group.automatic);assertArrayEquals(new boolean[]{true,true,true},force);assertArrayEquals(new boolean[]{false,false,false},noFire);
        var stop=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();for(int i=0;i<3;i++)stop.add(new CoopCombatAuthorityFrame.WeaponState(h.entity,"s"+i,"gun"+i,0,-1,false,false));
        r.offer(new CoopCombatAuthorityFrame("s","b","host",2,32,List.of(h.state(CoopSharedCombatFrame.Side.FRIENDLY)),stop,List.of(),List.of(),List.of()),1016);r.advance(1016);h.nativeStep();
        assertFalse(group.automatic);assertArrayEquals(new boolean[]{false,true,false},force,"continuous beam grace and ongoing burst stay native");assertArrayEquals(new boolean[]{true,false,false},noFire);
        r.advance(1700);h.nativeStep();assertArrayEquals(new boolean[]{true,true,true},noFire,"stale presentation still gates weapons");r.cleanup();assertTrue(group.automatic);
    }
    @Test void fighterWingAiAndWeaponBookkeepingAreLeftNative(){
        var group=new Group(true);var h=new Hull("host","host","wing",group);h.fighter=true;var s=new Scene();var r=s.replica(h);
        // Fighters use native IDs, not shared fleet-member IDs.
        var state=new CoopCombatAuthorityFrame.EntityState(new CoopBattleEntityId("host","fighter:one").wireKey(),"host",CoopSharedCombatFrame.EntityKind.FIGHTER,CoopSharedCombatFrame.Side.FRIENDLY,"talon","fighter",0,0,0,0,0,0,1,0,0,true);
        var exact=new CoopCombatEngineReplica(s.engine,"guest",x->{},ship->state.entityId());
        exact.offer(new CoopCombatAuthorityFrame("s","b","host",1,16,List.of(state),List.of(),List.of(),List.of(),List.of()),1000);exact.advance(1000);
        assertSame(h.originalAi,h.ai);assertTrue(group.automatic);assertEquals(0,group.off);exact.cleanup();r.cleanup();assertSame(h.originalAi,h.ai);assertTrue(group.automatic);
    }
    @Test void topologyReplacementRestoresDetachedGroupAndCapturesNewOriginal(){
        var old=new Group(true);var add=new Group(true);var h=new Hull("host","host","r",old);var s=new Scene();var r=s.replica(h);advance(r,h,1);
        h.groups=new ArrayList<>(List.of(add.api));advance(r,h,2);assertTrue(old.automatic);assertFalse(add.automatic);r.cleanup();assertTrue(add.automatic);assertEquals(1,old.on);
    }
    @Test void removalBaselineAndNativeDisappearanceRestoreGroups(){
        for(int mode=0;mode<3;mode++){
            var group=new Group(true);var h=new Hull("host","host","r",group);var s=new Scene();var r=s.replica(h);advance(r,h,1);assertFalse(group.automatic);
            switch(mode){case 0->r.remove(h.ship,false);case 1->r.baseline(2000,2);case 2->{s.ships.remove(h.ship);r.advance(2000);}}
            assertTrue(group.automatic,"lifecycle mode "+mode);r.cleanup();
        }
    }
    @Test void deferredExitKeepsNativeAiSuppressedUntilCleanup(){
        var group=new Group(true);var h=new Hull("host","host","ending",group);var s=new Scene();var r=s.replica(h);advance(r,h,1);r.finish("WIN");assertFalse(group.automatic);r.cleanup();assertTrue(group.automatic);
    }
    @Test void groupFailureDoesNotSkipOtherGroupsAndPartialToggleCanBeRestored(){
        var broken=new Group(true);broken.throwsOff=1;var good=new Group(true);var h=new Hull("host","host","r",broken,good);var s=new Scene();var r=s.replica(h);
        advance(r,h,1);assertFalse(broken.automatic);assertFalse(good.automatic);r.cleanup();assertTrue(broken.automatic);assertTrue(good.automatic);
    }
    @Test void unreadableTopologyRestoresOwnedChangesThenCanResume(){
        var group=new Group(true);var h=new Hull("host","host","r",group);var s=new Scene();var r=s.replica(h);advance(r,h,1);h.topologyFailures=1;advance(r,h,2);assertTrue(group.automatic);advance(r,h,3);assertFalse(group.automatic);r.cleanup();assertTrue(group.automatic);
    }
    @Test void restoreFailureIsRetriedWithoutLosingOriginal(){
        var group=new Group(true);var h=new Hull("host","host","r",group);var guard=new CoopReplicaWeaponAi();guard.update(h.ship,true);group.throwsOn=1;guard.update(h.ship,false);assertTrue(group.automatic);group.automatic=false;guard.update(h.ship,false);assertTrue(group.automatic);guard.cleanup();
    }
    @Test void closedGuardCannotResuppressAndGroupBoundDoesNotLoseRestores(){
        var h=new Hull("host","host","many");var groups=new ArrayList<Group>();for(int i=0;i<4100;i++){var g=new Group(true);groups.add(g);h.groups.add(g.api);}
        var guard=new CoopReplicaWeaponAi();guard.update(h.ship,true);assertEquals(4096,groups.stream().filter(g->!g.automatic).count());guard.cleanup();assertTrue(groups.stream().allMatch(g->g.automatic));guard.update(h.ship,true);assertTrue(groups.stream().allMatch(g->g.automatic));
    }
}

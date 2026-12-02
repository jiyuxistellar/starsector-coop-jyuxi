package coop.combat;

import com.fs.starfarer.api.campaign.*;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

class CoopD11AORegressionTest {
    static final class World {
        final LocationAPI[] current=new LocationAPI[1];
        final Vector2f at=new Vector2f(10,20),enemyAt=new Vector2f(900,800);
        final LocationAPI original,remote;
        final CampaignFleetAPI player,target;
        final SectorAPI sector;
        boolean inTransition,inBattle;
        int movedTarget;
        World(){
            original=location("origin");remote=location("remote");current[0]=original;
            player=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getContainingLocation"->current[0];case "getLocation"->at;
                case "getFacing"->45f;case "isInHyperspaceTransition"->inTransition;
                default->null;
            });
            target=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getContainingLocation"->remote;case "getLocation"->enemyAt;
                case "getBattle"->inBattle?api(BattleAPI.class,(n,b)->null):null;default->null;
            });
            sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null);
        }
        LocationAPI location(String id){
            return api(LocationAPI.class,(m,a)->{
                if(m.equals("getId"))return id;
                if(m.equals("addEntity")){if(a[0]==target)movedTarget++;current[0]=id.equals("origin")?original:remote;}
                if(m.equals("removeEntity")&&a[0]==target)movedTarget++;
                return null;
            });
        }
    }
    @Test void remoteJoinPreviouslyFailsTheUnchangedOrdinaryGuardThenStagesAndReturns(){
        var w=new World();assertTrue(CoopBattleBridge.engagementContextBlockReason(w.sector,w.player,w.target).contains("left"));
        var anchor=CoopRemoteBattleStaging.stage(w.sector,w.player,w.target,true);
        assertEquals("",CoopBattleBridge.engagementContextBlockReason(w.sector,w.player,w.target));
        assertEquals(new Vector2f(1100,800),w.at);assertEquals(new Vector2f(900,800),w.enemyAt);assertEquals(0,w.movedTarget);
        anchor.restore();assertSame(w.original,w.current[0]);assertEquals(new Vector2f(10,20),w.at);
        w.at.set(30,40);anchor.restore();assertEquals(new Vector2f(30,40),w.at);
    }
    @Test void noConsentDoesNotMoveEitherFleet(){var w=new World();assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.player,w.target,false));assertSame(w.original,w.current[0]);assertEquals(new Vector2f(10,20),w.at);}
    @Test void staleTargetInBattleIsRejectedBeforeRelocation(){var w=new World();w.inBattle=true;assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.player,w.target,true));assertSame(w.original,w.current[0]);}
    @Test void hyperspaceTransitionDoesNotTeleportThePlayer(){var w=new World();w.inTransition=true;assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.player,w.target,true));assertSame(w.original,w.current[0]);}
    @Test void invalidRemoteCoordinatesCannotMoveThePlayer(){var w=new World();w.enemyAt.x=Float.NaN;assertThrows(IllegalStateException.class,()->CoopRemoteBattleStaging.stage(w.sector,w.player,w.target,true));assertSame(w.original,w.current[0]);}
    static CoopCombatAuthorityFrame fixture(){
        var f=CoopCombatEngineReplicaTest.frame();var entities=new ArrayList<>(f.entities());
        entities.add(CoopD11ANRegressionTest.missile().withPropulsion(new CoopCombatAuthorityFrame.MissileVisual(9,false,true,3.25f)));
        return new CoopCombatAuthorityFrame(f.sessionId(),f.battleId(),f.authorityPlayerId(),f.authorityTick(),f.simulationMillis(),entities,f.weapons(),f.hitEvents(),f.shipStates(),List.of(new CoopCombatAuthorityFrame.Removal("gone",1,true)),List.of(new CoopCombatAuthorityFrame.BeamState(1,2,3,4,5,0xff0000ff,.5f,"source","slot")),123456);
    }
    static Optional<CoopCombatAuthorityFrame> transfer(CoopCombatAuthorityFrame f,boolean binary){
        var a=new CoopCombatAuthorityFrameAssembler(f.sessionId(),f.battleId(),f.authorityPlayerId());
        var packets=new ArrayList<>(CoopCombatAuthorityFrameTransfer.encodeDatagrams(f,CoopMessages.wireToken(f.sessionId()),CoopMessages.wireToken(f.authorityPlayerId()),1000,binary));
        Collections.reverse(packets);Optional<CoopCombatAuthorityFrame> result=Optional.empty();
        for(var raw:packets){var d=CoopMessages.parseDatagram(raw);var s=d.sections().get(0);result=a.accept(f.authorityPlayerId(),s.body(),s.chunk(),1001);}
        return result;
    }
    @Test void fullBinaryRoundTripPreservesAllRuntimeFields(){var f=fixture();assertEquals(f,CoopCombatAuthorityFrameBinary.decode(CoopCombatAuthorityFrameBinary.encode(f)));assertEquals(f,transfer(f,true).orElseThrow());}
    @Test void legacyTextDatagramsRemainReadable(){var f=fixture();assertEquals(f,transfer(f,false).orElseThrow());}
    @Test void lostFrameDoesNotDesynchronizeTheNextFrameDictionary(){var f=stress();var a=new CoopCombatAuthorityFrameAssembler(f.sessionId(),f.battleId(),f.authorityPlayerId());
        var packets=CoopCombatAuthorityFrameTransfer.encodeDatagrams(f,"s","p",1000);
        var first=CoopMessages.parseDatagram(packets.get(0)).sections().get(0);
        assertTrue(a.accept(f.authorityPlayerId(),first.body(),first.chunk(),1001).isEmpty());
        var next=new CoopCombatAuthorityFrame(f.sessionId(),f.battleId(),f.authorityPlayerId(),26,2600,f.entities(),f.weapons(),f.hitEvents(),f.shipStates(),f.removals(),f.beams(),3100);
        Optional<CoopCombatAuthorityFrame> result=Optional.empty();
        for(var raw:CoopCombatAuthorityFrameTransfer.encodeDatagrams(next,"s","p",1100)){
            var part=CoopMessages.parseDatagram(raw).sections().get(0);result=a.accept(f.authorityPlayerId(),part.body(),part.chunk(),1101);
        }
        assertEquals(next,result.orElseThrow());}
    @Test void everyTruncatedBinaryPrefixIsRejected(){var b=CoopCombatAuthorityFrameBinary.encode(fixture());for(int i=0;i<b.length;i++){final int n=i;assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameBinary.decode(Arrays.copyOf(b,n)));}}
    @Test void trailingAndUnknownSchemasAreRejected(){var b=CoopCombatAuthorityFrameBinary.encode(fixture());assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameBinary.decode(Arrays.copyOf(b,b.length+1)));b[3]=2;assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameBinary.decode(b));}
    @Test void unknownDictionaryReferenceFailsWithoutAllocatingLargeArrays(){byte[] b={67,66,70,49,0};assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameBinary.decode(b));}
    @Test void oversizedAndRandomBinaryInputFailsClosed(){assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameBinary.decode(new byte[CoopCombatAuthorityFrameBinary.MAX_BYTES+1]));var r=new Random(73);for(int i=0;i<200;i++){byte[] b=new byte[20+r.nextInt(600)];r.nextBytes(b);b[0]=67;b[1]=66;b[2]=70;b[3]=49;assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameBinary.decode(b));}}
    static int stalls(boolean old){
        var current=new CoopCombatSnapshotBuffer();var baseline=new CoopD11AOBaselineSnapshotBuffer();
        int next=0,stalls=0;float before=-1;var f=CoopD11ANRegressionTest.frame(1,0,0);
        int[] jitter={0,35,5,45,0,20};
        for(int now=0;now<12000;now+=10){
            while(next*100+jitter[next%jitter.length]<=now){f=CoopD11ANRegressionTest.frame(next+1,next*100,next*100);if(old)baseline.offer(f,now);else current.offer(f,now);next++;}
            float x=old?baseline.pose(f.entities().get(0),now,false).x():current.pose(f.entities().get(0),now,false).x();
            if(now>2000&&x<=before+.001f)stalls++;before=x;
        }return stalls;
    }
    @Test void jitterPlaybackNoLongerStopsOnOrdinaryPacketArrivals(){int before=stalls(true),after=stalls(false);System.out.println("AO_CURSOR_STALLS before="+before+" after="+after);assertTrue(before>10);assertEquals(0,after);}
    static CoopCombatAuthorityFrame stress(){
        var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();var weapons=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();
        for(int i=0;i<180;i++){
            boolean ship=i<40;String id="entity-battle-session-"+i;
            entities.add(new CoopCombatAuthorityFrame.EntityState(id,ship?"host-player":"",ship?CoopSharedCombatFrame.EntityKind.SHIP:CoopSharedCombatFrame.EntityKind.MISSILE,i%2==0?CoopSharedCombatFrame.Side.FRIENDLY:CoopSharedCombatFrame.Side.HOSTILE,ship?"onslaught":"harpoon","",i*57.251f,-i*11.751f,i*.751f,-i*.251f,i*13.11f,i*.121f,.95f-i%30*.01f,i%13*.07f,0,true));
            if(ship)for(int slot=0;slot<6;slot++)weapons.add(new CoopCombatAuthorityFrame.WeaponState(id,"WS00"+slot,"weapon-"+slot,133,i%30,true,false,125.235f));
        }
        return new CoopCombatAuthorityFrame("session-1","battle-one","host-player",25,2500,entities,weapons,List.of()).withAuthorityMillis(3000);
    }
    @Test void packedWireBenchmarkAndSizeComparison(){
        var f=stress();String s=CoopMessages.wireToken(f.sessionId()),p=CoopMessages.wireToken(f.authorityPlayerId());
        var old=CoopCombatAuthorityFrameTransfer.encodeDatagrams(f,s,p,1000,false);var packed=CoopCombatAuthorityFrameTransfer.encodeDatagrams(f,s,p,1000,true);
        int oldBytes=old.stream().mapToInt(x->x.getBytes(StandardCharsets.UTF_8).length).sum(),newBytes=packed.stream().mapToInt(x->x.getBytes(StandardCharsets.UTF_8).length).sum();
        for(int i=0;i<60;i++){transfer(f,i%2==0);}
        long oldNanos=0,newNanos=0;
        for(int i=0;i<160;i++){long start=System.nanoTime();assertEquals(f,transfer(f,false).orElseThrow());oldNanos+=System.nanoTime()-start;start=System.nanoTime();assertEquals(f,transfer(f,true).orElseThrow());newNanos+=System.nanoTime()-start;}
        System.out.println("AO_WIRE_BENCH entities=180 weapons=240 samples=160 legacyChunks="+old.size()+" packedChunks="+packed.size()+" legacyBytes="+oldBytes+" packedBytes="+newBytes+" legacyMeanUs="+oldNanos/160/1000+" packedMeanUs="+newNanos/160/1000);
        assertTrue(newBytes<oldBytes,"representative frame should reduce wire bytes");
    }
    @Test void binaryCodecWorksWithAllIoStreamsDeniedByGameClassLoader()throws Exception {
        var location=CoopCombatAuthorityFrameBinary.class.getProtectionDomain().getCodeSource().getLocation();
        try(var loader=new java.net.URLClassLoader(new java.net.URL[]{location},getClass().getClassLoader()){
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException {
                if(name.startsWith("java.io."))throw new SecurityException("game sandbox stream restriction");
                if(name.startsWith("coop.combat.CoopCombatAuthorityFrameBinary")){
                    Class<?> c=findLoadedClass(name);if(c==null)c=findClass(name);if(resolve)resolveClass(c);return c;
                }return super.loadClass(name,resolve);
            }
        }){
            var codec=loader.loadClass(CoopCombatAuthorityFrameBinary.class.getName());var f=fixture();
            byte[] bytes=(byte[])codec.getMethod("encode",CoopCombatAuthorityFrame.class).invoke(null,f);
            assertEquals(f,codec.getMethod("decode",byte[].class).invoke(null,(Object)bytes));
        }
    }
    @Test void binaryCodecPreservesRealArmorAndUnicodeLoadout(){var f=CoopD11RCodecTest.detailed();assertEquals(f,transfer(f,true).orElseThrow());}

}

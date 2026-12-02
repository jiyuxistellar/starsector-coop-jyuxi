package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import coop.combat.CoopCombatAuthorityFrame.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopS7MinePresentationTest {
    static final String SOURCE=new CoopBattleEntityId("host","fleet-member:346c").wireKey();
    static final String MINE=new CoopBattleEntityId("host","transient:mine").wireKey();
    static EntityState mine(String spec){
        return new EntityState(MINE,"",CoopSharedCombatFrame.EntityKind.MISSILE,CoopSharedCombatFrame.Side.HOSTILE,
                spec,"",20,30,0,0,45,0,1,0,0,true).withOrigin(SOURCE,"","")
                .withPropulsion(new MissileVisual(0,false,false,1.5f));
    }
    static MineVisual primed(){return new MineVisual(true,1.25f,250,56.25f,.35f,true);}
    static CoopCombatAuthorityFrame frame(long tick,EntityState e){return new CoopCombatAuthorityFrame("session","battle","host",tick,tick*100,
            List.of(e),List.of(),List.of(),List.of(),List.of(),List.of(),1000+tick*100);}
    static class Rig {
        String spec="minelayer_mine_heavy",weaponId="minelayer2";boolean mounted,nativeEnabled;
        int spawns,damages,glowWrites;float glow,override=-1,baseAlpha=.35f;Set<Object> present=Collections.newSetFromMap(new IdentityHashMap<>());
        Map<String,Object> writes=new HashMap<>();Vector2f at=new Vector2f(),velocity=new Vector2f();
        DamageAPI damage=api(DamageAPI.class,(m,a)->{if(m.startsWith("set"))writes.put(m,a[0]);return null;});
        WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"WS":null);
        WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m){case "getId"->weaponId;case "getSlot"->slot;case "getLocation"->new Vector2f();default->null;});
        ShipAPI source=api(ShipAPI.class,(m,a)->switch(m){case "getAllWeapons"->mounted?List.of(weapon):List.of();case "getLocation","getVelocity"->new Vector2f();default->null;});
        MissileAPI missile=api(MissileAPI.class,(m,a)->switch(m){
            case "getSource"->source;case "getProjectileSpecId"->spec;case "getLocation"->at;case "getVelocity"->velocity;case "getDamage"->damage;
            case "isMine","isMinePrimed","isRenderGlowAbove"->true;
            case "getUntilMineExplosion"->1.25f;case "getMineExplosionRange"->250f;case "getGlowRadius"->glow;
            case "getSpriteAlphaOverride"->override;case "getCurrentBaseAlpha"->baseAlpha;
            case "getBehaviorSpecParams"->new JSONObject(Map.of("pingRadius",450));
            case "setGlowRadius"->{glowWrites++;glow=(float)a[0];writes.put(m,a[0]);yield null;}
            case "setSpriteAlphaOverride"->{override=(float)a[0];writes.put(m,a[0]);yield null;}
            default->{if(m.startsWith("set"))writes.put(m,a[0]);yield null;}
        });
        CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "spawnProjectile"->{spawns++;assertSame(source,a[0]);assertEquals(weaponId,a[2]);if(mounted)assertSame(weapon,a[1]);else assertNull(a[1]);present.add(missile);yield missile;}
            case "isEntityInPlay"->present.contains(a[0]);case "getMissiles"->List.copyOf(present);case "getShips","getProjectiles"->List.of();
            case "removeEntity"->{present.remove(a[0]);yield null;}case "applyDamage","spawnDamagingExplosion"->{damages++;yield null;}default->null;
        });
        CoopCombatNativePresentation create(){var p=new CoopCombatNativePresentation(engine,id->SOURCE.equals(id)?source:null);
            if(nativeEnabled)p.nativeWeapons(s->true,s->false,()->0);return p;}
    }
    @Test void realBlankWeaponStationMinesUseTheirAuditedNativeSpawnerOnce(){
        for(String spec:List.of("minelayer_mine","minelayer_mine_heavy")){
            var r=new Rig();r.spec=spec;r.weaponId=spec.endsWith("heavy")?"minelayer2":"minelayer1";
            var p=r.create();p.offer(frame(1,mine(spec)),1000);p.advance(1000);p.advance(1010);
            assertEquals(1,r.spawns);assertTrue(r.writes.containsKey("setMissileAI"));assertNull(r.writes.get("setMissileAI"));
            assertEquals(CollisionClass.NONE,r.writes.get("setCollisionClass"));assertEquals(0f,r.writes.get("setDamageAmount"));
            assertEquals(0f,r.writes.get("setMultiplier"));assertEquals(0,r.damages);p.cleanup();
        }
    }
    @Test void nativeWeaponModeStillCannotEnableDamageOrCollisionForScriptedMines(){
        var r=new Rig();r.nativeEnabled=true;var p=r.create();p.offer(frame(1,mine(r.spec)),1000);p.advance(1000);p.advance(1100);
        assertEquals(1,r.spawns);assertEquals(CollisionClass.NONE,r.writes.get("setCollisionClass"));assertEquals(0f,r.writes.get("setDamageAmount"));assertEquals(0,r.damages);
    }
    @Test void missingSourceUnknownProjectileOrConflictingWeaponNeverGuessesASpawner(){
        var r=new Rig();var p=new CoopCombatNativePresentation(r.engine,id->null);p.offer(frame(1,mine(r.spec)),1000);p.advance(1000);assertEquals(0,r.spawns);
        p=r.create();p.offer(frame(1,mine("unknown_mine")),1000);p.advance(1000);assertEquals(0,r.spawns);
        p=r.create();p.offer(frame(1,mine(r.spec).withOrigin(SOURCE,"","unrelated_weapon")),1000);p.advance(1000);assertEquals(0,r.spawns);
        assertNull(CoopCombatMineVisuals.sourceWeapon(mine(r.spec).withOrigin(SOURCE,"WS","minelayer2")));
    }
    @Test void mountedPhaseChargeStillUsesTheActualMountedWeapon(){
        var r=new Rig();r.spec="phase_charge";r.weaponId="phasecl";r.mounted=true;
        var p=r.create();p.offer(frame(1,mine(r.spec).withOrigin(SOURCE,"WS","phasecl")),1000);p.advance(1000);
        assertEquals(1,r.spawns);assertFalse(r.writes.containsKey("setMinePrimed"));
    }
    @Test void authorityRemovalSuppressesRetainedMineInsteadOfRespawning(){
        var r=new Rig();var p=r.create();var e=mine(r.spec);p.offer(frame(1,e),1000);p.advance(1000);
        p.offer(new CoopCombatAuthorityFrame("session","battle","host",2,200,List.of(),List.of(),List.of(),List.of(),List.of(new Removal(MINE,2,true)),List.of()),1100);
        p.advance(1100);p.offer(frame(3,e),1110);p.advance(1110);assertEquals(1,r.spawns);assertTrue(r.present.isEmpty());
    }
    @Test void primedNativeAppearanceIsCapturedAndAppliedWithoutRunningDamage(){
        var r=new Rig();r.glow=56.25f;var state=CoopCombatMineVisuals.capture(r.missile);assertEquals(primed(),state);
        r.glow=0;CoopCombatMineVisuals.apply(r.missile,state);assertEquals(1.25f,r.writes.get("setUntilMineExplosion"));
        assertEquals(true,r.writes.get("setMinePrimed"));assertEquals(250f,r.writes.get("setMineExplosionRange"));
        assertEquals(.35f,r.writes.get("setSpriteAlphaOverride"));assertEquals(.2f,r.writes.get("setShineBrightness"));
        CoopCombatMineVisuals.apply(r.missile,state);assertEquals(1,r.glowWrites);assertEquals(0,r.damages);
    }
    @Test void alphaCaptureUsesNativeReplacementOverrideAndUnsetUsesEffectiveBaseOnce(){
        var r=new Rig();r.baseAlpha=.35f;r.override=-1;assertEquals(.35f,CoopCombatMineVisuals.capture(r.missile).spriteAlpha());
        r.override=.7f;assertEquals(.7f,CoopCombatMineVisuals.capture(r.missile).spriteAlpha());
        r.override=0;assertEquals(0,CoopCombatMineVisuals.capture(r.missile).spriteAlpha());
        r.override=-1;r.baseAlpha=1.2f;assertEquals(1,CoopCombatMineVisuals.capture(r.missile).spriteAlpha());
        r.baseAlpha=Float.NaN;assertNull(CoopCombatMineVisuals.capture(r.missile));
    }
    @Test void oldMissileConstructorDoesNotTouchMineOrAlphaState(){
        var r=new Rig();CoopCombatMissileVisuals.apply(r.missile,new MissileVisual(0,false,false,1),true);
        assertFalse(r.writes.containsKey("setMinePrimed"));assertEquals(-1,r.override);assertEquals(0,r.glowWrites);
    }
    @Test void binaryV2AndTextV11RoundTripNativeMineState(){
        var f=frame(1,mine("minelayer_mine_heavy").withPropulsion(new MissileVisual(3,false,false,1.5f,primed())));
        byte[] bytes=CoopCombatAuthorityFrameBinary.encode(f);assertEquals('2',bytes[3]);assertTrue(CoopCombatAuthorityFrameBinary.matches(bytes));
        assertEquals(f,CoopCombatAuthorityFrameBinary.decode(bytes));assertEquals(f,CoopCombatAuthorityFrame.decodeBody(f.encodeBody()));
    }
    @Test void actualCrcCheckedStationMineProfileNowCreatesTheNativeGraphic(){
        // Original host log starsector.log line 804, stream serial 91318: preserved CBF1 PROFILE bytes.
        var f=CoopCombatAuthorityFrameBinary.decode(Base64.getDecoder().decode("Q0JGMUliZGY2NTRjOC0wOTY3LTRkNjAtODNjZi01NjQwNjEzYTdiMjDVAWNiMS5ZbVJtTmpVMFl6Z3RNRGsyTnkwMFpEWXdMVGd6WTJZdE5UWTBNRFl4TTJFM1lqSXcuWlRSbU9UUXhNR010WWpBMVpDMDBOalV4TFRneU5EY3RPREppT0dJelpUQXlOV1ppLjI4ODRJZTRmOTQxMGMtYjA1ZC00NjUxLTgyNDctODJiOGIzZTAyNWZiAAAAAAAAAAAAAAAAAAAAAAGTAWNlMS5aVFJtT1RReE1HTXRZakExWkMwME5qVXhMVGd5TkRjdE9ESmlPR0l6WlRBeU5XWmkuZEhKaGJuTnBaVzUwT2pFNE1qWTABAgEpbWluZWxheWVyX21pbmVfaGVhdnkIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAP4AAAAAAAAAAAAAAAAAAAAAAAAAAAAABmQFjZTEuWlRSbU9UUXhNR010WWpBMVpDMDBOalV4TFRneU5EY3RPREppT0dJelpUQXlOV1ppLlpteGxaWFF0YldWdFltVnlPak0wTm1NCAgAAAAAAAAAAAAAAAAAAA=="));
        var e=f.entities().get(0);assertEquals("minelayer_mine_heavy",e.specId());assertEquals("",e.sourceSlotId());assertEquals("",e.sourceWeaponId());
        var r=new Rig();var p=new CoopCombatNativePresentation(r.engine,id->e.sourceEntityId().equals(id)?r.source:null);
        p.offer(f,1000);p.advance(1000);assertEquals(1,r.spawns);assertEquals(0,r.damages);
    }
    @Test void goldenV1FrameWithPropulsionRemainsReadable(){
        byte[] bytes=Base64.getDecoder().decode("Q0JGMQ9zZXNzaW9uDWJhdHRsZQlob3N0AAAAAAAAAAEAAAAAAAAAZAEJc2hvdAECASltaW5lbGF5ZXJfbWluZV9oZWF2eQhBoAAAQfAAAAAAAAAAAAAAQjQAAAAAAAA/gAAAAAAAAAAAAEI0AAAAAAAAAAAAAAFFY2UxLmFHOXpkQS5abXhsWlhRdGJXVnRZbVZ5T2pNME5tTQgIAQAAAAMAAD/AAAAAAAAAAP//////////");assertTrue(CoopCombatAuthorityFrameBinary.matches(bytes));
        var f=CoopCombatAuthorityFrameBinary.decode(bytes);assertEquals("minelayer_mine_heavy",f.entities().get(0).specId());
        assertEquals(new MissileVisual(3,false,false,1.5f),f.entities().get(0).propulsion());assertNull(f.entities().get(0).propulsion().mine());
    }
    @Test void textV10WithoutMineExtensionRemainsReadable(){
        var f=frame(1,mine("minelayer_mine_heavy"));String[] rows=f.encodeBody().split("\\n");rows[0]=rows[0].replaceFirst("\\|11\\|","|10|");
        rows[1]=String.join("|",Arrays.copyOf(rows[1].split("\\|",-1),30));assertEquals(f,CoopCombatAuthorityFrame.decodeBody(String.join("\n",rows)));
    }
    @Test void streamCarriesMinePresentationAndKeepsOrdinaryMissilesUnextended(){
        var ordinary=mine("minelayer_mine_heavy");var f=frame(1,ordinary);var profile=new CoopCombatEntityStream.Profile(1,CoopCombatEntityStream.definition(f,ordinary,null,List.of()));
        byte[] old=CoopCombatEntityStream.dynamicRecord(1,profile,null,ordinary,null,List.of(),null);assertEquals(35,old.length);assertEquals(3,old[28]);
        var mine=ordinary.withPropulsion(new MissileVisual(0,false,false,1.5f,primed()));byte[] updated=CoopCombatEntityStream.dynamicRecord(1,profile,null,mine,null,List.of(),null);
        assertEquals(old.length+18,updated.length);assertEquals(7,updated[28]);
        var receiver=new CoopCombatEntityStream.Receiver("session","battle","host");
        receiver.acceptRaw(CoopCombatEntityStream.Sender.batch(f,List.of(CoopCombatEntityStream.profileRecord(1,profile),updated)),1000);
        assertEquals(mine,receiver.flush(1000).entities().get(0));
    }
    @Test void streamRejectsOrphanTruncatedAndNonfiniteMineBeforeMutation(){
        var e=mine("minelayer_mine_heavy").withPropulsion(new MissileVisual(0,false,false,1.5f,primed()));var f=frame(1,e);
        var profile=new CoopCombatEntityStream.Profile(1,CoopCombatEntityStream.definition(f,e,null,List.of()));
        var raw=CoopCombatEntityStream.dynamicRecord(1,profile,null,e,null,List.of(),null);var orphan=raw.clone();orphan[28]=5;
        var nan=raw.clone();nan[36]=0x7f;nan[37]=(byte)0xc0;nan[38]=0;nan[39]=0;
        for(byte[] invalid:List.of(orphan,nan,Arrays.copyOf(raw,raw.length-1))){
            var receiver=new CoopCombatEntityStream.Receiver("session","battle","host");
            assertThrows(IllegalArgumentException.class,()->receiver.acceptRaw(CoopCombatEntityStream.Sender.batch(f,List.of(CoopCombatEntityStream.profileRecord(1,profile),invalid)),1000));
            assertNull(receiver.flush(1000));
        }
    }
    @Test void mineStateBoundsRejectNonfiniteAlphaFuseAndRadius(){
        assertThrows(IllegalArgumentException.class,()->new MineVisual(true,Float.NaN,250,0,1,false));
        assertThrows(IllegalArgumentException.class,()->new MineVisual(true,-1,250,0,1,false));
        assertThrows(IllegalArgumentException.class,()->new MineVisual(true,1,Float.POSITIVE_INFINITY,0,1,false));
        assertThrows(IllegalArgumentException.class,()->new MineVisual(true,1,250,-1,1,false));
        assertThrows(IllegalArgumentException.class,()->new MineVisual(true,1,250,0,-1,false));
        assertThrows(IllegalArgumentException.class,()->new MineVisual(true,1,250,0,1.01f,false));
    }
}

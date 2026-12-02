package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11ARAudioTest {
 final SettingsAPI prior=Global.getSettings();
 @AfterEach void restore(){Global.setSettings(prior);}
 static class F {
  List<String> heard=new ArrayList<>();String sound="loaded-mod-fire";WeaponSpecAPI spec=api(WeaponSpecAPI.class,(m,a)->m.equals("getWeaponId")?"weapon":null);
  Vector2f location=new Vector2f(10,20),velocity=new Vector2f(3,4);
  ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getLocation"->location;case "getVelocity"->velocity;default->null;});
  WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m){case "getSpec"->spec;case "getLocation"->location;case "giveCommand","setForceFireOneFrame"->throw new AssertionError("audio fired a weapon");default->null;});
  SoundPlayerAPI sounds=api(SoundPlayerAPI.class,(m,a)->{if(m.equals("playLoop")){heard.add("loop:"+a[0]);return null;}if(m.equals("playSound")){heard.add((String)a[0]);assertSame(location,a[3]);assertSame(velocity,a[4]);}return null;});
  CoopCombatReplicaAudio audio=new CoopCombatReplicaAudio(()->sounds);
  F(){Global.setSettings(api(SettingsAPI.class,(m,a)->{if(m.equals("loadJSON")){assertEquals("data/weapons/weapon.wpn",a[0]);try{return new JSONObject().put("fireSoundTwo",sound);}catch(Exception ex){throw new AssertionError(ex);}}return null;}));}
 }
 @Test void projectileUsesLoadedModSpecAndNativePosition(){var f=new F();f.audio.projectile("shot1",f.weapon,f.ship,100);assertEquals(List.of("loaded-mod-fire"),f.heard);}
 @Test void repeatedPacketAndProjectileRespawnDoNotReplaySound(){var f=new F();f.audio.projectile("shot1",f.weapon,f.ship,100);f.audio.projectile("shot1",f.weapon,f.ship,200);assertEquals(1,f.heard.size());}
 @Test void simultaneousPelletsDoNotMultiplyWeaponSound(){var f=new F();for(int n=0;n<20;n++)f.audio.projectile("shot"+n,f.weapon,f.ship,100);assertEquals(1,f.heard.size());f.audio.projectile("next",f.weapon,f.ship,200);assertEquals(2,f.heard.size());}
 @Test void separateWeaponsCanSoundInSameSample(){var f=new F();var other=api(WeaponAPI.class,(m,a)->m.equals("getSpec")?f.spec:m.equals("getLocation")?f.location:null);f.audio.projectile("s1",f.weapon,f.ship,100);f.audio.projectile("s2",other,f.ship,100);assertEquals(2,f.heard.size());}
 @Test void noAudioDefinitionNeverInventsGenericSound(){var f=new F();f.sound="";f.audio.projectile("s",f.weapon,f.ship,100);assertTrue(f.heard.isEmpty());}
 @Test void unavailableAudioDeviceDoesNotRetryOrBreakRendering(){var f=new F();int[] calls={0};var audio=new CoopCombatReplicaAudio(()->{calls[0]++;throw new IllegalStateException("audio unavailable");});assertDoesNotThrow(()->audio.projectile("s",f.weapon,f.ship,100));audio.projectile("s",f.weapon,f.ship,200);assertEquals(1,calls[0]);assertTrue(audio.statistics().contains("audioFailures=1"));}
 @Test void existingNativeBeamNeverGetsSecondAudioLoop(){var f=new F();f.audio.beam(f.weapon,f.ship,true,true,0);f.audio.beam(f.weapon,f.ship,true,true,500);assertTrue(f.heard.isEmpty());}
 @Test void missingNativeBeamGetsLoopOnlyAfterGraceAndStopsAtNativeRecovery(){var f=new F();f.audio.beam(f.weapon,f.ship,true,false,0);f.audio.beam(f.weapon,f.ship,true,false,249);assertTrue(f.heard.isEmpty());f.audio.beam(f.weapon,f.ship,true,false,250);assertEquals(List.of("loop:loaded-mod-fire"),f.heard);f.audio.beam(f.weapon,f.ship,true,true,300);f.audio.beam(f.weapon,f.ship,false,false,400);assertEquals(1,f.heard.size());}
 @Test void staleOrStoppedBeamDoesNotPlayFallback(){var f=new F();f.audio.beam(f.weapon,f.ship,true,false,0);f.audio.beam(f.weapon,f.ship,false,false,300);assertTrue(f.heard.isEmpty());}
 @Test void cleanupAllowsNewBattleIds(){var f=new F();f.audio.projectile("s",f.weapon,f.ship,100);f.audio.clear();f.audio.projectile("s",f.weapon,f.ship,100);assertEquals(2,f.heard.size());}
}

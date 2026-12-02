package coop.campaign;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.ui.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DKWeatherAndPortraitTest {
 @Test void weatherCanBeCapturedAndAppliedWhenTheScriptLoaderRejectsReflectionClasses()throws Exception{
  var loader=new ClassLoader(getClass().getClassLoader()){
   protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
    synchronized(getClassLoadingLock(name)){
     if(name.startsWith("java.lang.reflect."))throw new SecurityException("scripts cannot load reflection");
     if(name.startsWith("coop.campaign.CoopHyperspaceWeatherSync")){
      var type=findLoadedClass(name);if(type==null)try(var in=getParent().getResourceAsStream(name.replace('.','/')+".class")){byte[] b=Objects.requireNonNull(in).readAllBytes();type=defineClass(name,b,0,b.length);}catch(java.io.IOException e){throw new ClassNotFoundException(name,e);}
      if(resolve)resolveClass(type);return type;
     }return super.loadClass(name,resolve);
    }
   }
  };
  var type=loader.loadClass("coop.campaign.CoopHyperspaceWeatherSync");var host=new CoopD11CNWeatherTest.Grid(30);var guest=new CoopD11CNWeatherTest.Grid(30);host.getTiles()[15][15]=1;
  var nativeType=com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.class;
  String packet=(String)type.getMethod("capture",nativeType,int.class,int.class).invoke(null,host,15,15);type.getMethod("apply",nativeType,String.class).invoke(null,guest,packet);assertEquals(1,guest.getTiles()[15][15]);
 }
 @Test void portraitSurvivesSnapshotAndIsUsedForBothTheIntelIconAndDescription(){
  var old=Global.getSettings();var loads=new AtomicInteger();var images=new ArrayList<String>();try{
   Global.setSettings(api(SettingsAPI.class,(m,a)->{if(m.equals("loadTexture"))loads.incrementAndGet();return null;}));
   var row=new CoopHostBountySync.Row("b","悬赏","fleet","system","clue",8000,10,"星系","星球","势力","旗舰","舰型",1,1,5,List.of(),"graphics/portraits/test.png");
   var decoded=CoopHostBountySync.decode(CoopHostBountySync.encode(List.of(row))).get(0);assertEquals(row,decoded);var intel=new CoopHostBountySync.Mirror(decoded);assertEquals(row.portrait(),intel.getIcon());
   var info=api(TooltipMakerAPI.class,(m,a)->{if(m.equals("addImage"))images.add((String)a[0]);return null;});intel.createSmallDescription(info,400,500);assertEquals(List.of(row.portrait()),images);assertEquals(1,loads.get());
  }finally{Global.setSettings(old);}
 }
 @Test void absentOldPortraitFieldAndUntrustedPathsAreSafe(){
  for(String path:List.of("https://example/a.png","../x.png","graphics/../x.jpg","C:/a.png","graphics/x.png\n"))assertEquals("",CoopHostBountySync.portraitPath(path));
  var row=new CoopHostBountySync.Row("b","t","f","l","c",1,2);assertEquals("",CoopHostBountySync.decode(CoopHostBountySync.encode(List.of(row))).get(0).portrait());
 }
}

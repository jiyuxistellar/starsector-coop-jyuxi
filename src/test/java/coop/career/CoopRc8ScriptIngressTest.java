package coop.career;

import java.net.URLClassLoader;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopRc8ScriptIngressTest {
    @Test void stockLoaderChecksArchiveAndNativeProjections() throws Exception {
        // Headless RC8 has not yet loaded the settings JSON. Its loader reads the devMode flag.
        var settings=Class.forName("com.fs.starfarer.settings.StarfarerSettings").getDeclaredField("public.class");
        settings.setAccessible(true);
        var old=settings.get(null);
        try {
            settings.set(null,new org.json.JSONObject().put("devMode",false));
            var rc=(ClassLoader)Class.forName("com.fs.starfarer.loading.scripts.new")
                    .getConstructor(ClassLoader.class).newInstance(getClass().getClassLoader());
            for(String prohibited:List.of("java.io.ByteArrayOutputStream","java.lang.reflect.Proxy","java.lang.reflect.Constructor"))
                assertThrows(SecurityException.class,()->rc.loadClass(prohibited));
            var jar=coop.save.CoopGuestFleetImage.class.getProtectionDomain().getCodeSource().getLocation();
            try(var isolated=new URLClassLoader(new java.net.URL[]{jar},rc){
                @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
                    if(!name.startsWith("coop."))return super.loadClass(name,resolve);
                    var found=findLoadedClass(name);
                    if(found==null)found=findClass(name);
                    if(resolve)resolveClass(found);
                    return found;
                }
            }){
                var image=isolated.loadClass("coop.save.CoopGuestFleetImage");
                var pack=image.getDeclaredMethod("pack",Map.class);pack.setAccessible(true);
                var unpack=image.getDeclaredMethod("unpack",String.class);unpack.setAccessible(true);
                var payload=Map.of("career",Map.of("progress",Map.of("story","19")),"cargo",Map.of("crew","316","heavy_machinery","42"));
                var wire=(String)pack.invoke(null,payload);
                assertEquals(payload,unpack.invoke(null,wire));
                for(String type:List.of("NativeDebrisRoll","DebrisNativeSource","DebrisFleetBinding","CareerFleetRecovery",
                        "DebrisViews$CampaignFleetAPI","DebrisViews$MemoryAPI","DebrisViews$CargoAPI","DebrisViews$TextPanelAPI",
                        "DebrisViews$SectorEntityToken","NexAgentOrders","NexMissionWork"))
                    assertSame(isolated,isolated.loadClass("coop.career."+type).getClassLoader());
                var orders=isolated.loadClass("coop.combat.CoopRc8MemberOrders");
                var available=orders.getDeclaredMethod("available");
                available.setAccessible(true);
                assertEquals(true,available.invoke(null),"member order public API not linked");
                var targeting=isolated.loadClass("coop.combat.CoopCombatTargeting");
                var display=targeting.getDeclaredMethod("reticleAvailable");
                display.setAccessible(true);
                assertEquals(true,display.invoke(null),"targeting public API not linked");
                System.out.println("RC8 public member orders and HUD bindings verified");
                System.out.println("RC8 SCRIPT devMode=false old dependencies rejected; isolated packaged archive roundtrip + adapter class loading OK");
            }
        } finally {settings.set(null,old);}
    }
}

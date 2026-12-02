package coop.presence;
import com.fs.starfarer.api.impl.campaign.terrain.*;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker;
import java.lang.reflect.Field;
/** Narrow, typed native weather access. Must be loaded from coop-forks.jar, never the script jar. */
public final class CoopWeatherAccess {
 private static Field field(Class<?> type,String name){try{var f=type.getDeclaredField(name);f.setAccessible(true);return f;}catch(ReflectiveOperationException e){throw new IllegalStateException("Unsupported native weather field "+name,e);}}
 private static final Field AUTO=field(HyperspaceTerrainPlugin.class,"auto"),NEXT=field(HyperspaceAutomaton.class,"next"),SIGNAL=field(CellStateTracker.class,"maxSignal"),WANE=field(CellStateTracker.class,"maxWane");
 private static HyperspaceAutomaton auto(HyperspaceTerrainPlugin p){try{return (HyperspaceAutomaton)AUTO.get(p);}catch(IllegalAccessException e){throw new IllegalStateException(e);}}
 public static int[][] grid(HyperspaceTerrainPlugin p,boolean next){try{var a=auto(p);return a==null?null:next?(int[][])NEXT.get(a):a.getCells();}catch(IllegalAccessException e){throw new IllegalStateException(e);}}
 public static float period(HyperspaceTerrainPlugin p){var a=auto(p);return a==null?5:Math.max(.01f,a.getInterval().getIntervalDuration());}
 public static float timer(CellStateTracker c,String name){try{return (switch(name){case "maxSignal"->SIGNAL;case "maxWane"->WANE;default->throw new IllegalArgumentException("weather timer");}).getFloat(c);}catch(IllegalAccessException e){throw new IllegalStateException(e);}}
 private CoopWeatherAccess(){}
}

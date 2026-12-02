package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Method;

/** Local selection and native HUD presentation; no damage or target-state authority. */
final class CoopCombatTargeting {
    private static final ClassValue<Method> RETICLE_GETTER=new ClassValue<>() {
        @Override protected Method computeValue(Class<?> type){try{return type.getMethod("getTargetReticleRenderer");}catch(NoSuchMethodException e){return null;}}
    };
    private static final ClassValue<Method> RETICLE_SHOW=new ClassValue<>() {
        @Override protected Method computeValue(Class<?> type){
            // 0.98a-RC8's public reticle method: super(Ship,float), verified from engine bytecode.
            for(var m:type.getMethods())if(m.getName().equals("super")&&m.getParameterCount()==2
                    &&ShipAPI.class.isAssignableFrom(m.getParameterTypes()[0])&&m.getParameterTypes()[1]==float.class)return m;
            return null;
        }
    };
    static ShipAPI select(CombatEngineAPI engine,ShipAPI pilot){
        return select(engine,pilot,ship->true);
    }
    static ShipAPI select(CombatEngineAPI engine,ShipAPI pilot,java.util.function.Predicate<ShipAPI> eligible){
        if(engine==null||pilot==null||pilot.getMouseTarget()==null)return null;
        ShipAPI best=null;double score=Double.POSITIVE_INFINITY;
        for(ShipAPI ship:engine.getShips()){
            if(ship==null||!eligible.test(ship)||ship==pilot||!ship.isAlive()||ship.isHulk()||ship.getOwner()==pilot.getOwner()||ship.getOwner()<0||ship.getLocation()==null)continue;
            double x=ship.getLocation().x-pilot.getMouseTarget().x,y=ship.getLocation().y-pilot.getMouseTarget().y;
            double distance=x*x+y*y;if(distance<score){score=distance;best=ship;}
        }
        if(best==pilot.getShipTarget())best=null;
        pilot.setShipTarget(best);
        var ui=engine.getCombatUI();if(ui!=null){ui.reFanOutShipInfo();ui.setShipInfoFanOutBrightness(1f);}
        refresh(engine,pilot);return best;
    }
    static void refresh(CombatEngineAPI engine,ShipAPI pilot){
        if(engine==null||pilot==null)return;var target=pilot.getShipTarget();var ui=engine.getCombatUI();
        if(ui==null||target==null||!target.isAlive()||target.isHulk())return;
        try{
            var getter=RETICLE_GETTER.get(ui.getClass());if(getter==null)return;
            var reticle=getter.invoke(ui);if(reticle==null)return;
            var show=RETICLE_SHOW.get(reticle.getClass());if(show!=null&&show.getParameterTypes()[0].isInstance(target))show.invoke(reticle,target,1f);
        }catch(ReflectiveOperationException|RuntimeException ignored){/* Public ShipAPI target remains usable on other engine versions. */}
    }
}

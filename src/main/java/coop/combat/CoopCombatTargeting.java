package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import static java.lang.invoke.MethodType.methodType;

/** The optional reticle is presentation only. Native ship selection always uses the public API. */
final class CoopCombatTargeting {
    private record Reticle(Class<?> ui,Class<?> ship,MethodHandle getter,MethodHandle show) {}
    private static final class Binding {
        static final Reticle INSTANCE=resolve();
        private static Reticle resolve(){
            try{
                var lookup=MethodHandles.publicLookup();
                var loader=CoopCombatTargeting.class.getClassLoader();
                var ui=Class.forName("com.fs.starfarer.combat.CombatState",false,loader);
                var renderer=Class.forName("com.fs.starfarer.renderers.A.new",false,loader);
                var ship=Class.forName("com.fs.starfarer.combat.entities.Ship",false,loader);
                return new Reticle(ui,ship,lookup.findVirtual(ui,"getTargetReticleRenderer",methodType(renderer)),
                        lookup.findVirtual(renderer,"super",methodType(void.class,ship,float.class)));
            }catch(ReflectiveOperationException|LinkageError|RuntimeException failure){
                coop.util.CoopLog.warn(CoopCombatTargeting.class,"RC8 optional target renderer unavailable",failure);
                return null;
            }
        }
    }
    static boolean reticleAvailable(){return Binding.INSTANCE!=null;}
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
        var binding=Binding.INSTANCE;
        if(binding==null||!binding.ui().isInstance(ui)||!binding.ship().isInstance(target))return;
        try{
            Object renderer=binding.getter().invoke(ui);
            if(renderer!=null)binding.show().invoke(renderer,target,1f);
        }catch(Throwable failure){
            if(failure instanceof Error fatal && !(fatal instanceof LinkageError))throw fatal;
            coop.util.CoopLog.warn(CoopCombatTargeting.class,"RC8 target refresh failed",failure);
        }
    }
}

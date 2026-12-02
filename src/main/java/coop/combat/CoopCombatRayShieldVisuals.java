package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Cosmetic shield contacts for zero-damage pulses; never applies a hit to the simulation. */
final class CoopCombatRayShieldVisuals {
    record Contact(ShipAPI target,Vector2f point,double fraction){}
    private final IdentityHashMap<DamagingProjectileAPI,Vector2f> heads=new IdentityHashMap<>();
    private static final class Circle {float x,y,radius;int generation=-1;}
    private static final class Target {int owner,ownerGeneration=-1,shieldGeneration=-1;ShieldAPI shield;}
    /** Samples belong to one synchronous observation only. An impact invalidates every sample. */
    static final class Frame {
        private final IdentityHashMap<ShieldAPI,Circle> circles=new IdentityHashMap<>();
        private final IdentityHashMap<ShipAPI,Target> targets=new IdentityHashMap<>();
        private int generation;
        void invalidate(){generation++;}
        private Target target(ShipAPI ship){
            var target=targets.computeIfAbsent(ship,s->new Target());
            if(target.ownerGeneration!=generation){target.owner=ship.getOwner();target.ownerGeneration=generation;}
            return target;
        }
        private ShieldAPI shield(ShipAPI ship,Target target){
            if(target.shieldGeneration!=generation){
                ShieldAPI shield=null;
                if(ship.isAlive()&&!ship.isHulk()&&!ship.isPhased()&&ship.getCollisionClass()!=CollisionClass.NONE){
                    var candidate=ship.getShield();if(candidate!=null&&candidate.isOn())shield=candidate;
                }
                target.shield=shield;
                target.shieldGeneration=generation; // Throwing getters never publish a partial sample.
            }
            return target.shield;
        }
        private Circle circle(ShieldAPI shield){
            var circle=circles.computeIfAbsent(shield,s->new Circle());
            if(circle.generation!=generation){
                var at=shield.getLocation();float radius=shield.getRadius();
                circle.x=at==null?Float.NaN:at.x;circle.y=at==null?Float.NaN:at.y;circle.radius=radius;
                circle.generation=generation; // failed getters never publish a cached sample
            }
            return circle;
        }
    }
    /** A ray's subtraction and quadratic coefficient are invariant across candidate shields. */
    private static final class Segment {
        final float x,y,toX,toY;
        final double dx,dy,a;
        Segment(Vector2f from,Vector2f to){x=from.x;y=from.y;toX=to.x;toY=to.y;dx=to.x-from.x;dy=to.y-from.y;a=dx*dx+dy*dy;}
        double entry(float cx,float cy,float radius){
            if(!Float.isFinite(radius)||radius<=0)return Double.NaN;
            // Axis bounds reject distant shields before the quadratic and square root. Use
            // doubles for radius expansion so float addition cannot shrink a tangent bound.
            if(Math.max(x,toX)<(double)cx-radius||Math.min(x,toX)>(double)cx+radius
                    ||Math.max(y,toY)<(double)cy-radius||Math.min(y,toY)>(double)cy+radius)return Double.NaN;
            double fx=x-cx,fy=y-cy,b=2*(fx*dx+fy*dy),c=fx*fx+fy*fy-radius*radius;
            if(!Double.isFinite(a+b+c)||a<.000001)return Double.NaN;
            // A pulse born inside a shield is allowed to leave; do not invent a back-side hit.
            if(c<0)return Double.NaN;
            double disc=b*b-4*a*c;if(disc<0)return Double.NaN;
            double t=(-b-Math.sqrt(disc))/(2*a);return t>=0&&t<=1?t:Double.NaN;
        }
        Vector2f point(double t){return new Vector2f((float)(x+dx*t),(float)(y+dy*t));}
    }
    Contact contact(DamagingProjectileAPI shot,List<ShipAPI> ships){return contact(shot,ships,new Frame());}
    Contact contact(DamagingProjectileAPI shot,List<ShipAPI> ships,Frame frame){
        var head=shot.getLocation();if(head==null)return null;
        var from=heads.get(shot);if(from==null)from=shot.getTailEnd();
        if(heads.size()<512||heads.containsKey(shot))heads.put(shot,new Vector2f(head));
        if(from==null)return null;
        var source=shot.getSource();int owner=shot.getOwner();var segment=new Segment(from,head);
        Contact nearest=null;int budget=128;
        for(var ship:ships){
            if(budget--<=0)break;
            if(ship==null||ship==source)continue;
            var target=frame.target(ship);if(target.owner==owner)continue;
            var shield=frame.shield(ship,target);if(shield==null)continue;
            var circle=frame.circle(shield);
            double t=segment.entry(circle.x,circle.y,circle.radius);if(!Double.isFinite(t))continue;
            var point=segment.point(t);
            if(!shield.isWithinArc(point))continue;
            if(nearest==null||t<nearest.fraction())nearest=new Contact(ship,point,t);
        }
        return nearest;
    }
    static double entry(Vector2f from,Vector2f to,Vector2f center,float radius){
        return from==null||to==null||center==null?Double.NaN:new Segment(from,to).entry(center.x,center.y,radius);
    }
    void retain(Set<DamagingProjectileAPI> live){heads.keySet().retainAll(live);}
    void clear(){heads.clear();}
}

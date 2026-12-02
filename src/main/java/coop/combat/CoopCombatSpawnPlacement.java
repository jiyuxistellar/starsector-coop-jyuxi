package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Bounded search inside the map, respecting every existing hull and a deployment margin. */
final class CoopCombatSpawnPlacement {
    private CoopCombatSpawnPlacement() { }
    record Reserved(Vector2f at,float radius){}
    /** Reinforcements arrive from the same lower edge as the native player deployment. */
    static Vector2f entry(CombatEngineAPI engine,float radius,java.util.List<Reserved> reserved){
        return edge(engine,radius,reserved,false);
    }
    static Vector2f reinforcement(CombatEngineAPI engine,float radius,java.util.List<Reserved> reserved){return edge(engine,radius,reserved,true);}
    private static Vector2f edge(CombatEngineAPI engine,float radius,java.util.List<Reserved> reserved,boolean top){
        float halfW=engine.getMapWidth()/2f-radius-100f;
        if(halfW<=0||engine.getMapHeight()<=0)return null;
        float spacing=2*radius+200f;
        Occupancy occupancy = new Occupancy(engine, reserved);
        for(int row=0;row<4;row++)for(int slot=0;slot<32;slot++){
            float x=(slot==0?0:((slot+1)/2)*(slot%2==1?1:-1))*spacing;
            if(Math.abs(x)>halfW)continue;
            // A friendly ship above the enemy retreat boundary may be removed by native escape logic.
            // Enter just inside the upper edge while retaining friendly owner 0.
            float y=top?engine.getMapHeight()/2f-radius-150f-row*spacing:-engine.getMapHeight()/2f-radius-200f-row*spacing;
            if(top&&y<radius+100f)continue;
            if(occupancy.free(x,y,radius,true))return new Vector2f(x,y);
        }
        return null;
    }
    static Vector2f find(CombatEngineAPI engine, Vector2f origin, float radius) {return find(engine,origin,radius,java.util.List.of());}
    static Vector2f find(CombatEngineAPI engine, Vector2f origin, float radius,java.util.List<Reserved> reserved) {
        float halfW=engine.getMapWidth()/2f-radius-100f;
        float halfH=engine.getMapHeight()/2f-radius-100f;
        if (halfW<=0 || halfH<=0) return null;
        Occupancy occupancy = new Occupancy(engine, reserved);
        for (int ring=1;ring<=12;ring++) for (int slot=0;slot<24;slot++) {
            double a=2*Math.PI*slot/24;
            float distance=(radius+200f)*ring;
            float x=origin.x+(float)Math.cos(a)*distance;
            float y=origin.y+(float)Math.sin(a)*distance;
            if (Math.abs(x)>halfW || Math.abs(y)>halfH) continue;
            if (occupancy.free(x,y,radius,false)) return new Vector2f(x,y);
        }
        return null;
    }

    /** Membership is stable during this read-only search; a later deployment gets a fresh list. */
    private static final class Occupancy {
        private final CombatEngineAPI engine;
        private final List<Reserved> reserved;
        private List<ShipAPI> ships;

        Occupancy(CombatEngineAPI engine, List<Reserved> reserved) {
            this.engine = engine;
            this.reserved = reserved;
        }

        boolean free(float x, float y, float radius, boolean skipMissingLocations) {
            // Lazy capture preserves the no-native-read path when no candidate fits the map.
            if (ships == null) ships = new ArrayList<>(engine.getShips());
            for (ShipAPI ship : ships) {
                if (ship == null || skipMissingLocations && ship.getLocation() == null
                        || !engine.isEntityInPlay(ship)) continue;
                float occupiedRadius = Math.max(0f, ship.getCollisionRadius());
                if (overlaps(x, y, radius, ship.getLocation(), occupiedRadius)) return false;
            }
            for (Reserved occupied : reserved) {
                if (overlaps(x, y, radius, occupied.at(), occupied.radius())) return false;
            }
            return true;
        }
    }

    private static boolean overlaps(float x, float y, float radius, Vector2f at, float occupiedRadius) {
        float gap = radius + occupiedRadius + 150f;
        float dx = x - at.x, dy = y - at.y;
        return dx * dx + dy * dy < gap * gap;
    }
}

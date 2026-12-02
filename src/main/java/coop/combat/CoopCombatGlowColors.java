package coop.combat;

import java.awt.Color;
import java.util.LinkedHashMap;

/** Battle-owned bounded reuse of immutable colors; native glow writes still happen every frame. */
final class CoopCombatGlowColors {
    static final int CAPACITY=256;
    private final LinkedHashMap<Integer,Color> colors=new LinkedHashMap<>();
    private long created,reused;
    Color color(int rgba){
        var cached=colors.get(rgba);if(cached!=null){reused++;return cached;}
        if(colors.size()>=CAPACITY)colors.remove(colors.keySet().iterator().next());
        var color=new Color(rgba,true);colors.put(rgba,color);created++;return color;
    }
    void clear(){colors.clear();}
    String statistics(){return "glowColorCreations="+created+" glowColorReuses="+reused+" glowColorCache="+colors.size();}
}

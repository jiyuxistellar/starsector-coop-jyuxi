package coop.combat;

import com.fs.starfarer.api.combat.ShipSystemAPI;
import java.util.*;

/** Audited RC8 state/stat scripts. A stock package name alone does not imply visual-only behavior. */
final class CoopCombatSystemPolicy {
    private static final Map<String,String> SCRIPTS=Map.ofEntries(
        Map.entry("maneuveringjets","data.shipsystems.scripts.ManeuveringJetsStats"),
        Map.entry("burndrive","data.shipsystems.scripts.BurnDriveStats"),
        Map.entry("microburn","data.shipsystems.scripts.MicroBurnStats"),
        Map.entry("microburn_omega","data.shipsystems.scripts.MicroBurnOmegaStats"),
        Map.entry("ammofeed","data.shipsystems.scripts.AmmoFeedStats"),
        Map.entry("dynamic_stabilizer","data.shipsystems.scripts.DynamicStabilizerStats"),
        Map.entry("fortressshield","data.shipsystems.scripts.FortressShieldStats"),
        Map.entry("highenergyfocus","data.shipsystems.scripts.HighEnergyFocusStats"),
        Map.entry("damper","com.fs.starfarer.api.impl.combat.DamperFieldStats"),
        Map.entry("damper_omega","com.fs.starfarer.api.impl.combat.DamperFieldOmegaStats"),
        Map.entry("cryoflux","com.fs.starfarer.api.impl.combat.CryofluxTransducerStats"),
        Map.entry("plasmajets","com.fs.starfarer.api.impl.combat.PlasmaJetsStats"),
        Map.entry("temporalshell","com.fs.starfarer.api.impl.combat.TemporalShellStats"),
        Map.entry("lidararray","com.fs.starfarer.api.impl.combat.LidarArrayStats"),
        Map.entry("targetingfeed","com.fs.starfarer.api.impl.combat.TargetingFeedStats")
    );
    static boolean nativeState(ShipSystemAPI system,boolean phase){
        if(system==null)return false;
        String type=system.getClass().getName();
        if(type.equals("com.fs.starfarer.combat.systems.int")||type.equals("com.fs.starfarer.combat.systems.I"))return false;
        String id=Objects.toString(system.getId(),"");var script=system.getScript();
        if(phase)return Set.of("","phasecloak","phasecloak2","phasecloak3").contains(id)
                &&(script==null||script.getClass().getName().equals("com.fs.starfarer.api.impl.combat.PhaseCloakStats"));
        String expected=SCRIPTS.get(id);
        return expected!=null&&(script==null||script.getClass().getName().equals(expected));
    }
    private CoopCombatSystemPolicy(){}
}

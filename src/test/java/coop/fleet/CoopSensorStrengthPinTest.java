package coop.fleet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopSensorStrengthPinTest {
    @Test
    void sensorStrengthMatchesSourceNowAndAfterNativeRosterRecomputeWithLocalBonuses() {
        StatBonus strength=new StatBonus(), detected=new StatBonus(), range=new StatBonus();
        strength.modifyPercent("native-hullmod",75);
        strength.modifyFlat("native-ability",90);
        strength.modifyMult("native-ability",.5f);
        float[] current={77};
        MutableFleetStatsAPI stats=(MutableFleetStatsAPI)Proxy.newProxyInstance(
                getClass().getClassLoader(),new Class[]{MutableFleetStatsAPI.class},(p,m,a)->switch(m.getName()) {
                    case "getSensorStrengthMod" -> strength;
                    case "getSensorRangeMod" -> range;
                    default -> ProxyDefaults.defaultValue(m.getReturnType());
                });
        CampaignFleetAPI mirror=(CampaignFleetAPI)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{CampaignFleetAPI.class},(p,m,a)->switch(m.getName()) {
                    case "getStats" -> stats;
                    case "getDetectedRangeMod" -> detected;
                    case "getSensorProfile" -> 300f;
                    case "getSensorStrength" -> current[0];
                    case "setSensorStrength" -> {current[0]=(Float)a[0];yield null;}
                    default -> ProxyDefaults.defaultValue(m.getReturnType());
                });
        var profile=new CoopSensorSync.Profile(300,0,0,1,420);
        assertTrue(CoopSensorSync.apply(mirror,profile));
        assertEquals(420,current[0]);
        assertEquals(420,strength.computeEffective(600),.001);
        assertFalse(CoopSensorSync.apply(mirror,profile),"unchanged totals do not churn stats");
        strength.modifyPercent("native-hullmod",110);
        strength.modifyMult("native-ability",.25f);
        current[0]=strength.computeEffective(800);
        CoopSensorSync.apply(mirror,profile);
        assertEquals(420,current[0]);
        assertEquals(420,strength.computeEffective(800),.001);
    }
}

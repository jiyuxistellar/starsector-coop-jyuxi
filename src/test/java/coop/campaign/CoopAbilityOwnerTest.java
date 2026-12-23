package coop.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.characters.AbilityPlugin;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ProxyDefaults;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopAbilityOwnerTest {
    @AfterEach void clear() { CoopGuestMirrorHandle.clear(); }

    @Test void secondGuestActivatesOnlyTheirOwnFleet() {
        List<String> activated = new ArrayList<>();
        register("A", activated);
        CampaignFleetAPI b = register("B", activated);
        for (String id : List.of("interdiction_pulse", "distress_call")) {
            assertEquals(CoopAbilityEffectApplier.Decision.ACTIVATE_ON_MIRROR, CoopAbilityEffectApplier.apply(id, "B"));
        }
        assertEquals(List.of("B:interdiction_pulse", "B:distress_call"), activated);
        CoopGuestMirrorHandle.clearIfSame("B", b);
        assertEquals(CoopAbilityEffectApplier.Decision.SKIP_NO_MIRROR, CoopAbilityEffectApplier.apply("distress_call", "B"));
        assertEquals(2, activated.size());
    }

    @Test void soleGuestStillWorksAndUnknownPlayerDoesNotInheritThem() {
        List<String> activated = new ArrayList<>();
        register("A", activated);
        CoopAbilityEffectApplier.apply("interdiction_pulse", "A");
        CoopAbilityEffectApplier.apply("distress_call", "unknown");
        assertEquals(List.of("A:interdiction_pulse"), activated);
    }

    private static CampaignFleetAPI register(String owner, List<String> activated) {
        LocationAPI location = proxy(LocationAPI.class, (p,m,a) -> ProxyDefaults.defaultValue(m.getReturnType()));
        CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (p,m,a) -> switch (m.getName()) {
            case "isAlive", "hasAbility" -> true;
            case "getContainingLocation" -> location;
            case "getAbility" -> proxy(AbilityPlugin.class, (plugin, action, params) -> switch (action.getName()) {
                case "isUsable" -> true;
                case "activate" -> { activated.add(owner + ":" + a[0]); yield null; }
                default -> ProxyDefaults.defaultValue(action.getReturnType());
            });
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        CoopGuestMirrorHandle.publish(owner, fleet);
        return fleet;
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}

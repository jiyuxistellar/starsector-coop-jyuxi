package coop.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;

import java.util.List;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class CoopGuestDistressCallTest {
    @Test void eachCallerIsLocatedIndependentlyEvenWhenTheOtherGuestsAreVisible() {
        var meeting = proxy(StarSystemAPI.class, (method, args) -> null);
        var other = proxy(StarSystemAPI.class, (method, args) -> null);
        var responder = fleet(meeting, VisibilityLevel.COMPOSITION_DETAILS);
        var visible = fleet(meeting, VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS);
        var faint = fleet(meeting, VisibilityLevel.SENSOR_CONTACT);
        var distant = fleet(other, VisibilityLevel.COMPOSITION_DETAILS);
        var replacement = fleet(meeting, VisibilityLevel.COMPOSITION_DETAILS);
        try {
            List<String> guests = List.of("A", "B", "C");
            for (int i = 0; i < guests.size(); i++) {
                String caller = guests.get(i);
                String bystander = guests.get((i + 1) % guests.size());
                String away = guests.get((i + 2) % guests.size());
                CoopGuestMirrorHandle.clear();
                CoopGuestMirrorHandle.publish(bystander, visible);
                CoopGuestMirrorHandle.publish(away, distant);
                CoopGuestMirrorHandle.publish(caller, faint);
                assertNull(CoopGuestDistressCall.visibleCaller(responder, meeting, caller));
                assertNull(CoopGuestDistressCall.visibleCaller(responder, meeting, away));
                assertNull(CoopGuestDistressCall.visibleCaller(responder, meeting, "H"));
                CoopGuestMirrorHandle.publish(caller, replacement);
                assertSame(replacement, CoopGuestDistressCall.visibleCaller(responder, meeting, caller));
                CoopGuestMirrorHandle.clearIfSame(caller, replacement);
                assertNull(CoopGuestDistressCall.visibleCaller(responder, meeting, caller));
            }
        } finally {
            CoopGuestMirrorHandle.clear();
        }
    }

    private static CampaignFleetAPI fleet(StarSystemAPI system, VisibilityLevel visibility) {
        return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "isAlive" -> true;
            case "getContainingLocation" -> system;
            case "getVisibilityLevelTo" -> visibility;
            default -> null;
        });
    }
}

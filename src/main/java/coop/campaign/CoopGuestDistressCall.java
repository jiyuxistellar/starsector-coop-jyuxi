package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.abilities.DistressCallAbility;
import com.fs.starfarer.api.impl.campaign.abilities.DistressCallResponseAssignmentAI;
import com.fs.starfarer.api.impl.campaign.abilities.DistressCallResponsePirateAssignmentAI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;

import java.util.ArrayList;

/** Retains the native distress roll, routes and cooldown for each caller. */
final class CoopGuestDistressCall extends DistressCallAbility {
    private static final String CALLER = "$coop.guestDistress.";
    private final String owner;

    private CoopGuestDistressCall(String owner, CampaignFleetAPI mirror) {
        this.owner = owner;
        init(Abilities.DISTRESS_CALL, mirror);
    }

    static CoopAbilityEffectApplier.ActivationResult activate(SectorAPI sector, CampaignFleetAPI mirror, String owner) {
        if (sector == null || owner == null || owner.isBlank() || mirror.getContainingLocation() == null) {
            return CoopAbilityEffectApplier.ActivationResult.NOT_USABLE;
        }
        var saved = sector.getPersistentData();
        String key = CALLER + owner;
        CoopGuestDistressCall call;
        if (saved.get(key) instanceof CoopGuestDistressCall previous) {
            call = previous;
            call.entity = mirror;
        } else {
            call = new CoopGuestDistressCall(owner, mirror);
            sector.addScript(call);
            saved.put(key, call);
        }
        if (!call.isUsable()) return CoopAbilityEffectApplier.ActivationResult.NOT_USABLE;
        call.activate();
        return CoopAbilityEffectApplier.ActivationResult.ACTIVATED;
    }

    @Override
    protected void activateImpl() {
        super.activateImpl();
        performed = false;
    }

    @Override
    public void advance(float amount) {
        entity = CoopGuestMirrorHandle.current(owner);
        if (entity != null) {
            super.advance(amount);
            return;
        }
        float days = Global.getSector().getClock().convertToDays(amount);
        uses.advance(days);
        if (turnedOn) {
            activeDaysLeft = Math.max(0f, activeDaysLeft - days);
            if (activeDaysLeft == 0f) {
                turnedOn = false;
                level = 0f;
                cooldownLeft = getCooldownDays();
            }
        } else {
            cooldownLeft = Math.max(0f, cooldownLeft - days);
        }
    }

    @Override
    public CampaignFleetAPI spawnFleet(RouteData route) {
        CampaignFleetAPI fleet = super.spawnFleet(route);
        if (fleet == null) return null;
        var data = (DistressResponseData) route.getCustom();
        for (var script : new ArrayList<>(fleet.getScripts())) {
            if (script instanceof DistressCallResponseAssignmentAI || script instanceof DistressCallResponsePirateAssignmentAI) {
                fleet.removeScript(script);
            }
        }
        var entry = data.outer.getLocation();
        fleet.setLocation(entry.x, entry.y + fleet.getRadius() + 100f);
        if (data.outcome == DistressCallOutcome.HELP) CoopDistressAid.bind(fleet, owner);
        fleet.addScript(new Response(fleet, data.inner.getStarSystem(), owner, data.outcome == DistressCallOutcome.HELP));
        return fleet;
    }

    static CampaignFleetAPI visibleCaller(CampaignFleetAPI responder, StarSystemAPI system, String owner) {
        var caller = CoopGuestMirrorHandle.current(owner);
        if (caller == null || system == null || caller.getContainingLocation() != system
                || responder.getContainingLocation() != system) return null;
        var visibility = caller.getVisibilityLevelTo(responder);
        return visibility == null || visibility == VisibilityLevel.NONE || visibility == VisibilityLevel.SENSOR_CONTACT ? null : caller;
    }

    private static final class Response extends BaseAssignmentAI {
        private final StarSystemAPI system;
        private final String owner;
        private final boolean help;
        private boolean contacted;
        private boolean departing;

        private Response(CampaignFleetAPI fleet, StarSystemAPI system, String owner, boolean help) {
            this.fleet = fleet;
            this.system = system;
            this.owner = owner;
            this.help = help;
        }

        @Override
        protected void giveInitialAssignments() {
            // The native spawner has already assigned the jump point and the waiting orbit.
        }

        @Override
        protected void pickNext() {
            departing = true;
            if (help) {
                CoopDistressAid.clear(fleet);
                Misc.makeUnimportant(fleet, "distressResponse");
            }
            Misc.giveStandardReturnToSourceAssignments(fleet);
        }

        @Override
        public void advance(float amount) {
            super.advance(amount);
            if (departing) return;
            var caller = visibleCaller(fleet, system, owner);
            var assignment = fleet.getCurrentAssignment();
            if (contacted) {
                if (caller != null && assignment != null && assignment.getCustom() == this && assignment.getTarget() != caller) {
                    float remaining = assignment.getMaxDurationInDays() - assignment.getElapsedDays();
                    fleet.removeFirstAssignment();
                    if (remaining > 0f) intercept(caller, remaining);
                }
                return;
            }
            if (caller == null) return;
            contacted = true;
            intercept(caller, 3f);
        }

        private void intercept(CampaignFleetAPI caller, float days) {
            fleet.addAssignmentAtStart(FleetAssignment.INTERCEPT, caller, days, "approaching your fleet", null);
            var assignment = fleet.getCurrentAssignment();
            if (assignment != null && assignment.getTarget() == caller) assignment.setCustom(this);
        }
    }
}

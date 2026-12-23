package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import coop.fleet.CoopGuestMirrorHandle;
import org.lwjgl.util.vector.Vector2f;

import java.util.Random;

/** The native non-hostile courier intercepts the captain who made the promise. */
final class KantaFavorCourier extends DelayedFleetEncounter {
    static final String OWNER = "$coopKantaFavorCourierOwner";
    private static final float MAX_PURSUIT_DAYS = 90f;
    private final String owner;
    private final long scheduledAt;
    private CampaignFleetAPI courier;
    private boolean withdrawn;

    KantaFavorCourier(SectorAPI sector, String owner, Random random) {
        super(random, "kantaFavorCourier");
        this.owner = owner;
        scheduledAt = sector.getClock().getTimestamp();
        setDelayNone();
        setLocationInnerSector(false, null);
        setEncounterFromSomewhereInSystem();
        setDoNotAbortWhenPlayerFleetTooStrong();
    }

    void schedule() {
        beginCreate();
        checker = new GuestPosition();
        getCurrTrigger().setCondition(checker);
        for (var link : connections) {
            if (link.to == Stage.ENDED && !(link.checker instanceof GlobalBooleanChecker))
                link.checker = new CourierFinished(this);
        }
        triggerCreateFleet(FleetSize.VERY_SMALL, FleetQuality.HIGHER, Factions.PIRATES, FleetTypes.PATROL_SMALL, new Vector2f());
        triggerFleetSetName("Courier");
        triggerMakeNonHostile();
        triggerFleetMakeFaster(true, 0, true);
        triggerCustomAction(new PlaceCourier(this));
        triggerOrderFleetEBurn(1f);
        triggerSetGlobalMemoryValue(globalEndFlag, true);
        endTrigger();
        accept(null, null);
    }

    CampaignFleetAPI fleet() {
        return !withdrawn && courier != null && courier.isAlive() && !courier.isDespawning() ? courier : null;
    }

    void withdraw() {
        var target = fleet();
        if (target != null) {
            target.removeScriptsOfClass(CoopMissionPursuit.class);
            Misc.giveStandardReturnToSourceAssignments(target, true);
        }
        withdrawn = true;
    }

    @Override public void reportFleetTransitingGate(CampaignFleetAPI fleet, SectorEntityToken from, SectorEntityToken to) {
        // The host's native callback cannot resolve the guest's courier.
    }

    private boolean escaped(SectorAPI sector, CampaignFleetAPI actor) {
        if (actor == null || actor.getLocationInHyperspace() == null) return false;
        return CoopGuestGateTransit.confirmed(sector, owner, scheduledAt).stream().anyMatch(trip ->
                trip.campaignTimestamp() <= sector.getClock().getTimestamp()
                        && Misc.getDistanceLY(trip.from(), trip.to()) > 2f
                        && Misc.getDistanceLY(trip.from().getLocationInHyperspace(), actor.getLocationInHyperspace()) > 2f);
    }

    private final class GuestPosition extends CanSpawnFleetConditionChecker {
        GuestPosition() { daysBeforeInSystem = (1f + genRandom.nextFloat()) * 3f; }

        @Override public void advance(float amount) {
            var actor = CoopGuestMirrorHandle.current(owner);
            var system = actor == null ? null : actor.getStarSystem();
            if (system == null || conditionsMet) return;
            if (system != lastSystemPlayerWasIn) daysInSystem = 0f;
            lastSystemPlayerWasIn = system;
            daysInSystem += Global.getSector().getClock().convertToDays(amount);
        }

        @Override public void doCheck() {
            var sector = Global.getSector();
            var actor = CoopGuestMirrorHandle.current(owner);
            if (conditionsMet || withdrawn || !NativeKantaFavor.available(actor) || actor.getStarSystem() == null
                    || actor.getStarSystem() != lastSystemPlayerWasIn || daysInSystem <= daysBeforeInSystem || isInTimeout()
                    || !NativeKantaRetaliation.inInnerSector(sector, lastSystemPlayerWasIn, actor)
                    || escaped(sector, actor)) return;
            conditionsMet = true;
        }
    }

    private static final class CourierFinished implements ConditionChecker {
        private final KantaFavorCourier encounter;

        CourierFinished(KantaFavorCourier encounter) { this.encounter = encounter; }

        @Override public boolean conditionsMet() {
            return encounter.withdrawn || encounter.escaped(Global.getSector(), CoopGuestMirrorHandle.current(encounter.owner));
        }
    }

    private static final class PlaceCourier implements MissionTrigger.TriggerAction {
        private final KantaFavorCourier encounter;

        PlaceCourier(KantaFavorCourier encounter) { this.encounter = encounter; }

        @Override public void doAction(MissionTrigger.TriggerActionContext context) {
            var sector = Global.getSector();
            var actor = CoopGuestMirrorHandle.current(encounter.owner);
            if (!NativeKantaFavor.available(actor) || context.fleet == null || encounter.withdrawn) return;
            var fleet = context.fleet;
            var location = actor.getContainingLocation();
            var sources = new WeightedRandomPicker<MarketAPI>(encounter.genRandom);
            for (var market : sector.getEconomy().getMarkets(location)) {
                if (market.getPrimaryEntity() == null || market.getPrimaryEntity().getLocation() == null) continue;
                if (market.getFaction() == fleet.getFaction()) sources.add(market, market.getSize() * 10000f);
                else if (!market.getFaction().isHostileTo(fleet.getFaction())) sources.add(market, market.getSize());
            }
            var source = sources.pick();
            var position = source == null ? Misc.getPointAtRadius(actor.getLocation(), 3000f)
                    : pickLocationWithinArc(encounter.genRandom, actor,
                            Misc.getAngleInDegrees(actor.getLocation(), source.getPrimaryEntity().getLocation()), 30f, 3000f, 3000f, 3000f);
            fleet.getMemoryWithoutUpdate().set(OWNER, encounter.owner);
            location.addEntity(fleet);
            fleet.setLocation(position.x, position.y);
            CoopMissionPursuit.bind(fleet, encounter.owner, MAX_PURSUIT_DAYS);
            encounter.courier = fleet;
            setTimeout();
        }
    }

}

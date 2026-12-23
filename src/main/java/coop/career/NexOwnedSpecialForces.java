package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEventListener;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.util.Misc;
import coop.save.CoopGuestFleetImage;
import exerelin.campaign.fleets.NexRouteManager;
import exerelin.campaign.intel.specialforces.PlayerSpecialForcesIntel;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI.SpecialForcesTask;
import exerelin.campaign.intel.specialforces.SpecialForcesRouteAI.TaskType;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsFleet;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static exerelin.campaign.intel.fleets.NexAssembleStage.getAdjustedStrength;

/** D's actual personal task group with a specific guest's manifest and financial authority. */
public final class NexOwnedSpecialForces extends PlayerSpecialForcesIntel {
    private final String owner;
    private final String group;
    private final Map<String, String> originalShips = new LinkedHashMap<>();
    private final Map<String, Integer> bills = new LinkedHashMap<>();
    private final java.util.Set<String> payments = new HashSet<>();
    private long billNumber;
    private long commandRevision;
    private MarketAPI support;
    private boolean followingOwner;
    private boolean automaticRebuildPaused;

    NexOwnedSpecialForces(MarketAPI home, String owner, String group) {
        super(home, Global.getSector().getPlayerFaction());
        this.owner = owner;
        this.group = group;
    }

    String owner() { return owner; }
    String group() { return group; }
    long commandRevision() { return commandRevision; }
    MarketAPI home() { return origin; }
    MarketAPI support() { return support == null ? origin : support; }
    void support(MarketAPI market) {
        support = market;
        automaticRebuildPaused = false;
        commandRevision++;
    }
    boolean independent() { return independentMode; }
    void toggleIndependent() {
        independentMode = !independentMode;
        automaticRebuildPaused = false;
        commandRevision++;
    }
    boolean wantsAutomaticRepair() {
        return independentMode && !automaticRebuildPaused && !deadMembers.isEmpty()
                && (!isAlive || flagship == null || deadMembers.contains(flagship) || getDamage() > DAMAGE_TO_REBUILD * 100f);
    }
    void pauseAutomaticRepair() { automaticRebuildPaused = true; }
    CampaignFleetAPI inventory() { return tempFleet != null ? tempFleet : fleet; }
    Map<String, Integer> bills() { return bills; }

    void retryBill(String id, int fee) {
        bills.remove(id);
        bills.put("psf.upkeep." + group + '.' + (++billNumber), fee);
    }

    CampaignFleetAPI liveFleet() { return isAlive && route != null ? route.getActiveFleet() : null; }

    boolean launch(CoopGuestFleetImage.FleetAsset asset) {
        if (route != null || asset.ship() == null) return false;
        createTempFleet();
        if (!addAsset(asset)) return false;
        var commander = asset.officer() == null ? faction.createRandomPerson() : asset.officer().getPerson();
        tempFleet.setCommander(commander);
        setFlagship(asset.ship());
        tempFleet.getFleetData().setFlagship(asset.ship());
        startingFP = tempFleet.getFleetPoints();
        init(commander);
        return route != null && route.getSpawner() == this;
    }

    boolean addAsset(CoopGuestFleetImage.FleetAsset asset) {
        var inventory = inventory();
        if (inventory == null) return false;
        var data = inventory.getFleetData();
        var ship = asset.ship();
        var officer = asset.officer();
        if (ship != null && originalShips.containsValue(ship.getId())
                || officer != null && NexPersonalFleetCustody.memberOfficer(inventory, officer.getPerson().getId()) != null) return false;
        if (officer != null) data.addOfficer(officer);
        if (ship != null) {
            String original = ship.getId(), authorityId = "psf_" + CareerBoard.hash(owner + '|' + group + '|' + original);
            ship.setId(authorityId);
            originalShips.put(authorityId, original);
            data.addFleetMember(ship);
            if (officer != null && ship.getCaptain() == officer.getPerson()) ship.setCaptain(officer.getPerson());
            notifyShipsAdded(List.of(ship));
            if (flagship == null) setFlagship(ship);
        }
        inventory.forceSync();
        return true;
    }

    List<FleetMemberAPI> heldShips() {
        return membersBackup.stream().filter(ship -> originalShips.containsKey(ship.getId())).toList();
    }

    String originalId(FleetMemberAPI ship) { return originalShips.get(ship.getId()); }
    boolean lost(FleetMemberAPI member) { return deadMembers.contains(member); }
    boolean payRecorded(String id) { return payments.contains(id); }

    boolean revive(String invoice, FleetMemberAPI member) {
        if (payments.contains(invoice)) return true;
        if (member == null || !deadMembers.contains(member) || !originalShips.containsKey(member.getId())) return false;
        if (fleet == null) return false;
        if (!isAlive && !waitingForSpawn && (route == null || route.getActiveFleet() == null || route.getCurrent() == null || route.isExpired())) {
            var fresh = createTempFleet();
            for (var officer : fleet.getFleetData().getOfficersCopy()) fresh.getFleetData().addOfficer(officer);
            for (var current : fleet.getFleetData().getMembersListCopy()) {
                if (!deadMembers.contains(current) && originalShips.containsKey(current.getId())) fresh.getFleetData().addFleetMember(current);
            }
            createReplacementRoute(support());
        }
        var destination = inventory();
        if (destination == null) return false;
        deadMembers.remove(member);
        if (!destination.getFleetData().getMembersListCopy().contains(member)) destination.getFleetData().addFleetMember(member);
        member.getStatus().repairFully();
        member.getRepairTracker().setCR(member.getRepairTracker().getMaxCR());
        if (flagship == null || deadMembers.contains(flagship)) setFlagship(member);
        destination.getFleetData().setFlagship(flagship);
        if (route != null) route.getExtra().fp = (float)destination.getFleetPoints();
        destination.forceSync();
        payments.add(invoice);
        return true;
    }

    private void createReplacementRoute(MarketAPI port) {
        if (route != null) RouteManager.getInstance().removeRoute(route);
        var extra = new RouteManager.OptionalFleetData(port);
        extra.factionId = faction.getId(); extra.fleetType = FLEET_TYPE;
        extra.fp = startingFP; extra.strength = getAdjustedStrength(startingFP, port);
        route = RouteManager.getInstance().addRoute(SOURCE_ID, port, spawnSeed, extra, this);
        if (route instanceof NexRouteManager.NexRouteData data) data.getDataStore().put(NexRouteManager.DATA_KEY_NO_PROCESS_DAMAGE, true);
        var destination = port.getPrimaryEntity();
        // The route's expiry check and the route AI both require a starting position.
        route.addSegment(new RouteManager.RouteSegment(1f, destination));
        if (!go(TaskType.WAIT_ORBIT, destination)) throw new IllegalStateException("Could not initialize the replacement task-force route");
        waitingForSpawn = true;
        addListenerIfNeeded();
    }

    FleetMemberAPI owned(String id) {
        return heldShips().stream().filter(ship -> id.equals(originalShips.get(ship.getId()))).findFirst().orElse(null);
    }

    boolean selectFlagship(FleetMemberAPI ship) {
        if (ship == null || lost(ship) || !heldShips().contains(ship) || !inventory().getFleetData().getMembersListCopy().contains(ship)) return false;
        setFlagship(ship);
        inventory().getFleetData().setFlagship(ship);
        return true;
    }

    boolean selectCommander(OfficerDataAPI officer) {
        if (officer == null || inventory() == null || !inventory().getFleetData().getOfficersCopy().contains(officer)) return false;
        setCommander(officer.getPerson());
        inventory().setCommander(officer.getPerson());
        return true;
    }

    boolean go(TaskType type, SectorEntityToken target) {
        if (target == null || target.getContainingLocation() == null) return false;
        var task = new SpecialForcesTask(type, 100f);
        task.playerIssued = true;
        task.time = type == TaskType.PATROL ? 45f : 100_000f;
        task.system = target.getStarSystem();
        if (type == TaskType.PATROL && task.system == null) return false;
        if (target.getMarket() != null) task.setMarket(target.getMarket());
        else task.setEntity(target);
        if (!assign(task)) return false;
        followingOwner = type == TaskType.FOLLOW_PLAYER;
        return true;
    }

    boolean assign(SpecialForcesTask task) {
        if (task == null || route == null || route.isExpired() || routeAI == null || isEnding() || isEnded()) return false;
        routeAI.assignTask(task);
        if (routeAI.getCurrentTask() != task) return false;
        followingOwner = false;
        commandRevision++;
        return true;
    }

    void refreshOwnerFollow(CampaignFleetAPI currentOwner) {
        if (!followingOwner || currentOwner == null || !currentOwner.isAlive() || liveFleet() == null || liveFleet().getBattle() != null) return;
        var current = routeAI.getCurrentTask();
        if (current == null || current.type != TaskType.FOLLOW_PLAYER || current.getEntity() != currentOwner)
            go(TaskType.FOLLOW_PLAYER, currentOwner);
    }

    boolean recoverRoute(CampaignFleetAPI currentOwner) {
        var current = routeAI == null ? null : routeAI.getCurrentTask();
        var fleet = liveFleet();
        if (fleet == null || fleet.getBattle() != null || currentOwner == null || route.isExpired() || isEnding() || isEnded()) return false;
        var destination = followingOwner ? currentOwner : current == null ? null : current.getEntity();
        if (destination == null && current != null && current.getSystem() != null) destination = current.getSystem().getCenter();
        if (destination == null) destination = currentOwner;
        if (destination.getContainingLocation() == null || fleet.getContainingLocation() == null) return false;
        if (fleet.getContainingLocation() != destination.getContainingLocation()) {
            fleet.getContainingLocation().removeEntity(fleet);
            destination.getContainingLocation().addEntity(fleet);
        }
        fleet.setLocation(destination.getLocation().x, destination.getLocation().y);
        if (followingOwner) return go(TaskType.FOLLOW_PLAYER, currentOwner);
        if (current == null) return go(TaskType.WAIT_ORBIT, destination);
        routeAI.assignTask(current, true);
        if (routeAI.getCurrentTask() != current) return false;
        commandRevision++;
        return true;
    }

    String manifest(FleetMemberAPI ship, OfficerDataAPI officer) {
        if (ship == null) return CoopGuestFleetImage.portableFleetAsset(CoopGuestFleetImage.captureFleetAsset(null, officer));
        String old = ship.getId();
        String original = originalShips.get(old);
        if (original == null) throw new IllegalArgumentException("ship belongs to another task group");
        if (lost(ship)) ship.getRepairTracker().performRepairsFraction(.001f);
        String captured = CoopGuestFleetImage.captureFleetAsset(ship, officer);
        var detail = new LinkedHashMap<>(coop.net.CoopJson.parseObject(captured));
        detail.put("ship", coop.campaign.CoopShipDetail.decode((String)detail.get("ship")).withMemberId(original).encode());
        return CoopGuestFleetImage.portableFleetAsset(coop.compat.CoopNexCommandLedger.json(detail));
    }

    void removeAsset(FleetMemberAPI ship, OfficerDataAPI officer) {
        var inventory = inventory();
        var data = inventory.getFleetData();
        if (ship != null) {
            deadMembers.remove(ship);
            notifyShipsRemoved(List.of(ship));
            if (data.getMembersListCopy().contains(ship)) data.removeFleetMember(ship);
            originalShips.remove(ship.getId());
            if (flagship == ship) {
                var replacement = data.getMembersListCopy().stream().findFirst().orElse(null);
                setFlagship(replacement);
                if (replacement != null) data.setFlagship(replacement);
            }
        }
        if (officer != null) {
            for (var vessel : data.getMembersListCopy()) if (vessel.getCaptain() == officer.getPerson()) vessel.setCaptain(null);
            data.removeOfficer(officer.getPerson());
            if (commander == officer.getPerson()) {
                var replacement = data.getOfficersCopy().stream().findFirst();
                var person = replacement.map(OfficerDataAPI::getPerson).orElseGet(faction::createRandomPerson);
                setCommander(person);
                inventory.setCommander(person);
            }
        }
        if (route != null) route.getExtra().fp = (float) inventory.getFleetPoints();
        inventory.forceSync();
    }

    void closeEmpty() {
        if (!heldShips().isEmpty()) return;
        var current = liveFleet();
        if (current != null && current.isAlive()) current.despawn(CampaignEventListener.FleetDespawnReason.REACHED_DESTINATION, support().getPrimaryEntity());
        if (route != null) RouteManager.getInstance().removeRoute(route);
        if (!isEnding() && !isEnded()) endAfterDelay();
    }

    @Override public CampaignFleetAPI spawnFleet(RouteManager.RouteData current) {
        var spawned = super.spawnFleet(current);
        if (spawned != null) spawned.getMemoryWithoutUpdate().set(NexPersonalFleetCustody.OWNER_TAG, owner);
        return spawned;
    }

    @Override public boolean isHidden() { return true; }
    @Override protected boolean checkRebuild(float damage) { return false; }
    @Override protected void rebuildFleet() { }
    @Override protected void recreate(boolean all) { }
    @Override public void disband(MarketAPI ignored) { }
    @Override public void buttonPressConfirmed(Object buttonId, com.fs.starfarer.api.ui.IntelUIAPI ui) { }
    @Override protected void notifyEnding() { Global.getSector().getListenerManager().removeListener(this); }

    @Override public void reportFleetDespawned(CampaignEventListener.FleetDespawnReason reason, Object param) {
        isAlive = false;
        if (reason != CampaignEventListener.FleetDespawnReason.REACHED_DESTINATION) deadMembers.addAll(membersBackup);
        Global.getSector().getListenerManager().removeListener(this);
    }

    @Override public void reportEconomyTick(int iterIndex) {
        float divisor = Global.getSettings().getFloat("economyIterPerMonth");
        if (divisor <= 0f || isEnded() || isEnding() || commander == null) return;
        float expense = Global.getSettings().getFloat("officerSalaryBase") * 5 * OFFICER_SALARY_MULT / divisor;
        if (isAlive && fleet != null) {
            float salaries = 0f;
            for (var officer : fleet.getFleetData().getOfficersCopy()) salaries += Misc.getOfficerSalary(officer.getPerson());
            float crew = fleet.getFleetData().getMinCrew() * Global.getSettings().getInt("crewSalary") * CREW_SALARY_MULT;
            float supplies = NexUtilsFleet.getTrueMonthlyMaintenanceCost(fleet)
                    * Global.getSettings().getCommoditySpec(Commodities.SUPPLIES).getBasePrice() * SUPPLY_COST_MULT;
            float fuel = fuelUsedLastInterval * Global.getSettings().getCommoditySpec(Commodities.FUEL).getBasePrice() * FUEL_COST_MULT;
            expense += (salaries * OFFICER_SALARY_MULT + crew + supplies + fuel) * NexConfig.specialForcesMaintMult / divisor;
        }
        fuelUsedLastInterval = 0f;
        if (Float.isFinite(expense) && expense > 0f) bills.put("psf.upkeep." + group + '.' + (++billNumber), Math.round(expense));
    }
}

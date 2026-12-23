package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;

/** The Black Site vessel exists already. The native encounter's second introductory node records its scan. */
public final class CoopZigguratEncounter {
    static final String SCAN = "ZIGGURAT_SCAN";
    private static final String REF = "$gaPZ_ref";
    private static final String BOSS = "$ziggurat";
    private static final String IMPORTANT = "$gaPZ_ziggurat";
    private static final VarHandle CONNECTIONS = stageConnections();

    private CoopZigguratEncounter() {}

    /** Called on the host only after the stock wreck, original flagship loss and encounter owner agree. */
    static void restoreConfirmedScan(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !memory.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY)
                || memory.getBoolean("$gaATG_missionGiven")) return;
        Object ref = memory.get(REF);
        if (ref instanceof GAProjectZiggurat mission) {
            Object stage = mission.getCurrentStage();
            // RC8 clears the scan on RETURN_TO_ACADEMY until Baird debriefs the player.
            if (stage == Stage.GO_TO_NASCENT_WELL || stage == Stage.INVESTIGATE_SITE) {
                if (stage == Stage.GO_TO_NASCENT_WELL) mission.setCurrentStage(Stage.INVESTIGATE_SITE, null, null);
                memory.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
                mission.checkStageChangesAndTriggers(null, null);
                return;
            }
            if (stage != Stage.COMPLETED) return;
        } else if (ref != null || (memory.getBoolean("$gaPZ_missionGiven") || memory.getBoolean("$gaPZ_inProgress"))
                && !memory.getBoolean("$gaPZ_missionCompleted")) {
            return;
        }
        if (!memory.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT))
            memory.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
    }

    static CampaignFleetAPI exactTarget(SectorAPI sector, GAProjectZiggurat mission) {
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(REF) != mission || mission.isEnding() || mission.isEnded()
                || global.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY)) return null;
        var data = mission.getData(Stage.INVESTIGATE_SITE);
        if (data == null || data.important == null) return null;
        CampaignFleetAPI stock = null;
        for (var marker : data.important) {
            if (IMPORTANT.equals(marker.flag) && marker.entity instanceof CampaignFleetAPI fleet
                    && fleet.isAlive() && !fleet.isEmpty() && fleet.getId() != null && isNativeBoss(fleet)
                    && CoopZigguratVictory.stockConfiguration(fleet)
                    && CoopZigguratVictory.soleStockFlagship(fleet, fleet.getFlagship())) {
                if (stock != null && stock != fleet) return null;
                stock = fleet;
            }
        }
        return stock;
    }

    public static boolean isNativeBoss(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        return memory != null && memory.getBoolean(BOSS)
                && memory.get(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN) instanceof TTBlackSite.ZigFIDConfig;
    }

    /** Install the stock Black Site fleet context on the exact host-tagged NPC mirror. */
    public static void retainNativeMirrorContext(CampaignFleetAPI fleet) {
        if (isNativeBoss(fleet)) return;
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null) return;
        if (!(memory.get(CoopMirrorTags.NPC_MIRROR_TAG) instanceof String target) || target.isBlank()) return;
        memory.set(BOSS, true);
        memory.set(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new MirrorEncounter(target));
        memory.set(MemFlags.MEMORY_KEY_NO_SHIP_RECOVERY, true);
        memory.set(MemFlags.MEMORY_KEY_NO_REP_IMPACT, true);
        memory.set(MemFlags.MEMORY_KEY_MAKE_HOSTILE, true);
        memory.set(MemFlags.MEMORY_KEY_MAKE_ALWAYS_PURSUE, true);
    }

    private static final class MirrorEncounter extends TTBlackSite.ZigFIDConfig {
        private final String target;

        MirrorEncounter(String target) { this.target = target; }

        @Override public FleetInteractionDialogPluginImpl.FIDConfig createConfig() {
            var config = super.createConfig();
            var stock = config.delegate;
            config.delegate = new FleetInteractionDialogPluginImpl.BaseFIDDelegate() {
                @Override public void battleContextCreated(InteractionDialogAPI dialog, BattleCreationContext context) {
                    stock.battleContextCreated(dialog, context);
                }

                @Override public void postPlayerSalvageGeneration(InteractionDialogAPI dialog,
                                                                   FleetEncounterContext context, CargoAPI salvage) {
                    stock.postPlayerSalvageGeneration(dialog, context, salvage);
                }

                @Override public void notifyLeave(InteractionDialogAPI dialog) {
                    stock.notifyLeave(dialog);
                    var wreck = dialog.getInteractionTarget();
                    if (CoopZigguratVictory.isExactNativeWreck(wreck)) CoopZigguratRecovery.pin(wreck, target);
                }
            };
            return config;
        }
    }

    static boolean canScan(SectorAPI sector, GAProjectZiggurat mission, CampaignFleetAPI actor) {
        if (sector.getMemoryWithoutUpdate().getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT)) return false;
        if (!scanning(mission) || actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null) return false;
        var target = exactTarget(sector, mission);
        return target != null && target.getBattle() == null && NativeCareerMissions.near(actor, target);
    }

    private static boolean scanning(GAProjectZiggurat mission) {
        Object stage = mission.getCurrentStage();
        return stage == Stage.GO_TO_NASCENT_WELL || stage == Stage.INVESTIGATE_SITE;
    }

    /** Route the stock location transition through the current investigator's fleet in co-op. */
    @SuppressWarnings("unchecked")
    static void bindArrival(SectorAPI sector, GAProjectZiggurat mission, String id, String host) {
        if (CONNECTIONS == null || sector.getMemoryWithoutUpdate().get(REF) != mission) return;
        String owner = CareerBoard.table(sector.getPersistentData(), "owners").get(id);
        if (owner == null || owner.equals(host)) return;
        var target = exactTarget(sector, mission);
        if (target == null || target.getContainingLocation() == null) return;
        for (var connection : (List<BaseHubMission.StageConnection>) CONNECTIONS.get(mission)) {
            if (connection.from == null && connection.to == Stage.INVESTIGATE_SITE
                    && connection.checker instanceof BaseHubMission.EnteredLocationChecker stock
                    && stock.location == target.getContainingLocation()) {
                connection.checker = new InvestigatorArrival(mission, id, host, stock.location);
            }
        }
    }

    private record InvestigatorArrival(GAProjectZiggurat mission, String id, String host,
                                      LocationAPI location) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() {
            var sector = Global.getSector();
            String owner = CareerBoard.table(sector.getPersistentData(), "owners").get(id);
            if (owner == null || host.equals(owner)) return sector.getCurrentLocation() == location;
            if (mission.getCurrentStage() != Stage.GO_TO_NASCENT_WELL) return false;
            var fleet = CoopGuestMirrorHandle.current(owner);
            return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getContainingLocation() == location;
        }
    }

    private static VarHandle stageConnections() {
        try {
            return MethodHandles.privateLookupIn(BaseHubMission.class, MethodHandles.lookup())
                    .findVarHandle(BaseHubMission.class, "connections", List.class);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    /** Host admission for an authenticated guest's ordinary native ENGAGE request against this exact fleet. */
    public static boolean admitGuestEngage(SectorAPI sector, String targetId, String actor, String request) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null
                || !(sector.getMemoryWithoutUpdate().get(REF) instanceof GAProjectZiggurat mission)) return true;
        var target = exactTarget(sector, mission);
        if (target == null || !targetId.equals(target.getId())) return true;
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!NativeCareerMissions.near(fleet, target)) return false;
        var global = sector.getMemoryWithoutUpdate();
        Object stage = mission.getCurrentStage();
        if (!scanning(mission)) return true;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id != null) {
            String owner = CareerBoard.table(sector.getPersistentData(), "owners").get(id);
            if (owner != null && !owner.equals(actor)) return false;
        }
        if (global.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT)) {
            return resumeScan(sector, mission, actor);
        }
        return scan(sector, mission, fleet, actor, request, String.valueOf(stage));
    }

    static boolean scan(SectorAPI sector, GAProjectZiggurat mission, CampaignFleetAPI actorFleet,
                        String actor, String request, String version) {
        if (!canScan(sector, mission, actorFleet)) return false;
        var target = exactTarget(sector, mission);
        if (target == null) return false;
        var records = CareerBoard.table(sector.getPersistentData(), "zigguratScans");
        String targetId = target.getId();
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        String proof = CoopNexCommandLedger.json(List.of(actor, id == null ? targetId : id,
                version, request, targetId, target.getFlagship().getId()));
        // Record the request before executing a shared native stage transition. A replay can finish
        // the same request after an interrupted update, with the same already-existing vessel.
        String previous = records.putIfAbsent(targetId, proof);
        if (previous != null && !matchesScan(previous, actor, id, target)) return false;
        return finishScan(sector, mission);
    }

    static boolean resumeScan(SectorAPI sector, GAProjectZiggurat mission, String actor) {
        if (!scanning(mission)) return false;
        var target = exactTarget(sector, mission);
        if (target == null || target.getBattle() != null) return false;
        String previous = CareerBoard.table(sector.getPersistentData(), "zigguratScans").get(target.getId());
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        return matchesScan(previous, actor, id, target) && finishScan(sector, mission);
    }

    private static boolean matchesScan(String raw, String actor, String id, CampaignFleetAPI target) {
        if (raw == null) return false;
        try {
            if (!(CoopJson.parse(raw) instanceof List<?> proof) || proof.size() != 5 && proof.size() != 6) return false;
            String targetId = target.getId();
            return actor.equals(proof.get(0)) && (id == null ? targetId : id).equals(proof.get(1)) && targetId.equals(proof.get(4))
                    && (proof.size() == 5 || target.getFlagship().getId().equals(proof.get(5)));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static boolean finishScan(SectorAPI sector, GAProjectZiggurat mission) {
        if (mission.getCurrentStage() == Stage.GO_TO_NASCENT_WELL) {
            // Stock EnteredLocationChecker examines the host fleet. The admitted actor has already
            // reached this exact Alpha Site fleet, which also proves entry into its native location.
            mission.setCurrentStage(Stage.INVESTIGATE_SITE, null, null);
        }
        var global = sector.getMemoryWithoutUpdate();
        global.set(GAProjectZiggurat.SCANNED_ZIGGURAT, true);
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY;
    }
}

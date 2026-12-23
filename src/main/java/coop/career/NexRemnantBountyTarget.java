package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import coop.combat.CoopStationFleetIdentity;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Read-only binding to the accepted Nexerelin Remnant bounty's exact native target. */
final class NexRemnantBountyTarget {
    static final String CLASS = "exerelin.campaign.intel.missions.remnant.RemnantCustomBounty";
    private static final String MISSION_SPEC = "nex_remcb";
    private static final String TARGET_FLAG = "$nex_remcb_target";

    record Target(String fleet, String commander, String flagship, long observedAt) {
        Target(String fleet, String commander) {
            this(fleet, commander, "", Long.MAX_VALUE);
        }

        boolean sameAssignment(Target other) {
            return fleet.equals(other.fleet) && commander.equals(other.commander);
        }

        String encode() {
            return json(Map.of("fleet", fleet, "commander", commander, "flagship", flagship, "observedAt", observedAt));
        }

        static Target parse(String raw) {
            if (raw == null) return null;
            var saved = CoopJson.parseObject(raw);
            return new Target((String) saved.get("fleet"), (String) saved.get("commander"),
                    (String) saved.getOrDefault("flagship", ""),
                    ((Number) saved.getOrDefault("observedAt", Long.MAX_VALUE)).longValue());
        }
    }

    private final Map<String, String> targets;

    NexRemnantBountyTarget(Map<String, Object> save) {
        targets = CareerBoard.table(save, "nexRemnantBountyTargets");
    }

    Target forIntel(String instance, BaseCustomBounty mission, long timestamp) {
        if (!CLASS.equals(mission.getClass().getName()) || !MISSION_SPEC.equals(mission.getMissionId())) return null;
        var prior = Target.parse(targets.get(instance));
        if (mission.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY) return prior;

        var observed = capture(mission, timestamp);
        if (observed == null) return null;
        if (prior != null) {
            if (!prior.sameAssignment(observed)) return null;
            if (!prior.flagship().isEmpty() || observed.flagship().isEmpty()) return prior;
        }
        targets.put(instance, observed.encode());
        return observed;
    }

    /** Observe the current native binding without caching a partially read guest preview. */
    static Target observeAccepted(BaseCustomBounty mission, long originalTimestamp) {
        return mission.getCurrentStage() == BaseCustomBounty.Stage.BOUNTY ? capture(mission, originalTimestamp) : null;
    }

    static CampaignFleetAPI exactFleet(BaseCustomBounty mission) {
        var stage = mission.getData(BaseCustomBounty.Stage.BOUNTY);
        if (stage == null || stage.important == null) return null;
        CampaignFleetAPI targetFleet = null;
        for (var important : stage.important) {
            if (important == null || !TARGET_FLAG.equals(important.flag)
                    || !(important.entity instanceof CampaignFleetAPI fleet)) continue;
            if (targetFleet != null && targetFleet != fleet) return null;
            targetFleet = fleet;
        }
        return targetFleet;
    }

    private static Target capture(BaseCustomBounty mission, long timestamp) {
        var targetFleet = exactFleet(mission);
        if (targetFleet == null) return null;
        boolean station = targetFleet.isStationMode();
        String fleet = fleetIdentity(targetFleet);
        if (fleet.isEmpty()) return null;
        var flagship = timestamp == Long.MAX_VALUE ? null : targetFleet.getFlagship();
        String member = flagship == null ? null : flagship.getId();
        if (station) {
            return validId(member) ? new Target(fleet, "", member, timestamp) : new Target(fleet, "");
        }

        var acceptedCommander = AcceptedCommander.read(mission);
        String commander = acceptedCommander == null ? null : acceptedCommander.getId();
        if (!validId(commander)) return null;
        if (validId(member) && flagship.getCaptain() == acceptedCommander) {
            return new Target(fleet, commander, member, timestamp);
        }
        return new Target(fleet, commander);
    }

    static String fleetIdentity(CampaignFleetAPI fleet) {
        if (fleet == null) return "";
        String id = fleet.isStationMode() ? CoopStationFleetIdentity.id(fleet) : fleet.getId();
        return validId(id) ? id : "";
    }

    private static boolean validId(String id) {
        return id != null && !id.isBlank() && id.length() <= 200 && id.indexOf('\0') < 0;
    }

    /** RC8 pins this PersonAPI in BaseCustomBounty.accept. Fleets can acquire a new commander later. */
    private static final class AcceptedCommander {
        private static final MethodHandle GETTER = find();

        private static MethodHandle find() {
            try {
                return MethodHandles.privateLookupIn(BaseCustomBounty.class, MethodHandles.lookup())
                        .findGetter(BaseCustomBounty.class, "target", PersonAPI.class);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                CoopLog.warn(NexRemnantBountyTarget.class, "Could not read the accepted Remnant bounty commander", ex);
                return null;
            }
        }

        static PersonAPI read(BaseCustomBounty mission) {
            if (GETTER == null) return null;
            try {
                return (PersonAPI) GETTER.invokeExact(mission);
            } catch (RuntimeException | Error ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new IllegalStateException("Accepted bounty commander could not be read", ex);
            }
        }
    }
}

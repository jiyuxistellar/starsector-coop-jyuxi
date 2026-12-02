package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBDerelict;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBRemnant;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBRemnantPlus;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator;
import com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.LinkedHashMap;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Return an exact local-host stock contract to its existing mission transition. */
public final class CoopVanillaRemnantBounty {
    private static final String KEY = "coop.career.hostVanillaRemnantBounties.v1";
    private static final Set<Class<?>> TYPES = Set.of(CBRemnant.class, CBRemnantPlus.class, CBDerelict.class);
    private static final MethodHandle CREATOR = field("creator", CustomBountyCreator.class);
    private static final MethodHandle CAPTAIN = field("target", PersonAPI.class);
    private static final MethodHandle DATA = field("data", CustomBountyCreator.CustomBountyData.class);
    private static final MethodHandle LIMIT = field(BaseHubMission.class, "timeLimit", BaseHubMission.TimeLimitData.class);
    private static final MethodHandle ELAPSED = field(BaseHubMission.class, "elapsed", float.class);
    private static final Map<DifficultyChoice, MethodHandle> OFFER_CREATORS = offerFields("creator", CustomBountyCreator.class);
    private static final Map<DifficultyChoice, MethodHandle> OFFER_DATA = offerFields("data", CustomBountyCreator.CustomBountyData.class);

    private CoopVanillaRemnantBounty() {}

    record Target(CampaignFleetAPI fleet, PersonAPI captain, String flagship) {}
    record Quote(String creator, CustomBountyCreator.CustomBountyData data, int credits) {}

    static boolean exact(Object candidate) {
        return candidate != null && candidate.getClass() == MilitaryCustomBounty.class
                && "mcb".equals(((MilitaryCustomBounty) candidate).getMissionId());
    }

    static Quote quote(Object candidate, DifficultyChoice difficulty) {
        if (!exact(candidate) || difficulty == null) return null;
        var bounty = (MilitaryCustomBounty) candidate;
        if (bounty.getCurrentStage() != null || bounty.getPerson() == null
                || bounty.getPerson().getMemoryWithoutUpdate().get("$mcb_ref") != bounty) return null;
        try {
            var creator = (CustomBountyCreator) OFFER_CREATORS.get(difficulty).invoke(bounty);
            var data = (CustomBountyCreator.CustomBountyData) OFFER_DATA.get(difficulty).invoke(bounty);
            if (creator == null || !TYPES.contains(creator.getClass()) || data == null || data.fleet == null
                    || data.system == null || data.fleet.isStationMode()) return null;
            int amount = BaseHubMission.getRoundNumber(data.baseReward * bounty.getRewardMult());
            return amount > 0 && amount <= 100_000_000 ? new Quote(creator.getId(), data, amount) : null;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    static List<CampaignFleetAPI> offeredFleets(MilitaryCustomBounty bounty) {
        var result = new java.util.ArrayList<CampaignFleetAPI>(3);
        try {
            for (var getter : OFFER_DATA.values()) {
                var data = (CustomBountyCreator.CustomBountyData) getter.invoke(bounty);
                if (data != null && data.fleet != null) result.add(data.fleet);
            }
            return List.copyOf(result);
        } catch (Throwable unavailable) {
            return List.of();
        }
    }

    static Target originalTarget(MilitaryCustomBounty bounty) {
        if (!exact(bounty)) return null;
        try {
            var creator = (CustomBountyCreator) CREATOR.invoke(bounty);
            var captain = (PersonAPI) CAPTAIN.invoke(bounty);
            var data = (CustomBountyCreator.CustomBountyData) DATA.invoke(bounty);
            var fleet = data == null ? null : data.fleet;
            if (creator == null || !TYPES.contains(creator.getClass()) || captain == null || fleet == null
                    || fleet.isStationMode() || !validId(fleet.getId()) || fleet.getFlagship() == null
                    || !validId(fleet.getFlagship().getId()) || fleet.getFlagship().getCaptain() != captain) return null;
            return new Target(fleet, captain, fleet.getFlagship().getId());
        } catch (Throwable failure) {
            CoopLog.warn(CoopVanillaRemnantBounty.class, "Could not verify the original military bounty flagship", failure);
            return null;
        }
    }

    private static boolean validId(String id) {
        return id != null && !id.isBlank() && id.length() <= 256;
    }

    public static void accepted(SectorAPI sector, String owner, Object candidate) {
        if (sector == null || sector.getClock() == null || sector.getIntelManager() == null
                || !exact(candidate) || !(candidate instanceof MilitaryCustomBounty bounty) || !sector.getIntelManager().hasIntel(bounty)
                || bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY) return;
        try {
            var target = originalTarget(bounty);
            if (target == null) return;
            var fleet = target.fleet();
            if (sector.getEntityById(fleet.getId()) != fleet || !fleet.getEventListeners().contains(bounty)) return;
            var memory = bounty.getPerson().getMemoryWithoutUpdate();
            if (memory.get("$mcb_ref") != bounty) return;
            var rows = rows(sector, true);
            if (rows.size() < 256)
                rows.putIfAbsent(fleet.getId(), List.of(bounty, fleet, target.captain(), target.flagship(),
                        owner, sector.getClock().getTimestamp()));
        } catch (Throwable failure) {
            CoopLog.warn(CoopVanillaRemnantBounty.class, "Could not retain the original stock Remnant contract", failure);
        }
    }

    public static void witnessCasualty(SectorAPI sector, String owner, String round, String authority, String target) {
        if (sector == null) return;
        var rows = rows(sector, false);
        var binding = rows.get(target);
        if (binding == null || binding.size() != 6 || !(binding.get(0) instanceof MilitaryCustomBounty bounty)
                || !(binding.get(1) instanceof CampaignFleetAPI fleet) || !owner.equals(binding.get(4))
                || bounty.getResult() != null || bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY
                || sector.getEntityById(target) != fleet || !near(sector.getPlayerFleet(), fleet)
                || !beforeDeadline(bounty, fleet.getContainingLocation()))
            return;
        var fact = CoopEncounterRounds.casualties(sector.getPersistentData(), round, target);
        if (fact == null || !fact.authority().equals(authority) || !fact.memberIds().contains(binding.get(3))
                || fact.campaignTimestamp() < (Long) binding.get(5)) return;
        var witnessed = new java.util.ArrayList<>(binding);
        witnessed.add(round);
        witnessed.add(fact.campaignTimestamp());
        rows.put(target, List.copyOf(witnessed));
    }

    public static void completeWinningReturn(SectorAPI sector, String owner, String round, String authority, String target,
                                             java.util.function.BiPredicate<Object, Set<String>> pinRecipients) {
        if (sector == null || sector.getIntelManager() == null) return;
        var rows = rows(sector, false);
        var binding = rows.get(target);
        if (binding == null || binding.size() != 8 || !owner.equals(binding.get(4)) || !round.equals(binding.get(6))
                || !(binding.get(0) instanceof MilitaryCustomBounty bounty)
                || !(binding.get(1) instanceof CampaignFleetAPI fleet) || bounty.getResult() != null
                || bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY
                || !sector.getIntelManager().hasIntel(bounty) || sector.getEntityById(target) != fleet) return;
        var save = sector.getPersistentData();
        var encounter = CoopEncounterRounds.get(save, round);
        var casualty = CoopEncounterRounds.casualties(save, round, target);
        if (encounter == null || casualty == null || !casualty.returnSettled()
                || !encounter.authority().equals(authority) || !casualty.authority().equals(authority)
                || !encounter.targets().contains(target) || !binding.get(7).equals(casualty.campaignTimestamp())
                || !casualty.memberIds().contains(binding.get(3))) return;
        var memory = bounty.getPerson().getMemoryWithoutUpdate();
        if (memory.get("$mcb_ref") != bounty || memory.getBoolean("$mcb_failed")) return;
        if (!pinRecipients.test(bounty, encounter.players())) return;
        memory.set("$mcb_completed", true);
        bounty.checkStageChangesAndTriggers(null, null);
        if (bounty.getCurrentStage() == BaseCustomBounty.Stage.COMPLETED && bounty.getResult() != null) rows.remove(target);
    }

    private static boolean near(CampaignFleetAPI player, CampaignFleetAPI fleet) {
        return player != null && player.getContainingLocation() != null
                && player.getContainingLocation() == fleet.getContainingLocation() && fleet.isInCurrentLocation()
                && Misc.getDistance(fleet, player) < 2000f;
    }

    static boolean beforeDeadline(BaseHubMission bounty, LocationAPI playerLocation) {
        try {
            var limit = (BaseHubMission.TimeLimitData) LIMIT.invoke(bounty);
            float elapsed = (float) ELAPSED.invoke(bounty);
            return limit == null || Float.isFinite(elapsed)
                    && (elapsed <= limit.days || playerLocation != null && limit.noLimitWhileInSystem == playerLocation);
        } catch (Throwable unreadable) {
            return false;
        }
    }

    static BaseHubMission.TimeLimitData timeLimit(BaseHubMission mission) {
        try {
            return (BaseHubMission.TimeLimitData) LIMIT.invoke(mission);
        } catch (Throwable unreadable) {
            return null;
        }
    }

    private static Map<DifficultyChoice, MethodHandle> offerFields(String prefix, Class<?> type) {
        var result = new EnumMap<DifficultyChoice, MethodHandle>(DifficultyChoice.class);
        result.put(DifficultyChoice.LOW, field(prefix + "Low", type));
        result.put(DifficultyChoice.NORMAL, field(prefix + "Normal", type));
        result.put(DifficultyChoice.HIGH, field(prefix + "High", type));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> rows(SectorAPI sector, boolean create) {
        var save = sector.getPersistentData();
        if (create) return (Map<String, List<Object>>) save.computeIfAbsent(KEY, ignored -> new LinkedHashMap<>());
        return save.get(KEY) instanceof Map<?, ?> map ? (Map<String, List<Object>>) map : Map.of();
    }

    private static MethodHandle field(String name, Class<?> type) {
        return field(BaseCustomBounty.class, name, type);
    }

    private static MethodHandle field(Class<?> owner, String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findGetter(owner, name, type);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }
}

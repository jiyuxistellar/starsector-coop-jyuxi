package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HyperspaceTopographyEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HyperspaceTopographyEventIntel.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddAbility;
import com.fs.starfarer.api.util.Misc;
import coop.seed.CoopSeedSync;
import coop.compat.CoopNexWorldgenProfile;
import coop.config.CoopNexWorldgenData;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The host records earned campaign knowledge, and each recipient saves and restores its awards locally. */
public final class RoomStoryUnlocks {
    private static final String TABLE = "roomStoryUnlocks";
    private enum Kind { ACADEMY_ABILITY, STRANDED_ABILITY, EXPLORATION_ABILITY, SPECIMEN_HULLMOD }

    private enum Unlock {
        TRANSVERSE_JUMP(Abilities.TRANSVERSE_JUMP, Kind.STRANDED_ABILITY),
        GRAVITIC_SCAN(Abilities.GRAVITIC_SCAN, Kind.ACADEMY_ABILITY),
        REVERSE_POLARITY(Abilities.REVERSE_POLARITY, Kind.EXPLORATION_ABILITY, Stage.REVERSE_POLARITY, Abilities.SCAVENGE),
        GENERATE_SLIPSURGE(Abilities.GENERATE_SLIPSURGE, Kind.EXPLORATION_ABILITY, Stage.GENERATE_SLIPSURGE, Abilities.DISTRESS_CALL),
        SHROUDED_MANTLE("shrouded_mantle", Kind.SPECIMEN_HULLMOD),
        SHROUDED_THUNDERHEAD("shrouded_thunderhead", Kind.SPECIMEN_HULLMOD),
        SHROUDED_LENS("shrouded_lens", Kind.SPECIMEN_HULLMOD);

        final String id;
        final Kind kind;
        final Stage stage;
        final String alternateTo;

        Unlock(String id, Kind kind) {
            this(id, kind, null, null);
        }

        Unlock(String id, Kind kind, Stage stage, String alternateTo) {
            this.id = id;
            this.kind = kind;
            this.stage = stage;
            this.alternateTo = alternateTo;
        }

        boolean guestCanDiscover() {
            return kind != Kind.ACADEMY_ABILITY;
        }
    }

    private static final List<Unlock> UNLOCKS = List.of(Unlock.values());
    private static final Map<String, Unlock> BY_ID = UNLOCKS.stream().collect(
            java.util.stream.Collectors.toUnmodifiableMap(unlock -> unlock.id, unlock -> unlock));
    private static final long GUEST_DISCOVERY_LIMIT = UNLOCKS.stream().filter(Unlock::guestCanDiscover).count();

    private RoomStoryUnlocks() {}

    static String campaign(Map<String, Object> save) {
        Object value = save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID);
        return value instanceof String id ? id : "";
    }

    private static Map<String, String> facts(Map<String, Object> save) {
        return CareerBoard.table(save, TABLE + "." + CareerBoard.hash(campaign(save)));
    }

    static void record(Map<String, Object> save, String ability) {
        if (!campaign(save).isBlank() && ability != null && BY_ID.containsKey(ability)) facts(save).putIfAbsent(ability, "earned");
    }

    public static boolean permitsSlipsurge(SectorAPI sector) {
        return sector != null && sector.getPersistentData() != null
                && earned(sector.getPersistentData()).contains(Abilities.GENERATE_SLIPSURGE);
    }

    static List<String> earned(Map<String, Object> save) {
        if (campaign(save).isBlank()) return List.of();
        var facts = facts(save);
        return UNLOCKS.stream().map(unlock -> unlock.id).filter(id -> "earned".equals(facts.get(id))).toList();
    }

    static void advanceHost(SectorAPI sector, String owner) {
        observeHost(sector);
        var save = sector.getPersistentData();
        if (campaign(save).isBlank()) return;
        for (String id : localFindings(sector, owner)) record(save, id);
        restoreEarned(sector);
    }

    static void restoreEarned(SectorAPI sector) {
        if (!canApply(sector)) return;
        var save = sector.getPersistentData();
        if (save == null || campaign(save).isBlank()) return;
        var known = facts(save);
        for (var unlock : UNLOCKS) {
            if ("earned".equals(known.get(unlock.id))) grant(sector, unlock);
        }
    }

    static void writeGuestFindings(SectorAPI sector, String player, Map<String, Object> envelope) {
        var findings = localFindings(sector, player);
        if (findings.isEmpty()) return;
        envelope.put("researchCampaign", campaign(sector.getPersistentData()));
        envelope.put("researcher", player);
        envelope.put("findings", findings);
    }

    static Map<String, Object> acceptFindingsAndSnapshot(SectorAPI sector, String sender, Map<String, Object> body) {
        var save = sector.getPersistentData();
        acceptFindings(save, sender, body);
        var knowledge = earned(save);
        return knowledge.isEmpty() ? Map.of() : Map.of("campaign", campaign(save), "knowledge", knowledge);
    }

    static void applyRemoteSnapshot(SectorAPI sector, Map<String, Object> body) {
        if (sector == null || sector != Global.getSector()) return;
        var save = sector.getPersistentData();
        if (save == null) return;
        String current = campaign(save);
        if (current.isBlank() || !current.equals(body.get("campaign"))) return;
        var earned = validatedUnlocks(body.get("knowledge"), false);
        if (earned == null) return;
        // Keep the host's award even if the local fleet or the ability bar is still loading.
        for (var unlock : earned) record(save, unlock.id);
        restoreEarned(sector);
    }

    static void observeHost(SectorAPI sector) {
        var save = sector.getPersistentData();
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || campaign(save).isBlank()) return;
        var known = facts(save);
        if (hasAcademyAbilities(known)) return;
        if (!known.containsKey(Abilities.TRANSVERSE_JUMP)) {
            if (memory.getBoolean("$gaTJ_completed") || memory.get("$gaTJ_ref") instanceof GATransverseJump mission
                    && "gaTJ".equals(mission.getMissionId())
                    && mission.getCurrentStage() == GATransverseJump.Stage.RETURN_TO_ACADEMY
                    && memory.getBoolean("$gaTJ_needToReturn") && knows(sector, Abilities.TRANSVERSE_JUMP)) {
                record(save, Abilities.TRANSVERSE_JUMP);
            }
        }
        if (!known.containsKey(Abilities.GRAVITIC_SCAN)
                && (accepted(memory.get("$gaDA_ref"), GADerelictArtifact.class, "gaDA")
                    || accepted(memory.get("$gaProbe_ref"), GAProbePackage.class, "gaProbe"))) {
            record(save, Abilities.GRAVITIC_SCAN);
        }
        if (!hasAcademyAbilities(known)) restoreCompletedOffers(sector);
        if (known.containsKey(Abilities.TRANSVERSE_JUMP) && !known.containsKey(Abilities.GRAVITIC_SCAN)
                && knows(sector, Abilities.GRAVITIC_SCAN) && skippedAcademyResearch(save, known))
            record(save, Abilities.GRAVITIC_SCAN);
    }

    private static boolean hasAcademyAbilities(Map<String, String> known) {
        return known.containsKey(Abilities.TRANSVERSE_JUMP) && known.containsKey(Abilities.GRAVITIC_SCAN);
    }

    private static boolean skippedAcademyResearch(Map<String, Object> save, Map<String, String> facts) {
        String cached = facts.get("nexAcademySkip");
        if (cached != null) return "yes".equals(cached);
        Object raw = save.get(CoopNexWorldgenProfile.PROFILE_KEY);
        if (!(raw instanceof String profile) || !profile.startsWith("{")) return false;
        try {
            var creation = CoopNexWorldgenData.parse(profile);
            boolean skipped = creation.questsRecorded() && creation.quests().get("galatiaAcademy") instanceof Map<?, ?> chain
                    && chain.get("transverseJump") instanceof Number value && value.intValue() == 1;
            facts.put("nexAcademySkip", skipped ? "yes" : "no");
            return skipped;
        } catch (IllegalArgumentException invalidProfile) {
            return false;
        }
    }

    private static boolean accepted(Object reference, Class<? extends BaseHubMission> type, String id) {
        return type.isInstance(reference) && reference instanceof BaseHubMission mission && id.equals(mission.getMissionId())
                && mission.getCurrentStage() != null;
    }

    // RC8 discards short-lived mission flags after cleanup. The same counter prevents the
    // non-repeatable offer in stock saves and is set by the Nexerelin Academy skip.
    private static final class CompletedOffers {
        static final VarHandle CREATORS = findCreators();
        private static VarHandle findCreators() {
            try {
                return MethodHandles.privateLookupIn(BaseMissionHub.class, MethodHandles.lookup())
                        .findVarHandle(BaseMissionHub.class, "creators", List.class);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                return null;
            }
        }
    }

    private static void restoreCompletedOffers(SectorAPI sector) {
        var people = sector.getImportantPeople();
        var officer = people == null ? null : people.getPerson(People.SEBESTYEN);
        if (officer == null || officer.getMemoryWithoutUpdate() == null
                || !(officer.getMemoryWithoutUpdate().get("$mHub") instanceof BaseMissionHub hub)
                || CompletedOffers.CREATORS == null) return;
        Object creators = CompletedOffers.CREATORS.get(hub);
        if (!(creators instanceof List<?> list)) return;
        for (Object entry : list) {
            if (!(entry instanceof HubMissionCreator mission) || mission.getNumCompleted() < 1) continue;
            String id = mission.getSpecId();
            if ("gaTJ".equals(id)) record(sector.getPersistentData(), Abilities.TRANSVERSE_JUMP);
            if ("gaDA".equals(id) || "gaProbe".equals(id)) record(sector.getPersistentData(), Abilities.GRAVITIC_SCAN);
        }
    }

    // Only these local stock rewards originate away from the host. A replica has no analysis
    // receipt or completed exploration stage and cannot turn a received unlock into a new proof.
    static List<String> localFindings(SectorAPI sector, String owner) {
        if (owner == null || owner.isBlank() || campaign(sector.getPersistentData()).isBlank()) return List.of();
        var result = new ArrayList<>(CoopDwellerHullmods.analyzed(sector, owner));
        if (CoopStrandedJumpReceipt.earned(sector, owner)) result.add(Abilities.TRANSVERSE_JUMP);
        if (sector.getMemoryWithoutUpdate() != null
                && sector.getMemoryWithoutUpdate().get(HyperspaceTopographyEventIntel.KEY) instanceof HyperspaceTopographyEventIntel event) {
            for (var unlock : UNLOCKS) {
                if (unlock.kind == Kind.EXPLORATION_ABILITY && event.isStageActive(unlock.stage)
                        && knows(sector, unlock.id)) result.add(unlock.id);
            }
        }
        return result;
    }

    static void acceptFindings(Map<String, Object> save, String sender, Map<String, Object> body) {
        if (sender == null || sender.isBlank() || !sender.equals(body.get("researcher"))
                || !campaign(save).equals(body.get("researchCampaign"))) return;
        var findings = validatedUnlocks(body.get("findings"), true);
        if (findings == null) return;
        for (var unlock : findings) record(save, unlock.id);
    }

    private static java.util.Set<Unlock> validatedUnlocks(Object raw, boolean guestFindings) {
        long limit = guestFindings ? GUEST_DISCOVERY_LIMIT : UNLOCKS.size();
        if (!(raw instanceof List<?> entries) || entries.size() > limit) return null;
        var accepted = java.util.EnumSet.noneOf(Unlock.class);
        for (Object entry : entries) {
            var unlock = entry instanceof String id ? BY_ID.get(id) : null;
            if (unlock == null || (guestFindings && !unlock.guestCanDiscover())) return null;
            accepted.add(unlock);
        }
        return accepted;
    }

    private static boolean knows(SectorAPI sector, String ability) {
        var character = sector.getCharacterData();
        return character != null && character.getAbilities() != null && character.getAbilities().contains(ability);
    }

    static void apply(SectorAPI sector, Object snapshot) {
        var earned = validatedUnlocks(snapshot, false);
        if (earned == null || !canApply(sector)) return;
        for (var unlock : UNLOCKS) {
            if (earned.contains(unlock)) grant(sector, unlock);
        }
    }

    private static boolean canApply(SectorAPI sector) {
        return sector != null && Global.getSector() == sector && sector.getPlayerFleet() != null
                && sector.getCharacterData() != null && sector.getCharacterData().getAbilities() != null;
    }

    private static void grant(SectorAPI sector, Unlock unlock) {
        String id = unlock.id;
        if (unlock.kind == Kind.SPECIMEN_HULLMOD) {
            var faction = sector.getPlayerFaction();
            if (faction != null && !faction.knowsHullMod(id) && !sector.getCharacterData().knowsHullMod(id)) {
                faction.addKnownHullMod(id);
            }
            return;
        }
        if (knows(sector, id)) return;
        var ui = sector.getUIData();
        if (ui == null || ui.getAbilitySlotsAPI() == null) return;
        if (unlock.kind == Kind.EXPLORATION_ABILITY) grantHyperspace(sector, unlock);
        else new AddAbility().execute(null, null, Misc.tokenize(id), Map.of());
    }

    private static void grantHyperspace(SectorAPI sector, Unlock unlock) {
        String id = unlock.id;
        // Use the stock ability grant even before this character opens the exploration Intel.
        // Put the hyperspace alternate on an available original button and preserve the selected bar.
        new AddAbility().execute(null, null, Misc.tokenize(id + " -1"), Map.of());
        String base = unlock.alternateTo;
        var slots = sector.getUIData().getAbilitySlotsAPI();
        int original = slots.getCurrBarIndex();
        try {
            AbilitySlotAPI replacement = null;
            for (int i = 0; i < 5; i++) {
                slots.setCurrBarIndex(i);
                for (var slot : slots.getCurrSlotsCopy()) {
                    String alternate = slot.getInHyperAbilityId();
                    if (id.equals(alternate)) return;
                    if (replacement == null && base.equals(slot.getAbilityId())
                            && (alternate == null || alternate.isBlank())) replacement = slot;
                }
            }
            if (replacement != null) replacement.setInHyperAbilityId(id);
        } finally {
            slots.setCurrBarIndex(original);
        }
    }
}

package coop.career;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.Random;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToBaird;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.campaign.CoopStoryChainGate;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

/** The Baird meeting advances the actual RC8 missions from an actor-bound Intel action. */
public final class AcademyBairdFlow {
    private static final String ACADEMY = "station_galatia_academy";
    private static final String INTRO = "$gaTTB_ref";
    private static final String ARCHIVE = "$gaKA_ref";
    private static final String COUREUSE = "$gaFC_ref";
    private static final String TABLE = "coop.career.bairdMeeting.v1";
    private static final String REQUESTED = "$bairdWantsToTalk";
    static final String MEET = "BAIRD_MEET";
    static final String PROBES = "BAIRD_PROBES";
    static final String FIKENHILD = "BAIRD_FIKENHILD";
    private static final String CHOOSING = "CHOOSING";
    private static final String APPLYING = "APPLYING";
    private static final String DONE = "DONE";

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> meetings;

    private record Meeting(String owner, String phase, String choice) {
        static Meeting parse(String json) {
            var map = CoopJson.parseObject(json);
            return new Meeting((String) map.get("owner"), (String) map.get("phase"), (String) map.get("choice"));
        }
        String serialize() {
            return CoopNexCommandLedger.json(Map.of("owner", owner, "phase", phase, "choice", choice));
        }
    }

    AcademyBairdFlow(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        this.meetings = CareerBoard.table(sector.getPersistentData(), "bairdMeeting");
    }

    String state(String id) {
        return meetings.getOrDefault(id, "");
    }

    boolean awaitingOutcome(String id) {
        String raw = meetings.get(id);
        return raw != null && APPLYING.equals(Meeting.parse(raw).phase());
    }

    List<CareerBoard.Choice> choices(String id, Object intel, String player, CampaignFleetAPI fleet) {
        if (!(intel instanceof GATalkToBaird intro)
                || !NativeCareerMissions.near(fleet, sector.getEntityById(ACADEMY))
                || meetingContact(intro) == null) return List.of();
        var row = meetings.get(id);
        if (row == null) {
            var memory = sector.getMemoryWithoutUpdate();
            var ui = sector.getCampaignUI();
            var talk = ui == null ? null : ui.getCurrentInteractionDialog();
            var target = talk == null ? null : talk.getInteractionTarget();
            var station = sector.getEntityById(ACADEMY);
            if (!memory.contains(ARCHIVE) && !memory.contains(COUREUSE)
                    && (target == null || target != station && target.getMarket() != station.getMarket())) {
                return List.of(new CareerBoard.Choice(MEET, "会见加拉提亚学院的拜尔德"));
            }
            return List.of();
        }
        var meeting = Meeting.parse(row);
        if (!CHOOSING.equals(meeting.phase()) || !meeting.owner().equals(player)) return List.of();
        return List.of(new CareerBoard.Choice(PROBES, "寻找库鲁兹：调查实验探测器"),
                new CareerBoard.Choice(FIKENHILD, "寻找库鲁兹：前往菲肯希尔德"));
    }

    String execute(String id, GATalkToBaird intro, String player, CampaignFleetAPI fleet, String choice,
                   BiConsumer<IntelInfoPlugin, String> assignFollowUp) {
        if (choices(id, intro, player, fleet).stream().noneMatch(option -> option.id().equals(choice))) {
            return "会谈条件或执行人已变化";
        }
        if (MEET.equals(choice)) {
            meetings.put(id, new Meeting(player, CHOOSING, "").serialize());
            return "拜尔德委托调查卡利科里档案，并请你选择寻找库鲁兹的路线";
        }
        meetings.put(id, new Meeting(player, APPLYING, choice).serialize());
        advance(id, intro, assignFollowUp);
        return "拜尔德已登记卡利科里档案与寻找库鲁兹委托";
    }

    void advance(String id, Object intel, BiConsumer<IntelInfoPlugin, String> assignFollowUp) {
        var raw = meetings.get(id);
        if (raw == null || !(intel instanceof GATalkToBaird intro)) return;
        var meeting = Meeting.parse(raw);
        if (!APPLYING.equals(meeting.phase())) return;
        var academy = sector.getEntityById(ACADEMY);
        var baird = bairdAt(academy);
        if (baird == null) throw new IllegalStateException("Baird no longer at the Academy");
        var memory = sector.getMemoryWithoutUpdate();
        boolean completed = intro.getCurrentStage() == GATalkToBaird.Stage.COMPLETED;
        if (!completed && meetingContact(intro) == null) throw new IllegalStateException("Baird chapter changed");

        var archive = nativeMission("gaKA", ARCHIVE, GAKallichore.class, academy, baird);
        assignFollowUp.accept(archive, meeting.owner());
        var coureuse = nativeMission("gaFC", COUREUSE, GAFindingCoureuse.class, academy, baird);
        assignFollowUp.accept(coureuse, meeting.owner());

        var desired = PROBES.equals(meeting.choice()) ? GAFindingCoureuse.Stage.FOLLOW_THE_EXPERIMENTS
                : GAFindingCoureuse.Stage.INVESTIGATE_FIKENHILD;
        if (coureuse.getCurrentStage() == GAFindingCoureuse.Stage.CHOOSE_PATH) {
            memory.set(PROBES.equals(meeting.choice()) ? "$gaFC_pickedBranchProbes" : "$gaFC_pickedBranchFikenhild", true);
            coureuse.checkStageChangesAndTriggers(null, null);
        }
        if (coureuse.getCurrentStage() != desired) throw new IllegalStateException("Coureuse branch changed");

        if (!completed) {
            academy.getMarket().getMemoryWithoutUpdate().set("$gaTTB_completed", true, 0f);
            intro.checkStageChangesAndTriggers(null, null);
        }
        if (intro.getCurrentStage() != GATalkToBaird.Stage.COMPLETED) {
            throw new IllegalStateException("The native Baird objective did not settle");
        }
        memory.unset(REQUESTED);
        memory.unset("$asebSayBairdWantsToTalk");
        // The stock outro grants one story point to the captain who attends the meeting.
        transfers.queue(new CareerTransfers.Effect(id + ".baird.story", meeting.owner(), "STORY", "", "", 1));
        meetings.put(id, new Meeting(meeting.owner(), DONE, meeting.choice()).serialize());
    }

    private PersonAPI meetingContact(GATalkToBaird intro) {
        if (intro.getCurrentStage() != GATalkToBaird.Stage.TALK_TO_BAIRD || intro.isEnding() || intro.isEnded()) return null;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.get(INTRO) != intro || !memory.getBoolean(REQUESTED)) return null;
        return bairdAt(sector.getEntityById(ACADEMY));
    }

    private PersonAPI bairdAt(SectorEntityToken academy) {
        var important = sector.getImportantPeople();
        if (academy == null || academy.getMarket() == null || important == null) return null;
        var baird = important.getPerson(People.BAIRD);
        return baird != null && baird.getMarket() == academy.getMarket() ? baird : null;
    }

    private <T extends BaseHubMission> T nativeMission(String specId, String reference, Class<T> type,
                                                       SectorEntityToken academy, PersonAPI baird) {
        var memory = sector.getMemoryWithoutUpdate();
        Object existing = memory.get(reference);
        if (existing != null) {
            if (!type.isInstance(existing)) throw new IllegalStateException("Wrong native mission for " + specId);
            T mission = type.cast(existing);
            if (mission.getCurrentStage() != null) return mission;
            // A previous creation stopped before acceptance. Discard only this unaccepted handle.
            mission.abort();
            if (memory.get(reference) != null) throw new IllegalStateException("Native mission creation in doubt");
        }
        var spec = Global.getSettings().getMissionSpec(specId);
        if (spec == null) throw new IllegalStateException("Missing native mission spec " + specId);
        var candidate = spec.createMission();
        if (!type.isInstance(candidate)) throw new IllegalStateException("Incompatible native mission " + specId);
        T mission = type.cast(candidate);
        mission.setPersonOverride(baird);
        var bairdMemory = baird.getMemoryWithoutUpdate();
        String seedKey = "$beginMission_seedExtra";
        long seed = BarEventManager.getInstance().getSeed(null, baird, bairdMemory.getString(seedKey));
        bairdMemory.set(seedKey, Long.toString(seed));
        mission.setGenRandom(new Random(seed));
        mission.createAndAbortIfFailed(academy.getMarket(), false);
        if (mission.isMissionCreationAborted() || memory.get(reference) != mission) {
            throw new IllegalStateException("Native mission creation did not complete " + specId);
        }
        mission.accept(null, null);
        return mission;
    }

    /** Local vanilla UI must defer when the saved room chapter belongs to a remote player. */
    public static boolean blocksNativeShuttle(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        Object chapter = memory.get(INTRO);
        if (chapter instanceof GATalkToBaird intro && intro.getCurrentStage() == GATalkToBaird.Stage.TALK_TO_BAIRD
                && CoopAcademyResearchAuthority.blocksLocalOperation(sector, intro)) return true;
        var data = sector.getPersistentData();
        if (chapter == null || data == null || !(data.get(NativeCareerMissions.REFERENCES) instanceof Map<?, ?> refs)
                || !(data.get(TABLE) instanceof Map<?, ?> state)) return false;
        for (var entry : refs.entrySet()) {
            if (entry.getValue() == chapter && state.get(entry.getKey()) instanceof String row) {
                return !DONE.equals(Meeting.parse(row).phase());
            }
        }
        return false;
    }
}

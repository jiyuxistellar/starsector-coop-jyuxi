package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.fleets.PersonalFleetOxanaHyder;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** The original Hyder armada, the officer's disposition and the visitor's corresponding reward. */
record UsurpersHyderMeeting(SectorAPI sector, CareerTransfers transfers) {
    static final String PREFIX = "VISIT.FIELD.SDTU_HYDER_";
    static final String TRAIT = "USURPERS_HYDER_TRAIT";
    static final String MET = "USURPERS_HYDER_MET";
    private static final VarHandle HYDER = field("hyder", PersonAPI.class);
    private static final VarHandle LOW = field("xpRewardLow", int.class);
    private static final VarHandle MEDIUM = field("xpRewardMedium", int.class);

    private enum Answer {
        TRANSFER("向海德尔说明巡逻的处置，并移交军官"),
        MACARIO("向海德尔说明巡逻的处置，坚持将军官交给马卡里奥"),
        RELEASED("向海德尔说明已经按承诺释放军官，并交代处理经过");

        final String label;
        Answer(String label) { this.label = label; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice(PREFIX + name(), label); }
    }

    private record Receipt(String actor, String fleet, Answer answer, int experience,
                           List<String> standing, List<String> traits, boolean reportedSmuggling) {
        Map<String, Object> wire() {
            return Map.of("actor", actor, "fleet", fleet, "answer", answer.name(), "xp", experience,
                    "standing", standing, "traits", traits, "smuggling", reportedSmuggling ? 1 : 0);
        }
        static Receipt read(String encoded) {
            var row = CoopJson.parseObject(encoded);
            return new Receipt((String) row.get("actor"), (String) row.get("fleet"), Answer.valueOf((String) row.get("answer")),
                    ((Number) row.get("xp")).intValue(), strings(row.get("standing")), strings(row.get("traits")),
                    ((Number) row.get("smuggling")).intValue() == 1);
        }
        private static List<String> strings(Object value) {
            return ((List<?>) value).stream().map(String.class::cast).toList();
        }
    }

    private static VarHandle field(String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(TheUsurpers.class, MethodHandles.lookup()).findVarHandle(TheUsurpers.class, name, type);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    static boolean guards(String option) { return option != null && option.startsWith("sdtu_hyder"); }

    private Map<String, String> rows() { return CareerBoard.table(sector.getPersistentData(), "usurpersHyder"); }

    boolean pending(String identity) { return rows().containsKey(identity); }

    private CampaignFleetAPI originalArmada(TheUsurpers mission) {
        var hyder = HYDER == null ? null : (PersonAPI) HYDER.get(mission);
        var scripts = sector.getScripts();
        if (hyder == null || scripts == null || !People.HYDER.equals(hyder.getId())) return null;
        var matches = scripts.stream().filter(PersonalFleetOxanaHyder.class::isInstance).map(PersonalFleetOxanaHyder.class::cast)
                .filter(script -> !script.isDone()).map(PersonalFleetOxanaHyder::getFleet)
                .filter(fleet -> fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getCommander() == hyder
                        && fleet.getFaction() != null && Factions.DIKTAT.equals(fleet.getFaction().getId())).distinct().limit(2).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private boolean current(TheUsurpers mission) {
        return mission.getCurrentStage() == Stage.MEET_HYDER && !mission.isEnding() && !mission.isEnded()
                && sector.getMemoryWithoutUpdate().get(UsurpersOpening.REF) == mission;
    }

    List<CareerBoard.Choice> choices(TheUsurpers mission, CampaignFleetAPI traveller) {
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || pending(id) || !current(mission) || LOW == null || MEDIUM == null) return List.of();
        var armada = originalArmada(mission);
        if (armada == null || armada.getBattle() != null
                || traveller == null || !traveller.isAlive() || traveller.isDespawning() || traveller.isInHyperspaceTransition()
                || traveller.getBattle() != null || !NativeCareerMissions.near(traveller, armada) || armada.isHostileTo(traveller)) return List.of();
        var flags = sector.getMemoryWithoutUpdate();
        if (flags.getBoolean("$sdtu_fulfilledPromiseToPatrolTraitor")) return List.of(Answer.RELEASED.choice());
        if (!flags.getBoolean("$sdtu_foughtDiktatPatrol") && !flags.getBoolean("$sdtu_promisedToHelpPatrolLeader")
                && !flags.getBoolean("$sdtu_gotPatrolCrewToMutiny")) return List.of();
        return List.of(Answer.TRANSFER.choice(), Answer.MACARIO.choice());
    }

    boolean choose(TheUsurpers mission, String actor, CampaignFleetAPI traveller, String action) {
        if (choices(mission, traveller).stream().noneMatch(choice -> action.equals(choice.id()))) return false;
        var armada = originalArmada(mission);
        if (armada == null || armada.getId() == null) return false;
        var hyder = (PersonAPI) HYDER.get(mission);
        var flags = sector.getMemoryWithoutUpdate();
        var answer = Answer.valueOf(action.substring(PREFIX.length()));
        var traits = new ArrayList<String>();
        boolean smuggling = flags.getBoolean("$sdtu_foughtDiktatPatrol");
        if (!smuggling) traits.add("$ethosMercy");
        if (answer == Answer.TRANSFER && flags.getBoolean("$sdtu_promisedToHelpPatrolLeader")) traits.add("$ethosLiar");
        var standing = switch (answer) {
            case TRANSFER -> PersonalStoryStanding.payload(hyder, Factions.DIKTAT, .02f, RepLevel.FRIENDLY);
            case RELEASED -> PersonalStoryStanding.payload(hyder, Factions.DIKTAT, .01f, RepLevel.FRIENDLY);
            case MACARIO -> PersonalStoryStanding.payload(hyder, Factions.DIKTAT, -.01f, RepLevel.VENGEFUL);
        };
        int experience = (int) (answer == Answer.MACARIO ? LOW : MEDIUM).get(mission);
        if (standing == null || experience < 1) return false;
        // Taking the officer to Macario passes two original -1 responses before closing the channel.
        var terms = answer == Answer.MACARIO ? List.of(standing, standing) : List.of(standing);
        String identity = NativeCareerMissions.savedIdentity(sector, mission);
        rows().put(identity, json(new Receipt(actor, armada.getId(), answer, experience, terms, traits, smuggling).wire()));
        advance(Map.of(identity, mission), Map.of(identity, actor));
        return true;
    }

    void advance(Map<String, IntelInfoPlugin> missions, Map<String, String> owners) {
        for (var entry : List.copyOf(rows().entrySet())) {
            String id = entry.getKey();
            var receipt = Receipt.read(entry.getValue());
            if (!(missions.get(id) instanceof TheUsurpers mission) || !receipt.actor().equals(owners.get(id))) continue;
            if (current(mission)) {
                var fleet = originalArmada(mission);
                if (fleet == null || !receipt.fleet().equals(fleet.getId()) || fleet.getBattle() != null) continue;
                var flags = sector.getMemoryWithoutUpdate();
                if (receipt.reportedSmuggling()) flags.set("$sdtu_HyderSaidMacarioOpsTreason", true);
                if (receipt.answer() == Answer.TRANSFER) flags.set("$sdtu_didPatrolTraitorTransfer", true);
                if (receipt.answer() == Answer.MACARIO) flags.set("$sdtu_toldHyderPrisonerToMacario", true);
                flags.unset("$sdtu_meetHyder");
                flags.set("$sdtu_reportToMacario1", true);
                Misc.makeUnimportant(fleet, UsurpersOpening.REF);
                mission.checkStageChangesAndTriggers(null, null);
            }
            if (mission.getCurrentStage() != Stage.RETURN_TO_MACARIO) continue;
            String key = CareerBoard.hash(id + ".hyder");
            transfers.queue(new CareerTransfers.Effect(key + ".hyder.xp", receipt.actor(), "XP", "", "", receipt.experience()));
            transfers.queue(new CareerTransfers.Effect(key + ".hyder.met", receipt.actor(), MET, "", "", 1));
            for (int i = 0; i < receipt.standing().size(); i++)
                transfers.queue(new CareerTransfers.Effect(key + ".storyrep." + i, receipt.actor(), PersonalStoryStanding.KIND, "", receipt.standing().get(i), 1));
            for (int i = 0; i < receipt.traits().size(); i++)
                transfers.queue(new CareerTransfers.Effect(key + ".hyder.trait." + i, receipt.actor(), TRAIT, receipt.traits().get(i), "", 1));
            rows().remove(id);
        }
    }

    static boolean validTrait(String id, String item, String payload, int amount) {
        return amount == 1 && payload.isEmpty() && Set.of("$ethosMercy", "$ethosLiar").contains(item)
                && id.matches("[a-f0-9-]{36}\\.hyder\\.trait\\.[01]");
    }

    static String met(CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getPlayerMemoryWithoutUpdate() == null) return "WAIT";
        sector.getPlayerMemoryWithoutUpdate().set("$metHyder", true);
        return sector.getPlayerMemoryWithoutUpdate().getBoolean("$metHyder") ? "APPLIED" : "WAIT";
    }
}

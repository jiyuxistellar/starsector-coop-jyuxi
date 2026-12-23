package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.util.Misc;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse.Stage;

/** The two original Isirah evidence sites and the Archon who can open the safehouse. */
record AcademyCoureuseSearch(SectorAPI sector, BiPredicate<String, String> docked) {
    static final String GROOMBRIDGE = "GROOMBRIDGE";
    static final String TECHNICIANS = "TECHNICIANS";
    static final String RELAY = "ISIRAH_RELAY.";
    static final String ARCHON = "ARCHON";
    private static final String GROOMBRIDGE_CLUE = "$gaFC_foundGroombridgeRelay";
    private static final String RELAY_CLUE = "$gaFC_hackedIsirahRelay";
    private static final String WHERE = "$gaFC_knowWhereScyllaIs";
    private static final String CLUES = "$gaFC_isirahClues";
    private static final String[] EVIDENCE = {
            GROOMBRIDGE_CLUE, RELAY_CLUE, "$gaFC_knowAboutLeagueOp", "$gaFC_gotIsirahLeadFromSiyavong"
    };
    private static final java.lang.invoke.VarHandle GROOMBRIDGE_TARGET =
            NativeIndependentStory.field(GAFindingCoureuse.class, "groombridge", SectorEntityToken.class);

    List<CareerBoard.Choice> choices(GAFindingCoureuse mission, String actor, CampaignFleetAPI fleet) {
        var global = sector.getMemoryWithoutUpdate();
        var choices = new ArrayList<CareerBoard.Choice>();
        var contact = archon(mission, actor, fleet);
        if (mission.getCurrentStage() == Stage.SEARCH_ISIRAH) {
            if (contact != null && !global.getBoolean("$gaFC_ghostStory") && !global.getBoolean(GROOMBRIDGE_CLUE))
                add(choices, TECHNICIANS, "向拉凯伊酒馆的技术员打听格鲁姆布里奇信号");
            if (!global.getBoolean(GROOMBRIDGE_CLUE)
                    && (global.getBoolean("$gaFC_gotIsirahLeadFromProbes") || global.getBoolean("$gaFC_ghostStory"))
                    && GROOMBRIDGE_TARGET.get(mission) instanceof SectorEntityToken station && station.isAlive()
                    && sector.getEntityById("groombridge_habitat") == station && NativeCareerMissions.near(fleet, station))
                add(choices, GROOMBRIDGE, "在格鲁姆布里奇搜索原中继信号");
            var relay = relay(fleet);
            if (!global.getBoolean(RELAY_CLUE) && relay != null && !CoopKallichoreAction.detected(fleet))
                add(choices, RELAY + relay.getId(), "在伊西拉中继取得潜伏者的通讯证据");
        }
        if (contact != null && global.getBoolean(WHERE) && global.getInt(CLUES) >= 2
                && evidenceCount(global) >= 2) add(choices, ARCHON, "出示两条线索，请执政官带路去库鲁兹的安全屋");
        return choices;
    }

    boolean act(GAFindingCoureuse mission, String actor, CampaignFleetAPI fleet, String action) {
        var global = sector.getMemoryWithoutUpdate();
        if (TECHNICIANS.equals(action)) global.set("$gaFC_ghostStory", true);
        else if (GROOMBRIDGE.equals(action)) recordClue(global, GROOMBRIDGE_CLUE);
        else if (action.startsWith(RELAY)) recordClue(global, RELAY_CLUE);
        else if (ARCHON.equals(action)) {
            var archon = archon(mission, actor, fleet);
            var coureuse = sector.getImportantPeople().getPerson(People.COUREUSE);
            var academy = sector.getEntityById(AcademyMainStory.STATION);
            var market = academy == null ? null : academy.getMarket();
            if (archon == null || coureuse == null || market == null || market.getPrimaryEntity() != academy) return false;
            if (coureuse.getMarket() == archon.getMarket()) {
                setHidden(coureuse, true);
                Misc.moveToMarket(coureuse, market, true);
            }
            if (coureuse.getMarket() != market) return false;
            global.set("$gaFC_visitCoureuse", true);
            global.unset("$gaFC_searchIsirah");
            mission.checkStageChangesAndTriggers(null, null);
            return mission.getCurrentStage() == Stage.VISIT_COUREUSE;
        } else return false;
        return true;
    }

    private PersonAPI archon(GAFindingCoureuse mission, String actor, CampaignFleetAPI fleet) {
        var stage = mission.getCurrentStage();
        if (stage != Stage.SEARCH_ISIRAH && stage != Stage.CONFRONT_ARCHON || sector.getImportantPeople() == null) return null;
        var archon = sector.getImportantPeople().getPerson(People.LAICAILLE_ARCHON);
        var port = archon == null ? null : archon.getMarket();
        if (port == null || !"laicaille_habitat".equals(port.getId()) || !AcademyGateJourney.atPort(sector, docked, actor, fleet, port)) return null;
        String flag = stage == Stage.SEARCH_ISIRAH ? "$gaFC_clue" : "$gaFC_confront";
        var memory = archon.getMemoryWithoutUpdate();
        return memory != null && memory.getBoolean(flag) && mission.getData(stage).important.stream()
                .anyMatch(marker -> marker.person == archon && flag.equals(marker.flag)) ? archon : null;
    }

    private SectorEntityToken relay(CampaignFleetAPI fleet) {
        var system = fleet.getStarSystem();
        if (system == null || !"isirah".equals(system.getId()) || fleet.getContainingLocation() != system) return null;
        for (var entity : system.getEntitiesWithTag(Tags.COMM_RELAY)) {
            if (entity == null || !entity.isAlive() || !NativeCareerMissions.near(fleet, entity)
                    || entity.getId() == null || entity.getId().isBlank() || entity.getId().length() > 120) continue;
            var flags = entity.getMemoryWithoutUpdate();
            if (flags != null && !flags.getBoolean("$cob_hacked") && !flags.getBoolean("$objectiveNonFunctional")) return entity;
        }
        return null;
    }

    private static void recordClue(MemoryAPI global, String clue) {
        if (global.getBoolean(clue)) return;
        global.set(clue, true);
        global.set(WHERE, true);
        global.set(CLUES, global.getInt(CLUES) + 1);
    }

    private static int evidenceCount(MemoryAPI memory) {
        int count = 0;
        for (var flag : EVIDENCE) if (memory.getBoolean(flag)) count++;
        return count;
    }

    static void setHidden(PersonAPI contact, boolean hidden) {
        MarketAPI market = contact.getMarket();
        var directory = market == null ? null : market.getCommDirectory();
        var listing = directory == null ? null : directory.getEntryForPerson(contact);
        if (listing != null) listing.setHidden(hidden);
    }

    private static void add(List<CareerBoard.Choice> choices, String action, String label) {
        choices.add(new CareerBoard.Choice(AcademyCoureuseLeads.PREFIX + action, label));
    }
}

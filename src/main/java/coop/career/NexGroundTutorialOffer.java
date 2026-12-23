package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.Nex_GBTutMission;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.missions.GroundBattleTutorial;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiPredicate;

/** Routes the native bar introduction into the existing personal ground-tutorial workflow. */
final class NexGroundTutorialOffer {
    private static final String SPEC = "nex_gbTut";
    private static final String REF = "$nex_gbTut_ref";
    private static final String USED = "$nex_interactedWithGBTutBarEvent";
    private static final String OFFER = "nexGroundTutorial";
    private final SectorAPI sector;
    private final BiPredicate<String, String> docked;
    private final Map<String, String> visits = new HashMap<>();
    private final Map<String, Integer> marinesAtIlm = new HashMap<>();

    NexGroundTutorialOffer(SectorAPI sector, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.docked = docked;
    }

    static void advertise(InteractionDialogAPI dialog, Map<String, Object> message) {
        var panel = dialog == null ? null : dialog.getOptionPanel();
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var agent = target == null ? null : target.getActivePerson();
        if (panel == null || agent == null || agent.getFaction() == null
                || !Factions.PERSEAN.equals(agent.getFaction().getId()) || !Ranks.AGENT.equals(agent.getRankId())) return;
        if (panel.hasOption("nex_gbTut_barEventAccept")) message.put(OFFER, true);
    }

    void observe(String actor, Map<String, Object> message) {
        if (Boolean.TRUE.equals(message.get(OFFER)) && message.get("dockMarket") instanceof String market
                && !market.isBlank() && market.length() <= 160) visits.put(actor, market);
        else visits.remove(actor);
        if (NexMissionWork.GROUND_TUTORIAL_PORT.equals(message.get("dockMarket"))
                && message.get(NexMissionWork.TUTORIAL_MARINES) instanceof Number count
                && count.doubleValue() == count.intValue() && count.intValue() >= 0)
            marinesAtIlm.put(actor, count.intValue());
        else marinesAtIlm.remove(actor);
    }

    Integer marineCount(String actor) { return marinesAtIlm.get(actor); }

    CareerBoard.Card card(String actor) {
        var market = market(actor);
        return market == null ? null : CareerBoard.Card.of(NexMissionWork.GROUND_TUTORIAL, 10, "地面战斗教程",
                "在酒馆听取联盟特工的邀请", actor, market.getId(), "可接取", market.getId(),
                List.of(new CareerBoard.Choice("acceptTutorial", "接受地面战斗教程")));
    }

    private MarketAPI market(String actor) {
        String visited = visits.get(actor);
        var global = sector.getMemoryWithoutUpdate();
        if (visited == null || global == null || global.getBoolean(USED) || global.contains(REF)
                || global.getFloat("$daysSinceStart") <= 365f && !global.getBoolean("$isDevMode")
                || sector.getEconomy() == null || !docked.test(actor, visited)) return null;
        var market = sector.getEconomy().getMarket(visited);
        var fleet = CoopGuestMirrorHandle.current(actor);
        return NexMissionSite.current(market, sector) && !market.isHidden() && fleet != null && fleet.getBattle() == null
                && NativeCareerMissions.near(fleet, market.getPrimaryEntity()) && Nex_GBTutMission.isAllowed(market) ? market : null;
    }

    String accept(String actor, CareerBoard.Card shown, String choice, NexBarContracts.Accept accept) {
        if (!"acceptTutorial".equals(choice) || !shown.equals(card(actor))) return "原酒馆邀请、停靠或教程资格已变化";
        var market = market(actor);
        var global = sector.getMemoryWithoutUpdate();
        var manager = BarEventManager.getInstance();
        var spec = Global.getSettings().getMissionSpec(SPEC);
        var faction = sector.getFaction(Factions.INDEPENDENT);
        if (market == null || manager == null || faction == null || spec == null
                || !(spec.createMission() instanceof GroundBattleTutorial mission)) return "原生地面战斗教程暂不可用";
        var agent = faction.createRandomPerson();
        if (agent == null) return "原生酒馆特工暂不可用";
        agent.setFaction(Factions.PERSEAN);
        agent.setRankId(Ranks.AGENT);
        agent.setPostId(Ranks.POST_AGENT);
        agent.setMarket(market);
        mission.setPersonOverride(agent);
        mission.setGenRandom(new Random(manager.getSeed(null, agent, SPEC)));
        mission.createAndAbortIfFailed(market, false);
        if (mission.isMissionCreationAborted() || global.get(REF) != mission) return "原生教程或伊尔姆已变化";
        try {
            return accept.run(actor, mission, () -> {
                mission.accept(null, null);
                if (mission.getCurrentStage() == GroundBattleTutorial.Stage.START) global.set(USED, true);
            });
        } finally {
            if (mission.getCurrentStage() == null && !global.getBoolean(USED)) mission.abort();
        }
    }
}

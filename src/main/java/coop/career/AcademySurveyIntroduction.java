package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI.SurveyLevel;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAIntro2;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/** Binds the original survey interruption to one guest and one original data-core mission. */
final class AcademySurveyIntroduction {
    static final String CARD = "academy.survey.dataCore";
    static final String RETURN = "RETURN_SURVEY_CORE";
    private static final String SIGNAL = "academySurveySignal";
    private static final String REF = "$gaIntro2_ref";
    private static final String DONE = "$gaIntro2_completed";
    private static final int DATA_CORE_REWARD = 18000;
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final BiPredicate<String, String> docked;
    private final Map<String, String> discoveries = new HashMap<>();
    private final Map<String, String> carriers, handIns;

    AcademySurveyIntroduction(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.transfers = transfers;
        this.docked = docked;
        carriers = CareerBoard.table(sector.getPersistentData(), "academySurveyCoreHolders");
        handIns = CareerBoard.table(sector.getPersistentData(), "academySurveyCoreHandIns");
    }

    static void advertise(InteractionDialogAPI dialog, Map<String, Object> message) {
        var options = dialog == null ? null : dialog.getOptionPanel();
        if (options == null || !options.hasOption("gaIntro2_leaveWithCore")
                || !(dialog.getInteractionTarget() instanceof PlanetAPI planet)) return;
        String key = address(planet);
        if (key != null && !key.isBlank() && key.length() <= 200) message.put(SIGNAL, key);
    }

    static String address(PlanetAPI planet) {
        try { return CoopWorldIdentityRegistry.entityKey(planet); }
        catch (IllegalArgumentException unavailable) { return null; }
    }

    void observe(String player, Map<String, Object> message) {
        if (message.get(SIGNAL) instanceof String key && !key.isBlank() && key.length() <= 200)
            discoveries.put(player, key);
        else discoveries.remove(player);
    }

    List<CareerBoard.Card> cards(String player, CampaignFleetAPI fleet) {
        var site = surveySite(player, fleet);
        if (site != null) return List.of(CareerBoard.Card.of(CARD, 1, "回收银河学院数据核心",
                site.getName(), player, discoveries.get(player), "已发现", discoveries.get(player),
                List.of(new CareerBoard.Choice("RECOVER_SURVEY_CORE", "取回本次调查发现的数据核心"))));
        var mission = sector.getMemoryWithoutUpdate().get(REF);
        if (!(mission instanceof GAIntro2 intro) || intro.getCurrentStage() != GAIntro2.Stage.GO_TO_ACADEMY) return List.of();
        String id = NativeCareerMissions.savedIdentity(sector, intro);
        var station = sector.getEntityById(AcademyMainStory.STATION);
        if (id == null || !player.equals(carriers.get(id)) || handIns.containsKey(id) || station == null
                || !AcademyGateJourney.atPort(sector, docked, player, fleet, station.getMarket())) return List.of();
        return List.of(CareerBoard.Card.of(CARD, 1, "归还银河学院数据核心", station.getName(), player,
                station.getId(), "待交付", id, List.of(new CareerBoard.Choice(RETURN, "向学院归还调查取得的核心"))));
    }

    private PlanetAPI surveySite(String player, CampaignFleetAPI fleet) {
        String key = discoveries.get(player);
        var world = sector.getMemoryWithoutUpdate();
        if (key == null || fleet == null || !fleet.isAlive() || fleet.getBattle() != null
                || world.getBoolean("$gaIntro2found") || world.getBoolean(DONE) || world.contains(REF)) return null;
        if (!(CoopWorldIdentityRegistry.resolveEntity(sector, key) instanceof PlanetAPI planet)
                || !planet.isAlive() || planet.getMarket() == null || planet.getMarket().getSurveyLevel() == SurveyLevel.FULL
                || planet.hasTag(Tags.NOT_RANDOM_MISSION_TARGET) || !NativeCareerMissions.near(fleet, planet)) return null;
        var location = planet.getContainingLocation();
        return location != null && !location.hasTag(Tags.THEME_HIDDEN) && !location.hasTag(Tags.THEME_CORE) ? planet : null;
    }

    String execute(String player, CampaignFleetAPI fleet, CareerBoard.Card card, String choice,
                   BiConsumer<GAIntro2, String> register) {
        if (!cards(player, fleet).contains(card) || card.choices().stream().noneMatch(option -> option.id().equals(choice)))
            return "调查地点、数据核心或执行人已变化";
        var world = sector.getMemoryWithoutUpdate();
        if (RETURN.equals(choice)) {
            var mission = (GAIntro2) world.get(REF);
            String id = NativeCareerMissions.savedIdentity(sector, mission);
            if (id == null || handIns.putIfAbsent(id, player) != null) return "交付回执正在核对";
            resume(id, mission);
            return handIns.containsKey(id) ? "已登记归还，正在核对原任务和报酬" : "原版核心已归还，报酬已登记";
        }
        var site = surveySite(player, fleet);
        if (site == null) return "原调查地点已变化";
        var original = AcademyMainStory.create("gaIntro2", REF, GAIntro2.class, site.getMarket(), null, sector);
        if (original == null || original.getCurrentStage() != GAIntro2.Stage.GO_TO_ACADEMY) return "原生数据核心任务暂未生成";
        register.accept(original, player);
        String id = NativeCareerMissions.savedIdentity(sector, original);
        if (id == null) return "原任务归属正在核对";
        carriers.putIfAbsent(id, player);
        reserveTurnIn(original);
        world.set("$gaIntro2found", true);
        return "已回收数据核心，请前往加拉提亚学院归还";
    }

    void resume(String id, GAIntro2 mission) {
        if (carriers.containsKey(id) && id.equals(NativeCareerMissions.savedIdentity(sector, mission))) reserveTurnIn(mission);
        String player = handIns.get(id);
        if (player == null || !player.equals(carriers.get(id)) || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var global = sector.getMemoryWithoutUpdate();
        if (global.get(REF) == mission && mission.getCurrentStage() == GAIntro2.Stage.GO_TO_ACADEMY) {
            global.set(DONE, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() == GAIntro2.Stage.COMPLETED && mission.getResult() != null && mission.getResult().success
                && (mission.isEnding() || mission.isEnded())) {
            transfers.queue(new CareerTransfers.Effect(id + ".credits", player, "CREDITS", "", "", DATA_CORE_REWARD));
            global.set(DONE, true);
            handIns.remove(id, player);
        }
    }

    private void reserveTurnIn(GAIntro2 mission) {
        if (mission.getCurrentStage() != GAIntro2.Stage.GO_TO_ACADEMY || sector.getMemoryWithoutUpdate().get(REF) != mission) return;
        for (var marker : mission.getData(GAIntro2.Stage.GO_TO_ACADEMY).important) {
            if ("$gaIntro2_returnHere".equals(marker.flag) && marker.market != null && marker.memory != null
                    && marker.memory == marker.market.getMemoryWithoutUpdate()) {
                // Otherwise the host's ordinary Sebestyen greeting can close the guest's chapter.
                marker.memory.unset(marker.flag);
            }
        }
    }
}

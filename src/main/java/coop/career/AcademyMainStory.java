package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAIntro;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToBaird;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToSebestyen;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/** Accepts original Academy chapters on the host when the acting guest reaches the original port. */
final class AcademyMainStory {
    static final String CARD = "academy.main.contact";
    static final String INVITATION = "academy.main.invitation";
    private static final String BAR_OFFER = "academyInvitation";
    static final String STATION = "station_galatia_academy";
    private static final String DECLINE = "INTRO_DECLINE";
    private final SectorAPI sector;
    private final BiPredicate<String, String> docked;
    private final CareerTransfers transfers;
    private final Map<String, String> introductions;
    private final Map<String, String> invitationPorts = new HashMap<>();

    enum Chapter {
        INTRO("gaTTS", GATalkToSebestyen.class, People.BAIRD, "请求会见教务长并接受引介"),
        REPORT("gaTTS", GATalkToSebestyen.class, People.SEBESTYEN, "与塞贝斯蒂安会面"),
        BAIRD("gaTTB", GATalkToBaird.class, People.SEBESTYEN, "问塞贝斯蒂安拜尔德是否有委托"),
        ZIGGURAT("gaPZ", GAProjectZiggurat.class, People.BAIRD, "接受泽古拉特调查"),
        GATES("gaATG", GAAtTheGates.class, People.BAIRD, "接受星门之际");

        final String spec, ref, person, title;
        final Class<? extends BaseHubMission> type;

        Chapter(String spec, Class<? extends BaseHubMission> type, String person, String title) {
            this.spec = spec;
            this.ref = "$" + spec + "_ref";
            this.type = type;
            this.person = person;
            this.title = title;
        }
    }

    static void advertiseBar(InteractionDialogAPI dialog, Map<String, Object> message) {
        var options = dialog == null ? null : dialog.getOptionPanel();
        if (options != null && options.hasOption("goToGA_barEvent4")) message.put(BAR_OFFER, true);
    }

    void observeBar(String actor, Map<String, Object> report) {
        if (Boolean.TRUE.equals(report.get(BAR_OFFER)) && report.get("dockMarket") instanceof String port
                && !port.isBlank() && port.length() <= 160) invitationPorts.put(actor, port);
        else invitationPorts.remove(actor);
    }

    CareerBoard.Card barCard(String actor, CampaignFleetAPI fleet) {
        var port = invitationMarket(actor, fleet);
        return port == null ? null : CareerBoard.Card.of(INVITATION, 1, "银河学院的酒馆邀请",
                port.getName(), actor, port.getId(), "可接取", port.getId(),
                List.of(new CareerBoard.Choice("ACCEPT", "接受学者的学院邀请")));
    }

    private MarketAPI invitationMarket(String actor, CampaignFleetAPI fleet) {
        String market = invitationPorts.get(actor);
        var world = sector.getMemoryWithoutUpdate();
        var character = sector.getCharacterData();
        if (market == null || sector.getEconomy() == null || character == null || character.getMemoryWithoutUpdate() == null
                || character.getMemoryWithoutUpdate().getBoolean("$metBaird") || world.getBoolean("$isInTutorial")
                || world.getFloat("$daysSinceStart") <= 180 || world.getBoolean("$interactedWithGABarEvent")
                || world.contains("$gaIntro_ref") || world.contains("$gaTTS_ref") || fleet == null
                || !fleet.isAlive() || fleet.getBattle() != null) return null;
        var port = sector.getEconomy().getMarket(market);
        return port != null && !port.isHidden() && AcademyGateJourney.atPort(sector, docked, actor, fleet, port) ? port : null;
    }

    String acceptBar(String actor, CampaignFleetAPI fleet, CareerBoard.Card shown, String choice,
                     BiConsumer<BaseHubMission, String> register) {
        if (!"ACCEPT".equals(choice) || !shown.equals(barCard(actor, fleet))) return "当前原版酒馆邀请已变化";
        var mission = create("gaIntro", "$gaIntro_ref", GAIntro.class, invitationMarket(actor, fleet), null, sector);
        if (mission == null || mission.getCurrentStage() != GAIntro.Stage.GO_TO_ACADEMY)
            return "原生学院邀请暂未生成";
        register.accept(mission, actor);
        sector.getMemoryWithoutUpdate().set("$interactedWithGABarEvent", true);
        return "已接下学院邀请，请前往加拉提亚学院";
    }

    AcademyMainStory(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.transfers = transfers;
        this.docked = docked;
        introductions = CareerBoard.table(sector.getPersistentData(), "academyIntroductions");
    }

    private MarketAPI market() {
        var station = sector.getEntityById(STATION);
        return station == null ? null : station.getMarket();
    }

    private PersonAPI officer(MarketAPI market, String id) {
        var people = sector.getImportantPeople();
        var person = people == null ? null : people.getPerson(id);
        return person != null && person.getMarket() == market ? person : null;
    }

    // A standalone Academy can be attached to the station without an economy listing.
    // Keep this exception local to the introduction. Require the canonical object graph,
    // a fresh authenticated dock and the host's own fleet position.
    private boolean directReception(String actor, CampaignFleetAPI fleet, MarketAPI market) {
        if (market == null || !CoopKallichoreAction.ACADEMY_MARKET.equals(market.getId())
                || market.isInEconomy() || sector.getEconomy()==null) return false;
        var station=sector.getEntityById(STATION);
        var registered=sector.getEconomy().getMarket(market.getId());
        return station!=null && STATION.equals(station.getId()) && station.isAlive()
                && station.getMarket()==market && market.getPrimaryEntity()==station
                && (registered==null || registered==market)
                && docked.test(actor,market.getId()) && NativeCareerMissions.near(fleet,station);
    }

    private Chapter available(String actor, CampaignFleetAPI fleet) {
        var market = market();
        if (fleet==null || fleet.getBattle()!=null || !fleet.isAlive() || fleet.isDespawning()) return null;
        boolean regular=AcademyGateJourney.atPort(sector,docked,actor,fleet,market);
        if (!regular && !directReception(actor,fleet,market)) return null;
        var memory = sector.getMemoryWithoutUpdate();
        var local = market.getMemoryWithoutUpdate();
        if (memory == null || local == null) return null;
        if (memory.getBoolean("$isInTutorial")) return null;
        Chapter next = null;
        var character = sector.getCharacterData();
        boolean metSebestyen = character != null && character.getMemoryWithoutUpdate() != null
                && character.getMemoryWithoutUpdate().getBoolean("$metSebestyen");
        if (memory.getBoolean("$gaKA_missionCompleted") && memory.getBoolean("$gaFC_missionCompleted")) {
            next = continuation(memory);
        } else if (!local.getBoolean("$gaTTS_completed") && !metSebestyen) {
            Object meeting = memory.get(Chapter.INTRO.ref);
            if (meeting == null)
                next = Chapter.INTRO;
            else if (meeting instanceof GATalkToSebestyen intro
                    && intro.getCurrentStage() == GATalkToSebestyen.Stage.TALK_TO_SEBESTYEN
                    && !intro.isEnding() && !intro.isEnded()
                    && availableTo(actor, intro))
                next = Chapter.REPORT;
        } else if (memory.getBoolean("$asebSayBairdWantsToTalk") && !memory.contains(Chapter.BAIRD.ref)
                && !local.getBoolean("$gaTTB_completed") && !memory.contains("$gaKA_ref") && !memory.contains("$gaFC_ref")) {
            next = Chapter.BAIRD;
        }
        if (!regular && next!=Chapter.INTRO && next!=Chapter.REPORT) return null;
        return next != null && officer(market, next.person) != null ? next : null;
    }

    private static Chapter continuation(MemoryAPI memory) {
        if (memory.getBoolean(GAProjectZiggurat.SCANNED_ZIGGURAT)) {
            // Vanilla also allows a scan done independently of the project. An accepted project
            // clears this flag until its debrief; an interrupted scan must not open the next chapter.
            if (memory.contains(Chapter.ZIGGURAT.ref) && !memory.getBoolean("$gaPZ_missionCompleted")) return null;
            return chapterUnstarted(memory, Chapter.GATES) ? Chapter.GATES : null;
        }
        return !memory.getBoolean("$defeatedZiggurat") && chapterUnstarted(memory, Chapter.ZIGGURAT)
                ? Chapter.ZIGGURAT : null;
    }

    private static boolean chapterUnstarted(MemoryAPI memory, Chapter chapter) {
        String prefix = "$" + chapter.spec + "_";
        return !memory.contains(chapter.ref) && !memory.getBoolean(prefix + "inProgress")
                && !memory.getBoolean(prefix + "missionGiven") && !memory.getBoolean(prefix + "missionCompleted");
    }

    private boolean availableTo(String actor, BaseHubMission mission) {
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        return id == null || actor.equals(CareerBoard.table(sector.getPersistentData(), "owners").getOrDefault(id, actor));
    }

    CareerBoard.Card card(String actor, CampaignFleetAPI fleet) {
        var next = available(actor, fleet);
        if (next == null) return null;
        var accepted = new CareerBoard.Choice(next.name(), next.title);
        var choices = next == Chapter.INTRO ? List.of(accepted, new CareerBoard.Choice(DECLINE, "暂不答应，保留学院联络")) : List.of(accepted);
        return CareerBoard.Card.of(CARD, 1, "银河学院 · 主线", "加拉提亚学院的原生剧情联系人", actor,
                market().getId(), "可接续", next.name(), choices);
    }

    String execute(String actor, CampaignFleetAPI fleet, CareerBoard.Card offered, String choice,
                   BiConsumer<BaseHubMission, String> register) {
        var current = card(actor, fleet);
        if (current == null || !Objects.equals(current, offered)
                || current.choices().stream().noneMatch(option -> option.id().equals(choice)))
            return "学院停靠、原生任务或可用对话已变化";
        boolean declined = DECLINE.equals(choice);
        var chapter = declined ? Chapter.INTRO : Chapter.valueOf(choice);
        var market = market();
        var memory = sector.getMemoryWithoutUpdate();
        if (chapter == Chapter.REPORT) {
            var mission = (GATalkToSebestyen) memory.get(chapter.ref);
            register.accept(mission, actor);
            String id = NativeCareerMissions.savedIdentity(sector, mission);
            var person = officer(market, People.SEBESTYEN);
            if (id == null || person.getFaction() == null || person.getMemoryWithoutUpdate() == null
                    || PersonalStoryStanding.payload(person, person.getFaction().getId(), .10f, RepLevel.COOPERATIVE) == null)
                return "学院会谈缺少原生联系人记录";
            var previous = introductions.putIfAbsent(id, actor);
            if (previous != null && !actor.equals(previous)) return "学院会谈执行人已变化";
            market.getMemoryWithoutUpdate().set("$gaTTS_completed", true);
            mission.checkStageChangesAndTriggers(null, null);
            finishIntroduction(id, mission);
            return introductions.containsKey(id) ? "会谈已登记，等待学院原生结果核对"
                    : "已与塞贝斯蒂安会面，可以在学院查询原生委托";
        }
        var mission = create(chapter.spec, chapter.ref, chapter.type, market, officer(market, chapter.person), sector);
        if (mission == null) return "原生任务暂无法生成，请重新查看学院的任务";
        register.accept(mission, actor);
        switch (chapter) {
            case INTRO -> {
                var station = market.getPrimaryEntity();
                if (station != null && station.getMemoryWithoutUpdate() != null)
                    station.getMemoryWithoutUpdate().set(declined ? "$declinedProvost" : "$acceptedProvost", true);
                market.getMemoryWithoutUpdate().set("$gaIntro_completed", true);
                var character = sector.getCharacterData();
                if (character != null && character.getMemoryWithoutUpdate() != null)
                    character.getMemoryWithoutUpdate().set("$metBaird", true);
                if (memory.get("$gaIntro_ref") instanceof BaseHubMission invitation)
                    invitation.checkStageChangesAndTriggers(null, null);
                reveal(market, People.BAIRD);
                reveal(market, People.SEBESTYEN);
            }
            case BAIRD -> memory.set("$bairdWillTalk", true);
            case ZIGGURAT, GATES -> memory.set("$" + chapter.spec + "_missionGiven", true);
            default -> throw new IllegalStateException("Unexpected Academy action");
        }
        return "已接取学院原生剧情";
    }

    void finishIntroduction(String id, GATalkToSebestyen mission) {
        String actor = introductions.get(id);
        if (actor == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var market = market();
        if (market == null) return;
        var person = officer(market, People.SEBESTYEN);
        if (person == null || person.getFaction() == null || person.getMemoryWithoutUpdate() == null) return;
        if (mission.getCurrentStage() == GATalkToSebestyen.Stage.TALK_TO_SEBESTYEN
                && sector.getMemoryWithoutUpdate().get(Chapter.REPORT.ref) == mission
                && market.getMemoryWithoutUpdate().getBoolean("$gaTTS_completed"))
            mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != GATalkToSebestyen.Stage.COMPLETED || mission.getResult() == null
                || !mission.getResult().success || !(mission.isEnding() || mission.isEnded())) return;
        market.getMemoryWithoutUpdate().set("$gaTTS_completed", true);
        person.getMemoryWithoutUpdate().set("$metAlready", true);
        var character = sector.getCharacterData();
        if (character != null && character.getMemoryWithoutUpdate() != null)
            character.getMemoryWithoutUpdate().set("$metSebestyen", true);
        PersonalStoryStanding.queue(transfers, id, actor, person, person.getFaction().getId(), .10f, RepLevel.COOPERATIVE, 0);
        AcademyReception.completed(sector,actor,id);
        introductions.remove(id, actor);
    }

    private void reveal(MarketAPI market, String id) {
        var directory = market.getCommDirectory();
        var entry = directory == null ? null : directory.getEntryForPerson(id);
        if (entry != null) entry.setHidden(false);
    }

    static <T extends BaseHubMission> T create(String specId, String reference, Class<T> type, MarketAPI market,
                                               PersonAPI person, SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        Object existing = memory.get(reference);
        if (existing != null) {
            if (!type.isInstance(existing)) return null;
            T mission = type.cast(existing);
            if (mission.getCurrentStage() != null) return mission;
            mission.abort();
            if (memory.get(reference) != null) return null;
        }
        var settings = Global.getSettings();
        var manager = BarEventManager.getInstance();
        if (settings == null || manager == null) return null;
        var spec = settings.getMissionSpec(specId);
        var candidate = spec == null ? null : spec.createMission();
        if (!type.isInstance(candidate)) return null;
        // Reuse the exact native generator, including its mission-site selection and prerequisites.
        T mission = type.cast(candidate);
        long seed = manager.getSeed(null, null, "");
        if (person != null) {
            var personMemory = person.getMemoryWithoutUpdate();
            if (personMemory == null) return null;
            String seedKey = "$beginMission_seedExtra";
            seed = manager.getSeed(null, person, personMemory.getString(seedKey));
            personMemory.set(seedKey, Long.toString(seed));
            mission.setPersonOverride(person);
        }
        mission.setGenRandom(new Random(seed));
        mission.createAndAbortIfFailed(market, false);
        if (mission.isMissionCreationAborted() || memory.get(reference) != mission) return null;
        mission.accept(null, null);
        return mission.getCurrentStage() == null ? null : mission;
    }
}

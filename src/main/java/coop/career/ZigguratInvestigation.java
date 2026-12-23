package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** The original contacts and relay leading the assigned investigator to the Black Site. */
record ZigguratInvestigation(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
    static final String REF = "$gaPZ_ref";
    static final String PREFIX = "ZIGGURAT_INVESTIGATION.";
    private static final String CULANN_MARKER = "$gaPZ_culannAdmin";
    private static final String CULANN_TIP = "$gaPZ_pointedToCulannAdmin";
    private static final String CALLISTO = "$gaPZ_talkToCallisto";
    private static final String RELAY = "$gaPZ_goToRelaySystem";
    private static final String WELL = "$gaPZ_goToWell";
    private static final VarHandle CULANN_PRICE = priceField();
    private static final Set<String> NATIVE_OPTIONS = Set.of("gaPZ_gargKelise1", "gaPZ_arroyoAskKelise2a",
            "gaPZ_arroyoAskKelise2b", "gaPZ_arroyoAskKelise2c", "gaPZ_returnArroyo4", "gaPZ_keliseBarEvent1",
            "gaPZ_adminAstraia4a", "gaPZ_adminAstraia7", "gaPZ_calHamatsu", "gaPZ_calHamatsu6", "gaPZ_investigateRelay3",
            "gaPZSellFakes3", "gaPZSellFakes3c", "gaPZSellFakes1b", "gaPZSellFakes2",
            "gaPZ_return5", "gaPZ_return6", "gaPZ_return7");

    static boolean handlesNative(String option) { return option != null && NATIVE_OPTIONS.contains(option); }

    List<CareerBoard.Choice> choices(String id, GAProjectZiggurat mission, String actor, CampaignFleetAPI fleet) {
        var global = sector.getMemoryWithoutUpdate();
        if (global.get(REF) != mission || mission.isEnding() || mission.isEnded() || pending(id)
                || !(mission.getCurrentStage() instanceof Stage stage)
                || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null) return List.of();
        var choices = new ArrayList<CareerBoard.Choice>();
        switch (stage) {
            case GET_KELISE_LEAD -> {
                if (atContact(People.GARGOYLE, actor, fleet)) add(choices, "GARGOYLE", "向石像鬼打听凯莉丝·阿斯特莱亚");
                if (atContact(People.ARROYO, actor, fleet)) add(choices, "ARROYO", "向阿罗约接收伪造的通讯档案");
                if (!global.getBoolean(CULANN_TIP) && atHybrasilBar(actor, fleet))
                    add(choices, "BAR", "在海布拉希尔的酒馆打听凯莉丝·阿斯特莱亚");
                int price = originalPrice(mission);
                if (price > 0 && atCulannAdministrator(mission, actor, fleet))
                    add(choices, "CULANN." + price, "向库兰铸造厂管理员支付 " + price + " 信用点，取得人事档案");
            }
            case SOLD_BLACKMAIL_MATERIAL -> {
                if (atContact(People.ARROYO, actor, fleet)) add(choices, "RETURN_ARROYO", "向阿罗约取得哈马松号及易卜拉欣的线索");
            }
            case TALK_TO_CALLISTO -> {
                if (atContact(People.IBRAHIM, actor, fleet)) add(choices, "CALLISTO", "向易卜拉欣取得哈马松号的航线和改装图");
            }
            case GO_TO_RELAY_SYSTEM -> {
                var relay = relay(mission);
                if (relay != null && NativeCareerMissions.near(fleet, relay) && !hostileNearby(fleet))
                    add(choices, "RELAY." + CareerBoard.hash(relay.getId()), "调查原隐蔽中继，取得黑站航点");
            }
            default -> { }
        }
        return choices;
    }

    boolean choose(String id, GAProjectZiggurat mission, String actor, CampaignFleetAPI fleet, String choice) {
        if (choices(id, mission, actor, fleet).stream().noneMatch(candidate -> candidate.id().equals(choice))) return false;
        String action = choice.substring(PREFIX.length());
        if (action.startsWith("CULANN.")) {
            var order = new Bribe("ziggurat-culann." + UUID.randomUUID(), actor, originalPrice(mission), false);
            if (!transfers.canQueue(order.fee())) return false;
            bribes().put(id, order.encode());
            transfers.queue(order.fee());
            return true;
        }
        if (action.startsWith("RELAY.")) return advance(mission, WELL, Stage.GO_TO_NASCENT_WELL);
        return switch (action) {
            case "GARGOYLE" -> NativeIndependentStory.call(mission, "makeArroyoImportant");
            case "BAR" -> {
                if (!NativeIndependentStory.call(mission, "makeCulannAdminImportant")) yield false;
                sector.getMemoryWithoutUpdate().set(CULANN_TIP, true);
                yield true;
            }
            case "ARROYO" -> advance(mission, "$gaPZ_sellBlackmail", Stage.SELL_BLACKMAIL_MATERIAL);
            case "RETURN_ARROYO" -> {
                if (!advance(mission, CALLISTO, Stage.TALK_TO_CALLISTO)) yield false;
                transfers.queue(new CareerTransfers.Effect(id + ".ziggurat.arroyo", actor,
                        CoopKallichoreAction.CONTACT_EFFECT, People.ARROYO, "", 1));
                yield true;
            }
            case "CALLISTO" -> {
                sector.getMemoryWithoutUpdate().set("$metCallisto", true);
                yield advance(mission, RELAY, Stage.GO_TO_RELAY_SYSTEM);
            }
            default -> false;
        };
    }

    private boolean advance(GAProjectZiggurat mission, String flag, Stage target) {
        sector.getMemoryWithoutUpdate().set(flag, true);
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == target;
    }

    void resume(String id, GAProjectZiggurat mission) {
        var order = read(id);
        if (order == null) return;
        String payment = transfers.status(order.fee().id());
        if ("PENDING".equals(payment)) {
            transfers.queue(order.fee());
        } else if ("REFUSED".equals(payment)) {
            bribes().remove(id);
        } else if ("APPLIED".equals(payment)) {
            var global = sector.getMemoryWithoutUpdate();
            if (!order.advancing() && (global.get(REF) != mission || mission.isEnding()
                    || mission.getCurrentStage() != Stage.GET_KELISE_LEAD || order.price() != originalPrice(mission))) {
                var refund = new CareerTransfers.Effect(order.id() + ".refund", order.actor(), "CREDITS", "", "", order.price());
                transfers.queue(refund);
                bribes().remove(id);
                return;
            }
            if (global.get(REF) == mission && !mission.isEnding() && mission.getCurrentStage() == Stage.GET_KELISE_LEAD) {
                bribes().put(id, new Bribe(order.id(), order.actor(), order.price(), true).encode());
                advance(mission, CALLISTO, Stage.TALK_TO_CALLISTO);
            }
            if (global.getBoolean(CALLISTO) && mission.getCurrentStage() instanceof Stage stage
                    && stage.ordinal() >= Stage.TALK_TO_CALLISTO.ordinal()) bribes().remove(id);
        }
    }

    boolean reviewable(String id, String actor) {
        var order = read(id);
        return order != null && actor.equals(order.actor()) && "REVIEW".equals(transfers.status(order.fee().id()));
    }

    void recheck(String id, GAProjectZiggurat mission) {
        var order = read(id);
        if (order != null && transfers.recheck(order.fee())) resume(id, mission);
    }

    boolean pending(String id) { return bribes().containsKey(id); }

    private record Bribe(String id, String actor, int price, boolean advancing) {
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(id + ".fee", actor, "CREDITS", "", "", -price); }
        String encode() { return json(List.of(id, actor, price, advancing ? "ADVANCING" : "FEE")); }
    }

    private Map<String, String> bribes() { return CareerBoard.table(sector.getPersistentData(), "zigguratCulann"); }

    private Bribe read(String id) {
        String raw = bribes().get(id);
        if (raw == null) return null;
        var row = (List<?>) CoopJson.parse(raw);
        return new Bribe((String) row.get(0), (String) row.get(1), ((Number) row.get(2)).intValue(),
                "ADVANCING".equals(row.get(3)));
    }

    private boolean atContact(String contact, String actor, CampaignFleetAPI fleet) {
        var people = sector.getImportantPeople();
        var person = people == null ? null : people.getPerson(contact);
        return person != null && atContact(person, actor, fleet);
    }

    private boolean atContact(PersonAPI person, String actor, CampaignFleetAPI fleet) {
        var market = person.getMarket();
        if (!AcademyGateJourney.atPort(sector, docked, actor, fleet, market)) return false;
        var directory = market.getCommDirectory();
        var entry = directory == null ? null : directory.getEntryForPerson(person);
        return entry != null && !entry.isHidden();
    }

    private boolean atCulannAdministrator(GAProjectZiggurat mission, String actor, CampaignFleetAPI fleet) {
        var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket("culann");
        if (market == null || !AcademyGateJourney.atPort(sector, docked, actor, fleet, market)) return false;
        var admin = mission.getPersonAtMarketPost(market, Ranks.POST_ADMINISTRATOR);
        return admin != null && admin.getMemoryWithoutUpdate().getBoolean(CULANN_MARKER) && atContact(admin, actor, fleet);
    }

    private boolean atHybrasilBar(String actor, CampaignFleetAPI fleet) {
        return fleet.getStarSystem() != null && "hybrasil".equals(fleet.getStarSystem().getId()) && sector.getEconomy() != null
                && sector.getEconomy().getMarketsCopy().stream().filter(market -> Factions.TRITACHYON.equals(market.getFactionId()))
                .anyMatch(market -> AcademyGateJourney.atPort(sector, docked, actor, fleet, market));
    }

    private SectorEntityToken relay(GAProjectZiggurat mission) {
        return mission.getData(Stage.GO_TO_RELAY_SYSTEM).important.stream()
                .filter(marker -> "$gaPZ_relayImportant".equals(marker.flag)).map(marker -> marker.entity)
                .filter(site -> site != null && site.isAlive() && sector.getEntityById(site.getId()) == site
                        && site.getMemoryWithoutUpdate().getBoolean("$gaPZ_relayImportant")).findFirst().orElse(null);
    }

    private static boolean hostileNearby(CampaignFleetAPI actor) {
        for (var fleet : actor.getContainingLocation().getFleets()) {
            if (fleet == actor || fleet.getAI() == null || fleet.getFaction().isPlayerFaction() || fleet.isStationMode()
                    || !fleet.isHostileTo(actor) || fleet.getBattle() != null || Misc.isInsignificant(fleet)
                    || actor.getVisibilityLevelTo(fleet) == SectorEntityToken.VisibilityLevel.NONE
                    || fleet.isEmpty() || Misc.getDistance(actor, fleet) > 1500f) continue;
            if (!(fleet.getAI() instanceof ModularFleetAIAPI ai) || ai.getTacticalModule() == null
                    || !ai.getTacticalModule().isFleeing() && !ai.getTacticalModule().isMaintainingContact()
                    && !ai.getTacticalModule().isStandingDown()) return true;
        }
        return false;
    }

    private static void add(List<CareerBoard.Choice> choices, String action, String label) {
        choices.add(new CareerBoard.Choice(PREFIX + action, label));
    }

    private static int originalPrice(GAProjectZiggurat mission) {
        int price = CULANN_PRICE == null ? 0 : (int) CULANN_PRICE.get(mission);
        return price >= 20_000 && price <= 30_000 ? price : 0;
    }

    private static VarHandle priceField() {
        try {
            return MethodHandles.privateLookupIn(GAProjectZiggurat.class, MethodHandles.lookup())
                    .findVarHandle(GAProjectZiggurat.class, "culannBribe", int.class);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }
}

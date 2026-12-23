package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** The original negotiated route through Kanta's Den and Cotton's meeting on Epiphany. */
record AcademyKantaJourney(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
    static final String PREFIX = "ACADEMY_KANTA.";
    static final String KANTA = "kantas_den";
    static final String EPIPHANY = "epiphany";
    static final String DECLINE = PREFIX + "DECLINE";
    static final String TEA = PREFIX + "MEET_TEA";
    static final String AIRLOCK = PREFIX + "DEPART_AIRLOCK";
    static final String ACTOR_FACT = "ACADEMY_KANTA_ACTOR_FACT";
    private static final String REF = "$gaATG_ref";
    private static final String WORKING = "$gaATG_workingForKanta";
    private static final String LOOKING = "$gaATG_findingLoke";
    private static final String FOUND_LOKE = "$gaATG_foundLoke";
    private static final String FOUND_ZAL = "$gaATG_foundZal";

    private enum Step {
        PACT(KANTA, Stage.TALK_TO_KANTA, Stage.FINDING_LOKE, "出示库鲁兹的信物，接受坎塔寻找洛克的条件"),
        ARRANGE(EPIPHANY, Stage.FINDING_LOKE, Stage.FINDING_LOKE, "请港口联系人在酒馆安排与科顿会面"),
        MEET(EPIPHANY, Stage.FINDING_LOKE, Stage.RETURN_TO_KANTA, "在茶室见科顿，接回克隆人洛克"),
        DEPART(KANTA, Stage.RETURN_TO_KANTA, Stage.GO_TO_MAGEC_GATE, "带扎尔登舰，让洛克携生存装备离船，前往 Magec 星门");

        final String market;
        final Stage before;
        final Stage after;
        final String label;

        Step(String market, Stage before, Stage after, String label) {
            this.market = market;
            this.before = before;
            this.after = after;
            this.label = label;
        }

        String option() { return PREFIX + name(); }
    }

    private static Step step(String action) {
        if (DECLINE.equals(action)) return Step.ARRANGE;
        if (TEA.equals(action)) return Step.MEET;
        if (AIRLOCK.equals(action)) return Step.DEPART;
        for (var step : Step.values()) if (step.option().equals(action)) return step;
        return null;
    }

    static boolean fits(String action, SectorEntityToken target, boolean bar) {
        var market = target == null ? null : target.getMarket();
        if (market == null || market.getPrimaryEntity() != target) return false;
        var step = step(action);
        return step != null && step.market.equals(market.getId()) && (!bar || step == Step.MEET);
    }

    static boolean barChoice(String action) { return step(action) == Step.MEET; }

    List<CareerBoard.Choice> choices(String id, GAAtTheGates mission, String actor, CampaignFleetAPI fleet) {
        var available = available(id, mission, actor, fleet);
        if (available == null) return List.of();
        var normal = new CareerBoard.Choice(available.option(), available.label);
        return switch (available) {
            case ARRANGE -> List.of(normal, new CareerBoard.Choice(DECLINE, "暂不安排与科顿的会面"));
            case MEET -> List.of(normal, new CareerBoard.Choice(TEA, "与科顿握手并坐下喝茶，再接回洛克"));
            case DEPART -> List.of(normal, new CareerBoard.Choice(AIRLOCK, "让扎尔登舰，将未穿生存装备的洛克推出气闸"));
            default -> List.of(normal);
        };
    }

    boolean choose(String id, GAAtTheGates mission, String actor, CampaignFleetAPI fleet, String action) {
        var step = available(id, mission, actor, fleet);
        if (step == null || step != step(action)) return false;
        if (DECLINE.equals(action)) return true;
        var standing = standing(id, step, actor, action);
        if (standing == null || standing.stream().anyMatch(effect -> !transfers.canQueue(effect))) return false;
        String key = key(id, step);
        var decision = Map.of("actor", actor, "action", action, "standing", standing.stream().map(CareerTransfers.Effect::wire).toList());
        if (journal().putIfAbsent(key, json(decision)) != null) return false;
        resume(id, mission, actor);
        return true;
    }

    void resume(String id, GAAtTheGates mission, String owner) {
        if (sector.getMemoryWithoutUpdate().get(REF) != mission || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        for (var step : Step.values()) {
            String key = key(id, step);
            String raw = journal().get(key);
            if (raw == null || raw.startsWith("COMMITTED:")) continue;
            var row = CoopJson.parseObject(raw);
            if (!owner.equals(row.get("actor"))) continue;
            var action = (String) row.getOrDefault("action", step.option());
            if (mission.getCurrentStage() == step.before && !apply(mission, step, action)) continue;
            if (mission.getCurrentStage() != step.after) continue;
            if (AIRLOCK.equals(action)) HamatsuKantaProtection.revoke(sector, owner);
            for (var value : (List<?>) row.get("standing")) {
                var effect = CareerTransfers.Effect.parse(CoopJson.parseObject(json(value)));
                transfers.queue(effect);
            }
            journal().put(key, "COMMITTED:" + owner);
        }
    }

    boolean pending(String id) {
        for (var step : Step.values()) {
            String raw = journal().get(key(id, step));
            if (raw != null && !raw.startsWith("COMMITTED:")) return true;
        }
        return false;
    }

    private Step available(String id, GAAtTheGates mission, String actor, CampaignFleetAPI fleet) {
        if (!id.equals(NativeCareerMissions.savedIdentity(sector, mission)) || sector.getMemoryWithoutUpdate().get(REF) != mission
                || !actor.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id))
                || mission.isEnding() || mission.isEnded() || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null) return null;
        for (var step : Step.values()) {
            if (mission.getCurrentStage() != step.before || journal().containsKey(key(id, step)) || !ready(mission, id, step)) continue;
            var market = originalMarket(mission, step);
            if (market == null || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())) continue;
            if (EPIPHANY.equals(step.market) && !docked.test(actor, step.market)) continue;
            if (KANTA.equals(step.market) && sector.getEntityById(KANTA) != market.getPrimaryEntity()) continue;
            return step;
        }
        return null;
    }

    private boolean ready(GAAtTheGates mission, String id, Step step) {
        var memory = sector.getMemoryWithoutUpdate();
        return switch (step) {
            case PACT -> memory.getBoolean("$gaATG_gotKantaToken") && !memory.getBoolean(FOUND_LOKE) && !memory.getBoolean(FOUND_ZAL);
            case ARRANGE -> memory.getBoolean(LOOKING) && !memory.getBoolean(FOUND_LOKE) && person(People.COTTON) != null;
            case MEET -> memory.getBoolean(LOOKING) && !memory.getBoolean(FOUND_LOKE)
                    && journal().getOrDefault(key(id, Step.ARRANGE), "").startsWith("COMMITTED:")
                    && meetingArranged(mission)
                    && person(People.COTTON) != null && person(People.CLONE_LOKE) != null;
            case DEPART -> memory.getBoolean(FOUND_LOKE) && !memory.getBoolean(FOUND_ZAL)
                    && AcademyMagecPassage.canPrepareDeparture(sector, mission);
        };
    }

    private MarketAPI originalMarket(GAAtTheGates mission, Step step) {
        if (sector.getEconomy() == null) return null;
        var market = sector.getEconomy().getMarket(step.market);
        if (market == null || !market.isInEconomy() || market.getPrimaryEntity() == null || !market.getPrimaryEntity().isAlive()) return null;
        if (KANTA.equals(step.market) && (person(People.KANTA) == null || person(People.KANTA).getMarket() != market)) return null;
        return mission.getData(step.before).important.stream().anyMatch(mark -> mark.market == market) ? market : null;
    }

    private boolean meetingArranged(GAAtTheGates mission) {
        var site = originalMarket(mission, Step.MEET);
        return site != null && site.getPrimaryEntity().getMemoryWithoutUpdate().getBoolean("$setUpCottonMeeting");
    }

    private boolean apply(GAAtTheGates mission, Step step, String action) {
        var market = originalMarket(mission, step);
        if (market == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        switch (step) {
            case PACT -> {
                memory.unset("$gaATG_getMissionFromCoureuse");
                memory.set(WORKING, true);
                memory.set(LOOKING, true);
                memory.set("$bairdWillTalk", true);
                market.getMemoryWithoutUpdate().unset("$gotPermissionToLandFromSK");
            }
            case ARRANGE -> market.getPrimaryEntity().getMemoryWithoutUpdate().set("$setUpCottonMeeting", true);
            case MEET -> {
                market.getPrimaryEntity().getMemoryWithoutUpdate().unset("$setUpCottonMeeting");
                memory.unset(LOOKING);
                memory.set(FOUND_LOKE, true);
            }
            case DEPART -> {
                if (!AcademyMagecPassage.prepareDeparture(sector, mission)) return false;
                if (AIRLOCK.equals(action)) memory.set("$murderedCloneLoke", true);
                memory.unset(WORKING);
                memory.set("$gaATG_returnedLoke", true);
                memory.set(FOUND_ZAL, true);
            }
        }
        if (step.before != step.after) mission.checkStageChangesAndTriggers(null, null);
        return true;
    }

    private List<CareerTransfers.Effect> standing(String id, Step step, String actor, String action) {
        if (step == Step.ARRANGE) return List.of();
        var effects = new ArrayList<CareerTransfers.Effect>();
        String tx = CareerBoard.hash(key(id, step));
        if (step == Step.PACT) {
            String payload = PersonalStoryStanding.payload(null, Factions.PIRATES, -.05f, RepLevel.VENGEFUL);
            effects.add(new CareerTransfers.Effect(tx + ".storyrep.0", actor, PersonalStoryStanding.KIND, "", payload, 1));
        } else if (step == Step.MEET) {
            if (!TEA.equals(action)) return List.of();
            var cotton = person(People.COTTON);
            if (cotton == null || cotton.getFaction() == null) return null;
            String gain = PersonalStoryStanding.payload(cotton, cotton.getFaction().getId(), .01f, RepLevel.COOPERATIVE);
            if (gain == null) return null;
            effects.add(new CareerTransfers.Effect(tx + ".storyrep.0", actor, PersonalStoryStanding.KIND, "", gain, 1));
            effects.add(new CareerTransfers.Effect(tx + ".storyrep.1", actor, PersonalStoryStanding.KIND, "", gain, 1));
            effects.add(new CareerTransfers.Effect(tx + ".kantafact", actor, ACTOR_FACT, "", "tea", 1));
        } else return departureStanding(sector, tx, actor, AIRLOCK.equals(action));
        return effects;
    }

    static List<CareerTransfers.Effect> departureStanding(SectorAPI sector, String tx, String actor, boolean airlock) {
        var people = sector.getImportantPeople();
        var kanta = people == null ? null : people.getPerson(People.KANTA);
        var zal = people == null ? null : people.getPerson(People.ZAL);
        if (kanta == null || zal == null || kanta.getFaction() == null || zal.getFaction() == null) return null;
        String loss = PersonalStoryStanding.payload(kanta, kanta.getFaction().getId(), -.20f, RepLevel.VENGEFUL);
        String gain = PersonalStoryStanding.payload(zal, zal.getFaction().getId(), .20f, RepLevel.COOPERATIVE);
        if (loss == null || gain == null) return null;
        var effects = new ArrayList<CareerTransfers.Effect>(4);
        effects.add(new CareerTransfers.Effect(tx + ".storyrep.0", actor, PersonalStoryStanding.KIND, "", loss, 1));
        effects.add(new CareerTransfers.Effect(tx + ".storyrep.1", actor, PersonalStoryStanding.KIND, "", gain, 1));
        if (airlock) {
            String furtherLoss = PersonalStoryStanding.payload(kanta, kanta.getFaction().getId(), -1f, RepLevel.VENGEFUL);
            if (furtherLoss == null) return null;
            effects.add(new CareerTransfers.Effect(tx + ".storyrep.2", actor, PersonalStoryStanding.KIND, "", furtherLoss, 1));
            effects.add(new CareerTransfers.Effect(tx + ".kantafact", actor, ACTOR_FACT, "", "airlock", 1));
        }
        return effects;
    }

    static boolean validFact(String id, String item, String payload, int quantity) {
        return quantity == 1 && item.isEmpty() && List.of("tea", "airlock").contains(payload) && id.matches("[a-f0-9-]{36}\\.kantafact");
    }

    static String applyFact(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getCharacterData() == null) return "WAIT";
        var memory = sector.getCharacterData().getMemoryWithoutUpdate();
        if (memory == null || sector.getMemoryWithoutUpdate() == null) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) return hash.equals(previous) ? "APPLIED" : "REVIEW";
        if ("tea".equals(effect.payload())) {
            memory.set("$metBrotherCotton", true);
            memory.set("$satWithCottonCount", memory.getInt("$satWithCottonCount") + 1);
        } else {
            sector.getMemoryWithoutUpdate().set("$murderedCloneLoke", true);
            if (memory.getBoolean(KantaCMD.KANTA_PROTECTION)) {
                Misc.incrUntrustwortyCount();
                memory.unset(KantaCMD.KANTA_PROTECTION);
            }
        }
        receipts.put(effect.id(), hash);
        return "APPLIED";
    }

    private PersonAPI person(String id) {
        return sector.getImportantPeople() == null ? null : sector.getImportantPeople().getPerson(id);
    }

    private static String key(String mission, Step step) { return mission + "." + step.name(); }

    private Map<String, String> journal() { return CareerBoard.table(sector.getPersistentData(), "academyKantaJourney"); }
}

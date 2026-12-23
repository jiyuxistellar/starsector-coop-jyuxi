package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Guest outcomes for the original Academy outpost, with personal fees and rewards. */
final class AcademyOutpostParley {
    static final String REF = "$gaOp_ref";
    static final String EFFECT = "ACADEMY_OUTPOST_PARLEY";
    private static final String CHOICE = "MISSION_FIELD.gaOp.parley.";
    private static final String RETURN = "$gaOp_needToReturn";
    private static final String COMMITTED = "$coop_gaOp_parley";
    private static final String SURRENDER = "gaOp_negConvince";
    private static final String STRIKE = "gaOp_strikeConfirm";
    private static final String REFUND = "refund";
    private static final Map<String, Integer> EXCHANGE = Map.of(
            Commodities.SUPPLIES, 10, Commodities.FUEL, 30, Commodities.HEAVY_MACHINERY, 5);
    private static final List<String> ETHOS = List.of("$ethosAntiAI", "$ethosRuthless");

    private enum Answer {
        EXCHANGE_GOODS("gaOp_negAccept1", "交出 10 补给、30 燃料和 5 重型机械，换回研究员"),
        CONVINCE(SURRENDER, "用 1 故事点劝降 AI，获得一个贝塔核心"),
        BOMBARD(STRIKE, "轰炸前哨并返院汇报"),
        BOARD("gaOp_raid1", "派穿梭机救援（至少 5 名陆战队员）");

        final String option;
        final String label;

        Answer(String option, String label) {
            this.option = option;
            this.label = label;
        }
    }

    private record Attempt(String actor, String site, String token, Answer answer, String phase) {
        Attempt with(String next) { return new Attempt(actor, site, token, answer, next); }
        CareerTransfers.Effect effect(String suffix, String option, int count) {
            return new CareerTransfers.Effect(token + "." + suffix, actor, EFFECT, option, site, count);
        }
        CareerTransfers.Effect fee() {
            return effect("fee", answer.option, answer == Answer.BOARD ? 5 : -1);
        }
        String wire() {
            return json(Map.of("actor", actor, "site", site, "token", token, "answer", answer.name(), "phase", phase));
        }
        static Attempt read(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Attempt((String) data.get("actor"), (String) data.get("site"), (String) data.get("token"),
                    Answer.valueOf((String) data.get("answer")), (String) data.get("phase"));
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> attempts;

    AcademyOutpostParley(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        attempts = CareerBoard.table(sector.getPersistentData(), "academyOutpostParleys");
    }

    static boolean nativeOption(String option) { return option != null && option.startsWith("gaOp_"); }
    static boolean isChoice(String choice) { return choice.startsWith(CHOICE); }
    boolean pending(String id) { return attempts.containsKey(id); }

    private String site(String id, GAOutpost mission, SectorEntityToken target) {
        if (sector.getMemoryWithoutUpdate().get(REF) != mission || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))
                || target == null || !target.isAlive() || target.getId() == null || target.getId().isBlank()
                || target.getId().length() > 200 || sector.getEntityById(target.getId()) != target) return "";
        return target.getId();
    }

    private static String choice(String id, String actor, String site, Answer answer) {
        return CHOICE + CareerBoard.hash(json(List.of(id, actor, site, answer.option)));
    }

    List<CareerBoard.Choice> choices(String id, GAOutpost mission, String actor, SectorEntityToken target) {
        String site = site(id, mission, target);
        if (site.isEmpty()) return List.of();
        return java.util.Arrays.stream(Answer.values()).map(answer ->
                new CareerBoard.Choice(choice(id, actor, site, answer), answer.label)).toList();
    }

    boolean start(String id, GAOutpost mission, String actor, SectorEntityToken target, String selected) {
        String site = site(id, mission, target);
        if (site.isEmpty() || pending(id)) return false;
        for (var answer : Answer.values()) {
            if (!choice(id, actor, site, answer).equals(selected)) continue;
            var attempt = new Attempt(actor, site, "academy-outpost." + UUID.randomUUID(), answer,
                    answer == Answer.BOMBARD ? "READY" : "FEE");
            attempts.put(id, attempt.wire());
            advance(id, attempt, mission, actor);
            return true;
        }
        return false;
    }

    void reconcile(Map<String, IntelInfoPlugin> missions, Map<String, String> owners) {
        for (String id : List.copyOf(attempts.keySet())) {
            if (missions.get(id) instanceof GAOutpost mission)
                advance(id, Attempt.read(attempts.get(id)), mission, owners.get(id));
        }
    }

    private void advance(String id, Attempt attempt, GAOutpost mission, String owner) {
        if ("REVIEW".equals(attempt.phase)) return;
        var memory = sector.getMemoryWithoutUpdate();
        boolean identity = memory.get(REF) == mission && id.equals(NativeCareerMissions.savedIdentity(sector, mission));
        boolean belongs = identity && attempt.actor.equals(owner);
        if ("REFUND".equals(attempt.phase) || "STORY_REFUND".equals(attempt.phase)) {
            var refund = "REFUND".equals(attempt.phase) ? attempt.effect("refund", REFUND, 1)
                    : NativeStoryPointReceipt.refund(attempt.fee());
            transfers.queue(refund);
            if ("APPLIED".equals(transfers.status(refund.id()))) attempts.remove(id);
            else if (List.of("REVIEW", "REFUSED").contains(transfers.status(refund.id()))) store(id, attempt.with("REVIEW"));
            return;
        }
        if ("FEE".equals(attempt.phase)) {
            var fee = attempt.fee();
            if (!transfers.isQueued(fee.id()) && (!belongs || !eligible(mission))) {
                attempts.remove(id);
                return;
            }
            transfers.queue(fee);
            switch (transfers.status(fee.id())) {
                case "PENDING" -> { return; }
                case "REFUSED" -> { attempts.remove(id); return; }
                case "APPLIED" -> attempt = store(id, attempt.with("READY"));
                default -> { store(id, attempt.with("REVIEW")); return; }
            }
        }
        if ("READY".equals(attempt.phase)) {
            if (belongs && eligible(mission) && atOriginalSite(mission, attempt.site)
                    && !memory.getBoolean(RETURN)) {
                attempt = store(id, attempt.with("COMMIT"));
            } else {
                if (!identity && mission.getResult() == null && !mission.isEnding() && !mission.isEnded()) return;
                switch (attempt.answer) {
                    case EXCHANGE_GOODS -> store(id, attempt.with("REFUND"));
                    case CONVINCE -> store(id, attempt.with("STORY_REFUND"));
                    default -> attempts.remove(id);
                }
                return;
            }
        }
        if (!belongs) return;
        if (mission.getCurrentStage() == GAOutpost.Stage.GO_TO_OUTPOST && atOriginalSite(mission, attempt.site)) {
            if (memory.getBoolean(RETURN) && !attempt.token.equals(memory.get(COMMITTED))) return;
            memory.set(COMMITTED, attempt.token);
            memory.set(RETURN, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != GAOutpost.Stage.RETURN_TO_ACADEMY
                || !attempt.token.equals(memory.get(COMMITTED))) return;
        if (attempt.answer == Answer.CONVINCE) transfers.queue(new CareerTransfers.Effect(
                attempt.token + ".core", attempt.actor, "COMMODITY", Commodities.BETA_CORE, "", 1));
        if (attempt.answer == Answer.BOMBARD) transfers.queue(attempt.effect("ethos", STRIKE, 1));
        attempts.remove(id);
    }

    boolean reviewable(String id, String actor) {
        String raw = attempts.get(id);
        if (raw == null) return false;
        var row = Attempt.read(raw);
        return row.actor.equals(actor) && ("REVIEW".equals(row.phase) || "COMMIT".equals(row.phase));
    }

    void recheck(String id, GAOutpost mission, String owner) {
        var row = Attempt.read(attempts.get(id));
        if ("REVIEW".equals(row.phase)) {
            var materialRefund = row.effect("refund", REFUND, 1);
            var storyRefund = NativeStoryPointReceipt.refund(row.fee());
            if (transfers.isQueued(materialRefund.id())) {
                transfers.recheck(materialRefund);
                row = store(id, row.with("REFUND"));
            } else if (transfers.isQueued(storyRefund.id())) {
                transfers.recheck(storyRefund);
                row = store(id, row.with("STORY_REFUND"));
            } else if ("APPLIED".equals(transfers.status(row.fee().id())) || transfers.recheck(row.fee())) {
                row = store(id, row.with("FEE"));
            }
        }
        advance(id, row, mission, owner);
    }

    private Attempt store(String id, Attempt value) {
        attempts.put(id, value.wire());
        return value;
    }

    private static boolean eligible(GAOutpost mission) {
        return mission.getCurrentStage() == GAOutpost.Stage.GO_TO_OUTPOST && mission.getResult() == null
                && !mission.isEnding() && !mission.isEnded();
    }

    private boolean atOriginalSite(GAOutpost mission, String id) {
        var data = mission.getData(GAOutpost.Stage.GO_TO_OUTPOST);
        var target = sector.getEntityById(id);
        return target != null && target.isAlive() && data != null && data.important != null
                && data.important.stream().anyMatch(mark -> mark != null && mark.entity == target
                && "$gaOp_targetPlanet".equals(mark.flag) && mark.memory != null && mark.memory.getBoolean(mark.flag));
    }

    static boolean valid(String id, String option, String site, int quantity) {
        if (site.isBlank() || site.length() > 200) return false;
        return switch (option) {
            case "gaOp_negAccept1" -> quantity == -1 && id.matches("academy-outpost\\.[a-f0-9-]{36}\\.fee");
            case SURRENDER -> quantity == -1 && id.matches("academy-outpost\\.[a-f0-9-]{36}\\.fee")
                    || quantity == 1 && id.matches("academy-outpost\\.[a-f0-9-]{36}\\.fee\\.refund");
            case "gaOp_raid1" -> quantity == 5 && id.matches("academy-outpost\\.[a-f0-9-]{36}\\.fee");
            case STRIKE -> quantity == 1 && id.matches("academy-outpost\\.[a-f0-9-]{36}\\.ethos");
            case REFUND -> quantity == 1 && id.matches("academy-outpost\\.[a-f0-9-]{36}\\.refund");
            default -> false;
        };
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || actor == null || sector.getPlayerFleet() != actor) return "WAIT";
        if (SURRENDER.equals(effect.item())) return NativeStoryPointReceipt.apply(effect, hash, actor,
                receipts, fleet -> atLocalSite(sector, fleet, effect.payload()), "劝降银河学院前哨的失控 AI");
        String saved = receipts.get(effect.id());
        var previous = saved == null ? null : CoopJson.parseObject(saved);
        if (previous != null) {
            if (!hash.equals(previous.get("hash"))) return "REVIEW";
            String state = (String) previous.get("state");
            if (!"APPLYING".equals(state)) return state;
        }
        if (STRIKE.equals(effect.item())) return ethos(sector, effect, hash, receipts, previous);
        var cargo = actor.getCargo();
        if (cargo == null) return "WAIT";
        boolean refund = REFUND.equals(effect.item());
        if (previous == null && !refund && !atLocalSite(sector, actor, effect.payload()))
            return finish(effect, hash, "REFUSED", receipts);
        if ("gaOp_raid1".equals(effect.item()))
            return finish(effect, hash, cargo.getMarines() >= effect.quantity() ? "APPLIED" : "REFUSED", receipts);
        return stockExchange(cargo, effect, hash, refund, receipts, previous);
    }

    private static boolean atLocalSite(SectorAPI sector, CampaignFleetAPI actor, String site) {
        var target = sector.getEntityById(site);
        return actor.isAlive() && !actor.isDespawning() && actor.getBattle() == null
                && target != null && target.isAlive() && NativeCareerMissions.near(actor, target);
    }

    private static String stockExchange(CargoAPI cargo, CareerTransfers.Effect effect, String hash, boolean refund,
                                        Map<String, String> receipts, Map<String, Object> previous) {
        var before = new LinkedHashMap<String, String>();
        for (var entry : EXCHANGE.entrySet()) {
            String item = entry.getKey();
            float actual = cargo.getCommodityQuantity(item);
            float was = previous == null ? actual : Float.parseFloat((String) ((Map<?, ?>) previous.get("before")).get(item));
            int delta = refund ? entry.getValue() : -entry.getValue();
            float after = was + delta;
            if (!Float.isFinite(was) || after < 0f || after - was != delta)
                return finish(effect, hash, "REFUSED", receipts);
            if (actual != was && actual != after) return "REVIEW";
            before.put(item, Float.toString(was));
        }
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING", "before", before)));
        for (var entry : EXCHANGE.entrySet()) {
            String item = entry.getKey();
            float was = Float.parseFloat(before.get(item));
            int count = entry.getValue();
            float after = refund ? was + count : was - count;
            if (cargo.getCommodityQuantity(item) == was) {
                if (refund) cargo.addCommodity(item, count);
                else cargo.removeCommodity(item, count);
            }
            if (cargo.getCommodityQuantity(item) != after) return "REVIEW";
        }
        return finish(effect, hash, "APPLIED", receipts);
    }

    private static String ethos(SectorAPI sector, CareerTransfers.Effect effect, String hash,
                                 Map<String, String> receipts, Map<String, Object> previous) {
        var character = sector.getCharacterData();
        if (character == null || character.getMemory() == null) return "WAIT";
        var memory = character.getMemory();
        var before = new LinkedHashMap<String, Object>();
        for (String flag : ETHOS) {
            int actual = memory.getInt(flag);
            int was = previous == null ? actual : ((Number) ((Map<?, ?>) previous.get("before")).get(flag)).intValue();
            if (was == Integer.MAX_VALUE || actual != was && actual != was + 1)
                return finish(effect, hash, "REVIEW", receipts);
            before.put(flag, was);
        }
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING", "before", before)));
        for (String flag : ETHOS) {
            int after = ((Number) before.get(flag)).intValue() + 1;
            if (memory.getInt(flag) != after) memory.set(flag, after);
            if (memory.getInt(flag) != after) return finish(effect, hash, "REVIEW", receipts);
        }
        return finish(effect, hash, "APPLIED", receipts);
    }

    private static String finish(CareerTransfers.Effect effect, String hash, String state, Map<String, String> receipts) {
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", state)));
        return state;
    }
}

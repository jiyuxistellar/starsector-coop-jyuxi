package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins.Stage;
import coop.net.CoopJson;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The stock decivilized-ruins distraction uses one private receipt for both costs. */
final class CoopAcademyRuinsDistraction {
    static final String CHOICE = "DISTRACT_DECIV_RUINS";
    static final String KIND = "ACADEMY_RUINS_DISTRACTION";
    private static final String OPTION = "gaData_avoidCombat";
    static final String DATA_SWAP_OPTION = "rdsm_avoidCombat";
    private static final String DATA = "$gaData_gotData";
    private static final String COORDINATES_GIVEN = "$gaData_gaveCoordsToPirates";
    private static final int SUPPLIES = 10;

    private enum Phase { FEE, RECOVER, REVIEW }

    private record Attempt(String token, String owner, String target, Phase phase) {
        Attempt with(Phase next) { return new Attempt(token, owner, target, next); }
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(token + ".fee", owner, KIND, OPTION, target, -1); }
        String save() { return json(Map.of("token", token, "owner", owner, "target", target, "phase", phase.name())); }
    }

    private static Map<String, String> attempts(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "academyRuinsDistractions");
    }

    private static Attempt read(SectorAPI sector, String id) {
        String raw = attempts(sector).get(id);
        if (raw == null) return null;
        var row = CoopJson.parseObject(raw);
        return new Attempt((String) row.get("token"), (String) row.get("owner"), (String) row.get("target"),
                Phase.valueOf((String) row.get("phase")));
    }

    static boolean pending(SectorAPI sector, String id) {
        var row = read(sector, id);
        return row != null && row.phase() != Phase.REVIEW;
    }

    static String note(SectorAPI sector, String id, String owner) {
        var row = read(sector, id);
        if (row == null || !owner.equals(row.owner())) return "";
        return row.phase() == Phase.REVIEW ? "本机支出或遗迹进度待核对" : "等待本人补给和剧情点回执";
    }

    private static boolean owns(SectorAPI sector, String id, String owner) {
        return owner.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id));
    }

    private static SectorEntityToken target(SectorAPI sector, GADataFromRuins mission) {
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(CoopAcademyRuinsMission.REFERENCE) != mission || global.getBoolean(DATA)
                || global.getBoolean(COORDINATES_GIVEN)
                || mission.isEnding() || mission.isEnded()) return null;
        var site = LegacyRuinsRelay.distractionTarget(mission);
        return site != null && site.isAlive() && valid(OPTION, site.getId(), -1)
                && sector.getEntityById(site.getId()) == site ? site : null;
    }

    static boolean available(SectorAPI sector, GADataFromRuins mission, String id, String owner,
                             CampaignFleetAPI actor, ResearchCustody.Entry entry) {
        return entry != null && "BEFORE".equals(entry.state()) && owns(sector, id, owner)
                && id.equals(NativeCareerMissions.savedIdentity(sector, mission)) && !attempts(sector).containsKey(id)
                && !CoopAcademyRuinsParley.pending(sector, id)
                && !CoopAcademyRuinsGroundRaid.pending(sector, id)
                && usable(actor) && NativeCareerMissions.near(actor, target(sector, mission));
    }

    static boolean begin(SectorAPI sector, GADataFromRuins mission, String id, String owner,
                         CampaignFleetAPI actor, ResearchCustody custody, CareerTransfers transfers) {
        if (!available(sector, mission, id, owner, actor, custody.get(id))) return false;
        var row = new Attempt("academy-deciv." + UUID.randomUUID(), owner, LegacyRuinsRelay.distractionTarget(mission).getId(), Phase.FEE);
        attempts(sector).put(id, row.save());
        transfers.queue(row.fee());
        return true;
    }

    static void advance(SectorAPI sector, GADataFromRuins mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var row = read(sector, id);
        if (row == null || row.phase() == Phase.REVIEW || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        var journal = attempts(sector);
        if (row.phase() == Phase.FEE) {
            switch (transfers.status(row.fee().id())) {
                case "PENDING" -> { transfers.queue(row.fee()); return; }
                case "REFUSED" -> { journal.remove(id); return; }
                case "APPLIED" -> {
                    var site = target(sector, mission);
                    Phase next = site != null && row.target().equals(site.getId()) && owns(sector, id, row.owner())
                            ? Phase.RECOVER : Phase.REVIEW;
                    row = row.with(next);
                    journal.put(id, row.save());
                    if (next == Phase.REVIEW) return;
                }
                default -> { journal.put(id, row.with(Phase.REVIEW).save()); return; }
            }
        }
        var global = sector.getMemoryWithoutUpdate();
        var site = LegacyRuinsRelay.originalPlanet(mission);
        if (global == null || global.get(CoopAcademyRuinsMission.REFERENCE) != mission || site == null
                || !row.target().equals(site.getId()) || sector.getEntityById(row.target()) != site || !site.isAlive()) return;
        if (mission.getCurrentStage() == Stage.GO_TO_RUINS) {
            if (!global.getBoolean(DATA)) {
                if (target(sector, mission) != site) return;
                global.set(DATA, true);
            }
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.GET_IN_COMMS_RANGE || !global.getBoolean(DATA)) return;
        var entry = custody.observe(id, Stage.GET_IN_COMMS_RANGE.name(), true, true, row.owner());
        if (row.owner().equals(entry.holder())) journal.remove(id);
    }

    static boolean reviewable(SectorAPI sector, String id, String player) {
        var row = read(sector, id);
        return row != null && row.phase() == Phase.REVIEW && row.owner().equals(player);
    }

    static void recheck(SectorAPI sector, GADataFromRuins mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var row = read(sector, id);
        if ("APPLIED".equals(transfers.status(row.fee().id())) && owns(sector, id, row.owner())) {
            var site = LegacyRuinsRelay.originalPlanet(mission);
            var memory = sector.getMemoryWithoutUpdate();
            if (site == null || !row.target().equals(site.getId()) || memory.get(CoopAcademyRuinsMission.REFERENCE) != mission
                    || target(sector, mission) != site && !memory.getBoolean(DATA)) return;
            attempts(sector).put(id, row.with(Phase.RECOVER).save());
            advance(sector, mission, id, custody, transfers);
        } else if (transfers.recheck(row.fee())) {
            attempts(sector).put(id, row.with(Phase.FEE).save());
        }
    }

    static boolean valid(String item, String target, int quantity) {
        return (OPTION.equals(item) || DATA_SWAP_OPTION.equals(item)) && target != null && !target.isBlank() && target.length() <= 160 && quantity == -1;
    }

    private static boolean usable(CampaignFleetAPI actor) {
        return actor != null && actor.isAlive() && !actor.isDespawning() && actor.getBattle() == null;
    }

    static String applyFee(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || actor == null || sector.getPlayerFleet() != actor) return "WAIT";
        var stats = sector.getPlayerStats();
        var cargo = actor.getCargo();
        if (stats == null || !stats.isPlayerStats() || cargo == null) return "WAIT";
        String raw = receipts.get(effect.id());
        var transaction = raw == null ? null : CoopJson.parseObject(raw);
        if (transaction != null) {
            if (!hash.equals(transaction.get("hash"))) return "REVIEW";
            String state = (String) transaction.get("state");
            if (!"PREPARED".equals(state) && !"SUPPLIES".equals(state)) return state;
        }
        if (transaction == null) {
            var site = sector.getEntityById(effect.payload());
            boolean swap=DATA_SWAP_OPTION.equals(effect.item());
            if (!usable(actor) || site == null || !site.isAlive() || !NativeCareerMissions.near(actor, site)
                    || swap && (!(site instanceof com.fs.starfarer.api.campaign.PlanetAPI planet)
                            || !planet.hasCondition(com.fs.starfarer.api.impl.campaign.ids.Conditions.DECIVILIZED)
                            || CoopAcademyRuinsMission.adjacentThreat(actor)))
                return finish(effect, hash, "REFUSED", receipts);
            float before = cargo.getCommodityQuantity(Commodities.SUPPLIES);
            float after = before - SUPPLIES;
            if (!Float.isFinite(before) || after < 0f || before - after != SUPPLIES || stats.getStoryPoints() < 1)
                return finish(effect, hash, "REFUSED", receipts);
            var settings = Global.getSettings();
            if (settings == null || settings.getLevelupPlugin() == null) return "WAIT";
            float fraction = settings.getBonusXP(effect.item());
            if (!Float.isFinite(fraction) || fraction < 0f || fraction > 1f || !swap && Float.compare(fraction,1f)!=0)
                return finish(effect, hash, "REFUSED", receipts);
            var story = fraction==0f ? Map.<String,Object>of("points",stats.getStoryPoints()-1,
                    "bonus",stats.getBonusXp(),"deferred",stats.getDeferredBonusXp())
                    : CoopZigguratBlackmail.expectedStorySpend(stats, settings, fraction);
            if (story == null) return finish(effect, hash, "REVIEW", receipts);
            transaction = new HashMap<>(Map.of("hash", hash, "state", "PREPARED", "suppliesBefore", Float.toString(before),
                    "suppliesAfter", Float.toString(after), "fraction",Float.toString(fraction),"storyBefore", Map.of("points", stats.getStoryPoints(),
                            "bonus", stats.getBonusXp(), "deferred", stats.getDeferredBonusXp()), "storyAfter", story));
            receipts.put(effect.id(), json(transaction));
        }
        float supplies = cargo.getCommodityQuantity(Commodities.SUPPLIES);
        float before = Float.parseFloat((String) transaction.get("suppliesBefore"));
        float after = Float.parseFloat((String) transaction.get("suppliesAfter"));
        var storyBefore = (Map<?, ?>) transaction.get("storyBefore");
        var storyAfter = (Map<?, ?>) transaction.get("storyAfter");
        if ("PREPARED".equals(transaction.get("state"))) {
            if (CoopZigguratBlackmail.expected(stats, storyAfter) && Float.compare(supplies, after) == 0)
                return finish(effect, hash, "APPLIED", receipts);
            if (!CoopZigguratBlackmail.expected(stats, storyBefore)) return "REVIEW";
            if (Float.compare(supplies, before) == 0) cargo.removeCommodity(Commodities.SUPPLIES, SUPPLIES);
            if (Float.compare(cargo.getCommodityQuantity(Commodities.SUPPLIES), after) != 0)
                return "REVIEW";
            transaction.put("state", "SUPPLIES");
            receipts.put(effect.id(), json(transaction));
        }
        if (Float.compare(cargo.getCommodityQuantity(Commodities.SUPPLIES), after) != 0)
            return "REVIEW";
        if (CoopZigguratBlackmail.expected(stats, storyBefore))
            stats.spendStoryPoints(1, false, null, false, Float.parseFloat((String)transaction.getOrDefault("fraction","1.0")),
                    DATA_SWAP_OPTION.equals(effect.item())?"用补给引开遗迹居民并取回交易数据":"使用补给引开遗迹居民并为银河学院回收资料");
        boolean complete = CoopZigguratBlackmail.expected(stats, storyAfter)
                && Float.compare(cargo.getCommodityQuantity(Commodities.SUPPLIES), after) == 0;
        return complete ? finish(effect, hash, "APPLIED", receipts) : "REVIEW";
    }

    private static String finish(CareerTransfers.Effect effect, String hash, String state, Map<String, String> receipts) {
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", state)));
        return state;
    }
}

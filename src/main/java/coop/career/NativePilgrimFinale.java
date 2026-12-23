package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.compat.CoopNativeOptionConfirmation;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Authoritative world completion and a personal award for the exact stock Gilead finale. */
final class NativePilgrimFinale {
    static final String CHOICE = "FINISH_LUDDIC_PILGRIMAGE";
    static final String OPTION = "lpp_gileadPilgrimageEnd2";
    static final String MARKET = "gilead";
    static final String DEFER_JASPIS = "DEFER_GILEAD_JASPIS_ROUTE";
    private static final String GILEAD_VISITED = "$lpp_visitedShrineGilead";
    private static final String JASPIS_ROUTE_REJECTED = "$lpp_playerRejectedJaspisRoute";
    private static final String JASPIS_MEETING_REJECTED = "$lpp_playerRejectedFirstJaspisMeeting";
    private static final String JASPIS_MADE_OFFER = "$jaspisMadeOffer";
    private static final String TABLE = "pilgrimageFinale";
    private static final String DONE_FLAG = "$lpp_completed";
    private static final String FINISH_MARKET_FLAG = "$lpp_finishPilgrimage";
    private static final String VISITED_ALL = "$lpp_visitedAllShrines";
    private static final String NATIVE_COMPLETE = "$lpp_missionCompleted";

    static String guestFinished(SectorAPI sector) {
        var global = sector.getMemoryWithoutUpdate();
        var data = sector.getPersistentData();
        if (global == null || data == null || !global.getBoolean(NATIVE_COMPLETE) || !global.getBoolean(GILEAD_VISITED)
                || !(data.get("coop.career." + TABLE + ".v1") instanceof Map<?, ?> completions)) return null;
        for (Object raw : completions.values()) {
            if (raw instanceof String value) {
                var receipt = Completion.decode(value);
                if (receipt.phase() != Phase.NATIVE) return receipt.actor();
            }
        }
        return null;
    }

    private enum Phase { NATIVE, REPUTATION_APPLYING, COMPLETE }
    private enum Route { UNDECIDED, DEFERRING, DEFERRED }

    private record Completion(String actor, int previous, int shrines, int xp, Phase phase, Route route) {
        String encode() {
            return json(Map.of("actor", actor, "previous", previous, "shrines", shrines, "xp", xp, "phase", phase.name(),
                    "route", route.name()));
        }

        static Completion decode(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Completion((String) row.get("actor"), ((Number) row.get("previous")).intValue(),
                    ((Number) row.get("shrines")).intValue(), ((Number) row.get("xp")).intValue(),
                    Phase.valueOf((String) row.get("phase")),
                    Route.valueOf((String) row.getOrDefault("route", Route.UNDECIDED.name())));
        }

        Completion withPhase(Phase phase) { return new Completion(actor, previous, shrines, xp, phase, route); }
        Completion withRoute(Route route) { return new Completion(actor, previous, shrines, xp, phase, route); }
    }

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final CareerEntitlements entitlements;
    private final Map<String, String> selections;
    private final Map<String, String> completions;

    NativePilgrimFinale(SectorAPI sector, String host, CareerTransfers transfers, CareerEntitlements entitlements) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.entitlements = entitlements;
        selections = CareerBoard.table(sector.getPersistentData(), "pilgrimageFinaleSelection");
        completions = CareerBoard.table(sector.getPersistentData(), TABLE);
    }

    static boolean blocksStock(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(NativePilgrimVisits.REF) instanceof LuddicPilgrimsPath mission)) return false;
        String identity = NativeCareerMissions.savedIdentity(sector, mission);
        if (identity == null) return false;
        var saved = sector.getPersistentData();
        if (saved.get("coop.career." + TABLE + ".v1") instanceof Map<?, ?> table && table.containsKey(identity)) return true;
        var local = saved.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID);
        return local instanceof String player && !player.isBlank()
                && saved.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners
                && owners.get(identity) instanceof String owner && !owner.isBlank() && !player.equals(owner);
    }

    private MarketAPI market(LuddicPilgrimsPath mission) {
        var fields = NativePilgrimVisits.rewards();
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(MARKET);
        return fields != null && market != null && market.isInEconomy() && fields.gilead().get(mission) == market ? market : null;
    }

    private boolean ready(LuddicPilgrimsPath mission) {
        var global = sector.getMemoryWithoutUpdate();
        return Global.getSector() == sector && global != null && global.get(NativePilgrimVisits.REF) == mission
                && global.getBoolean("$lpp_inProgress") && global.getBoolean(VISITED_ALL) && !global.getBoolean(DONE_FLAG)
                && mission.getCurrentStage() == LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD
                && !mission.isEnding() && !mission.isEnded();
    }

    private boolean registered(String id, LuddicPilgrimsPath mission) {
        return sector.getPersistentData().get(NativeCareerMissions.REFERENCES) instanceof Map<?, ?> references
                && references.get(id) == mission;
    }

    void remember(String id, LuddicPilgrimsPath mission, String owner, InteractionDialogAPI dialog) {
        if (owner.isBlank() || completions.containsKey(id) || !registered(id, mission) || !ready(mission) || dialog == null) return;
        var market = market(mission);
        var target = dialog.getInteractionTarget();
        var options = dialog.getOptionPanel();
        if (market != null && target != null && target.getMarket() == market && options != null
                && market.getMemoryWithoutUpdate().getBoolean(FINISH_MARKET_FLAG) && options.hasOption(OPTION)
                && CoopNativeOptionConfirmation.canRelay(options, OPTION)) {
            selections.put(id, owner);
        }
    }

    void rememberGuest(String id, LuddicPilgrimsPath mission, String owner, MarketAPI market, String option) {
        if (OPTION.equals(option) && !owner.isBlank() && !completions.containsKey(id) && market != null && market == market(mission)
                && registered(id, mission) && ready(mission) && market.getMemoryWithoutUpdate().getBoolean(FINISH_MARKET_FLAG))
            selections.put(id, owner);
    }

    boolean permits(String id, LuddicPilgrimsPath mission, String owner, String actor) {
        if (!actor.equals(owner) || !actor.equals(selections.get(id)) || completions.containsKey(id)
                || !registered(id, mission) || !ready(mission)) return false;
        var market = market(mission);
        return market != null && market.getMemoryWithoutUpdate().getBoolean(FINISH_MARKET_FLAG);
    }

    boolean begin(String id, LuddicPilgrimsPath mission, String owner, String actor) {
        if (!permits(id, mission, owner, actor)) return false;
        var fields = NativePilgrimVisits.rewards();
        int previous = fields.visits(mission);
        int shrines = mission.getNumberOfShrinesVisited();
        if (previous < 0 || shrines < 6 || previous > shrines) return false;
        long xp = fields.finalXP(mission, shrines);
        if (xp <= 0 || xp > 100_000_000) return false;
        completions.put(id, new Completion(actor, previous, shrines, (int) xp, Phase.NATIVE, Route.UNDECIDED).encode());
        selections.remove(id);
        advance(id, mission);
        return true;
    }

    void advance(String id, LuddicPilgrimsPath mission) {
        String raw = completions.get(id);
        if (raw == null || Global.getSector() != sector || !registered(id, mission)) return;
        var completion = Completion.decode(raw);
        if (completion.phase() != Phase.NATIVE || NativePilgrimVisits.rewards() == null) return;
        var fields = NativePilgrimVisits.rewards();
        int next = completion.previous() + 1;
        var global = sector.getMemoryWithoutUpdate();
        if (global == null) return;
        if (mission.getCurrentStage() == LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD) {
            if (mission.isEnding() || mission.isEnded() || global.get(NativePilgrimVisits.REF) != mission
                    || !global.getBoolean("$lpp_inProgress") || !global.getBoolean(VISITED_ALL)
                    || market(mission) == null || mission.getNumberOfShrinesVisited() != completion.shrines()) return;
            int current = fields.visits(mission);
            if (current == completion.previous() && fields.finalXP(mission, completion.shrines()) == completion.xp()) {
                fields.visits().set(mission, next);
            } else if (current != next) {
                return;
            }
            mission.callEvent("lppGileadShrineLeave0", null, List.of(new Token("postMissionCleanup", TokenType.LITERAL)), Map.of());
            global.set(DONE_FLAG, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        var result = mission.getResult();
        if (mission.getCurrentStage() != LuddicPilgrimsPath.Stage.COMPLETED || fields.visits(mission) != next
                || !global.getBoolean(NATIVE_COMPLETE) || result == null || !result.success
                || !mission.isEnding() && !mission.isEnded()) return;
        entitlements.reserveAsset(id, "gilead-finale-xp", "卢德朝圣 · 基列终章",
                "领取朝圣终章经验", completion.actor(), "XP", "", "", completion.xp(), false);

        if (!host.equals(completion.actor())) {
            PersonalStoryStanding.queue(transfers, CareerBoard.hash("gilead-finale." + id), completion.actor(),
                    null, Factions.LUDDIC_CHURCH, .1f, RepLevel.FRIENDLY, 0);
            completions.put(id, completion.withPhase(Phase.COMPLETE).encode());
            return;
        }

        // The native reputation plugin can throw after changing the relationship. Preserve the
        // pre-call receipt and never replay an adjustment with an uncertain outcome.
        completions.put(id, completion.withPhase(Phase.REPUTATION_APPLYING).encode());
        var impact = new CustomRepImpact();
        impact.limit = RepLevel.FRIENDLY;
        impact.delta = .1f;
        sector.adjustPlayerReputation(new RepActionEnvelope(RepActions.CUSTOM, impact, null, null, true, false), Factions.LUDDIC_CHURCH);
        completions.put(id, completion.withPhase(Phase.COMPLETE).encode());
    }

    private MemoryAPI pendingJaspisRoute() {
        var global = sector.getMemoryWithoutUpdate();
        var economy = sector.getEconomy();
        var gilead = economy == null ? null : economy.getMarket(MARKET);
        return Global.getSector() == sector && gilead != null && gilead.isInEconomy() && global != null
                && Factions.LUDDIC_CHURCH.equals(gilead.getFactionId()) && gilead.hasTag(Tags.LUDDIC_SHRINE)
                && global.getBoolean(NATIVE_COMPLETE) && global.getBoolean(GILEAD_VISITED)
                && !global.getBoolean(JASPIS_MADE_OFFER) && !global.getBoolean(JASPIS_MEETING_REJECTED) ? global : null;
    }

    boolean canDeferJaspis(String id, String owner, String actor) {
        String raw = completions.get(id);
        if (raw == null || !actor.equals(owner)) return false;
        var completion = Completion.decode(raw);
        var global = pendingJaspisRoute();
        return completion.actor().equals(actor) && completion.phase() == Phase.COMPLETE
                && completion.route() == Route.UNDECIDED && global != null
                && !global.getBoolean(JASPIS_ROUTE_REJECTED);
    }

    boolean deferJaspis(String id, String owner, String actor) {
        if (!canDeferJaspis(id, owner, actor)) return false;
        var applying = Completion.decode(completions.get(id)).withRoute(Route.DEFERRING);
        completions.put(id, applying.encode());
        reconcileJaspis(id, applying);
        return true;
    }

    void reconcileJaspis() {
        for (var entry : completions.entrySet()) {
            var completion = Completion.decode(entry.getValue());
            if (completion.route() == Route.DEFERRING) reconcileJaspis(entry.getKey(), completion);
        }
    }

    private void reconcileJaspis(String id, Completion completion) {
        var global = pendingJaspisRoute();
        if (global == null) return;
        // The exact original lpp_startEndingAbortB leaves the scene and permits a later original revisit.
        if (!global.getBoolean(JASPIS_ROUTE_REJECTED)) global.set(JASPIS_ROUTE_REJECTED, true);
        if (global.getBoolean(JASPIS_ROUTE_REJECTED)) completions.put(id, completion.withRoute(Route.DEFERRED).encode());
    }

    String note(String id) {
        String raw = completions.get(id);
        if (raw == null) return "";
        var completion = Completion.decode(raw);
        return switch (completion.phase()) {
            case NATIVE -> "终章已提交，等待原生任务结果核对";
            case REPUTATION_APPLYING -> "终章经验已保留，卢德教会声望待核对";
            case COMPLETE -> completion.route() == Route.DEFERRING ? "已提交暂缓，等待原生剧情标记核对" : "";
        };
    }
}

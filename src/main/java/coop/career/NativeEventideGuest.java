package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import com.fs.starfarer.api.impl.campaign.rulecmd.BeginMission;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static coop.career.NativeEventideRelay.Ending;
import static coop.compat.CoopNexCommandLedger.json;

/** Owns the guest's original Eventide conversation and observes the native visual delegate's result. */
final class NativeEventideGuest {
    private static final String LOCAL_WIN = "$soe_playerWonDuel";
    private static final String LOCAL_LOSS = "$soe_playerLostDuel";
    private static final String PLAYER_WIN = "$soe_wonDuel";
    private static final String PLAYER_LOSS = "$soe_lostDuel";
    private enum State { INSTALLING, READY, DUEL_RESULT, FINISHING, COMPLETE, ACKNOWLEDGED, REVIEW }

    private record Row(NativeEventideRelay.Grant grant, State state, SwordOfEventide mission, Ending ending) {
        List<?> saved() {
            return List.of(json(grant.wire()), state.name(), mission == null ? "" : mission, ending == null ? "" : ending.name());
        }

        Row withState(State next, Ending outcome) { return new Row(grant, next, mission, outcome); }

        static Row read(List<?> row) {
            if (row.size() != 4) throw new IllegalStateException("invalid saved guest Eventide state");
            String ending = (String) row.get(3);
            return new Row(NativeEventideRelay.Grant.read(CoopJson.parseObject((String) row.get(0))),
                    State.valueOf((String) row.get(1)), row.get(2) instanceof SwordOfEventide mission ? mission : null,
                    ending.isEmpty() ? null : Ending.valueOf(ending));
        }
    }

    private record DuelWindow(InteractionDialogAPI dialog, RuleBasedDialog plugin, Map<String, MemoryAPI> scopes,
                              MemoryAPI local, SwordOfEventide mission) { }

    private final SectorAPI sector;
    private final Map<String, Object> save;
    private final String key;
    private NativeEventideRelay.Grant authorized;
    private DuelWindow duel;

    NativeEventideGuest(SectorAPI sector, String scope) {
        this.sector = sector;
        save = sector.getPersistentData();
        key = "coop.career.guestEventide.v1." + CareerBoard.hash(scope);
    }

    boolean receive(String actor, NativeEventideRelay.Grant grant) {
        var row = find();
        if (!grant.actor().equals(actor) || (row != null && !grant.equals(row.grant()))) return false;
        authorized = grant;
        return true;
    }

    NativeEventideBarInvitation pendingBarInvitation() {
        return save.get(key + ".bar") instanceof String raw ? NativeEventideBarInvitation.read(CoopJson.parseObject(raw)) : null;
    }

    NativeEventideBarInvitation queueBarInvitation(NativeEventideBarInvitation invitation) {
        var pending = pendingBarInvitation();
        if (pending != null && pending.market().equals(invitation.market())) return pending;
        save.put(key + ".bar", json(invitation.wire()));
        return invitation;
    }

    boolean acknowledgeBarInvitation(String id) {
        var pending = pendingBarInvitation();
        if (pending == null || !pending.id().equals(id)) return false;
        save.remove(key + ".bar");
        return true;
    }

    boolean install() {
        if (authorized == null || find() != null || Global.getSector() != sector) return false;
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog == null || !(dialog.getPlugin() instanceof RuleBasedDialog plugin)) return false;
        var scopes = plugin.getMemoryMap();
        if (!scene(dialog, scopes) || dialog.getInteractionTarget().getActivePerson() != null
                || scopes.get(MemKeys.LOCAL) != dialog.getInteractionTarget().getMemoryWithoutUpdate()) return false;
        var global = sector.getMemoryWithoutUpdate();
        if (played(scopes.get(MemKeys.PLAYER))) return false;
        var nativeReference = global.get(NativeEventideInvitation.REF);
        if (nativeReference instanceof SwordOfEventide mission && NativeEventideRelay.awaitingInvitation(sector, mission)) {
            write(new Row(authorized, State.READY, mission, null));
            return true;
        }
        if (nativeReference != null || global.getBoolean(NativeEventideRelay.IN_PROGRESS)
                || global.getBoolean(NativeEventideInvitation.COMPLETE) || global.getBoolean("$didEventideRaoBall")) return false;
        var beginning = new Row(authorized, State.INSTALLING, null, null);
        write(beginning);
        try {
            boolean accepted = new BeginMission().execute(null, dialog, Misc.tokenize("soe"), scopes);
            if (accepted && global.get(NativeEventideInvitation.REF) instanceof SwordOfEventide mission
                    && NativeEventideRelay.awaitingInvitation(sector, mission)) {
                write(new Row(authorized, State.READY, mission, null));
                return true;
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not install the original Eventide invitation on its guest", ex);
        }
        write(beginning.withState(State.REVIEW, null));
        return false;
    }

    boolean permits(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var row = find();
        return row != null && row.grant().equals(authorized) && (row.state() == State.READY || row.state() == State.DUEL_RESULT)
                && currentMission(row) && scene(dialog, scopes);
    }

    boolean start(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, BooleanSupplier runStock) {
        if (!selected(dialog, scopes, "soe_duelStart") || !phase(SwordOfEventide.SOE_STATE_PRE_DUEL)) return false;
        var row = find();
        var target = dialog.getInteractionTarget();
        var local = scopes.get(MemKeys.LOCAL);
        if (row.state() != State.READY || target.getActivePerson() != null || target.getMemoryWithoutUpdate() != local
                || played(scopes.get(MemKeys.PLAYER)) || local.getBoolean(LOCAL_WIN) || local.getBoolean(LOCAL_LOSS)
                || duel != null) return false;
        var window = new DuelWindow(dialog, (RuleBasedDialog) dialog.getPlugin(), scopes, local, row.mission());
        duel = window;
        boolean started = false;
        try {
            started = runStock.getAsBoolean() && phase(SwordOfEventide.SOE_STATE_DUEL)
                    && window.local() == scopes.get(MemKeys.LOCAL) && window.plugin() == dialog.getPlugin();
            return started;
        } finally {
            if (!started) duel = null;
        }
    }

    String stockDuelResult(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var window = duel;
        if (window == null || !permits(dialog, scopes) || !phase(SwordOfEventide.SOE_STATE_DUEL)
                || window.dialog() != dialog || window.plugin() != dialog.getPlugin() || window.scopes() != scopes
                || window.local() != scopes.get(MemKeys.LOCAL) || window.mission() != find().mission()
                || played(scopes.get(MemKeys.PLAYER))) return "";
        boolean win = window.local().getBoolean(LOCAL_WIN);
        boolean loss = window.local().getBoolean(LOCAL_LOSS);
        return win == loss ? "" : win ? "soeFightWin" : "soeFightLose";
    }

    boolean result(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, BooleanSupplier runStock) {
        String rule = stockDuelResult(dialog, scopes);
        if (rule.isEmpty()) return false;
        var ending = "soeFightWin".equals(rule) ? Ending.WIN : Ending.LOSS;
        var row = find();
        duel = null;
        if (!runStock.getAsBoolean() || !phase(SwordOfEventide.SOE_STATE_POST_DUEL)
                || !playerOutcome(scopes.get(MemKeys.PLAYER), ending)) return false;
        write(row.withState(State.DUEL_RESULT, ending));
        return true;
    }

    boolean finish(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option, BooleanSupplier runStock) {
        if (!selected(dialog, scopes, option)) return false;
        var row = find();
        var ending = ending(option);
        var stats = sector.getPlayerStats();
        var player = scopes.get(MemKeys.PLAYER);
        if (ending == null || stats == null || !permitsEnding(row, ending, player)) return false;
        int before = stats.getStoryPoints();
        if (before < 0 || before > Integer.MAX_VALUE - ending.points) return false;
        write(row.withState(State.FINISHING, ending));
        boolean passed = false;
        try {
            passed = runStock.getAsBoolean() && NativeEventideInvitation.completed(row.mission())
                    && stats.getStoryPoints() == before + ending.points && playerOutcome(player, ending);
            return passed;
        } finally {
            write(row.withState(passed ? State.COMPLETE : State.REVIEW, ending));
        }
    }

    NativeEventideRelay.Proof pending(String actor) {
        var row = find();
        return row != null && row.state() == State.COMPLETE && actor.equals(row.grant().actor())
                ? new NativeEventideRelay.Proof(row.grant(), row.ending()) : null;
    }

    boolean acknowledge(String actor, NativeEventideRelay.Proof proof) {
        if (!proof.equals(pending(actor))) return false;
        write(find().withState(State.ACKNOWLEDGED, proof.ending()));
        return true;
    }

    private boolean selected(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option) {
        return permits(dialog, scopes) && dialog.getOptionPanel() != null && dialog.getOptionPanel().hasOption(option)
                && scopes.get(MemKeys.LOCAL) != null && option.equals(scopes.get(MemKeys.LOCAL).getString("$option"));
    }

    private boolean permitsEnding(Row row, Ending ending, MemoryAPI player) {
        if (!playerOutcome(player, ending)) return false;
        return switch (ending) {
            case WIN, LOSS -> row.state() == State.DUEL_RESULT && row.ending() == ending && phase(SwordOfEventide.SOE_STATE_POST_DUEL);
            case INVITATION_DECLINED -> row.state() == State.READY && !sector.getMemoryWithoutUpdate().contains(SwordOfEventide.SOE_MUSIC_STATE);
            case DUEL_DECLINED -> row.state() == State.READY && phase(SwordOfEventide.SOE_STATE_PRE_DUEL);
            case DANCE_ESCAPE -> row.state() == State.READY && phase(SwordOfEventide.SOE_STATE_PARTY);
        };
    }

    private static Ending ending(String option) {
        return switch (option) {
            case "soe_deleteInvite", "soe_arriveAttendNever" -> Ending.INVITATION_DECLINED;
            case "soe_danceEscapeEnd" -> Ending.DANCE_ESCAPE;
            case "soe_duelPrepLeaveEnd" -> Ending.DUEL_DECLINED;
            case "soe_fightWinPrevail" -> Ending.WIN;
            case "soe_fightLoseLeave" -> Ending.LOSS;
            default -> null;
        };
    }

    private boolean currentMission(Row row) {
        var mission = row.mission();
        var global = sector.getMemoryWithoutUpdate();
        return mission != null && global != null && global.get(NativeEventideInvitation.REF) == mission
                && global.getBoolean(NativeEventideRelay.IN_PROGRESS) && !global.getBoolean(NativeEventideInvitation.COMPLETE)
                && mission.getCurrentStage() == SwordOfEventide.Stage.GO_TO_EVENTIDE && !mission.isEnding() && !mission.isEnded()
                && NativeEventideInvitation.destination(sector, mission) != null;
    }

    private boolean scene(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog || dialog == null || scopes == null
                || !(dialog.getPlugin() instanceof RuleBasedDialog plugin) || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin())
                || plugin.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != sector.getMemoryWithoutUpdate()
                || sector.getCharacterData() == null || scopes.get(MemKeys.PLAYER) != sector.getCharacterData().getMemory()) return false;
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(NativeEventideInvitation.MARKET);
        var target = dialog.getInteractionTarget();
        return target != null && market != null && market.isInEconomy() && target.getMarket() == market
                && market.getPrimaryEntity() == target && scopes.get(MemKeys.MARKET) == market.getMemoryWithoutUpdate()
                && scopes.get(MemKeys.PLAYER) != null && scopes.get(MemKeys.GLOBAL) != null;
    }

    private static boolean played(MemoryAPI player) { return player.getBoolean(PLAYER_WIN) || player.getBoolean(PLAYER_LOSS); }

    private static boolean playerOutcome(MemoryAPI player, Ending ending) {
        return player.getBoolean(PLAYER_WIN) == (ending == Ending.WIN) && player.getBoolean(PLAYER_LOSS) == (ending == Ending.LOSS);
    }

    private boolean phase(String phase) { return phase.equals(sector.getMemoryWithoutUpdate().get(SwordOfEventide.SOE_MUSIC_STATE)); }

    private Row find() { return save.get(key) instanceof List<?> row ? Row.read(row) : null; }

    private void write(Row row) { save.put(key, row.saved()); }
}

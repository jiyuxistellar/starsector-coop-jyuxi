package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.intel.missions.remnant.RemnantM1;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;

final class NexCaptiveOpening {
    static final String ID = "nex_remM1";
    static final String REF = "$nex_remM1_ref";
    static final String SEEN = "$nex_remM1_seenMission";
    static final String REQUEST = "NEX_CAPTIVE_OPENING";
    static final String REPLY = "NEX_CAPTIVE_OPENING_REPLY";
    private static final String APPROVAL = "coop.career.nexCaptiveOpening.v1";
    private static final String ACCEPT = "nex_remM1_accept";
    private static final String REJECT = "nex_remM1_reject";
    private static final String PRISM = "nex_prismFreeport";
    private static final String DRAFT_SEED = "$coopNexCaptiveDraftSeed";
    private static final String DRAFT_REF = "$coopNexCaptiveDraftRef";

    record Decision(String id, String port, String target, long seed, int reward, boolean accepting) {
        Decision {
            if (!UUID.fromString(id).toString().equals(id) || reward <= 0) throw new IllegalArgumentException("Nex captive quote");
            CareerBoard.word(port, 160);
            CareerBoard.word(target, 160);
            if (port.equals(target)) throw new IllegalArgumentException("Nex captive target");
        }

        Map<String,Object> wire() {
            return Map.of("id",id,"port",port,"target",target,"seed",Long.toString(seed),"reward",reward,
                    "choice",accepting ? ACCEPT : REJECT);
        }

        static Decision read(Map<String,Object> body) {
            boolean accepting = switch ((String)body.get("choice")) {
                case ACCEPT -> true;
                case REJECT -> false;
                default -> throw new IllegalArgumentException("Nex captive choice");
            };
            return new Decision((String)body.get("id"),(String)body.get("port"),(String)body.get("target"),
                    Long.parseLong((String)body.get("seed")), Math.toIntExact(((Number)body.get("reward")).longValue()),accepting);
        }
    }

    private NexCaptiveOpening() {}

    static Decision fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String,MemoryAPI> scopes) {
        var local = scopes == null ? null : scopes.get(MemKeys.LOCAL);
        var ui = sector.getCampaignUI();
        var global = sector.getMemoryWithoutUpdate();
        if (dialog == null || local == null || ui == null || ui.getCurrentInteractionDialog() != dialog
                || !(dialog.getPlugin() instanceof RuleBasedDialog rules) || rules.getMemoryMap() != scopes
                || scopes.get(MemKeys.GLOBAL) != global || !global.getBoolean(SEEN)
                || !(global.get(REF) instanceof RemnantM1 draft) || !isDraft(draft)) return null;
        String option = local.getString("$option");
        if ((!ACCEPT.equals(option) && !REJECT.equals(option)) || dialog.getOptionPanel() == null
                || !dialog.getOptionPanel().hasOption(option)) return null;
        var token = dialog.getInteractionTarget();
        var port = token == null ? null : token.getMarket();
        var target = NexCaptiveCores.target(draft);
        if (port == null || port != NexCaptiveCores.source(draft) || port.getPrimaryEntity() != token
                || token.getActivePerson() != draft.getPerson() || !NexMissionSite.current(target,sector)) return null;
        Long seed = local.get(DRAFT_SEED) instanceof Long remembered ? remembered : nativeSeed(dialog);
        if (seed == null) return null;
        return new Decision(UUID.randomUUID().toString(),port.getId(),target.getId(),seed,draft.getCreditsReward(),ACCEPT.equals(option));
    }

    static boolean rememberSeed(InteractionDialogAPI dialog, Map<String,MemoryAPI> scopes) {
        var global = scopes == null ? null : scopes.get(MemKeys.GLOBAL);
        if (dialog == null || global == null || !(global.get(REF) instanceof RemnantM1 draft)
                || !isDraft(draft) || scopes.get(MemKeys.LOCAL) == null) return false;
        var local = scopes.get(MemKeys.LOCAL);
        if (local.get(DRAFT_REF) == draft) return false;
        Long seed = nativeSeed(dialog);
        if (seed == null) return false;
        local.set(DRAFT_REF,draft);
        local.set(DRAFT_SEED,seed);
        return true;
    }

    private static Long nativeSeed(InteractionDialogAPI dialog) {
        var token = dialog.getInteractionTarget();
        var person = token == null ? null : token.getActivePerson();
        var memory = person == null ? null : person.getMemoryWithoutUpdate();
        String seed = memory == null ? null : memory.getString("$beginMission_seedExtra");
        if (seed != null) {
            try { return Long.parseLong(seed); }
            catch (NumberFormatException ignored) { /* The original bar has no active contact. */ }
        }
        var bar = BarEventManager.getInstance();
        return bar == null ? null : bar.getSeed(null,null,"");
    }

    static String decide(SectorAPI sector, String actor, Decision decision, boolean docked) {
        var data = sector.getPersistentData();
        if (data.get(APPROVAL) instanceof String raw) {
            var saved = CoopJson.parseObject(raw);
            var original = Decision.read(map(saved.get("decision")));
            if (!actor.equals(saved.get("actor")) || !decision.equals(original))
                return "TAKEN";
            return "PENDING".equals(saved.get("result")) ? resume(sector,actor,decision) : (String)saved.get("result");
        }
        var global = sector.getMemoryWithoutUpdate();
        if (global.getBoolean(SEEN) || global.getBoolean("$nex_remM1_completed")) return "TAKEN";
        if (global.getFloat("$daysSinceStart") <= 180 && !global.getBoolean("$isDevMode")) return "UNAVAILABLE";
        var port = sector.getEconomy().getMarket(decision.port());
        var target = sector.getEconomy().getMarket(decision.target());
        if (!validSource(sector,port) || !NexMissionSite.current(target,sector)) return "UNAVAILABLE";
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!docked || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || fleet.getBattle() != null || !NativeCareerMissions.near(fleet,port.getPrimaryEntity())) return null;
        var existing = global.get(REF);
        if (existing != null && (!(existing instanceof RemnantM1 draft) || !isDraft(draft))) return "TAKEN";

        var mission = existing instanceof RemnantM1 draft && sameQuote(draft,port,target,decision) ? draft : null;
        if (mission == null) {
            var spec = Global.getSettings().getMissionSpec(ID);
            if (spec == null || !(spec.createMission() instanceof RemnantM1 created) || created.getClass() != RemnantM1.class)
                return "UNAVAILABLE";
            created.setGenRandom(new Random(decision.seed()));
            created.createAndAbortIfFailed(port,false);
            if (created.isMissionCreationAborted() || !sameQuote(created,port,target,decision)) {
                created.abort();
                return "UNAVAILABLE";
            }
            mission = created;
        }
        if (mission.getPerson() == null || mission.getPerson().getMarket() != port
                || !RemnantQuestUtils.PERSON_DISSONANT.equals(mission.getPerson().getId())) return "UNAVAILABLE";
        save(sector,actor,decision,"PENDING");
        return resume(sector,actor,decision);
    }

    private static boolean sameQuote(RemnantM1 mission, MarketAPI port, MarketAPI target, Decision decision) {
        return NexCaptiveCores.source(mission) == port && NexCaptiveCores.target(mission) == target
                && mission.getCreditsReward() == decision.reward();
    }

    private static boolean validSource(SectorAPI sector, MarketAPI port) {
        return NexMissionSite.current(port,sector) && (PRISM.equals(port.getId())
                || Factions.INDEPENDENT.equals(port.getFactionId()) && sector.getEconomy().getMarket(PRISM) == null);
    }

    private static boolean isDraft(RemnantM1 mission) {
        return mission.getClass() == RemnantM1.class && !mission.isMissionCreationAborted() && mission.getCurrentStage() == null;
    }

    private static String resume(SectorAPI sector, String actor, Decision decision) {
        var global = sector.getMemoryWithoutUpdate();
        if (!decision.accepting() && global.getBoolean(SEEN) && global.get(REF) == null)
            return save(sector,actor,decision,"DECLINED");
        if (!(global.get(REF) instanceof RemnantM1 mission)) return null;
        var port = sector.getEconomy().getMarket(decision.port());
        var target = sector.getEconomy().getMarket(decision.target());
        if (!validSource(sector,port) || !NexMissionSite.current(target,sector) || !sameQuote(mission,port,target,decision))
            return save(sector,actor,decision,"UNAVAILABLE");
        if (!decision.accepting()) {
            if (!isDraft(mission)) return save(sector,actor,decision,"TAKEN");
            port.removePerson(mission.getPerson());
            global.set(SEEN,true);
            mission.abort();
            return save(sector,actor,decision,"DECLINED");
        }
        if (isDraft(mission)) {
            if (NativeCareerMissions.registerOwnedMission(sector.getPersistentData(),mission,actor) == null)
                return save(sector,actor,decision,"TAKEN");
            mission.callEvent("nex_remM1_accept",null,List.of(new Token("accept",TokenType.LITERAL)),Map.of());
        }
        if (mission.getCurrentStage() != RemnantM1.Stage.RETRIEVE_CORES || target.getMemoryWithoutUpdate().get(REF) != mission
                || !sector.getIntelManager().hasIntel(mission)) return null;
        global.set(SEEN,true);
        return save(sector,actor,decision,"ACCEPTED");
    }

    private static String save(SectorAPI sector, String actor, Decision decision, String result) {
        sector.getPersistentData().put(APPROVAL,json(Map.of("actor",actor,"decision",decision.wire(),"result",result)));
        return result;
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant.Stage.GO_TO_MAZALOT;
import static coop.compat.CoopNexCommandLedger.json;

/** The original post-Chalcedon interceptor, with dialogue eligibility and payment from its assigned pilot. */
final class KnightPatherPatrol {
    static final String PREFIX = "knightPatherPatrol.";
    static final String STOCK = "$lke_patherIntercept";
    static final String PEACE = "$coop_knightPatherPatrolReleased";
    static final String STORY = "lke_patherFleetSP";
    static final String TRAIT = "KNIGHT_PATROL_ETHOS";
    private static final String CLOSED = "$coop_knightPatherParleyClosed";
    private static final String PROOF = "knightPatherQualifications";
    private static final Set<String> TRAITS = Set.of("$ethosLiar","$ethosMercy","$ethosRuthless","$ethosOrder","$ethosSarcastic","$ethosCocky");
    private static final List<String> ATTITUDES = List.of("Faithful","Cynical","Agnostic","Pather","Atheistic");
    private static final int FAITH = 1, PATH = 2, PROTEST = 4, COTTON = 8, TEA = 16, BOOK = 32;
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> fleets;
    private final Map<String,String> owners, decisions, rejected;
    private final Map<String,Integer> qualifications = new HashMap<>();

    KnightPatherPatrol(SectorAPI sector, String host, CareerTransfers transfers,
                     Function<String,CampaignFleetAPI> fleets, Map<String,String> owners) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.fleets = fleets;
        this.owners = owners;
        decisions = CareerBoard.table(sector.getPersistentData(), "knightPatrolDecisions");
        rejected = CareerBoard.table(sector.getPersistentData(), "knightPatrolRejectedOffer");
    }

    private enum Answer {
        CONTINUE("告诉原舰长，我不会停止搜寻"), CEASE("假意答应停止搜寻"),
        MERCY("以信仰为由劝原舰长停战"), CONDEMN("以信仰为由谴责原舰长"),
        SERVE("以左径信念或江格拉经历劝原舰长放行"),
        QUESTION("询问柯顿修士的原话"), CONTACT("告诉原舰长，我有东西带给柯顿修士"),
        THREAT("威胁原舰长离开"), SARCASTIC("讥讽原舰长，再要求他离开"),
        BLUFF("花费本人 1 故事点，称奉柯顿修士之命搜寻"), CUT("结束通话");
        final String label;
        Answer(String label) { this.label = label; }
        String id() { return "KNIGHT_PATROL_" + name(); }
    }

    private record Decision(String actor, String patrol, String tx, Answer reply, int proof, boolean cocky) {
        String save() { return json(List.of(actor, patrol, tx, reply.name(), proof, cocky ? 1 : 0)); }
        static Decision read(String raw) {
            var row = (List<?>)CoopJson.parse(raw);
            return new Decision((String)row.get(0),(String)row.get(1),(String)row.get(2),Answer.valueOf((String)row.get(3)),
                    ((Number)row.get(4)).intValue(), ((Number)row.get(5)).intValue() == 1);
        }
        CareerTransfers.Effect cost() {
            return new CareerTransfers.Effect("knight-patrol." + tx + ".story", actor, NativeStoryPointReceipt.KIND, STORY, patrol, -1);
        }
    }

    private static int qualification(SectorAPI sector) {
        var memory = sector == null ? null : sector.getPlayerMemoryWithoutUpdate();
        if (memory == null) return 0;
        String ethos = "";
        int best = 3;
        for (String candidate : ATTITUDES) {
            int score = memory.getInt("$luddicAttitude" + candidate);
            if (score > best) { best = score; ethos = candidate; }
        }
        int report = "Faithful".equals(ethos) ? FAITH : "Pather".equals(ethos) ? PATH : 0;
        if (memory.getBoolean("$joinedJangalaProtest")) report |= PROTEST;
        if (memory.getBoolean("$metBrotherCotton")) report |= COTTON;
        if (memory.getInt("$satWithCottonCount") >= 2) report |= TEA;
        if (memory.getBoolean("$jaspisCottonBook")) report |= BOOK;
        return report;
    }

    static void write(SectorAPI sector, Map<String,Object> message) { message.put(PROOF, qualification(sector)); }

    static boolean patherFaith(SectorAPI sector) { return (qualification(sector) & PATH) != 0; }

    void observe(String actor, Map<String,Object> message) {
        Object value = message.get(PROOF);
        if (value instanceof Number bits && bits.longValue() >= 0 && bits.longValue() <= 63
                && (bits.intValue() & (FAITH | PATH)) != (FAITH | PATH)) qualifications.put(actor, bits.intValue());
        else qualifications.remove(actor);
    }

    private static boolean identifies(LuddicKnightErrant mission, CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getFaction() != null
                && Factions.LUDDIC_PATH.equals(fleet.getFaction().getId()) && fleet.getMemoryWithoutUpdate() != null
                && fleet.getMemoryWithoutUpdate().getBoolean(STOCK) && fleet.getMemoryWithoutUpdate().get(NativeKnightOptions.REF) == mission;
    }

    private static CampaignFleetAPI original(LuddicKnightErrant mission) {
        var matches = mission.getData(GO_TO_MAZALOT).important.stream().map(entry -> entry.entity)
                .filter(entity -> entity instanceof CampaignFleetAPI).map(CampaignFleetAPI.class::cast)
                .filter(fleet -> identifies(mission,fleet)).distinct().limit(2).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private LuddicKnightErrant live(Object intel) {
        return intel instanceof LuddicKnightErrant mission && sector.getMemoryWithoutUpdate().get(NativeKnightOptions.REF) == mission
                && mission.getCurrentStage() == GO_TO_MAZALOT && mission.getResult() == null
                && !mission.isEnding() && !mission.isEnded() ? mission : null;
    }

    void maintain(String id, Object intel) {
        String owner = owners.get(id);
        if (!(intel instanceof LuddicKnightErrant quest) || owner == null || host.equals(owner)) return;
        NexMissionTravel.bind(quest,owner);
        var mission = live(quest);
        if (mission == null) return;
        var patrol = original(mission);
        if (patrol == null || patrol.getBattle() != null || patrol.getMemoryWithoutUpdate().getBoolean(PEACE)) return;
        var current = patrol.getCurrentAssignment();
        if (!patrol.getMemoryWithoutUpdate().contains(CoopMissionPursuit.OWNER) && current != null
                && current.getAssignment() == FleetAssignment.INTERCEPT
                && (current.getTarget() == sector.getPlayerFleet() || current.getTarget() == fleets.apply(owner))) {
            float remaining = current.getMaxDurationInDays() - current.getElapsedDays();
            if (Float.isFinite(remaining) && remaining > 0) {
                patrol.removeFirstAssignment();
                CoopMissionPursuit.bind(patrol,owner,remaining);
            }
        }
    }

    boolean locked(String id, Object intel) {
        if (decisions.containsKey(id)) return true;
        var mission = live(intel);
        var patrol = mission == null ? null : original(mission);
        return patrol != null && !patrol.getMemoryWithoutUpdate().getBoolean(PEACE)
                && patrol.getMemoryWithoutUpdate().contains(CoopMissionPursuit.OWNER);
    }

    private static boolean ready(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null;
    }

    static boolean localPatrol(CampaignFleetAPI actor, String expected) {
        if (!ready(actor) || actor.getContainingLocation() == null) return false;
        return actor.getContainingLocation().getFleets().stream().filter(fleet -> ready(fleet) && fleet != actor
                && fleet.getFaction() != null && Factions.LUDDIC_PATH.equals(fleet.getFaction().getId())
                && fleet.getMemoryWithoutUpdate() != null && NativeCareerMissions.near(actor,fleet)
                && (expected.equals(fleet.getId()) && fleet.getMemoryWithoutUpdate().getBoolean(STOCK)
                || expected.equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG)))).limit(2).count() == 1;
    }

    static boolean localStory(SectorAPI sector, CampaignFleetAPI actor, String target) {
        return (qualification(sector) & (COTTON | TEA)) == COTTON && localPatrol(actor,target);
    }

    static boolean reserved(SectorAPI sector, CampaignFleetAPI fleet) {
        return sector.getMemoryWithoutUpdate().get(NativeKnightOptions.REF) instanceof LuddicKnightErrant mission
                && identifies(mission,fleet) && fleet.getMemoryWithoutUpdate().contains(CoopMissionPursuit.OWNER);
    }

    private static boolean offers(Answer reply, int proof, boolean refused) {
        return switch (reply) {
            case CEASE -> !refused;
            case MERCY, CONDEMN -> (proof & (FAITH | TEA)) == FAITH;
            case SERVE -> (proof & (PATH | PROTEST)) != 0;
            case QUESTION -> (proof & TEA) != 0;
            case CONTACT -> (proof & BOOK) != 0;
            case THREAT, SARCASTIC -> (proof & TEA) == 0;
            case BLUFF -> (proof & (COTTON | TEA)) == COTTON;
            default -> true;
        };
    }

    List<CareerBoard.Card> cards(String id, Object intel, String actor) {
        if (host.equals(actor) || !actor.equals(owners.get(id)) || decisions.containsKey(id)) return List.of();
        var mission = live(intel);
        var patrol = mission == null ? null : original(mission);
        var fleet = fleets.apply(actor);
        if (!ready(fleet) || !ready(patrol) || !NativeCareerMissions.near(fleet,patrol)
                || patrol.getMemoryWithoutUpdate().getBoolean(CLOSED) || patrol.getMemoryWithoutUpdate().getBoolean("$ignorePlayerCommRequests")
                || !actor.equals(patrol.getMemoryWithoutUpdate().get(CoopMissionPursuit.OWNER))) return List.of();
        int proof = qualifications.getOrDefault(actor,0);
        boolean refused = (actor + "|" + patrol.getId()).equals(rejected.get(id));
        var options = Arrays.stream(Answer.values()).filter(reply -> offers(reply,proof,refused))
                .map(reply -> new CareerBoard.Choice(reply.id(),reply.label)).toList();
        return List.of(CareerBoard.Card.of(PREFIX + id,4,"游侠骑士 · 左径拦截舰","与原左径舰长通话",
                actor,patrol.getId(),"原舰正在附近", Integer.toString(proof), options));
    }

    String choose(String id, Object intel, String actor, CareerBoard.Card card, String action) {
        if (!cards(id,intel,actor).contains(card)) return "原拦截舰、对话条件或任务执行人已变化";
        var reply = Arrays.stream(Answer.values()).filter(option -> option.id().equals(action)).findFirst().orElse(null);
        if (reply == null || card.choices().stream().noneMatch(option -> action.equals(option.id()))) return "此答复已经关闭";
        if (reply == Answer.CONTINUE) return "原舰长再次要求你停止搜寻。你仍可以选择如何回应。";
        if (reply == Answer.QUESTION) return "原舰长说明，他没有直接和柯顿修士交谈，只接到了转达的命令。";
        if (reply == Answer.CONTACT) return "原舰长答应转告上级，但没有承诺替你安排会面。";
        var patrol = original((LuddicKnightErrant)intel);
        var threat = reply == Answer.THREAT || reply == Answer.SARCASTIC;
        var strength = threat && patrol.getAI() != null ? patrol.getAI().pickEncounterOption(null,fleets.apply(actor),true) : null;
        var entry = new Decision(actor,patrol.getId(),UUID.randomUUID().toString(),reply,qualifications.getOrDefault(actor,0),
                strength == EncounterOption.ENGAGE || strength == EncounterOption.HOLD);
        decisions.put(id,entry.save());
        apply(id,intel,entry);
        if (reply == Answer.BLUFF) return "已请求使用本人的故事点，等待原舰与付款凭据确认";
        if (reply == Answer.CEASE && (entry.proof() & (FAITH | PATH)) == 0) return "原舰长不相信你的承诺。仍可继续交涉。";
        return "已登记本人对原左径舰长的答复";
    }

    void advance(Map<String,IntelInfoPlugin> missions) {
        for (var entry : missions.entrySet()) if (entry.getValue() instanceof LuddicKnightErrant) maintain(entry.getKey(),entry.getValue());
        for (var entry : List.copyOf(decisions.entrySet())) apply(entry.getKey(),missions.get(entry.getKey()),Decision.read(entry.getValue()));
    }

    private void apply(String id, Object intel, Decision entry) {
        var mission = live(intel);
        var patrol = mission == null ? null : original(mission);
        boolean matches = patrol != null && entry.patrol().equals(patrol.getId()) && entry.actor().equals(owners.get(id))
                && entry.actor().equals(patrol.getMemoryWithoutUpdate().get(CoopMissionPursuit.OWNER));
        if (entry.reply() == Answer.BLUFF) {
            var cost = entry.cost();
            if (matches) transfers.queue(cost);
            String status = transfers.status(cost.id());
            if (!transfers.isQueued(cost.id()) || "REFUSED".equals(status)) { decisions.remove(id); return; }
            if (!"APPLIED".equals(status)) return;
            if (!matches) {
                transfers.queue(NativeStoryPointReceipt.refund(cost));
                if ("APPLIED".equals(transfers.status(cost.id() + ".refund"))) decisions.remove(id);
                return;
            }
        }
        if (!matches) { decisions.remove(id); return; }
        if (patrol.getBattle() != null) return;
        if (entry.reply() == Answer.CEASE) trait(entry,"$ethosLiar",0);
        boolean refused = entry.reply() == Answer.CEASE && (entry.proof() & (FAITH | PATH)) == 0;
        if (refused) {
            standing(entry,patrol,-.01f,RepLevel.HOSTILE,false);
            rejected.put(id,entry.actor() + "|" + patrol.getId());
            decisions.remove(id);
            return;
        }
        switch (entry.reply()) {
            case MERCY -> trait(entry,"$ethosMercy",0);
            case CONDEMN -> { trait(entry,"$ethosRuthless",0); trait(entry,"$ethosOrder",1); }
            case SARCASTIC -> trait(entry,"$ethosSarcastic",0);
            case BLUFF -> {
                trait(entry,"$ethosLiar",0);
                transfers.queue(new CareerTransfers.Effect(entry.tx() + ".knight.cotton",entry.actor(),NativeKnightField.CONTACT,
                        "$heardCottonHearsSong","",1));
            }
            default -> { }
        }
        if (entry.cocky()) trait(entry,"$ethosCocky",1);
        boolean friendly = entry.reply() == Answer.CEASE || entry.reply() == Answer.MERCY
                || entry.reply() == Answer.SERVE || entry.reply() == Answer.BLUFF;
        if (friendly) standing(entry,patrol,.01f,RepLevel.WELCOMING,true);
        var memory = patrol.getMemoryWithoutUpdate();
        if (friendly || (entry.proof() & TEA) != 0) {
            memory.set(PEACE,true);
            Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE,"lke",false,-1);
            Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF,"lke",false,-1);
            Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"lke",true,-1);
            if (patrol.getAI() != null) patrol.getAI().setActionTextOverride(null);
            if (patrol.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
            Misc.giveStandardReturnToSourceAssignments(patrol,true);
        }
        memory.set(CLOSED,true);
        memory.set("$ignorePlayerCommRequests",true,1);
        mission.makeUnimportant(patrol);
        rejected.remove(id);
        decisions.remove(id);
    }

    private void trait(Decision action, String trait, int number) {
        transfers.queue(new CareerTransfers.Effect(action.tx() + ".knight.patrol.trait." + number,action.actor(),TRAIT,trait,"",1));
    }

    private void standing(Decision action, CampaignFleetAPI patrol, float delta, RepLevel limit, boolean faction) {
        if (patrol.getCommander() != null) {
            String person = PersonalStoryStanding.payload(patrol.getCommander(),Factions.LUDDIC_PATH,delta,limit);
            if (person != null) transfers.queue(new CareerTransfers.Effect(action.tx() + ".storyrep.0",action.actor(),PersonalStoryStanding.KIND,"",person,1));
        }
        if (faction) {
            String side = PersonalStoryStanding.payload(null,Factions.LUDDIC_PATH,delta,limit);
            transfers.queue(new CareerTransfers.Effect(action.tx() + ".storyrep.1",action.actor(),PersonalStoryStanding.KIND,"",side,1));
        }
    }

    static boolean validTrait(String id, String item, String payload, int quantity) {
        return quantity == 1 && payload.isEmpty() && TRAITS.contains(item) && id.matches("[a-f0-9-]{36}\\.knight\\.patrol\\.trait\\.[01]");
    }
}

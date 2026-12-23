package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import com.fs.starfarer.api.impl.campaign.missions.FleetCreatorMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import org.lwjgl.util.vector.Vector2f;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** The independent contractor spawned by the native protection agreement. */
final class PirateProtectionMercenaries {
    static final String PREFIX = CrisisPirateProtection.PREFIX + "merc.";
    static final String STORY = "pskMerc_story";
    private static final String STOCK = "$psk_merc";
    private static final String CONTRACT = "$coop_pirateMercenaryPact";
    private static final String REFS = "coop.career.pirateMercenaryRefs.v1";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> pilots;
    private final BiPredicate<String,String> openPact;

    PirateProtectionMercenaries(SectorAPI sector,CareerTransfers transfers,Function<String,CampaignFleetAPI> pilots,
                               BiPredicate<String,String> openPact) {
        this.sector = sector;
        this.transfers = transfers;
        this.pilots = pilots;
        this.openPact = openPact;
    }

    static final class Arrival {
        private boolean sampled;
        private boolean inside;

        boolean entered(CampaignFleetAPI signer,StarSystemAPI system) {
            if (!ready(signer) || signer.getContainingLocation() == null) return false;
            boolean present = signer.getContainingLocation() == system;
            boolean arrived = sampled && !inside && present;
            inside = present;
            sampled = true;
            return arrived;
        }
    }

    private enum Answer {
        THANKS("感谢提醒并关闭通讯"), ATTACK("结束通讯并准备迎战"),
        THREAT("以本人舰队实力要求佣兵离开"), STORY("花费本人 1 故事点劝佣兵取消合同");
        private final String label;
        Answer(String label) { this.label = label; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice("PIRATE_MERC_" + name(),label); }
    }

    private record Pact(String order,String owner,String base) {
        String wire() { return json(List.of(order,owner,base)); }

        static Pact read(CampaignFleetAPI fleet) {
            if (fleet == null || fleet.getMemoryWithoutUpdate() == null || !fleet.getMemoryWithoutUpdate().getBoolean(STOCK)
                    || !(fleet.getMemoryWithoutUpdate().get(CONTRACT) instanceof String raw)) return null;
            var fields = (List<?>)CoopJson.parse(raw);
            return new Pact((String)fields.get(0),(String)fields.get(1),(String)fields.get(2));
        }
    }

    private record Payment(String actor,String id,String fleet) {
        String wire() { return json(List.of(actor,id,fleet)); }
        static Payment read(String raw) {
            var row = (List<?>)CoopJson.parse(raw);
            return new Payment((String)row.get(0),(String)row.get(1),(String)row.get(2));
        }
        CareerTransfers.Effect cost() {
            return new CareerTransfers.Effect("pirate-merc." + id + ".story",actor,NativeStoryPointReceipt.KIND,STORY,fleet,-1);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String,CampaignFleetAPI> fleets(SectorAPI sector) {
        return (Map<String,CampaignFleetAPI>)sector.getPersistentData().computeIfAbsent(REFS,key -> new LinkedHashMap<String,CampaignFleetAPI>());
    }

    private Map<String,String> payments() { return CareerBoard.table(sector.getPersistentData(),"pirateMercenaryParleys"); }

    private static boolean ready(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null;
    }

    static JumpPointAPI spawnPoint(CampaignFleetAPI signer,StarSystemAPI system) {
        if (!ready(signer) || signer.getContainingLocation() != system || signer.getLocation() == null) return null;
        var point = Misc.findNearestJumpPointTo(signer);
        return point != null && Misc.getDistance(signer,point) <= 500f ? point : null;
    }

    static void spawn(SectorAPI sector,PirateBaseIntel base,CampaignFleetAPI signer,Random random,String order,String owner,String address) {
        var system = base.getSystem();
        if (spawnPoint(signer,system) == null || base.getTier() == null || base.getEntity() == null) return;
        int difficulty = 3 + base.getTier().ordinal() + random.nextInt(3);
        var mission = new FleetCreatorMission(random);
        mission.beginFleet();
        mission.createQualityFleet(difficulty,Factions.MERCENARY,system.getLocation());
        mission.triggerSetFleetFaction(Factions.INDEPENDENT);
        mission.triggerMakeLowRepImpact();
        mission.triggerFleetSetAllWeapons();
        mission.triggerFleetMakeImportantPermanent(null);
        mission.triggerSetFleetMemoryValue(STOCK,true);
        var mercenary = mission.createFleet();
        if (mercenary == null) return;
        var point = Misc.getPointAtRadius(new Vector2f(signer.getLocation()),400f);
        system.addEntity(mercenary);
        mercenary.setLocation(point.x,point.y);
        var staging = system.createToken(point);
        String name = base.getEntity().getName();
        mercenary.addAssignment(FleetAssignment.ORBIT_AGGRESSIVE,staging,2f + 3f * random.nextFloat(),"准备对" + name + "发动攻击");
        mercenary.addAssignment(FleetAssignment.GO_TO_LOCATION,base.getEntity(),20f,"前往" + name);
        mercenary.addScript(new MissionFleetAutoDespawn(null,mercenary));
        mercenary.addAssignmentAtStart(FleetAssignment.INTERCEPT,signer,1f,null);
        mercenary.getMemoryWithoutUpdate().set(CONTRACT,new Pact(order,owner,address).wire());
        fleets(sector).put(mercenary.getId(),mercenary);
    }

    static boolean localStory(CampaignFleetAPI signer,String original) {
        if (!ready(signer) || signer.getContainingLocation() == null) return false;
        return signer.getContainingLocation().getFleets().stream().filter(fleet -> ready(fleet) && fleet != signer
                && fleet.getFaction() != null && Factions.INDEPENDENT.equals(fleet.getFaction().getId())
                && NativeCareerMissions.near(signer,fleet) && fleet.getMemoryWithoutUpdate() != null
                && (original.equals(fleet.getId()) && fleet.getMemoryWithoutUpdate().getBoolean(STOCK)
                || original.equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG)))).limit(2).count() == 1;
    }

    static boolean reserved(CampaignFleetAPI fleet) { return Pact.read(fleet) != null; }

    private Pact current(CampaignFleetAPI mercenary,String actor) {
        var pact = Pact.read(mercenary);
        return pact != null && actor.equals(pact.owner()) && openPact.test(pact.base(),pact.order()) ? pact : null;
    }

    List<CareerBoard.Card> cards(String actor) {
        var pilot = pilots.apply(actor);
        if (!ready(pilot)) return List.of();
        return fleets(sector).entrySet().stream().filter(entry -> eligible(actor,pilot,entry.getValue()))
                .map(entry -> card(actor,entry.getValue())).toList();
    }

    private boolean eligible(String actor,CampaignFleetAPI pilot,CampaignFleetAPI mercenary) {
        return ready(mercenary) && current(mercenary,actor) != null && !payments().containsKey(mercenary.getId())
                && !mercenary.getMemoryWithoutUpdate().getBoolean("$ignorePlayerCommRequests") && NativeCareerMissions.near(pilot,mercenary);
    }

    private CareerBoard.Card card(String actor,CampaignFleetAPI mercenary) {
        var choices = Arrays.stream(Answer.values()).map(Answer::choice).toList();
        String id = PREFIX + CareerBoard.hash(mercenary.getId());
        return CareerBoard.Card.of(id,8,"海盗保护协议 · 佣兵舰队","这支舰队正准备袭击协议对应的海盗基地",
                actor,mercenary.getId(),"可联系原佣兵指挥官",Pact.read(mercenary).order(),choices);
    }

    String execute(String actor,CareerBoard.Card card,String decision) {
        if (!cards(actor).contains(card)) return "原佣兵、保护协议或执行人已变化";
        var answer = Arrays.stream(Answer.values()).filter(value -> value.choice().id().equals(decision)).findFirst().orElse(null);
        if (answer == null) return "该答复已关闭";
        var mercenary = fleets(sector).get(card.target());
        if (answer == Answer.STORY) {
            var payment = new Payment(actor,UUID.randomUUID().toString(),mercenary.getId());
            payments().put(mercenary.getId(),payment.wire());
            transfers.queue(payment.cost());
            return "已提交本人劝退请求，等待故事点回执";
        }
        mercenary.getMemoryWithoutUpdate().set("$ignorePlayerCommRequests",true,1f);
        if (answer == Answer.ATTACK) {
            var memory = mercenary.getMemoryWithoutUpdate();
            Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE,"psk",true,0f);
            Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE,"psk",true,0f);
            CoopMissionPursuit.bind(mercenary,actor,1f);
            return "原佣兵舰队已准备开战";
        }
        if (answer == Answer.THREAT) {
            var strength = mercenary.getAI() == null ? null : mercenary.getAI().pickEncounterOption(null,pilots.apply(actor),true);
            boolean conceded = strength != null && strength != EncounterOption.ENGAGE;
            consequence(mercenary,actor,UUID.randomUUID().toString(),conceded ? -.10f : -.05f,conceded ? -.05f : -.01f);
            if (conceded) leave(mercenary);
            return conceded ? "佣兵放弃原合同并撤离" : "佣兵拒绝威胁，继续执行合同";
        }
        return "已告知原佣兵指挥官收到提醒";
    }

    void advance() {
        for (var entry : List.copyOf(payments().entrySet())) {
            var payment = Payment.read(entry.getValue());
            var cost = payment.cost();
            String status = transfers.status(cost.id());
            var mercenary = fleets(sector).get(payment.fleet());
            if ("REFUSED".equals(status)) { payments().remove(entry.getKey()); continue; }
            if (!"APPLIED".equals(status)) continue;
            if (mercenary != null && mercenary.getBattle() != null) continue;
            if (!ready(mercenary) || current(mercenary,payment.actor()) == null) {
                var refund = NativeStoryPointReceipt.refund(cost);
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) payments().remove(entry.getKey());
                continue;
            }
            consequence(mercenary,payment.actor(),payment.id(),.05f,0);
            leave(mercenary);
            payments().remove(entry.getKey());
        }
        fleets(sector).entrySet().removeIf(entry -> !entry.getValue().isAlive() || entry.getValue().isDespawning());
    }

    private void consequence(CampaignFleetAPI mercenary,String actor,String receipt,float contact,float faction) {
        String id = mercenary.getFaction().getId();
        if (mercenary.getCommander() != null) PersonalStoryStanding.queue(transfers,receipt,actor,mercenary.getCommander(),id,contact,null,0);
        if (faction != 0) PersonalStoryStanding.queue(transfers,receipt,actor,null,id,faction,null,1);
    }

    private void leave(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE,"psk",false,-1f);
        Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"psk",true,-1f);
        if (fleet.getAI() != null) fleet.getAI().setActionTextOverride(null);
        if (fleet.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(fleet,true);
        fleets(sector).remove(fleet.getId());
    }
}

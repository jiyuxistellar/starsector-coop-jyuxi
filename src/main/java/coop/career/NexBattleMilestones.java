package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.net.CoopJson;
import exerelin.campaign.intel.MilestoneTracker;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Maps proven battle returns to the D tracker on each participating player's own campaign. */
public final class NexBattleMilestones {
    static final String KIND = "NEX_BATTLE_MILESTONE";
    private static final String TABLE = "nexBattleMilestoneRosters";
    private static final String LOCAL_LOSSES = "nexBattleMilestoneNativeLosses";
    private static final String ELITE = "eliteCrew";
    private static final String OMEGA = "defeatOmega";
    private static final String TESSERACT = "$nex_defeatedTesseract";
    private static final Set<String> MILESTONES = Set.of("firstBattle","encounterRemnants",OMEGA,"firstStation",
            "defeatNexus","firstCapital","defeatZiggurat",ELITE);
    private static final int STATION = 1, CAPITAL = 2, TESSERACT_HULL = 4, ZIGGURAT = 8;

    private NexBattleMilestones() {}
    private static final String DEPLOYED="nexBattleDeployment";
    /** Host evidence only. Do not narrow the consent roster used to recover the original encounter. */
    public static void participation(Map<String,Object> data,String id,Set<String> effective){
        var round=CoopEncounterRounds.get(data,id);
        if(round==null || !round.players().containsAll(effective))
            throw new IllegalArgumentException("unknown milestone participant");
        var proofs=CareerBoard.table(data,DEPLOYED);
        String value=json(effective.stream().sorted().toList());
        String prior=proofs.get(id);
        if(prior!=null && !prior.equals(value))throw new IllegalStateException("conflicting milestone participation");
        if(prior==null)boundedPut(proofs,id,value);
    }

    public static boolean active(SectorAPI sector) {
        return sector != null && NexInvasionReceipts.enabled(sector) && Global.getSettings().getBoolean("nex_milestones");
    }

    public static void open(SectorAPI sector,CoopEncounterRounds.Round round,Function<String,CampaignFleetAPI> fleet) {
        if (!active(sector)) return;
        snapshot(sector.getPersistentData(),round,fleet);
    }

    static void snapshot(Map<String,Object> data,CoopEncounterRounds.Round round,Function<String,CampaignFleetAPI> fleet) {
        if (round == null || !round.equals(CoopEncounterRounds.get(data,round.id()))) return;
        var table = CareerBoard.table(data,TABLE);
        for (String target : round.targets()) {
            String key = json(List.of(round.id(),target));
            if (table.containsKey(key)) continue;
            var enemy = fleet.apply(target);
            if (enemy == null || enemy.getFaction() == null || enemy.getFaction().isPlayerFaction() || enemy.getFleetData() == null) continue;
            String faction = enemy.getFaction().getId();
            if (faction == null || faction.isBlank()) continue;
            var members = new TreeMap<String,Integer>();
            var roster = enemy.getFleetData().getMembersListCopy();
            if (roster == null || roster.isEmpty()) continue;
            for (var member : roster) if (member != null && member.getId() != null && !member.getId().isBlank()) {
                members.put(member.getId(),mark(member));
            }
            if (members.size() != roster.size()) continue;
            boundedPut(table,key,json(Map.of("faction",faction,"members",members)));
        }
    }

    private static void boundedPut(Map<String,String> table,String key,String raw) {
        table.put(key,raw);
    }

    public static void nativeCasualties(SectorAPI sector,CoopEncounterRounds.Round round,String target,
                                        CampaignFleetAPI fleet,Set<FleetMemberAPI> casualties) {
        if (!active(sector) || round == null || !round.targets().contains(target)) return;
        var data = sector.getPersistentData();
        snapshot(data,round,key -> target.equals(key) ? fleet : null);
        if (casualties.isEmpty()) return;
        String key = json(List.of(round.id(),target));
        if (!CareerBoard.table(data,TABLE).containsKey(key)) return;
        var witnessed = casualties.stream().map(FleetMemberAPI::getId).filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (witnessed.isEmpty()) return;
        boundedPut(CareerBoard.table(data,LOCAL_LOSSES),key,json(witnessed));
    }

    private static int mark(FleetMemberAPI member) {
        int bitmask = member.isStation() ? STATION : member.isCapital() && !member.isCivilian() ? CAPITAL : 0;
        if ("ziggurat".equals(member.getHullId())) bitmask |= ZIGGURAT;
        var spec = member.getHullSpec();
        if (spec != null && spec.hasTag(Tags.OMEGA) && spec.getHullSize() != null && spec.getHullSize().compareTo(HullSize.CRUISER) >= 0)
            bitmask |= TESSERACT_HULL;
        return bitmask;
    }

    public static void returnSettled(SectorAPI sector,String round,String authority,boolean won) {
        if (active(sector)) settle(sector.getPersistentData(),round,authority,won);
    }

    /** A sealed defeat can still qualify for the native damage milestones. */
    public static void delegatedLosses(SectorAPI sector,String round,String authority,String target,Set<String> members) {
        if (active(sector)) recordDelegatedLosses(sector.getPersistentData(),round,authority,target,members);
    }

    static void recordDelegatedLosses(Map<String,Object> data,String roundId,String authority,String target,Set<String> members) {
        var round=CoopEncounterRounds.get(data,roundId);
        if (round==null || !round.authority().equals(authority) || !round.targets().contains(target)
                || members.isEmpty()) return;
        String key=json(List.of(roundId,target));
        String saved=CareerBoard.table(data,TABLE).get(key);
        if (saved==null || !(CoopJson.parseObject(saved).get("members") instanceof Map<?,?> original)
                || !original.keySet().containsAll(members)) return;
        var losses=CareerBoard.table(data,LOCAL_LOSSES);
        String encoded=json(members.stream().sorted().toList());
        String prior=losses.get(key);
        if (prior==null) boundedPut(losses,key,encoded);
        else if (!prior.equals(encoded)) return;
        settle(data,roundId,authority,false);
    }

    static void settle(Map<String,Object> data,String roundId,String authority,boolean victory) {
        var round = CoopEncounterRounds.get(data,roundId);
        if (round == null || !round.authority().equals(authority)) return;
        var facts = new LinkedHashSet<String>();
        var table = CareerBoard.table(data,TABLE);
        for (String target : round.targets()) {
            String targetKey = json(List.of(round.id(),target));
            String raw = table.get(targetKey);
            if (raw == null) continue;
            var roster = CoopJson.parseObject(raw);
            boolean remnant = Factions.REMNANTS.equals(roster.get("faction"));
            boolean omega = Factions.OMEGA.equals(roster.get("faction"));
            if (remnant) facts.add("encounterRemnants");
            var loss = CoopEncounterRounds.casualties(data,round.id(),target);
            var members = new LinkedHashSet<String>();
            if (loss != null && loss.returnSettled() && authority.equals(loss.authority())) members.addAll(loss.memberIds());
            String local = CareerBoard.table(data,LOCAL_LOSSES).get(targetKey);
            if (local != null) for (Object witnessed : (List<?>)CoopJson.parse(local)) members.add((String)witnessed);
            var original = (Map<?,?>)roster.get("members");
            for (String destroyed : members) {
                if (!(original.get(destroyed) instanceof Number entry)) continue;
                milestones(facts,entry.intValue(),remnant,omega,victory);
            }
        }
        String proof=CareerBoard.table(data,DEPLOYED).get(roundId);
        if(proof==null)return;
        var deployed=(List<?>)CoopJson.parse(proof);
        if(!round.players().containsAll(deployed))throw new IllegalStateException("unbound milestone roster");
        for (String actor : round.players()) {
            if(!deployed.contains(actor))continue;
            for (String id : facts) queue(data,actor,id,"");
            queue(data,actor,ELITE,round.id());
        }
    }

    private static void milestones(Collection<String> facts,int marks,boolean remnant,boolean omega,boolean victory) {
        facts.add("firstBattle");
        if ((marks & STATION) != 0) {
            facts.add("firstStation");
            if (remnant) facts.add("defeatNexus");
        }
        if ((marks & CAPITAL) != 0) facts.add("firstCapital");
        if ((marks & ZIGGURAT) != 0) facts.add("defeatZiggurat");
        if (victory && (remnant || omega) && (marks & TESSERACT_HULL) != 0) facts.add(OMEGA);
    }

    private static void queue(Map<String,Object> data,String actor,String item,String witness) {
        String id = "nex-battle-milestone." + CareerBoard.hash(json(List.of(actor,item,witness)));
        CareerTransfers.queue(data,new CareerTransfers.Effect(id,actor,KIND,item,"",1));
    }

    static boolean valid(String id,String item,String payload,int amount) {
        return amount == 1 && payload.isEmpty() && MILESTONES.contains(item) && id.matches("nex-battle-milestone\\.[a-f0-9-]{36}");
    }

    static String apply(CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() != fleet || fleet == null || sector.getMemoryWithoutUpdate() == null
                || !(sector.getMemoryWithoutUpdate().get(MilestoneTracker.MEMORY_KEY) instanceof MilestoneTracker tracker)) return "WAIT";
        String id = effect.item();
        if (ELITE.equals(id) && !qualifiedOfficers(fleet)) return "APPLIED";
        if (OMEGA.equals(id)) {
            var character = sector.getCharacterData();
            if (character == null || character.getMemoryWithoutUpdate() == null) return "WAIT";
            character.getMemoryWithoutUpdate().set(TESSERACT,true);
        }
        if (!tracker.wasMilestoneAwarded(id)) tracker.awardMilestone(id);
        return "APPLIED";
    }

    private static boolean qualifiedOfficers(CampaignFleetAPI fleet) {
        if (fleet.getFleetData() == null) return false;
        var officers = fleet.getFleetData().getOfficersCopy();
        return officers != null && officers.stream().filter(officer -> officer != null && officer.getPerson() != null
                && officer.getPerson().getStats() != null && officer.getPerson().getStats().getLevel() >= 5).limit(8).count() == 8;
    }
}

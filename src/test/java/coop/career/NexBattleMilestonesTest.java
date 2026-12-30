package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.MilestoneTracker;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexBattleMilestonesTest {
    private static final Set<String> REWARDS = Set.of("encounterRemnants","firstBattle","firstStation", "firstCapital",
            "defeatNexus","defeatZiggurat","defeatOmega","eliteCrew");

    @Test void participantsReceiveOnlyMilestonesFromTheFrozenNativeTargetAndCanReconnectBeforePayment() throws Exception {
        var prior = Global.getSector();
        var priorSettings = Global.getSettings();
        var definitions = new JSONObject();
        var configured = new LinkedHashSet<>(REWARDS);
        configured.addAll(List.of("firstColony","colonySize5","survey100","maxRep","firstRaid","agentLevel5","agentAction15"));
        for (String id : configured) definitions.put(id,new JSONObject().put("name",id).put("desc",id).put("points",1));
        var settings = new JSONObject().put("milestones",definitions);
        Global.setSettings(proxy(SettingsAPI.class,(method,args) -> "getMergedJSONForMod".equals(method) ? settings : null));
        try {
            var seats = List.of("H","A","B","C");
            for (String observer : seats) {
                var data = new HashMap<String,Object>();
                var using = new LinkedHashSet<>(seats);
                using.remove(observer);
                String authority = using.iterator().next();
                var round = CoopEncounterRounds.seal(data,"round","",authority,authority,using,List.of("target"));
                var enemy = enemy("target",List.of(member("base","station",true,false,false),
                        member("cruiser","tesseract",false,false,true),member("cap","paragon",false,true,false),
                        member("zig","ziggurat",false,false,false)));
                NexBattleMilestones.snapshot(data,round,id -> enemy);
                NexBattleMilestones.participation(data,round.id(),round.players());
                NexBattleMilestones.snapshot(data,round,id -> enemy("substitute",List.of(member("new","new",false,false,true))));
                assertNull(CoopEncounterRounds.confirmCasualties(data,"round",observer,"target",123L,Set.of("cruiser")));
                CoopEncounterRounds.confirmCasualties(data,"round",authority,"target",123L,Set.of("base","cruiser","cap","zig","new"));
                NexBattleMilestones.settle(data,"round",observer,true);
                var transfers = new CareerTransfers(data,"staff");
                for (String actor : seats) assertTrue(transfers.pending(actor).isEmpty());
                CoopEncounterRounds.settleCasualtyReturn(data,"round",authority,"target");
                NexBattleMilestones.settle(data,"round",authority,true);
                NexBattleMilestones.settle(data,"round",authority,true);
                assertTrue(transfers.pending(observer).isEmpty());
                for (String actor : using) {
                    var tracker = new Tracker();
                    var memory = ApiProxies.memory(new HashMap<>(Map.of(MilestoneTracker.MEMORY_KEY,tracker)));
                    var characterMemory = ApiProxies.memory(new HashMap<>());
                    var character = proxy(CharacterDataAPI.class,(method,args) -> "getMemoryWithoutUpdate".equals(method) ? characterMemory : null);
                    boolean fullCrew = "H".equals(actor) || "C".equals(actor);
                    var stats = proxy(MutableCharacterStatsAPI.class,(method,args) -> "getLevel".equals(method) ? 5 : null);
                    var person = proxy(PersonAPI.class,(method,args) -> "getStats".equals(method) ? stats : null);
                    var officer = proxy(OfficerDataAPI.class,(method,args) -> "getPerson".equals(method) ? person : null);
                    var roster = new java.util.ArrayList<OfficerDataAPI>();
                    for (int i = 0; i < (fullCrew ? 8 : 7); i++) roster.add(officer);
                    var fleetData = proxy(FleetDataAPI.class,(method,args) -> "getOfficersCopy".equals(method) ? roster : null);
                    var fleet = proxy(CampaignFleetAPI.class,(method,args) -> "getFleetData".equals(method) ? fleetData : null);
                    var sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
                        case "getMemoryWithoutUpdate" -> memory;
                        case "getCharacterData" -> character;
                        case "getPlayerFleet" -> fleet;
                        default -> null;
                    });
                    Global.setSector(sector);
                    assertEquals(REWARDS,transfers.pending(actor).stream().map(CareerTransfers.Effect::item).collect(Collectors.toSet()));
                    for (var effect : transfers.pending(actor)) {
                        assertEquals("REFUSED",transfers.apply(observer,effect,fleet));
                        assertEquals("APPLIED",new CareerTransfers(data,"staff").apply(actor,effect,fleet));
                        assertEquals("APPLIED",new CareerTransfers(data,"staff").apply(actor,effect,fleet));
                    }
                    assertEquals(fullCrew ? 8 : 7,tracker.awards.size());
                    assertTrue(tracker.awards.contains("defeatOmega"));
                    assertTrue(characterMemory.getBoolean("$nex_defeatedTesseract"));
                }
            }
        } finally { Global.setSector(prior); Global.setSettings(priorSettings); }
    }

    @Test void losingTheRoundKeepsFirstBattleButTheTesseractAndUnprovenHullAwardsStayUnavailable() {
        var data = new HashMap<String,Object>();
        var round = CoopEncounterRounds.seal(data,"round","","B","B",Set.of("B","C"),List.of("target"));
        var enemy = enemy("target",List.of(member("cruiser","tesseract",false,false,true),member("cap","paragon",false,true,false)));
        NexBattleMilestones.snapshot(data,round,id -> enemy);
                NexBattleMilestones.participation(data,round.id(),round.players());
        var transfers = new CareerTransfers(data,"room");
        NexBattleMilestones.recordDelegatedLosses(data,"round","C","target",Set.of("cap"));
        NexBattleMilestones.recordDelegatedLosses(data,"round","B","target",Set.of("cruiser","forged-station"));
        assertTrue(transfers.pending("B").isEmpty());
        NexBattleMilestones.recordDelegatedLosses(data,"round","B","target",Set.of("cruiser","cap"));
        NexBattleMilestones.recordDelegatedLosses(data,"round","B","target",Set.of("cruiser","cap"));
        assertNull(CoopEncounterRounds.casualties(data,"round","target"));
        for (String actor : List.of("B","C")) assertEquals(Set.of("firstBattle","firstCapital","encounterRemnants","eliteCrew"),
                transfers.pending(actor).stream().map(CareerTransfers.Effect::item).collect(Collectors.toSet()));
        assertTrue(transfers.pending("A").isEmpty());
        assertTrue(transfers.pending("H").isEmpty());
    }

    private static CampaignFleetAPI enemy(String id,List<FleetMemberAPI> members) {
        var faction = proxy(FactionAPI.class,(method,args) -> "getId".equals(method) ? Factions.REMNANTS : null);
        var data = proxy(FleetDataAPI.class,(method,args) -> "getMembersListCopy".equals(method) ? members : null);
        return proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
            case "getId" -> id;
            case "getFaction" -> faction;
            case "getFleetData" -> data;
            default -> null;
        });
    }

    private static FleetMemberAPI member(String id,String hull,boolean station,boolean capital,boolean omega) {
        var spec = proxy(ShipHullSpecAPI.class,(method,args) -> switch (method) {
            case "hasTag" -> omega && Tags.OMEGA.equals(args[0]);
            case "getHullSize" -> capital ? HullSize.CAPITAL_SHIP : HullSize.CRUISER;
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(method,args) -> switch (method) {
            case "getId" -> id;
            case "getHullId" -> hull;
            case "isStation" -> station;
            case "isCapital" -> capital;
            case "getHullSpec" -> spec;
            default -> null;
        });
    }

    private static final class Tracker extends MilestoneTracker {
        final List<String> awards = new java.util.ArrayList<>();
        @Override public boolean wasMilestoneAwarded(String id) { return awards.contains(id); }
        @Override public void awardMilestone(String id) { awards.add(id); }
    }

    @Test void expiredZeroSeatCannotConsumeTheHostsFirstBattleEvenOnReplay() throws Exception {
        var sector=Global.getSector();
        var settings=Global.getSettings();
        var definitions=new JSONObject();
        var configured=new LinkedHashSet<>(REWARDS);
        configured.addAll(List.of("firstColony","colonySize5","survey100","maxRep","firstRaid","agentLevel5","agentAction15"));
        for(String id:configured)definitions.put(id,new JSONObject().put("name",id).put("desc",id).put("points",1));
        var config=new JSONObject().put("milestones",definitions);
        Global.setSettings(proxy(SettingsAPI.class,(m,a)->"getMergedJSONForMod".equals(m)?config:null));
        try {
            var data=new HashMap<String,Object>();
            var r=CoopEncounterRounds.seal(data,"d14","","H","H",Set.of("H","A"),List.of("target"));
            NexBattleMilestones.snapshot(data,r,id->enemy("target",List.of(member("frigate","wolf",false,false,false))));
            NexBattleMilestones.participation(data,r.id(),Set.of("H"));
            CoopEncounterRounds.confirmCasualties(data,r.id(),"H","target",123L,Set.of("frigate"));
            CoopEncounterRounds.settleCasualtyReturn(data,r.id(),"H","target");
            NexBattleMilestones.settle(data,r.id(),"H",true);
            var transfers=new CareerTransfers(data,"room");
            assertTrue(transfers.pending("A").isEmpty());
            var first=transfers.pending("H").stream().filter(x->x.item().equals("firstBattle")).toList();
            assertEquals(1,first.size());
            var tracker=new Tracker();
            var memory=ApiProxies.memory(new HashMap<>(Map.of(MilestoneTracker.MEMORY_KEY,tracker)));
            var fleet=proxy(CampaignFleetAPI.class,(m,a)->null);
            Global.setSector(proxy(SectorAPI.class,(m,a)->switch(m){
                case "getMemoryWithoutUpdate"->memory;
                case "getPlayerFleet"->fleet;
                default->null;
            }));
            assertEquals("REFUSED",transfers.apply("A",first.get(0),fleet));
            assertTrue(tracker.awards.isEmpty());
            for(int attempt=0;attempt<2;attempt++){
                NexBattleMilestones.settle(data,r.id(),"H",true);
                var reload=new CareerTransfers(data,"room");
                assertTrue(reload.pending("A").isEmpty());
                assertEquals("APPLIED",reload.apply("H",first.get(0),fleet));
                assertEquals(List.of("firstBattle"),tracker.awards);
            }
        }finally{Global.setSector(sector);Global.setSettings(settings);}
    }

    @Test void zeroDeploymentKeepsNoFirstBattleEvenAfterFourReloads(){
        var data=new HashMap<String,Object>();
        var r=CoopEncounterRounds.seal(data,"d07","","A","A",Set.of("A","B"),List.of("target"));
        NexBattleMilestones.snapshot(data,r,id->enemy("target",List.of(member("cap","paragon",false,true,false))));
        NexBattleMilestones.recordDelegatedLosses(data,"d07","A","target",Set.of("cap"));
        var transfers=new CareerTransfers(data,"room");
        assertTrue(transfers.pending("A").isEmpty());assertTrue(transfers.pending("B").isEmpty());
        NexBattleMilestones.participation(data,"d07",Set.of("A"));
        assertThrows(IllegalStateException.class,()->NexBattleMilestones.participation(data,"d07",Set.of("B","A")));
        for(int i=0;i<4;i++){
            NexBattleMilestones.settle(data,"d07","A",true);
            var read=new CareerTransfers(data,"room");
            assertEquals(1,read.pending("A").stream().filter(x->x.item().equals("firstBattle")).count());
            assertTrue(read.pending("B").isEmpty());
        }
        System.out.println("D07 milestone transfer replay x4 deployed=A firstBattle=1 undeployed=B all=0");
    }
}

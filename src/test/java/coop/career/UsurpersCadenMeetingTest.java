package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.fleets.PersonalFleetHoracioCaden;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class UsurpersCadenMeetingTest {
    @Test void theSameNativeArmadaResolvesHandoverProtectionAndHostilityForTheActualActor() throws Exception {
        var prior=Global.getSector();
        var previousSettings=Global.getSettings();
        var previousFactory=Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            var actors=List.of("A","B","C");
            for (String actor:actors) {
                var save=new HashMap<String,Object>();
                var memory=ApiProxies.memory(new HashMap<>());
                var scripts=new ArrayList<EveryFrameScript>();
                var sector=proxy(SectorAPI.class,(method,args)->switch(method) {
                    case "getMemoryWithoutUpdate" -> memory;
                    case "getPersistentData" -> save;
                    case "getScripts" -> scripts;
                    case "addScript" -> { scripts.add((EveryFrameScript)args[0]); yield null; }
                    default -> null;
                });
                Global.setSector(sector);
                var cadenFaction=proxy(FactionAPI.class,(method,args)->"getId".equals(method)?Factions.DIKTAT:null);
                var caden=proxy(PersonAPI.class,(method,args)->switch(method) {
                    case "getId" -> "caden";
                    case "getFaction" -> cadenFaction;
                    case "getName" -> new FullName("Horacio","Caden",FullName.Gender.MALE);
                    case "getGender" -> FullName.Gender.MALE;
                    default -> null;
                });
                var location=proxy(LocationAPI.class,(method,args)->null);
                var visitorPosition=new Vector2f(500,0);
                var traveller=proxy(CampaignFleetAPI.class,(method,args)->switch(method) {
                    case "isAlive" -> true;
                    case "getContainingLocation" -> location;
                    case "getLocation" -> visitorPosition;
                    default -> null;
                });
                var fleetMemory=ApiProxies.memory(new HashMap<>());
                var original=proxy(CampaignFleetAPI.class,(method,args)->switch(method) {
                    case "getId" -> "native-caden-armada";
                    case "isAlive" -> true;
                    case "getCommander" -> caden;
                    case "getFaction" -> cadenFaction;
                    case "getContainingLocation" -> location;
                    case "getLocation" -> new Vector2f();
                    case "getMemoryWithoutUpdate" -> fleetMemory;
                    default -> null;
                });
                var stock=new PersonalFleetHoracioCaden();
                var mission=new TheUsurpers();
                mission.setMissionId("sdtu");
                FourPlayerFieldReviewTest.field(mission,"currentStage",TheUsurpers.Stage.MEET_CADEN);
                FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class,mission,"caden",caden);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class,mission,"xpRewardLow",2000);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class,mission,"xpRewardMedium",5000);
                NativeContactProductionLifecycleTest.field(TheUsurpers.class,mission,"xpRewardHigh",12000);
                mission.connectWithGlobalFlag(TheUsurpers.Stage.MEET_CADEN,TheUsurpers.Stage.AGAIN_WTH_MACARIO,"$sdtu_reportToMacario2");
                memory.set(UsurpersIntervention.REF,mission);
                memory.set("$sdtu_meetCaden",true);
                boolean protection="B".equals(actor);
                memory.set("$sdtu_umbraAgentCoop",protection);
                memory.set("$sdtu_knowMacarioWasLuddic",protection);
                var nativeIds=Map.<String,IntelInfoPlugin>of("usurpers",mission);
                save.put(NativeCareerMissions.REFERENCES,nativeIds);
                var wallet=new CareerTransfers(save,"H");
                var waypoints=new NativeStoryWaypoints(sector,"H",p->traveller,(p,m)->false,wallet);
                assertTrue(waypoints.choices(mission,actor,actor,null).isEmpty());
                stock.setFleet(original);
                assertTrue(waypoints.choices(mission,actor,actor,null).isEmpty());
                visitorPosition.set(100,0);
                String action=UsurpersCadenMeeting.PREFIX+switch(actor) {
                    case "A" -> "HAND_OVER";
                    case "B" -> "COVER";
                    default -> "PROVOKE";
                };
                assertTrue(waypoints.choices(mission,actor,actor,null).stream().anyMatch(choice->action.equals(choice.id())));
                for (String other:List.of("H","A","B","C")) if (!actor.equals(other)) {
                    assertTrue(waypoints.choices(mission,actor,other,null).isEmpty());
                    waypoints.execute(mission,actor,other,action,null);
                }
                assertEquals(TheUsurpers.Stage.MEET_CADEN,mission.getCurrentStage());
                waypoints.execute(mission,actor,actor,action,null);
                waypoints.reconcile(nativeIds,Map.of("usurpers",actor));
                waypoints.execute(mission,actor,actor,action,null);
                assertEquals(TheUsurpers.Stage.AGAIN_WTH_MACARIO,mission.getCurrentStage());
                assertEquals("A".equals(actor),memory.getBoolean("$sdtu_gaveDoubleAgentToSD"));
                assertEquals(protection,memory.getBoolean("$sdtu_liedToCadenAboutAgentToMacarioAlready"));
                assertEquals("C".equals(actor),memory.getBoolean("$sdtu_enragedCaden"));
                assertEquals("C".equals(actor)?actor:null,fleetMemory.get(CoopMissionPursuit.OWNER));
                var rewards=wallet.pending(actor);
                assertEquals(List.of(protection?12000:"A".equals(actor)?5000:2000),
                        rewards.stream().filter(reward->"XP".equals(reward.kind())).map(CareerTransfers.Effect::quantity).toList());
                assertEquals("C".equals(actor)?2:0,rewards.stream().filter(reward->UsurpersCadenMeeting.ETHOS.equals(reward.kind())).count());
                for (String other:List.of("H","A","B","C")) if (!actor.equals(other)) assertTrue(wallet.pending(other).isEmpty());
            }
        } finally {
            Global.setSector(prior);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }
}

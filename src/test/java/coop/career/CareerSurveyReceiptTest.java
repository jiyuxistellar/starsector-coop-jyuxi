package coop.career;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.SurveyPlanetMissionIntel;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerSurveyReceiptTest {
    @Test void aDatedSurveyCanPayAfterExpiryAndTheSnapshotRejectsAnActualLateSurvey() throws Exception {
        var prior=Global.getSector();
        try {
            for (String actor:List.of("A","B","C")) {
                var time=new AtomicLong(111);
                var full=new AtomicBoolean();
                var siteMemory=ApiProxies.memory(new HashMap<>());
                var save=new HashMap<String,Object>();
                var clock=proxy(CampaignClockAPI.class,(method,args)->switch(method) {
                    case "getTimestamp" -> time.get();
                    case "getElapsedDaysSince" -> (float)(time.get()-((Number)args[0]).longValue());
                    default -> null;
                });
                var market=proxy(MarketAPI.class,(method,args)->"getSurveyLevel".equals(method)?
                        (full.get()?MarketAPI.SurveyLevel.FULL:MarketAPI.SurveyLevel.NONE):null);
                var planet=proxy(PlanetAPI.class,(method,args)->switch(method) {
                    case "getId" -> "recorded-survey-world";
                    case "isAlive" -> true;
                    case "getMemoryWithoutUpdate" -> siteMemory;
                    case "getMarket" -> market;
                    default -> null;
                });
                var sector=proxy(SectorAPI.class,(method,args)->switch(method) {
                    case "getPersistentData" -> save;
                    case "getClock" -> clock;
                    default -> null;
                });
                Global.setSector(sector);
                var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                access.setAccessible(true);
                var mission=(SurveyPlanetMissionIntel)((sun.misc.Unsafe)access.get(null)).allocateInstance(SurveyPlanetMissionIntel.class);
                NativeContactProductionLifecycleTest.field(SurveyPlanetMissionIntel.class,mission,"planet",planet);
                mission.setMissionState(BaseMissionIntel.MissionState.ACCEPTED);
                var replacement=new Object();
                siteMemory.set("$spm_eventRef",replacement);
                String id="88888888-1888-4888-8888-888888888888";
                var rows=CareerBoard.table(save,"surveyDelegations");
                rows.put(id,json(Map.of("actor",actor,"site","recorded-survey-world","accepted",100,"daysAllowed","10.0",
                        "state","ACTIVE","issuer","independent","payment",20000)));
                save.put("coop.career.surveyMissionRefs.v1",Map.of(id,mission));
                var host=new CareerPlanetSurveys(sector,"H","room");
                var wallet=new CareerTransfers(save,"H");
                CareerPlanetSurveys.due(sector,id,mission);
                assertEquals("DUE",CoopJson.parseObject(rows.get(id)).get("state"));
                assertTrue(mission.isEnding());
                assertSame(replacement,siteMemory.get("$spm_eventRef"));
                assertTrue(wallet.pending(actor).isEmpty());
                assertTrue(CareerPlanetSurveys.withinDeadline(clock,CoopJson.parseObject(rows.get(id)),110L));
                assertFalse(CareerPlanetSurveys.withinDeadline(clock,CoopJson.parseObject(rows.get(id)),111L));

                time.set(121);
                var awaitingPage=Map.<String,Object>of("surveyVersion",2,"surveyWork",List.of(),"surveyThrough",120,
                        "surveyReceipts",List.of(id));
                host.host(actor,awaitingPage);
                assertEquals("DUE",CoopJson.parseObject(rows.get(id)).get("state"));
                var report=List.of(List.of(id,"recorded-survey-world","A".equals(actor)?109:111));
                var validFrame=Map.<String,Object>of("surveyVersion",2,"surveyWork","C".equals(actor)?List.of():report,
                        "surveyThrough",120,"surveyReceipts","C".equals(actor)?List.of():List.of(id));
                for (String wrong:List.of("H","A","B","C")) if (!wrong.equals(actor)) host.host(wrong,validFrame);
                assertTrue(wallet.pending(actor).isEmpty());
                if ("A".equals(actor)) {
                    host.host(actor,validFrame);
                    assertTrue(wallet.pending(actor).isEmpty());
                }
                full.set(true);
                host=new CareerPlanetSurveys(sector,"H","room");
                assertEquals(List.of(id),host.host(actor,validFrame).get(0).get("ack"));
                host.host(actor,validFrame);
                assertEquals("A".equals(actor),mission.isCompleted());
                assertEquals("A".equals(actor)?List.of(20000,1):List.of(-1),
                        wallet.pending(actor).stream().map(CareerTransfers.Effect::quantity).toList());
            }
        } finally {
            Global.setSector(prior);
        }
    }

    @Test void aSurveyDoneBeforeTheTaskListArrivesKeepsItsOriginalReceipt() {
        var save=new HashMap<String,Object>();
        var clock=proxy(CampaignClockAPI.class,(method,args)->switch(method) {
            case "getTimestamp" -> 291L;
            case "getElapsedDaysSince" -> (float)(291L-(Long)args[0]);
            default -> null;
        });
        var location=proxy(LocationAPI.class,(method,args)->null);
        var market=proxy(MarketAPI.class,(method,args)->"getSurveyLevel".equals(method)?MarketAPI.SurveyLevel.FULL:null);
        var site=proxy(PlanetAPI.class,(method,args)->switch(method) {
            case "getId" -> "survey-site";
            case "getContainingLocation" -> location;
            case "getMarket" -> market;
            case "getLocation" -> new Vector2f(10,10);
            default -> null;
        });
        var fleet=proxy(CampaignFleetAPI.class,(method,args)->switch(method) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(11,10);
            default -> null;
        });
        var sector=proxy(SectorAPI.class,(method,args)->switch(method) {
            case "getPersistentData" -> save;
            case "getPlayerFleet" -> fleet;
            case "getClock" -> clock;
            default -> null;
        });
        var surveys=new CareerPlanetSurveys(sector,"H","B");
        var choice=new CareerBoard.Choice("take","本人接取");
        String id="88888888-1888-4888-8888-888888888888";
        var card=CareerBoard.Card.of(CareerPlanetSurveys.PREFIX+id,5,"调查","","B","survey-site","可接取",id,List.of(choice));
        surveys.localRequest(card,choice);
        surveys.reportPlayerSurveyedPlanet(site);
        surveys=new CareerPlanetSurveys(sector,"H","B");
        var wire=new HashMap<String,Object>();
        surveys.write(wire);
        assertEquals(List.of(List.of(id,"survey-site",291L)),wire.get("surveyWork"));
        surveys.guest(Map.of("tasks",Map.of(id,"survey-site"),"ack",List.of(id)));
        surveys.write(wire);
        assertEquals(List.of(),wire.get("surveyWork"));
        assertTrue(CareerPlanetSurveys.afterAcceptance(clock,290L,291L));
        assertFalse(CareerPlanetSurveys.afterAcceptance(clock,290L,289L));
        assertFalse(CareerPlanetSurveys.afterAcceptance(clock,290L,292L));
        assertFalse(CareerPlanetSurveys.afterAcceptance(clock,null,291L));
    }

    @Test void datedWitnessMustFollowAcceptanceAndPrecedeBothTheDeadlineAndNow() {
        long now=-55658736000000L;
        var clock=ApiProxies.proxy(CampaignClockAPI.class,(k,args)->switch (k) {
            case "getTimestamp" -> now;
            case "getElapsedDaysSince" -> (float)(now-(long)args[0]);
            default -> null;
        });
        var rec=Map.<String,Object>of("accepted",now-7,"dueAt",now-1,"daysAllowed","6.0");
        assertTrue(CareerPlanetSurveys.withinDeadline(clock,rec,now-1));
        for (Object bad:List.of(now-8,now,now+1,-1L,0L,Long.MIN_VALUE,Double.NaN))
            assertFalse(CareerPlanetSurveys.withinDeadline(clock,rec,bad));
        assertFalse(CareerPlanetSurveys.afterAcceptance(clock,Long.MIN_VALUE,now-2));
        assertFalse(CareerPlanetSurveys.afterAcceptance(clock,now-3,(double)now-2.25));
    }
}

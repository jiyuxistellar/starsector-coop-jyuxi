package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.world.NamelessRock;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeOddityDiscoveryTest {
    @Test void onlyTheGuestAtTheOriginalArrayCanChooseItsNativeFirstRoute() {
        var previous = Global.getSector();
        var saved = new HashMap<String,Object>();
        var global = new HashMap<String,Object>();
        var worldMemory = memory(global);
        var arrayMemory = memory(new HashMap<>(Map.of(NamelessRock.ONESLAUGHT_SENSOR_ARRAY,true)));
        var points = new ArrayList<JumpPointAPI>();
        var system = proxy(StarSystemAPI.class,(name,args) -> "getJumpPoints".equals(name) ? points : null);
        var site = proxy(SectorEntityToken.class,(name,args) -> switch(name) {
            case "getId" -> "original-array";
            case "getStarSystem", "getContainingLocation" -> system;
            case "isAlive" -> true;
            case "getLocation" -> new Vector2f(0,0);
            case "getMemoryWithoutUpdate" -> arrayMemory;
            default -> null;
        });
        points.add(point("north",1000));
        points.add(point("south",-1000));
        var owner = fleet(system,5);
        var partner = fleet(system,2500);
        var sector = proxy(SectorAPI.class,(name,args) -> switch(name) {
            case "getPersistentData" -> saved;
            case "getMemoryWithoutUpdate" -> worldMemory;
            case "getPlayerFleet" -> fleet(system,-3000);
            default -> null;
        });
        saved.put(NamelessRock.ONESLAUGHT_SENSOR_ARRAY,site);
        try {
            CoopGuestMirrorHandle.clear();
            Global.setSector(sector);
            CoopGuestMirrorHandle.publish("A",partner);
            CoopGuestMirrorHandle.publish("B",owner);
            CoopGuestMirrorHandle.publish("C",fleet(system,-2500));
            var discovery = new NativeOddityDiscovery(sector,"H",(mission,actor)->{throw new AssertionError("unexpected adoption");},(actor,port)->false);
            for(String actor:List.of("H","A","B","C")) discovery.observe(actor,Map.of("oddityArrayFirst",1));
            var card=discovery.cards("B").get(0);
            assertEquals("original-array",card.target());
            assertEquals(List.of("ask-elek","enter-abyss"),card.choices().stream().map(CareerBoard.Choice::id).toList());
            assertEquals("north",NativeOddityDiscovery.closestJumpPoint(site,owner).getId());
            assertEquals("south",NativeOddityDiscovery.closestJumpPoint(site,sector.getPlayerFleet()).getId());
            for(String other:List.of("H","A","C")) assertTrue(discovery.cards(other).isEmpty());
            assertEquals("原阵列、出发条件或委托归属已变化",discovery.execute("A",card,"enter-abyss"));
            global.put("$gaDHO_ref",new Object());
            assertTrue(discovery.cards("B").isEmpty());
            global.remove("$gaDHO_ref");
            saved.remove(NamelessRock.ONESLAUGHT_SENSOR_ARRAY);
            assertTrue(discovery.cards("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
        }
    }

    @Test void commRelayInvitationBelongsToTheGuestWithTheCurrentDockReceipt() {
        var old=Global.getSector();
        var saved=new HashMap<String,Object>();
        var system=proxy(StarSystemAPI.class,(name,args)->"getJumpPoints".equals(name)?List.of(point("entrance",1000)):null);
        var local=memory(Map.of(NamelessRock.ONESLAUGHT_SENSOR_ARRAY,true));
        var array=proxy(SectorEntityToken.class,(name,args)->switch(name) {
            case "getId" -> "array";
            case "isAlive" -> true;
            case "getContainingLocation", "getStarSystem" -> system;
            case "getLocation" -> new Vector2f(0,0);
            case "getMemoryWithoutUpdate" -> local;
            default -> null;
        });
        saved.put(NamelessRock.ONESLAUGHT_SENSOR_ARRAY,array);
        var invited=new java.util.concurrent.atomic.AtomicBoolean(false);
        var age=new java.util.concurrent.atomic.AtomicInteger(366);
        var faction=new java.util.concurrent.atomic.AtomicReference<>(Factions.HEGEMONY);
        var world=proxy(MemoryAPI.class,(name,args)->switch(name) {
            case "getFloat" -> (float)age.get();
            case "getBoolean" -> "$gaDHO_didInvite".equals(args[0])&&invited.get();
            default -> null;
        });
        var relay=new java.util.concurrent.atomic.AtomicBoolean(true);
        var port=proxy(MarketAPI.class,(name,args)->switch(name) {
            case "getId", "getName" -> "radio-market";
            case "getFactionId" -> faction.get();
            case "isInEconomy" -> true;
            case "getSize" -> 4;
            case "getDaysInExistence" -> 61f;
            case "getPrimaryEntity" -> array;
            case "hasCondition" -> Conditions.COMM_RELAY.equals(args[0])&&relay.get();
            default -> null;
        });
        var economy=proxy(EconomyAPI.class,(name,args)->"getMarket".equals(name)?port:null);
        var character=proxy(CharacterDataAPI.class,(name,args)->"getAbilities".equals(name)?java.util.Set.of(Abilities.TRANSVERSE_JUMP):null);
        var sector=proxy(SectorAPI.class,(name,args)->switch(name) {
            case "getPersistentData" -> saved;
            case "getMemoryWithoutUpdate" -> world;
            case "getEconomy" -> economy;
            case "getCharacterData" -> character;
            default -> null;
        });
        try {
            Global.setSector(sector);
            CoopGuestMirrorHandle.clear();
            for (String actor:List.of("H","A","B","C")) CoopGuestMirrorHandle.publish(actor,fleet(system,"C".equals(actor)?1200f:40f));
            var discovery=new NativeOddityDiscovery(sector,"H",(mission,actor)->{throw new AssertionError("unexpected adoption");},
                    (actor,market)->!"A".equals(actor)&&port.getId().equals(market));
            for (String actor:List.of("H","A","B","C")) discovery.observe(actor,Map.of("oddityInvitationPort",port.getId()));
            var card=discovery.cards("B").get(0);
            assertEquals(NativeOddityDiscovery.INVITATION_CARD,card.id());
            for (String actor:List.of("H","A","C")) assertTrue(discovery.cards(actor).isEmpty());
            assertEquals("原通讯邀请或停靠口已变化",discovery.execute("A",card,"answer-elek"));
            age.set(365);
            assertTrue(discovery.cards("B").isEmpty());
            age.set(366);
            relay.set(false);
            assertTrue(discovery.cards("B").isEmpty());
            relay.set(true);
            faction.set(Factions.PIRATES);
            assertTrue(discovery.cards("B").isEmpty());
            faction.set(Factions.HEGEMONY);
            invited.set(true);
            assertTrue(discovery.cards("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(old);
        }
    }

    private static CampaignFleetAPI fleet(StarSystemAPI location,float x) {
        return proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
            case "isAlive", "isTransponderOn" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(x,0);
            default -> null;
        });
    }

    private static JumpPointAPI point(String id,float x) {
        return proxy(JumpPointAPI.class,(name,args)->switch(name) {
            case "getId" -> id;
            case "getLocation" -> new Vector2f(x,0);
            default -> null;
        });
    }
}

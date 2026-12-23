package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;
import exerelin.campaign.intel.diplomacy.TributeIntel;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexTimedProposalsOwnerTest {
    @Test void ownedColonyOfferRetiresTheOldBallotAndAnExpiredDemandOnlyPenalizesItsCurrentOwner() throws Exception {
        var original=Global.getSector();
        var originalSettings=Global.getSettings();
        var save=new HashMap<String,Object>();
        var portMemory=stringMemory(new HashMap<>());
        var worldMemory=memory(new HashMap<>());
        var faction=proxy(FactionAPI.class,(key,args)->switch(key) {
            case "getId" -> Factions.PLAYER;
            case "getDisplayName" -> "玩家势力";
            case "isPlayerFaction" -> true;
            default -> null;
        });
        var atWar = new AtomicBoolean(true);
        var sponsor=proxy(FactionAPI.class,(key,args)->"getId".equals(key)?Factions.TRITACHYON:null);
        var proposer=proxy(FactionAPI.class,(key,args)->switch(key) {
            case "getId" -> Factions.HEGEMONY;
            case "getDisplayName" -> "霸主";
            case "isHostileTo" -> atWar.get() && (args[0] == sponsor || Factions.TRITACHYON.equals(args[0]));
            default -> null;
        });
        var regionMemory=stringMemory(new HashMap<>(Map.of(MemFlags.CLAIMING_FACTION,Factions.HEGEMONY)));
        var region=proxy(LocationAPI.class,(key,args)->"getMemoryWithoutUpdate".equals(key)?regionMemory:null);
        var marketRef=new AtomicReference<MarketAPI>();
        var site=proxy(SectorEntityToken.class,(key,args)->switch(key) {
            case "getContainingLocation" -> region;
            case "getMarket" -> marketRef.get();
            default -> null;
        });
        var port=proxy(MarketAPI.class,(key,args)->switch(key) {
            case "getName", "getId" -> "test-colony";
            case "getFaction" -> faction;
            case "getFactionId" -> Factions.PLAYER;
            case "getPrimaryEntity" -> site;
            case "getMemoryWithoutUpdate" -> portMemory;
            case "isInEconomy", "isPlayerOwned" -> true;
            case "getSize" -> 4;
            default -> null;
        });
        marketRef.set(port);
        var demand=new TributeIntel(Factions.HEGEMONY,port);
        var scripts=new ArrayList<EveryFrameScript>(List.of(demand));
        var intel=proxy(IntelManagerAPI.class,(key,args)->switch(key) {
            case "hasIntel" -> args[0]==demand;
            case "getIntel" -> args!=null && args.length>0 && args[0]==TributeIntel.class?List.of(demand):List.of();
            default -> null;
        });
        var clock=proxy(CampaignClockAPI.class,(key,args)->"convertToDays".equals(key)?args[0]:null);
        var economy=proxy(EconomyAPI.class,(key,args)->"getMarket".equals(key)?port:null);
        var character=proxy(CharacterDataAPI.class,(key,args)->"getMemoryWithoutUpdate".equals(key)?worldMemory:null);
        var listeners=coop.testing.ApiProxies.listenerManager(new ArrayList<>());
        var sector=proxy(SectorAPI.class,(key,args)->switch(key) {
            case "getFaction" -> Factions.PLAYER.equals(args[0])?faction:proposer;
            case "getAllFactions" -> List.of();
            case "getMemoryWithoutUpdate" -> worldMemory;
            case "getPersistentData" -> save;
            case "getScripts" -> scripts;
            case "addScript" -> {scripts.add((EveryFrameScript)args[0]);yield null;}
            case "removeScript" -> {scripts.remove(args[0]);yield null;}
            case "getClock" -> clock;
            case "getEconomy" -> economy;
            case "getIntelManager" -> intel;
            case "getCharacterData" -> character;
            case "getListenerManager" -> listeners;
            default -> null;
        });
        try {
            Global.setSector(sector);
            var settings=new JSONObject("""
                    {"events":[],"builtInFactions":["neutral"],"enableVictory":false,"actions":{},"milestones":{}}
                    """);
            var mods = proxy(ModManagerAPI.class,(key,args)->null);
            Global.setSettings(proxy(SettingsAPI.class,(key,args)->switch (key) {
                case "getMergedJSONForMod" -> settings;
                case "getMergedSpreadsheetDataForMod" -> new org.json.JSONArray();
                case "getModManager" -> mods;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            new NexCollectivePeaceTest.CampaignFactions().install(save,java.util.Set.of(Factions.HEGEMONY,Factions.TRITACHYON));
            var room=Map.of("H","Host","A","Guest A","B","Guest B","C","Guest C");
            var transfers=new CareerTransfers(save,"H");
            var proposals=new NexTimedProposals(sector,"H",()->room,transfers);
            CoopColonyProvenance.record(port,"B");
            proposals.refresh();
            assertTrue(demand.isHidden());
            var deadline = scripts.stream().filter(NexTimedProposals.TributeDeadline.class::isInstance).findFirst().orElseThrow();
            var originalBallot=proposals.cards("B").get(0);
            assertEquals(List.of("accept","reject"),originalBallot.choices().stream().map(CareerBoard.Choice::id).toList());
            for (String other:List.of("H","A","C")) assertEquals("这份提案不属于本人势力",proposals.act(other,originalBallot,"accept"));
            assertEquals("已登记本人的外交意见",proposals.act("A",originalBallot,"yes"));
            CoopColonyProvenance.record(port,"C");
            assertEquals("提案条件已经变化",proposals.act("B",originalBallot,"reject"));
            proposals.refresh();
            var newBallot=proposals.cards("C").stream().filter(c->!c.choices().isEmpty()).findFirst().orElseThrow();
            assertNotEquals(originalBallot.id(),newBallot.id());

            // Read the existing ledger in a fresh controller and reuse the saved deadline script.
            assertTrue(proposer.isHostileTo(sponsor));
            float half = demand.getStrategicActionDaysRemaining() / 2f;
            deadline.advance(half);
            float remaining = demand.getStrategicActionDaysRemaining();
            assertEquals(half,remaining,.001f);
            atWar.set(false);
            assertFalse(proposer.isHostileTo(sponsor));
            proposals=new NexTimedProposals(sector,"H",()->room,transfers);
            proposals.refresh();
            assertEquals(remaining,demand.getStrategicActionDaysRemaining(),.001f);
            assertEquals(newBallot.id(),proposals.cards("C").stream().filter(c->!c.choices().isEmpty()).findFirst().orElseThrow().id());
            deadline.advance(demand.getStrategicActionDaysRemaining());
            assertEquals(-1,demand.getState());
            assertTrue(TributeIntel.hasRejectedTribute(Factions.HEGEMONY,port));
            assertEquals("提案已到期或结案",proposals.act("C",newBallot,"accept"));
            var consequence=transfers.pending("C").get(0);
            assertEquals(PersonalStoryStanding.KIND,consequence.kind());
            assertEquals(-.15f,Float.parseFloat((String)CoopJson.parseObject(consequence.payload()).get("delta")),.00001f);
            assertEquals(1,transfers.pending("C").size());
            for (String other:List.of("H","A","B")) assertTrue(transfers.pending(other).isEmpty());
            proposals.release();
            assertFalse(demand.isHidden());
            assertFalse(scripts.contains(deadline));
            assertTrue(scripts.contains(demand));
        } finally {
            Global.setSettings(originalSettings);
            Global.setSector(original);
        }
    }

    private static MemoryAPI stringMemory(Map<String,Object> values) {
        return proxy(MemoryAPI.class,(key,args)->switch(key) {
            case "getString", "get" -> values.get(args[0]);
            case "contains" -> values.containsKey(args[0]);
            case "set" -> {values.put((String)args[0],args[1]);yield null;}
            default -> null;
        });
    }

    @Test void factionOffersAndLegacyColoniesKeepNativeRuler() {
        assertEquals("H",NexTimedProposals.decisionOwner("H",true,null));
        assertEquals("H",NexTimedProposals.decisionOwner("H",false,"B"));
        assertEquals("B",NexTimedProposals.decisionOwner("H",true,"B"));
        var legacy=Map.<String,Object>of("faction","player","detail","pending");
        assertTrue(NexTimedProposals.termsMatch(legacy,"player","pending","H","H"));
        assertFalse(NexTimedProposals.termsMatch(legacy,"player","pending","B","H"));
    }
}

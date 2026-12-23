package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import exerelin.campaign.intel.rebellion.RebellionIntel.RebellionResult;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexRebellionSupplyTest {
    @Test void bothSidesReceiveRealSupplyAndRewardOnlyTheActualGuestAcrossACampaignReload() {
        var before=Global.getSector();var settings=Global.getSettings();
        try {
            var w=new World();
            w.use();
            w.intel.modifyPointsFromTrade(24f,false);
            float initialRebelStrength=w.intel.getRebelStrength();
            float initialGovernmentStrength=w.intel.getGovtStrength();
            assertEquals(12f,hostGovernmentPoints(w.intel));
            var journal=new CareerTransfers(w.save,"H");
            var board=w.board(journal);
            for (String actor:List.of("A","B","C")) w.observe(board,actor);
            assertTrue(board.act("C",offer(board,"A",true),"supplies.20").contains("已变化"));
            var a=offer(board,"A",true);
            assertTrue(board.act("A",a,"supplies.20").startsWith("已登记"));
            assertTrue(board.act("A",a,"supplies.20").contains("已变化"));
            assertTrue(board.act("B",offer(board,"B",false),"supplies.20").startsWith("已登记"));
            board.advance();
            var debitA=journal.pending("A").get(0);
            var debitB=journal.pending("B").get(0);
            assertEquals(NexRebellionSupply.DEBIT,debitA.kind());
            assertEquals(-20,debitB.quantity());
            journal.acknowledge("C",debitA.id(),"APPLIED");
            board.advance();
            assertTrue(w.trade.isEmpty());
            journal.acknowledge("A",debitA.id(),"APPLIED");
            journal.acknowledge("B",debitB.id(),"APPLIED");
            board.advance();
            assertEquals(List.of(20f,20f),List.copyOf(w.trade.values()));
            assertEquals(initialRebelStrength+4f,w.intel.getRebelStrength());
            assertEquals(initialGovernmentStrength+1f,w.intel.getGovtStrength());
            assertEquals(12f,hostGovernmentPoints(w.intel));
            assertEquals(200,journal.pending("A").get(0).quantity());
            assertEquals(200,journal.pending("B").get(0).quantity());

            w.end(RebellionResult.GOVERNMENT_VICTORY);
            board=w.board(journal);
            board.advance();
            board.advance();
            assertTrue(board.cards("A").get(0).state().contains("政府获胜"));
            assertEquals(2,standing(journal,"A").size());
            assertEquals(2,standing(journal,"B").size());
            assertTrue(amount(journal,"A","rebels")>0);
            assertTrue(amount(journal,"A","government")<0);
            assertTrue(amount(journal,"B","rebels")<0);
            assertTrue(amount(journal,"B","government")>0);
            assertTrue(journal.pending("C").isEmpty());
            assertTrue(journal.pending("H").isEmpty());
        } finally { Global.setSector(before);Global.setSettings(settings); }
    }

    @Test void aLateCargoReceiptRefundsTheSameSeatAndAnEarlierGovernmentReceivesNoClaim() {
        var before=Global.getSector();var settings=Global.getSettings();
        try {
            var w=new World();w.use();
            var journal=new CareerTransfers(w.save,"H");
            var board=w.board(journal);
            w.observe(board,"A");w.observe(board,"C");
            assertTrue(board.act("A",offer(board,"A",true),"supplies.20").startsWith("已登记"));
            board.advance();
            var debit=journal.pending("A").get(0);
            journal.acknowledge("A",debit.id(),"APPLIED");
            board.advance();
            assertTrue(board.act("C",offer(board,"C",false),"supplies.20").startsWith("已登记"));
            board.advance();
            var late=journal.pending("C").get(0);
            var other=w.faction("successor");
            board.transferred(w.market,other,false);
            w.government.set(other);
            NexMissionSite.field(RebellionIntel.class,"govtFaction",FactionAPI.class).set(w.intel,other);
            journal.acknowledge("C",late.id(),"APPLIED");
            board.advance();
            assertEquals(1,w.trade.size());
            var refund=journal.pending("C").get(0);
            assertEquals(20,refund.quantity());
            assertEquals(late.id().replace("debit","refund"),refund.id());
            journal.acknowledge("C",refund.id(),"APPLIED");
            w.end(RebellionResult.TIME_EXPIRED);
            board.advance();
            assertTrue(journal.pending("C").isEmpty());
            assertEquals(1,standing(journal,"A").size());
            assertTrue(amount(journal,"A","rebels")>0);
            assertEquals(List.of(20,100,264),NexRebellionSupply.quantities(264));
            assertEquals(List.of(20,100,500),NexRebellionSupply.quantities(500));
        } finally { Global.setSector(before);Global.setSettings(settings); }
    }

    private static CareerBoard.Card offer(NexRebellionSupply board,String actor,boolean rebels) {
        return board.cards(actor).stream().filter(c->c.id().endsWith(rebels?".rebels":".government")).findFirst().orElseThrow();
    }

    private static List<CareerTransfers.Effect> standing(CareerTransfers transfers,String actor) {
        return transfers.pending(actor).stream().filter(e->NexRebellionSupply.STANDING.equals(e.kind())).toList();
    }

    private static float amount(CareerTransfers transfers,String actor,String faction) {
        return Float.parseFloat(standing(transfers,actor).stream().filter(e->faction.equals(e.item())).findFirst().orElseThrow().payload());
    }

    private static float hostGovernmentPoints(RebellionIntel intel) {
        return (float)NexMissionSite.field(RebellionIntel.class,"govtTradePoints",float.class).get(intel);
    }

    private static final class World {
        final Map<String,Object> save=new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI worldMemory=memory(new HashMap<>());
        final Map<String,Float> trade=new LinkedHashMap<>();
        final AtomicReference<FactionAPI> government=new AtomicReference<>(faction("government"));
        final FactionAPI rebels=faction("rebels");
        final StarSystemAPI system=proxy(StarSystemAPI.class,(m,p)->null);
        final SectorEntityToken site=proxy(SectorEntityToken.class,(m,p)->switch(m) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final CampaignFleetAPI fleet=proxy(CampaignFleetAPI.class,(m,p)->switch(m) {
            case "isAlive" -> true;
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final PersonAPI admin=proxy(PersonAPI.class,(m,p)->switch(m) {
            case "getId" -> "administrator";
            case "getPostId" -> Ranks.POST_ADMINISTRATOR;
            case "getFaction" -> government.get();
            default -> null;
        });
        final PersonAPI agent=proxy(PersonAPI.class,(m,p)->switch(m) {
            case "getId" -> "rebelRepresentative";
            case "getFaction" -> rebels;
            case "getMemoryWithoutUpdate" -> memory(new HashMap<>(Map.of("$nex_rebel_representative",true)));
            default -> null;
        });
        final CommDirectoryAPI directory=proxy(CommDirectoryAPI.class,
                (m,p)->"getEntryForPerson".equals(m)?proxy(CommDirectoryEntryAPI.class,(n,a)->null):null);
        final CommodityOnMarketAPI resource=proxy(CommodityOnMarketAPI.class,(m,p)->{
            if (m.equals("addTradeModPlus")) trade.put((String)p[0],(float)p[1]);
            return null;
        });
        final MarketAPI market=proxy(MarketAPI.class,(m,p)->switch(m) {
            case "getFaction" -> government.get();
            case "getFactionId" -> government.get().getId();
            case "getId","getName" -> "port";
            case "getPrimaryEntity" -> site;
            case "getSize" -> 5;
            case "isInEconomy" -> true;
            case "getPeopleCopy" -> List.of(admin,agent);
            case "getCommDirectory" -> directory;
            case "getDemandPrice" -> (float)(10d*(double)p[1]);
            case "getCommodityData" -> resource;
            default -> null;
        });
        final RebellionIntel intel=new RebellionIntel(market,rebels,0f);
        final IntelManagerAPI manager=proxy(IntelManagerAPI.class,(m,p)->switch(m) {
            case "getIntel" -> List.of(intel);
            case "hasIntel" -> p[0]==intel;
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(m,p)->switch(m) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate","getMemory" -> worldMemory;
            case "getIntelManager" -> manager;
            case "getEconomy" -> proxy(EconomyAPI.class,(name,args)->"getMarket".equals(name)?market:null);
            case "getCampaignUI" -> proxy(CampaignUIAPI.class,(name,args)->null);
            default -> null;
        });

        FactionAPI faction(String id) { return proxy(FactionAPI.class,(m,p)->m.equals("getId")?id:null); }
        void use() {
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class,(m,p)->m.equals("getCommoditySpec")
                    ? proxy(CommoditySpecAPI.class,(n,a)->n.equals("getName")?p[0]:null):null));
            NexMissionSite.field(RebellionIntel.class,"govtFaction",FactionAPI.class).set(intel,government.get());
            NexMissionSite.field(RebellionIntel.class,"rebelRep",PersonAPI.class).set(intel,agent);
        }
        void end(RebellionResult state) { NexMissionSite.field(RebellionIntel.class,"result",RebellionResult.class).set(intel,state); }
        NexRebellionSupply board(CareerTransfers transfers) {
            return new NexRebellionSupply(sector,transfers,(actor,key)->!"H".equals(actor) && "port".equals(key),actor->fleet);
        }
        void observe(NexRebellionSupply board,String actor) {
            board.observe(actor,Map.of("rebellionSupplies",Map.of("supplies",20,"hand_weapons",0,"marines",0)));
        }
    }
}

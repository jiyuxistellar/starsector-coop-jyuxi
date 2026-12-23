package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_FleetRequest;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.fleets.InvasionFleetManager;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexFollowupCampaignReceiptsTest {
    @Test void aGuestCanQuoteNativeDefenseFromAnIsolatedPortOnlyWhileItsLaunchRouteExists() throws Exception {
        var original=Global.getSector();
        var settings=Global.getSettings();
        var factory=Global.getFactory();
        try {
            var save=new HashMap<String,Object>();
            var point = new org.lwjgl.util.vector.Vector2f(60, 0);
            var jumpMemory = coop.testing.ApiProxies.memory(new HashMap<>());
            var jump = proxy(JumpPointAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> jumpMemory;
                case "getLocation" -> point;
                default -> null;
            });
            var jumps = new ArrayList<>(List.of(jump));
            var loc=proxy(LocationAPI.class,(method,args)->"getEntities".equals(method)?jumps:null);
            var faction=proxy(FactionAPI.class,(method,args)->"getId".equals(method)?"player":null);
            var site=proxy(SectorEntityToken.class,(method,args)->switch (method) {
                case "getContainingLocation" -> loc;
                case "getLocation" -> point;
                default -> null;
            });
            var port=proxy(MarketAPI.class,(method,args)->switch(method) {
                case "getId","getName" -> "only-port";
                case "getPrimaryEntity" -> site;
                case "getContainingLocation" -> loc;
                case "getFaction" -> faction;
                case "getFactionId" -> "player";
                default -> null;
            });
            var markets=proxy(EconomyAPI.class,(method,args)->"getMarketsCopy".equals(method)?new ArrayList<>(List.of(port)):null);
            Global.setSector(proxy(SectorAPI.class,(method,args)->switch(method) {
                case "getPersistentData" -> save;
                case "getEconomy" -> markets;
                default -> null;
            }));
            var memory=proxy(MemoryAPI.class,(method,args)->null);
            Global.setFactory(proxy(FactoryAPI.class,(method,args)->"createMemory".equals(method)?memory:null));
            var config = new JSONObject("""
                    {"builtInFactions":["neutral"],"namesByAlignment":{},"prefixes":{"common":[]},"staticNames":{}}
                    """);
            Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch(method) {
                case "getFloat" -> 1200f;
                case "getMergedJSONForMod", "loadJSON" -> config;
                case "getJSONArray", "getMergedSpreadsheetDataForMod" -> new JSONArray();
                default -> null;
            }));
            var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            var manager=(InvasionFleetManager)((sun.misc.Unsafe)access.get(null)).allocateInstance(AvailableShips.class);
            save.put(InvasionFleetManager.MANAGER_MAP_KEY,manager);
            assertTrue(new NativeRequest().offers(port));
            var rows=new NexDispatchNative().quote(NexPersonalDispatches.Kind.DEFENSE,port,faction,150);
            assertEquals(1,rows.size());
            assertSame(port,rows.get(0).target());
            assertEquals(150,rows.get(0).fp());
            var expanded = new NexDispatchNative().quote(NexPersonalDispatches.Kind.DEFENSE, port, faction, 200);
            assertEquals(200, expanded.get(0).fp());
            assertTrue(expanded.get(0).fee() > rows.get(0).fee());
            jumps.clear();
            assertTrue(new NexDispatchNative().quote(NexPersonalDispatches.Kind.DEFENSE,port,faction,150).isEmpty());
        } finally {
            Global.setFactory(factory);
            Global.setSettings(settings);
            Global.setSector(original);
        }
    }

    @Test void anEndedDispatchReleasesOnlyTheOwnersSlotAndReadsTheOriginalLateOutcome() throws Exception {
        var original=Global.getSector();
        var settings=Global.getSettings();
        try {
            var mod=proxy(ModSpecAPI.class,(method,args)->"getVersion".equals(method)?"0.12.2d":null);
            var managerApi=proxy(ModManagerAPI.class,(method,args)->switch(method) {
                case "isModEnabled" -> true;
                case "getModSpec" -> mod;
                default -> null;
            });
            var config = new JSONObject("""
                    {"namesByAlignment":{},"prefixes":{"common":[]},"staticNames":{}}
                    """);
            Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch (method) {
                case "getModManager" -> managerApi;
                case "getMergedJSONForMod" -> config;
                default -> null;
            }));
            var save=new HashMap<String,Object>();
            var location=proxy(LocationAPI.class,(method,args)->null);
            var faction=proxy(FactionAPI.class,(method,args)->"getId".equals(method)?"player":null);
            var port=proxy(MarketAPI.class,(method,args)->switch(method) {
                case "getId","getName" -> "port";
                case "getFaction" -> faction;
                case "getFactionId" -> "player";
                case "isInEconomy" -> true;
                default -> null;
            });
            var markets=proxy(EconomyAPI.class,(method,args)->switch(method) {
                case "getMarketsCopy" -> List.of(port);
                case "getMarket" -> port;
                default -> null;
            });
            var intel=proxy(IntelInfoPlugin.class,(method,args)->"isEnded".equals(method)?true:null);
            var manager=proxy(IntelManagerAPI.class,(method,args)->"getIntel".equals(method)?List.of(intel):null);
            var sector=proxy(SectorAPI.class,(method,args)->switch(method) {
                case "getPersistentData" -> save;
                case "getEconomy" -> markets;
                case "getIntelManager" -> manager;
                case "getPlayerFaction" -> faction;
                default -> null;
            });
            Global.setSector(sector);
            for (String seat:List.of("A","B","C")) CoopGuestMirrorHandle.publish(seat,proxy(CampaignFleetAPI.class,(method,args)->switch(method) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                default -> null;
            }));
            var ledger=new CareerTransfers(save,"room");
            var debit=new CareerTransfers.Effect("dispatch.fee.order","A","CREDITS","","",-100);
            ledger.queue(debit);
            ledger.acknowledge("A",debit.id(),"APPLIED");
            var adapter=new NexPersonalDispatches(sector,"H",ledger);
            var result=new java.util.concurrent.atomic.AtomicReference<>(new NexPersonalDispatches.Result("ENDED_WITHOUT_RECORDED_OUTCOME",-1));
            var bridge=NexPersonalDispatches.class.getDeclaredField("engine");
            bridge.setAccessible(true);
            bridge.set(adapter,proxy(NexPersonalDispatches.Native.class,(method,args)->switch(method) {
                case "port" -> true;
                case "maxFleetPoints" -> 1200;
                case "quote" -> List.of();
                case "result" -> result.get();
                default -> null;
            }));
            @SuppressWarnings("unchecked") var refs=(Map<String,List<Object>>)save.get("coop.nex.dispatch.refs.v1");
            refs.put("order",List.of(port,port,intel));
            CareerBoard.table(save,"dispatchOrders").put("order",json(Map.of("id","order","actor","A","phase","REVIEW","from","port",
                    "target","port","fp",150,"kind","DEFENSE","fee",100)));
            var order=adapter.cards("A").get(0);
            assertFalse(adapter.cards("A").stream().anyMatch(row->row.id().endsWith("select")));
            assertTrue(adapter.execute("B",order,"RECHECK").contains("无权"));
            adapter.execute("A",order,"RECHECK");
            assertEquals("CLOSED_WITHOUT_OUTCOME",adapter.cards("A").get(0).state());
            assertTrue(adapter.cards("A").stream().anyMatch(row->row.id().endsWith("select")));
            assertTrue(ledger.pending("A").isEmpty());
            result.set(new NexPersonalDispatches.Result("CANCELLED",75));
            adapter.execute("A",adapter.cards("A").get(0),"RECHECK");
            adapter.advance();
            assertEquals(List.of(75),ledger.pending("A").stream().map(CareerTransfers.Effect::quantity).toList());
            assertTrue(ledger.pending("B").isEmpty());
            assertTrue(ledger.pending("C").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSettings(settings);
            Global.setSector(original);
        }
    }

    @Test void nativeAllianceReadbackUsesOnlyTheMatchingNewVoteIntel() {
        var rows=new ArrayList<IntelInfoPlugin>();
        var manager=proxy(IntelManagerAPI.class,(method,args)->"getIntel".equals(method)?rows:null);
        var sector=proxy(SectorAPI.class,(method,args)->"getIntelManager".equals(method)?manager:null);
        var empty=java.util.Set.<String>of();
        var lost=new exerelin.campaign.alliances.AllianceVoter.VoteResult(false,empty,empty,empty,empty);
        var passed=new exerelin.campaign.alliances.AllianceVoter.VoteResult(true,empty,empty,empty,empty);
        rows.add(new exerelin.campaign.intel.AllianceVoteIntel("alliance",lost,"opponent",false,true));
        var before=NexBallotEvidence.before(sector);
        rows.add(new exerelin.campaign.intel.AllianceVoteIntel("alliance",passed,"opponent",false,true));
        rows.add(new exerelin.campaign.intel.AllianceVoteIntel("other",lost,"opponent",false,false));
        assertEquals(Map.of(NexBallotEvidence.key("alliance","opponent"),true),NexBallotEvidence.emitted(sector,before,true));
        assertEquals(Map.of(NexBallotEvidence.key("other","opponent"),false),NexBallotEvidence.emitted(sector,before,false));
        rows.add(new exerelin.campaign.intel.AllianceVoteIntel("alliance",lost,"opponent",false,true));
        assertTrue(NexBallotEvidence.emitted(sector,before,true).isEmpty());
    }

    @Test void aGroundBattleWithMoreThanFiveHundredTwelveUnitsStillExposesTheLastOne() {
        var units=IntStream.range(0,513).boxed().toList();
        assertEquals(units,NexGroundDeployment.list(units));
        assertEquals(512,NexGroundDeployment.list(units).get(512));
    }

    private static class NativeRequest extends Nex_FleetRequest {
        boolean offers(MarketAPI origin) {
            source=origin;
            fleetType=FleetType.DEFENSE;
            return getValidTargets().contains(origin);
        }
    }

    private static final class AvailableShips extends InvasionFleetManager {
        @Override public float getFleetRequestStock() {return 1000f;}
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.group.BlockadeFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.FGBlockadeAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import coop.colony.CoopColonyProvenance;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.ai.StrategicAI;
import exerelin.campaign.ai.action.BaseStrategicAction;
import exerelin.campaign.ai.action.StrategicActionDelegate.ActionStatus;
import exerelin.campaign.ai.action.TransferFleetPointsAction;
import exerelin.campaign.ai.action.covert.DestabilizeMarketAction;
import exerelin.campaign.ai.action.fleet.BlockadeAction;
import exerelin.campaign.intel.agents.DestabilizeMarket;
import exerelin.campaign.intel.fleets.BlockadeWrapperIntel;
import exerelin.campaign.intel.fleets.NexBlockadeFGI;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexStrategicActivityTest {
    @Test void nativeFleetReserveTransferIsVisibleToBothPartiesAndStaysStableOnReload() throws Exception {
        var previous=Global.getSettings();
        Map<String,Object> save=new java.util.HashMap<>();
        var source=faction("hegemony");
        var recipient=faction("independent");
        SectorAPI sector=proxy(SectorAPI.class,(key,args)->switch(key) {
            case "getPersistentData" -> save;
            case "getFaction" -> source.getId().equals(args[0])?source:recipient;
            default -> null;
        });
        var previousSector=Global.getSector();
        try {
            Global.setSettings(proxy(SettingsAPI.class,(key,args)->"getColor".equals(key)?Color.WHITE:null));
            Global.setSector(sector);
            var nativeAction=new TransferFleetPointsAction();
            nativeAction.setAI(new StrategicAI(source));
            nativeAction.setDelegate(nativeAction);
            nativeAction.recipient=recipient;
            nativeAction.invPoints=75;
            nativeAction.fleetReqPoints=30;
            var base=nativeAction.getClass().getSuperclass();
            var status=base.getDeclaredField("status");status.setAccessible(true);status.set(nativeAction,ActionStatus.SUCCESS);
            var done=base.getDeclaredField("isEnded");done.setAccessible(true);done.set(nativeAction,true);
            var activity=NexStrategicActivity.describe(sector,nativeAction,Set.of());
            assertEquals("75 远征点 · 30 征调点",activity.details());
            assertFalse(activity.visibleTo(Factions.PLAYER,"H",null));
            assertTrue(activity.visibleTo(source.getId(),"A",null));
            assertTrue(activity.visibleTo(recipient.getId(),"B",null));
            assertFalse(activity.visibleTo("pirates","C",null));
            save.put("coop.nex.strategicActivityRefs.v1",new java.util.LinkedHashMap<>(Map.of("native-action",nativeAction)));
            var commissions=CareerBoard.table(save,"commissions");
            commissions.put("A",coop.compat.CoopNexCommandLedger.json(Map.of("faction",source.getId())));
            commissions.put("B",coop.compat.CoopNexCommandLedger.json(Map.of("faction",recipient.getId())));
            var monitor=new NexStrategicActivity(sector,"H");
            monitor.refresh();
            var bulletin=monitor.cards("B").get(0);
            assertEquals("原生行动已完成",bulletin.state());
            assertEquals(bulletin.id(),monitor.cards("A").get(0).id());
            assertTrue(monitor.cards("C").isEmpty());
            monitor=new NexStrategicActivity(sector,"H");
            monitor.refresh();
            assertEquals(bulletin,monitor.cards("B").get(0));
        } finally {
            Global.setSettings(previous);
            Global.setSector(previousSector);
        }
    }

    @Test void fourSeatsSeeThePublishedBlockadeAndOnlyEligibleNearbyDefendersCanIntercept() throws Exception {
        var original=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class,(key,args)->"getColor".equals(key)?Color.WHITE:null));
            var source=faction("hegemony");
            var recipient=faction("independent");
            var factionId=new AtomicReference<>(recipient.getId());
            var system=proxy(StarSystemAPI.class,(key,args)->null);
            var memory=coop.testing.ApiProxies.memory(new HashMap<>());
            var portFlags=new HashMap<String,Object>();
            var portMemory=proxy(MemoryAPI.class,(key,args)->switch(key) {
                case "getString" -> portFlags.get(args[0]);
                case "set" -> portFlags.put((String)args[0],args[1]);
                default -> null;
            });
            var anchor=proxy(SectorEntityToken.class,(key,args)->null);
            var market=proxy(MarketAPI.class,(key,args)->switch(key) {
                case "getName", "getId" -> "original-target";
                case "getStarSystem" -> system;
                case "isInEconomy" -> true;
                case "getFactionId" -> factionId.get();
                case "getPrimaryEntity" -> anchor;
                case "getMemoryWithoutUpdate" -> portMemory;
                default -> null;
            });
            CoopColonyProvenance.record(market,"C");
            var economy=proxy(EconomyAPI.class,(key,args)->"getMarket".equals(key) && market.getId().equals(args[0])?market:null);
            var published=new AtomicReference<List<IntelInfoPlugin>>(List.of());
            var manager=proxy(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class,(key,args)->"getIntel".equals(key)?published.get():null);
            var character=proxy(CharacterDataAPI.class,(key,args)->
                    "getMemoryWithoutUpdate".equals(key)?memory:null);
            var save=new HashMap<String,Object>();
            var sector=proxy(SectorAPI.class,(key,args)->switch(key) {
                case "getPersistentData" -> save;
                case "getIntelManager" -> manager;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCharacterData" -> character;
                case "getFaction" -> source.getId().equals(args[0])?source:recipient;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
            var blockade=allocate(NexBlockadeFGI.class);
            var wrapper=allocate(BlockadeWrapperIntel.class);
            field(OffensiveFleetIntel.class,wrapper,"target",market);
            wrapper.fgi=blockade;
            field(NexBlockadeFGI.class,blockade,"wrapper",wrapper);
            var parameters=new FGBlockadeAction.FGBlockadeParams();
            parameters.targetFaction=factionId.get();
            parameters.where=system;
            field(BlockadeFGI.class,blockade,"blockadeParams",parameters);
            var payload=new FGBlockadeAction(parameters,120);
            field(GenericRaidFGI.class,blockade,"raidAction",payload);
            field(GenericRaidFGI.class,blockade,"params",new GenericRaidFGI.GenericRaidParams(new Random(1),false));
            field(FleetGroupIntel.class,blockade,"fleets",List.of(fleet("real-blockader",system)));
            var action=new BlockadeAction();
            action.setAI(new StrategicAI(source));
            action.setDelegate(wrapper);
            field(BaseStrategicAction.class,action,"status",ActionStatus.STARTING);
            field(BaseStrategicAction.class,action,"isEnded",true);
            save.put("coop.nex.strategicActivityRefs.v1",new java.util.LinkedHashMap<>(Map.of("original-blockade",action)));
            var commissions=CareerBoard.table(save,"commissions");
            commissions.put("A",coop.compat.CoopNexCommandLedger.json(Map.of("faction",source.getId())));
            commissions.put("B",coop.compat.CoopNexCommandLedger.json(Map.of("faction",recipient.getId())));
            var monitor=new NexStrategicActivity(sector,"H");
            monitor.refresh();
            assertTrue(monitor.cards("B").isEmpty());
            published.set(List.of(blockade));
            monitor.refresh();
            for(String seat:List.of("H","A","B","C")) {
                var cards=monitor.cards(seat);
                assertEquals("H".equals(seat)?0:1,cards.size(),seat);
                for(var card:cards) {
                    assertEquals("nex.strategy.activity.original-blockade",card.id());
                    assertEquals("正在执行",card.state());
                }
                var intercept=CrisisInterceptions.cards(sector,fleet(seat,system),seat,Map.of("fleet-group",blockade));
                assertEquals("B".equals(seat)||"C".equals(seat)?1:0,intercept.size(),seat);
                for(var card:intercept) assertEquals("real-blockader",card.target());
            }
            field(FleetGroupIntel.class,blockade,"aborted",true);
            monitor=new NexStrategicActivity(sector,"H");
            monitor.refresh();
            assertEquals("原生行动已取消",monitor.cards("B").get(0).state());
            assertTrue(CrisisInterceptions.cards(sector,fleet("B",system),"B",Map.of("fleet-group",blockade)).isEmpty());
            factionId.set("changed-owner");
            monitor.refresh();
            assertTrue(monitor.cards("C").isEmpty());
        } finally { Global.setSector(original); Global.setSettings(settings); }
    }

    @Test void undetectedCovertResultNeverDisclosesItsSponsorOrUnpublishedOrder() throws Exception {
        var original=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class,(key,args)->"getColor".equals(key)?Color.WHITE:null));
            var source=faction("hegemony");
            var recipient=faction("independent");
            var memory=coop.testing.ApiProxies.memory(new HashMap<>());
            var sector=proxy(SectorAPI.class,(key,args)->"getMemoryWithoutUpdate".equals(key)?memory:null);
            Global.setSector(sector);
            var event=new DestabilizeMarket() {
                @Override public CovertOpsManager.CovertActionDef getDef() { return null; }
            };
            event.setAgentFaction(source);
            event.setTargetFaction(recipient);
            var action=new DestabilizeMarketAction();
            action.setAI(new StrategicAI(source));
            action.setDelegate(event);
            field(BaseStrategicAction.class,action,"status",ActionStatus.IN_PROGRESS);
            assertNull(NexStrategicActivity.describe(sector,action,Set.of(event)));
            event.setResult(CovertOpsManager.CovertActionResult.SUCCESS);
            assertNull(NexStrategicActivity.describe(sector,action,Set.of()));
            var hidden=NexStrategicActivity.describe(sector,action,Set.of(event));
            assertEquals("",hidden.sponsor());
            assertEquals("原生行动已完成",hidden.status());
            assertFalse(hidden.visibleTo(Factions.PLAYER,"H",null));
            assertFalse(hidden.visibleTo(source.getId(),"A",null));
            assertTrue(hidden.visibleTo(recipient.getId(),"B",null));
            assertFalse(hidden.visibleTo("pirates","C",null));
            event.setResult(CovertOpsManager.CovertActionResult.FAILURE_DETECTED);
            var detected=NexStrategicActivity.describe(sector,action,Set.of(event));
            assertEquals(source.getId(),detected.sponsor());
            assertEquals("原生行动失败",detected.status());
            assertTrue(detected.visibleTo(source.getId(),"A",null));
            event.setPlayerInvolved(true);
            assertNull(NexStrategicActivity.describe(sector,action,Set.of(event)));
        } finally { Global.setSector(original); Global.setSettings(settings); }
    }

    private static CampaignFleetAPI fleet(String id,StarSystemAPI region) {
        return proxy(CampaignFleetAPI.class,(key,args)->switch(key) {
            case "getName", "getId" -> id;
            case "getContainingLocation" -> region;
            case "getLocation" -> new Vector2f();
            case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS;
            case "isAlive" -> true;
            default -> null;
        });
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        var field=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        assertTrue(field.trySetAccessible());
        return type.cast(((sun.misc.Unsafe)field.get(null)).allocateInstance(type));
    }

    private static void field(Class<?> type,Object receiver,String name,Object value) throws Exception {
        var field=type.getDeclaredField(name);
        assertTrue(field.trySetAccessible());
        field.set(receiver,value);
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class,(key,args)->switch(key) {
            case "getId", "getDisplayName" -> id;
            default -> null;
        });
    }
}

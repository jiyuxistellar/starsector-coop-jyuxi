package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BuffManagerAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_MercHire;
import coop.net.CoopJson;
import exerelin.campaign.intel.merc.MercContractIntel;
import exerelin.campaign.intel.merc.MercDataManager;
import exerelin.campaign.intel.merc.MercFleetGenPlugin;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMercenaryArchiveTest {
    @Test void reconnectKeepsTheOriginalLeaseAndReferencesWithoutPayingForOrMintingTheFleetAgain() throws Exception {
        var oldSector=Global.getSector();
        var oldSettings=Global.getSettings();
        var config=new JSONObject().put("enabledFactions",new JSONArray()).put("disabledFactions",new JSONArray())
                .put("companies",new JSONObject());
        Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch(method) {
            case "getMergedJSONForMod" -> config;
            case "getScriptClassLoader" -> MercFleetGenPlugin.class.getClassLoader();
            default -> null;
        }));
        var def=new MercDataManager.MercCompanyDef();
        def.id="archive-company-test";
        def.feeUpfront=50_000;
        def.fleetFeeMult=.1f;
        var previous=MercDataManager.companyDefs.put(def.id,def);
        try {
            for (String actor:List.of("A","B","C")) {
                var original=new Room(actor,90000);
                Global.setSector(original.sector);
                var saved=Map.of("debt","2100","lease",Map.of("company",def.id,"seed","1847","starting","120000",
                        "days","32.5","over","false","ships",Map.of(original.member.getId(),List.of("$active","")),
                        "officers",List.of(original.officer.getId())));
                var wire=CoopJson.parseObject(json(saved));
                NexMercenaryArchive.restore(original.sector,wire,actor,false);
                var local=MercContractIntel.getOngoing();
                assertEquals(wire,CoopJson.parseObject(json(NexMercenaryArchive.capture(original.sector))));
                assertEquals(62000,local.getModifiedFeeUpfront());
                assertEquals(30000,local.getShipValueDiff());
                assertEquals(2100L,original.player.getLong(Nex_MercHire.MEM_KEY_UNPAID));
                assertEquals(List.of(local),original.listeners);
                assertEquals(List.of(local),original.scripts);
                assertNotNull(original.member.getBuffManager().getBuff(MercFleetGenPlugin.MERC_BUFF_ID));

                var cold=new Room(actor,78000);
                Global.setSector(cold.sector);
                NexMercenaryArchive.restore(cold.sector,wire,actor,false);
                var restored=MercContractIntel.getOngoing();
                assertNotSame(local,restored);
                assertSame(cold.officer,restored.getFirstOfficer());
                assertEquals(42000,restored.getShipValueDiff());
                assertEquals(List.of(cold.member),cold.sector.getPlayerFleet().getFleetData().getMembersListCopy());
                NexMercenaryArchive.restore(cold.sector,wire,actor,false);
                assertSame(restored,MercContractIntel.getOngoing());
                assertEquals(List.of(restored),cold.scripts);
                assertEquals(List.of(restored),cold.listeners);
                assertEquals(wire,CoopJson.parseObject(json(NexMercenaryArchive.capture(cold.sector))));
                cold.fleetMembers.clear();
                cold.save.put("coop.career.mercenaryStorageRestore.v1",new HashMap<>(Map.of(cold.member.getId(),"original")));
                var stored=proxy(FleetMemberAPI.class,(method,args)->switch(method) {
                    case "getId" -> cold.member.getId();
                    case "getBaseBuyValue" -> 78000f;
                    case "getBuffManager" -> cold.member.getBuffManager();
                    default -> null;
                });
                cold.storage("wrong",stored);
                assertFalse(NexMercenaryArchive.resolveStorage(cold.sector,actor));
                assertEquals(120000L,restored.getShipValueDiff());
                var originalStorage=cold.storage("original",stored);
                assertTrue(NexMercenaryArchive.resolveStorage(cold.sector,actor));
                assertTrue(NexMercenaryArchive.resolveStorage(cold.sector,actor));
                assertEquals(42000,restored.getShipValueDiff());
                assertEquals(List.of(stored),originalStorage);
                assertTrue(cold.fleetMembers.isEmpty());
                cold.fleetMembers.add(cold.member);
                NexMercenaryArchive.restore(cold.sector,null,actor,true);
                assertNull(MercContractIntel.getOngoing());
                assertTrue(cold.listeners.isEmpty());
                assertTrue(cold.scripts.isEmpty());
                assertEquals(List.of(cold.member),cold.sector.getPlayerFleet().getFleetData().getMembersListCopy());
            }
        } finally {
            if (previous==null) MercDataManager.companyDefs.remove(def.id);
            else MercDataManager.companyDefs.put(def.id,previous);
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    private static final class Room {
        final List<Object> scripts=new ArrayList<>(), listeners=new ArrayList<>(), intel=new ArrayList<>();
        final List<FleetMemberAPI> fleetMembers=new ArrayList<>();
        final Map<String,Object> save=new HashMap<>(), flags=new HashMap<>();
        final Map<String,MarketAPI> markets=new HashMap<>();
        final MemoryAPI player=proxy(MemoryAPI.class,(method,args)->switch(method) {
            case "getLong" -> flags.getOrDefault(args[0],0L);
            case "set" -> {flags.put((String)args[0],args[1]); yield null;}
            case "unset" -> {flags.remove(args[0]); yield null;}
            default -> null;
        });
        final FleetMemberAPI member;
        final PersonAPI officer;
        final SectorAPI sector;

        Room(String actor,float worth) {
            var buffs=new HashMap<String,BuffManagerAPI.Buff>();
            var buffManager=proxy(BuffManagerAPI.class,(method,args)->switch(method) {
                case "getBuff" -> buffs.get(args[0]);
                case "addBuffOnlyUpdateStat" -> {
                    var buff=(BuffManagerAPI.Buff)args[0];buffs.put(buff.getId(),buff);yield null;
                }
                default -> null;
            });
            member=proxy(FleetMemberAPI.class,(method,args)->switch(method) {
                case "getId" -> actor+"-leased-frigate";
                case "getBaseBuyValue" -> worth;
                case "getBuffManager" -> buffManager;
                default -> null;
            });
            fleetMembers.add(member);
            officer=proxy(PersonAPI.class,(method,args)->"getId".equals(method)?actor+"-leased-officer":null);
            var officerData=proxy(OfficerDataAPI.class,(method,args)->"getPerson".equals(method)?officer:null);
            var data=proxy(FleetDataAPI.class,(method,args)->switch(method) {
                case "getMembersListCopy" -> List.copyOf(fleetMembers);
                case "getOfficersCopy" -> List.of(officerData);
                default -> null;
            });
            var fleet=proxy(CampaignFleetAPI.class,(method,args)->"getFleetData".equals(method)?data:null);
            var manager=proxy(IntelManagerAPI.class,(method,args)->switch(method) {
                case "getIntel" -> intel.stream().filter(((Class<?>)args[0])::isInstance).toList();
                case "addIntel" -> {intel.add(args[0]);yield null;}
                case "removeIntel" -> {intel.remove(args[0]);yield null;}
                default -> null;
            });
            var listenersAPI=coop.testing.ApiProxies.listenerManager(listeners);
            var economy=proxy(EconomyAPI.class,(method,args)->switch(method) {
                case "getMarket" -> markets.get(args[0]);
                case "getMarketsCopy" -> List.copyOf(markets.values());
                default -> null;
            });
            sector=proxy(SectorAPI.class,(method,args)->switch(method) {
                case "getPersistentData" -> save;
                case "getIntelManager" -> manager;
                case "getListenerManager" -> listenersAPI;
                case "getPlayerFleet" -> fleet;
                case "getPlayerMemoryWithoutUpdate" -> player;
                case "getEconomy" -> economy;
                case "addScript" -> {scripts.add(args[0]);yield null;}
                case "removeScript" -> {scripts.remove(args[0]);yield null;}
                default -> null;
            });
        }

        List<FleetMemberAPI> storage(String id,FleetMemberAPI initial) {
            var contents=new ArrayList<>(List.of(initial));
            var mothballed=proxy(FleetDataAPI.class,(method,args)->"getMembersListCopy".equals(method)?List.copyOf(contents):null);
            var cargo=proxy(CargoAPI.class,(method,args)->"getMothballedShips".equals(method)?mothballed:null);
            var locker=proxy(SubmarketAPI.class,(method,args)->"getCargo".equals(method)?cargo:null);
            markets.put(id,proxy(MarketAPI.class,(method,args)->switch(method) {
                case "getId" -> id;
                case "isInEconomy" -> true;
                case "getSubmarket" -> locker;
                default -> null;
            }));
            return contents;
        }
    }
}

package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.SectorManager;
import exerelin.campaign.alliances.Alliance;
import exerelin.campaign.diplomacy.VassalManager;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopNexMembershipActionsTest {
    private static final String FORM = "ACTOR_ALLIANCE_FORM";
    private static final String JOIN = "ACTOR_ALLIANCE_JOIN";
    private static final String LEAVE = "ACTOR_ALLIANCE_LEAVE";

    @Test void eachCommissionCanFormJoinAndLeaveOnlyItsOwnNativeAlliance() throws Exception {
        try (var world = new World()) {
            world.commission("A",Factions.HEGEMONY);
            world.commission("B",Factions.TRITACHYON);
            var aForm = world.offer("A",FORM,"nex.faction."+Factions.PERSEAN);
            var bForm = world.offer("B",FORM,"nex.faction."+Factions.DIKTAT);
            assertThrows(CoopNexCommandLedger.PreconditionFailed.class,() -> world.execute("B",aForm));
            assertThrows(CoopNexCommandLedger.PreconditionFailed.class,() -> world.execute("H",aForm));

            world.execute("A",aForm);
            world.execute("B",bForm);
            Alliance a = AllianceManager.getFactionAlliance(Factions.HEGEMONY);
            Alliance b = AllianceManager.getFactionAlliance(Factions.TRITACHYON);
            assertNotNull(a);
            assertNotNull(b);
            assertNotSame(a,b);
            assertEquals(Set.of(Factions.HEGEMONY,Factions.PERSEAN),a.getMembersCopy());
            assertEquals(Set.of(Factions.TRITACHYON,Factions.DIKTAT),b.getMembersCopy());
            assertNull(AllianceManager.getFactionAlliance(Factions.PLAYER));

            var leaveA = world.offer("A",LEAVE,"nex.alliance."+a.uuId);
            world.reopen();
            assertThrows(CoopNexCommandLedger.PreconditionFailed.class,() -> world.execute("B",leaveA));
            world.execute("A",leaveA);
            assertNull(AllianceManager.getFactionAlliance(Factions.HEGEMONY));
            assertSame(b,AllianceManager.getFactionAlliance(Factions.TRITACHYON));
            var joinA = world.offer("A",JOIN,"nex.alliance."+b.uuId);
            world.commission("A",null);
            assertThrows(CoopNexCommandLedger.PreconditionFailed.class,() -> world.execute("A",joinA));
            assertNull(AllianceManager.getFactionAlliance(Factions.PLAYER));
            world.commission("A",Factions.HEGEMONY);
            world.execute("A",world.offer("A",JOIN,"nex.alliance."+b.uuId));
            assertEquals(Set.of(Factions.HEGEMONY,Factions.TRITACHYON,Factions.DIKTAT),b.getMembersCopy());
            assertThrows(CoopNexCommandLedger.PreconditionFailed.class,() -> world.execute("A",joinA));
            world.execute("B",world.offer("B",LEAVE,"nex.alliance."+b.uuId));
            assertEquals(Set.of(Factions.HEGEMONY,Factions.DIKTAT),b.getMembersCopy());
            assertNull(AllianceManager.getFactionAlliance(Factions.TRITACHYON));
            assertNull(AllianceManager.getFactionAlliance(Factions.PLAYER));
        }
    }

    private static final class World implements AutoCloseable {
        private final SectorAPI previous = Global.getSector();
        private final SettingsAPI previousSettings = Global.getSettings();
        private final Map<String,Object> save = new LinkedHashMap<>();
        private final Map<String,FactionAPI> factions = new LinkedHashMap<>();
        private final List<Object> listeners = new ArrayList<>();
        private final List<Object> intel = new ArrayList<>();
        final SectorAPI sector;
        CoopNexNativeCommands actions;
        private final boolean oldRulers, oldAlignment, oldAlliances, oldVictory;
        private final NexFactionConfig oldDefault;

        World() throws Exception {
            var names = new JSONObject();
            var prefixes = new JSONObject().put("common",new JSONArray(List.of("Frontier")));
            for (var alignment:Alliance.Alignment.values()) {
                var key = alignment.name().toLowerCase(Locale.ROOT);
                names.put(key,new JSONArray(List.of("Union","Accord","Federation")));
                prefixes.put(key,new JSONArray(List.of("Sector","Planetary")));
            }
            var config = new JSONObject(Map.of("events",new JSONArray(),"builtInFactions",new JSONArray(),
                    "namesByAlignment",names,"prefixes",prefixes,"staticNames",new JSONObject()));
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> switch (name) {
                case "getMergedJSONForMod", "loadJSON" -> config;
                case "getJSONArray", "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getScriptClassLoader" -> getClass().getClassLoader();
                case "getString" -> args[args.length-1];
                case "getColor" -> java.awt.Color.WHITE;
                case "getModManager" -> proxy(com.fs.starfarer.api.ModManagerAPI.class,(key,values) -> null);
                default -> null;
            }));
            for (String id:List.of(Factions.PLAYER,Factions.NEUTRAL,Factions.HEGEMONY,Factions.TRITACHYON,
                    Factions.PERSEAN,Factions.DIKTAT)) {
                var factionFlags = memory(new HashMap<>());
                factions.put(id,proxy(FactionAPI.class,(name,args) -> switch (name) {
                    case "getId", "getDisplayName", "getDisplayNameWithArticle" -> id;
                    case "getRelationship" -> .95f;
                    case "getMemoryWithoutUpdate", "getMemory" -> factionFlags;
                    case "isPlayerFaction" -> Factions.PLAYER.equals(id);
                    case "getBaseUIColor" -> java.awt.Color.WHITE;
                    default -> null;
                }));
            }
            var globals = memory(new HashMap<>());
            var economy = proxy(EconomyAPI.class,(name,args) -> name.equals("getMarketsCopy") ? List.of() : null);
            var clock = proxy(CampaignClockAPI.class,(name,args) -> "getTimestamp".equals(name) ? 12_000L : null);
            var intelManager = proxy(IntelManagerAPI.class,(name,args) -> switch (name) {
                case "getIntel" -> List.of();
                case "addIntel" -> {intel.add(args[0]);yield null;}
                default -> null;
            });
            var listenerManager = proxy(ListenerManagerAPI.class,(name,args) -> switch (name) {
                case "getListeners" -> listeners.stream().filter(((Class<?>)args[0])::isInstance).toList();
                case "addListener" -> {listeners.add(args[0]);yield null;}
                case "removeListener" -> {listeners.remove(args[0]);yield null;}
                default -> null;
            });
            sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getFaction" -> factions.get(args[0]);
                case "getAllFactions" -> List.copyOf(factions.values());
                case "getPlayerFaction" -> factions.get(Factions.PLAYER);
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> globals;
                case "getListenerManager" -> listenerManager;
                case "getIntelManager" -> intelManager;
                case "getClock" -> clock;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
            oldRulers = NexConfig.factionRuler;
            oldAlignment = NexConfig.ignoreAlignmentForAlliances;
            oldAlliances = NexConfig.enableAlliances;
            oldVictory = NexConfig.enableVictory;
            oldDefault = NexConfig.defaultConfig;
            NexConfig.factionRuler = NexConfig.ignoreAlignmentForAlliances = NexConfig.enableAlliances = true;
            NexConfig.enableVictory = false;
            if (oldDefault==null) NexConfig.defaultConfig = new NexFactionConfig(Factions.NEUTRAL);
            var sectorManager = SectorManager.create();
            var live = SectorManager.class.getDeclaredField("liveFactionIds");
            live.setAccessible(true);
            live.set(sectorManager,new LinkedHashSet<>(factions.keySet()));
            DiplomacyManager.create();
            AllianceManager.create();
            VassalManager.create();
            reopen();
        }

        @SuppressWarnings("unchecked")
        void commission(String actor,String faction) {
            var rows = (Map<String,String>)save.computeIfAbsent("coop.career.commissions.v1",ignored -> new LinkedHashMap<>());
            if (faction==null) rows.remove(actor); else rows.put(actor,json(Map.of("player",actor,"faction",faction)));
        }

        CoopNexCommandLedger.Offer offer(String actor,String action,String asset) throws Exception {
            return actions.guestCatalogue(actor,List.of()).stream().filter(offer -> action.equals(offer.action()) && asset.equals(offer.asset()))
                    .findFirst().orElseThrow(() -> new AssertionError(actor+" lacks "+action+" "+asset));
        }

        void reopen() { actions = new CoopNexNativeCommands(() -> sector,save); }

        void execute(String actor,CoopNexCommandLedger.Offer offer) throws Exception {
            actions.executeFor(actor,"H",offer);
        }

        @Override public void close() {
            NexConfig.factionRuler = oldRulers;
            NexConfig.ignoreAlignmentForAlliances = oldAlignment;
            NexConfig.enableAlliances = oldAlliances;
            NexConfig.enableVictory = oldVictory;
            NexConfig.defaultConfig = oldDefault;
            Global.setSector(previous);
            Global.setSettings(previousSettings);
        }
    }
}

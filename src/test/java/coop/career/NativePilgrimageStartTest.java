package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativePilgrimageStartTest {
    private static final String A = "pilgrim-a", B = "pilgrim-b";
    private final SectorAPI priorSector = Global.getSector();
    private final FactoryAPI priorFactory = Global.getFactory();
    private final SettingsAPI priorSettings = Global.getSettings();
    private Room host;

    @BeforeEach void setup() {
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> null));
        host = new Room();
        Global.setSector(host.sector);
        CoopGuestMirrorHandle.publish(A, host.guest);
        CoopGuestMirrorHandle.publish(B, host.other);
    }

    @AfterEach void restore() {
        if (host != null) {
            CoopGuestMirrorHandle.clearIfSame(A, host.guest);
            CoopGuestMirrorHandle.clearIfSame(B, host.other);
        }
        Global.setSector(priorSector);
        Global.setFactory(priorFactory);
        Global.setSettings(priorSettings);
    }

    @Test void actualCurateChoiceStartsTheAuthoritativePilgrimageWhileTheHostIsElsewhere() {
        var guest = new Room();
        var intro = NativePilgrimageStart.fromDialog(guest.sector, guest.dialog, guest.scopes);
        assertNotNull(intro);
        assertNull(NativePilgrimageStart.fromDialog(guest.sector, guest.dialog, Map.of()));
        var transmitted = NativePilgrimageStart.Introduction.read(CoopJson.parseObject(json(intro.wire())));
        assertNull(NativePilgrimageStart.accept(host.sector, B, transmitted));
        assertNull(host.global.get(NativePilgrimVisits.REF));
        assertEquals("ACCEPTED", NativePilgrimageStart.accept(host.sector, A, transmitted));
        assertEquals("ACCEPTED", NativePilgrimageStart.accept(host.sector, A, transmitted));
        assertEquals("TAKEN", NativePilgrimageStart.accept(host.sector, B, transmitted));
        var mission = assertInstanceOf(LuddicPilgrimsPath.class, host.global.get(NativePilgrimVisits.REF));
        assertEquals(LuddicPilgrimsPath.Stage.VISIT_SHRINES, mission.getCurrentStage());
        assertTrue(host.global.getBoolean("$lpp_inProgress"));
        String id = NativeCareerMissions.savedIdentity(host.sector, mission);
        assertEquals(A, CareerBoard.table(host.saved, "owners").get(id));
        assertEquals(0, NativePilgrimageStart.view(host.sector, B).get("active"));
        var state = NativePilgrimageStart.view(host.sector, A);
        assertEquals(1, state.get("active"));
        assertEquals(0, state.get("gilead"));
        NativePilgrimageStart.project(guest.sector, state);
        assertTrue(guest.global.getBoolean("$lpp_inProgress"));
        var gilead = guest.markets.get("gilead").getMemoryWithoutUpdate();
        NativePilgrimageStart.project(guest.sector, Map.of("active", 1, "gilead", 1));
        assertTrue(gilead.getBoolean("$lpp_finishPilgrimage"));
        NativePilgrimageStart.project(guest.sector, Map.of("active", 0));
        assertFalse(guest.global.getBoolean("$lpp_inProgress"));
        assertFalse(gilead.getBoolean("$lpp_finishPilgrimage"));
        host.intel.clear();
        host.scripts.clear();
        assertTrue(NativePilgrimageStart.resume(host.sector));
        assertEquals(List.of(mission), host.intel);
        assertEquals(List.of(mission), host.scripts);
        assertNull(guest.global.get(NativePilgrimVisits.REF));
    }

    @Test void originalMissionFromAnEarlierSaveKeepsItsIdentityWhenAnotherCaptainVisitsTheCurate() {
        var original = new LuddicPilgrimsPath();
        host.global.set(NativePilgrimVisits.REF, original);
        host.global.set("$lpp_inProgress", true);
        var introduction = NativePilgrimageStart.fromDialog(host.sector, host.dialog, host.scopes);
        assertNotNull(introduction);
        assertEquals("TAKEN", NativePilgrimageStart.accept(host.sector, A, introduction));
        assertSame(original, host.global.get(NativePilgrimVisits.REF));
        assertNull(NativeCareerMissions.savedIdentity(host.sector, original));
    }

    @Test void sixOriginalShrinesCanBeVisitedInDifferentOrdersWithoutAHostDialog() {
        var first = List.of(NativePilgrimVisits.Shrine.GILEAD, NativePilgrimVisits.Shrine.JANGALA,
                NativePilgrimVisits.Shrine.KILLA, NativePilgrimVisits.Shrine.VOLTURN,
                NativePilgrimVisits.Shrine.HESPERUS, NativePilgrimVisits.Shrine.BEHOLDER);
        var reverse = new ArrayList<>(first);
        java.util.Collections.reverse(reverse);
        for (var order : List.of(first, reverse)) {
            var room = new Room();
            Global.setSector(room.sector);
            CoopGuestMirrorHandle.publish(A, room.guest);
            try {
                var intro = NativePilgrimageStart.fromDialog(room.sector, room.dialog, room.scopes);
                assertEquals("ACCEPTED", NativePilgrimageStart.accept(room.sector, A, intro));
                var mission = assertInstanceOf(LuddicPilgrimsPath.class, room.global.get(NativePilgrimVisits.REF));
                var transfers = new CareerTransfers(room.saved, "visitor");
                var entitlements = new CareerEntitlements(room.saved, transfers, null);
                String id = NativeCareerMissions.savedIdentity(room.sector, mission);
                for (var shrine : order) {
                    var visit = new NativePilgrimVisits(room.sector, entitlements, transfers);
                    var site = visit.site(shrine);
                    assertNotNull(site);
                    if (shrine == NativePilgrimVisits.Shrine.HESPERUS)
                        visit.rememberGuestHesperus(id, mission, site, "ALLOWED");
                    visit.rememberGuestVisit(id, mission, A, site, shrine.nativeOptions.iterator().next());
                    assertFalse(visit.permits(id, mission, null, shrine, B));
                    assertTrue(visit.begin(id, mission, A, null, shrine, false), shrine.name());
                }
                assertEquals(6, mission.getNumberOfShrinesVisited());
                assertEquals(LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD, mission.getCurrentStage());
                assertEquals(1, NativePilgrimageStart.view(room.sector, A).get("gilead"));
                assertTrue(entitlements.cards(B).isEmpty());
                assertEquals(6, entitlements.cards(A).size());
            } finally {
                CoopGuestMirrorHandle.clearIfSame(A, room.guest);
                CoopGuestMirrorHandle.publish(A, host.guest);
                Global.setSector(host.sector);
            }
        }
    }

    private static final class Room {
        final Map<String, Object> saved = new HashMap<>();
        final Map<String, SectorEntityToken> sites = new HashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI local = ApiProxies.memory(new HashMap<>(Map.of("$option", NativePilgrimageStart.OPTION)));
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.GLOBAL, global, MemKeys.LOCAL, local);
        final StarSystemAPI stationSystem = system("kumari kandam", "beholder_station");
        final StarSystemAPI killaSystem = system("yma", "killa");
        final CampaignFleetAPI guest = fleet(stationSystem);
        final CampaignFleetAPI other = fleet(killaSystem);
        final PersonAPI curate = proxy(PersonAPI.class, (name, args) -> name.equals("getId") ? People.SHRINE_CURATE : null);
        final InteractionDialogPlugin rules = (InteractionDialogPlugin) Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class},
                (object, method, args) -> method.getName().equals("getMemoryMap") ? scopes : null);
        final OptionPanelAPI options = proxy(OptionPanelAPI.class, (name, args) ->
                name.equals("hasOption") && NativePilgrimageStart.OPTION.equals(args[0]));
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getPlugin" -> rules;
            case "getOptionPanel" -> options;
            case "getInteractionTarget" -> sites.get("beholder_station");
            default -> null;
        });
        final Map<String, MarketAPI> markets = new HashMap<>();
        final EconomyAPI economy = proxy(EconomyAPI.class, (name, args) -> name.equals("getMarket") ? markets.get(args[0]) : null);
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getMemoryWithoutUpdate" -> global;
            case "getPersistentData" -> saved;
            case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, values) ->
                    method.equals("getCurrentInteractionDialog") ? dialog : null);
            case "getEntityById" -> sites.get(args[0]);
            case "getPlayerFleet" -> other;
            case "getStarSystems" -> List.of(stationSystem, killaSystem);
            case "getStarSystem" -> "yma".equals(args[0]) ? killaSystem : "kumari kandam".equals(args[0]) ? stationSystem : null;
            case "getEconomy" -> economy;
            case "getScripts" -> scripts;
            case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
            case "getIntelManager" -> proxy(IntelManagerAPI.class, (method, values) -> {
                if (method.equals("addIntel")) intel.add(values[0]);
                if (!method.equals("getIntel")) return null;
                return values == null || values.length == 0 ? intel : intel.stream().filter(((Class<?>) values[0])::isInstance).toList();
            });
            default -> null;
        });

        Room() {
            sites.put("beholder_station", shrine("beholder_station", stationSystem));
            sites.put("killa", shrine("killa", killaSystem));
            for (var id : List.of("volturn", "gilead", "jangala", "hesperus")) {
                var flags = ApiProxies.memory(new HashMap<>());
                var site = shrine(id, stationSystem);
                markets.put(id, proxy(MarketAPI.class, (name, args) -> switch (name) {
                    case "getId", "getName" -> id;
                    case "getMemoryWithoutUpdate" -> flags;
                    case "isInEconomy" -> true;
                    case "getPrimaryEntity" -> site;
                    case "hasTag" -> Tags.LUDDIC_SHRINE.equals(args[0]);
                    default -> null;
                }));
            }
        }

        StarSystemAPI system(String id, String shrine) {
            return proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getEntitiesWithTag" -> Tags.LUDDIC_SHRINE.equals(args[0]) ? List.of(sites.get(shrine)) : List.of();
                default -> null;
            });
        }

        SectorEntityToken shrine(String id, StarSystemAPI system) {
            var flags = ApiProxies.memory(new HashMap<>());
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getMarket" -> markets.get(id);
                case "getMemoryWithoutUpdate" -> flags;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation" -> new Vector2f();
                case "hasTag" -> Tags.LUDDIC_SHRINE.equals(args[0]);
                case "isAlive" -> true;
                case "getActivePerson" -> curate;
                default -> null;
            });
        }

        CampaignFleetAPI fleet(StarSystemAPI system) {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }
    }
}

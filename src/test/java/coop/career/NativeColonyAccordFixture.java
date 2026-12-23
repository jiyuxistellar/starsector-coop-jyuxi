package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

final class NativeColonyAccordFixture implements AutoCloseable {
    final SectorAPI oldSector = Global.getSector();
    final SettingsAPI oldSettings = Global.getSettings();
    final CampaignFleetAPI oldA = CoopGuestMirrorHandle.current("A"), oldB = CoopGuestMirrorHandle.current("B");
    final Map<String, Object> saved = new HashMap<>(), playerData = new HashMap<>(), worldData = new HashMap<>();
    final Map<String, MarketAPI> markets = new HashMap<>();
    final Map<String, Set<String>> conditions = new HashMap<>();
    final List<Object> intel = new ArrayList<>();
    final LocationAPI location = proxy(LocationAPI.class, (name, args) -> null);
    final CampaignFleetAPI shipA = visitor(), shipB = visitor();
    final SectorAPI sector;
    CareerColonyAccords accords;
    CareerBoard board;
    int request;
    final String portId, personId;
    final List<Object> listeners = new ArrayList<>();
    final List<Float> factionReputationChanges = new ArrayList<>();

    NativeColonyAccordFixture(String portId, String factionId, String personId) {
        this.portId = portId;
        this.personId = personId;
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getSpriteName" -> "sprite";
            case "getInt" -> "economyIterPerMonth".equals(args[0]) ? 4 : 0;
            case "getFloat" -> switch ((String) args[0]) {
                case "economyIterPerMonth" -> 4f;
                case "diktatFuelFeeFraction" -> .25f;
                case "perseanLeagueFeeFraction" -> .20f;
                case "houseHannanFeeFraction" -> .05f;
                default -> 0f;
            };
            default -> null;
        }));
        var player = faction(Factions.PLAYER);
        var issuerFaction = faction(factionId);
        var personMemory = ApiProxies.memory(new HashMap<>());
        var person = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> personId;
            case "getPostId" -> Ranks.POST_STATION_COMMANDER;
            case "getFaction" -> issuerFaction;
            case "getMarket" -> markets.get(portId);
            case "getMemoryWithoutUpdate" -> personMemory;
            case "getRelToPlayer" -> relationship();
            default -> null;
        });
        var people = proxy(ImportantPeopleAPI.class, (name, args) ->
                name.equals("getPerson") && personId.equals(args[0]) ? person : null);
        var entry = proxy(CommDirectoryEntryAPI.class, (name, args) -> name.equals("getEntryData") ? person : null);
        var directory = proxy(CommDirectoryAPI.class, (name, args) ->
                name.equals("getEntryForPerson") && args[0] == person ? entry : null);
        markets.put(portId, market(portId, issuerFaction, 6, 0f, directory, List.of(person)));
        markets.put("colony-one", market("colony-one", player, 6, 60_000f, null, List.of()));
        markets.put("colony-two", market("colony-two", player, 5, 100_000f, null, List.of()));
        var economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
            case "getMarket" -> markets.get(args[0]);
            case "getMarketsCopy" -> new ArrayList<>(markets.values());
            default -> null;
        });
        var manager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
            case "addIntel" -> { intel.add(args[0]); yield null; }
            case "getIntel" -> intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
            default -> null;
        });
        var world = ApiProxies.memory(worldData);
        var playerMemory = ApiProxies.memory(playerData);
        var characterMemory = ApiProxies.memory(new HashMap<>(Map.of(MemFlags.FCM_FACTION, Factions.PERSEAN)));
        var character = proxy(CharacterDataAPI.class, (name, args) -> name.equals("getMemoryWithoutUpdate") ? characterMemory : null);
        var listener = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { listeners.add(args[0]); yield null; }
            case "removeListener" -> { listeners.remove(args[0]); yield null; }
            default -> null;
        });
        var ui = proxy(CampaignUIAPI.class, (name, args) -> null);
        var clock = proxy(CampaignClockAPI.class, (name, args) -> null);
        sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getEconomy" -> economy;
            case "getPersistentData" -> saved;
            case "getMemoryWithoutUpdate" -> world;
            case "getPlayerMemoryWithoutUpdate" -> playerMemory;
            case "getCharacterData" -> character;
            case "getPlayerFaction" -> player;
            case "getFaction" -> factionId.equals(args[0]) ? issuerFaction : player;
            case "getIntelManager" -> manager;
            case "getImportantPeople" -> people;
                case "adjustPlayerReputation" -> {
                    if (factionId.equals(args[1]) && args[0] instanceof RepActionEnvelope action
                            && action.param instanceof CustomRepImpact impact) factionReputationChanges.add(impact.delta);
                    yield null;
                }
            case "getListenerManager" -> listener;
            case "getCampaignUI" -> ui;
            case "getClock" -> clock;
            case "getScripts" -> List.of();
            default -> null;
        });
        Global.setSector(sector);
        CoopGuestMirrorHandle.publish("A", shipA);
        CoopGuestMirrorHandle.publish("B", shipB);
        reload();
    }

    private CampaignFleetAPI visitor() {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "getRadius" -> 35f;
            default -> null;
        });
    }

    private MarketAPI market(String id, FactionAPI faction, int size, float income, CommDirectoryAPI directory, List<PersonAPI> people) {
        var entity = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "getRadius" -> 30f;
            default -> null;
        });
        return proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getFaction" -> faction;
            case "getFactionId" -> faction.getId();
            case "isInEconomy" -> true;
            case "getSize" -> size;
            case "getGrossIncome" -> income;
            case "getPrimaryEntity" -> entity;
            case "getCommDirectory" -> directory;
            case "getIndustries" -> List.of();
            case "getPeopleCopy" -> people;
            case "hasCondition" -> conditions.getOrDefault(id, Set.of()).contains(args[0]);
            default -> null;
        });
    }

    private static FactionAPI faction(String id) {
        var memory = ApiProxies.memory(new HashMap<>());
        return proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "getId", "getDisplayName" -> id;
            case "getRelToPlayer" -> relationship();
            case "getCustomBoolean" -> "offersCommissions".equals(args[0]);
            case "getMemoryWithoutUpdate" -> memory;
            case "getBaseUIColor", "getBrightUIColor", "getDarkUIColor" -> Color.WHITE;
            default -> null;
        });
    }

    private static RelationshipAPI relationship() {
        return proxy(RelationshipAPI.class, (name, args) -> name.equals("getLevel") ? RepLevel.NEUTRAL : null);
    }

    void reload() {
        accords = new CareerColonyAccords(sector, "host", (owner, port) -> port.equals(portId),
                new CareerTransfers(saved, "host"));
        board = new CareerBoard(saved, new CareerBoard.Actions() {
            public List<CareerBoard.Card> view(String actor) { return accords.cards(actor); }
            public String execute(String actor, CareerBoard.Card card, String choice) { return accords.execute(actor, card, choice); }
        });
    }

    void offerBoth(String option) {
        var contact = Map.<String, Object>of("dockMarket", portId, "accordPerson", personId,
                "accordOptions", List.of(option));
        accords.contact("A", contact);
        accords.contact("B", contact);
    }

    CareerBoard.Card card(String actor, String choice) {
        return board.view(actor).stream().filter(c -> c.choices().stream().anyMatch(o -> o.id().equals(choice)))
                .findFirst().orElseThrow();
    }

    String choose(String actor, String id, CareerBoard.Card card, String choice) {
        return board.apply(actor, id, card.id(), card.revision(), choice);
    }

    /** Host approval is a current implementation limitation, not proof of native joint authority. */
    void rejectAfterReload(String action, String terms) {
        offerBoth(action);
        assertEquals("提议已送交房主", choose("A","first",card("A",terms),terms));
        var first = card("host","approve");
        for (var actor : List.of("A","B")) {
            assertEquals("可用操作已变化，请刷新",choose(actor,"foreign-"+actor,first,"approve"));
            assertTrue(board.view(actor).stream().noneMatch(row -> row.choices().stream()
                    .anyMatch(c -> "approve".equals(c.id()) || "decline".equals(c.id()))));
        }
        reload();
        assertEquals(first, card("host","approve"));
        assertEquals("提议已驳回",choose("host","reject",first,"decline"));
        assertEquals("提议已驳回",choose("host","reject",first,"decline"));
        assertTrue(board.view("A").stream().anyMatch(row -> row.state().contains("已驳回")));
        offerBoth(action);
        assertEquals("提议已送交房主",choose("B","next",card("B",terms),terms));
        var second=card("host","approve");
        assertNotEquals(first.revision(),second.revision());
        assertEquals("可用操作已变化，请刷新",choose("host","late",first,"approve"));
        assertEquals(second,card("host","decline"));
        assertEquals("提议已驳回",choose("host","reject2",second,"decline"));
        var tx=new CareerTransfers(saved,"host");
        for (String id : List.of("host","A","B")) assertTrue(tx.pending(id).isEmpty());
        assertTrue(factionReputationChanges.isEmpty());
    }

    void approve(String action) {
        offerBoth(action);
        assertEquals("提议已送交房主", choose("A", "request-" + request++, card("A", "propose"), "propose"));
        assertEquals("已提交联盟决定，等待原生结果与本人付款回执",
                choose("host", "request-" + request++, card("host", "approve"), "approve"));
        assertReceipt("A", action);
    }

    void assertReceipt(String actor, String action) {
        var receipt = board.view(actor).stream().filter(c -> c.id().equals(CareerColonyAccords.PREFIX + action + ".receipt"))
                .findFirst().orElseThrow();
        assertEquals("原生协议结果已确认", receipt.state());
        assertEquals(actor, receipt.owner());
        assertEquals(portId, receipt.target());
    }

    @Override public void close() {
        if (oldA == null) CoopGuestMirrorHandle.clearIfSame(shipA);
        else CoopGuestMirrorHandle.publish("A", oldA);
        if (oldB == null) CoopGuestMirrorHandle.clearIfSame(shipB);
        else CoopGuestMirrorHandle.publish("B", oldB);
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }
}


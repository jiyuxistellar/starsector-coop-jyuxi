package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CommissionDockedMarketTest {
    private final SettingsAPI previous = Global.getSettings();
    private boolean eligible = true;
    private String docked = "orbital";
    private LocationAPI system, otherSystem;
    private MarketAPI port(String id, FactionAPI faction, PersonAPI issuer, boolean other, float x) {
        var market = new MarketAPI[1];
        var entity = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> other ? otherSystem : system;
            case "getLocation" -> new Vector2f(x, 0);
            case "getMarket" -> market[0];
            case "getActivePerson" -> issuer;
            default -> null;
        });
        market[0] = proxy(MarketAPI.class, (name,args) -> switch(name) {
            case "getId" -> id;
            case "getPrimaryEntity" -> entity;
            case "getPeopleCopy" -> List.of(issuer);
            case "getFaction" -> faction;
            case "getFactionId" -> faction.getId();
            default -> null;
        });
        return market[0];
    }

    @AfterEach void reset() {
        CoopGuestMirrorHandle.clear();
        Global.setSettings(previous);
    }

    @Test void anAcceptedDockSelectsTheActualPortAndExpiresOnRelease() {
        Global.setSettings(ApiProxies.whiteSettings());
        system = proxy(LocationAPI.class, (name,args) -> null);
        otherSystem = proxy(LocationAPI.class, (name,args) -> null);
        var rep = proxy(RelationshipAPI.class, (name,args) -> name.equals("isAtWorst") && eligible);
        var faction = proxy(FactionAPI.class, (name,args) -> switch(name) {
            case "getId", "getDisplayName" -> "hegemony";
            case "getCustomBoolean" -> true;
            case "getRelToPlayer" -> rep;
            default -> null;
        });
        var officer = proxy(PersonAPI.class, (name,args) -> switch(name) {
            case "getPostId" -> Ranks.POST_STATION_COMMANDER;
            case "getFaction" -> faction;
            default -> null;
        });
        var ports = List.of(port("near",faction,officer,false,5), port("orbital",faction,officer,false,1800),
                port("distant",faction,officer,true,5));
        var economy = proxy(EconomyAPI.class, (name,args) -> switch(name) {
            case "getMarketsCopy" -> ports;
            case "getMarket" -> ports.stream().filter(p -> p.getId().equals(args[0])).findFirst().orElse(null);
            default -> null;
        });
        var clock = proxy(CampaignClockAPI.class, (name,args) -> null);
        var data = new HashMap<String,Object>();
        var sector = proxy(SectorAPI.class, (name,args) -> switch(name) {
            case "getPersistentData" -> data;
            case "getClock" -> clock;
            case "getFaction" -> faction;
            case "getEconomy" -> economy;
            default -> null;
        });
        var fleet = proxy(CampaignFleetAPI.class, (name,args) -> switch(name) {
            case "isAlive" -> true;
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f(0, 0);
            default -> null;
        });
        CoopGuestMirrorHandle.publish("A",fleet);
        CoopGuestMirrorHandle.publish("B",fleet);
        var commissions = new PersonalCommissions(sector,"host",new CareerTransfers(data,"host"),
                (owner,market) -> "A".equals(owner) && market.getId().equals(docked));
        var offer = commissions.cards("A").get(0);
        assertEquals(List.of("SIGN/orbital"),offer.choices().stream().map(CareerBoard.Choice::id).toList());
        assertEquals("SIGN/near",commissions.cards("B").get(0).choices().get(0).id());
        assertEquals("此处无法签约",commissions.execute("B",offer,"SIGN/orbital"));
        docked = "distant";
        assertEquals("此处无法签约",commissions.execute("A",offer,"SIGN/orbital"));
        assertEquals("此处无法签约",commissions.execute("A",offer,"SIGN/distant"));
        docked = "orbital";
        eligible = false;
        assertTrue(commissions.cards("A").get(0).choices().isEmpty());
        assertEquals("此处无法签约",commissions.execute("A",offer,"SIGN/orbital"));
        eligible = true;
        assertEquals("委任已生效",commissions.execute("A",offer,"SIGN/orbital"));
        assertEquals("hegemony",PersonalCommissions.forPlayer(sector,"A"));
        assertEquals("",PersonalCommissions.forPlayer(sector,"B"));
    }

    @Test void originalIssuerConversationsSignAndResignTwoIndependentContractsAcrossReload() {
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> "getFloat".equals(method) ? 0f : null));
        system = proxy(LocationAPI.class, (method, args) -> null);
        otherSystem = proxy(LocationAPI.class, (method, args) -> null);
        var east = commissionPort("east", "hegemony", false);
        var west = commissionPort("west", "persean", true);
        var ports = Map.of("east", east, "west", west);
        var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
            case "getMarketsCopy" -> List.copyOf(ports.values());
            case "getMarket" -> ports.get(args[0]);
            default -> null;
        });
        var active = new AtomicReference<InteractionDialogAPI>();
        var ui = proxy(CampaignUIAPI.class, (method, args) -> "getCurrentInteractionDialog".equals(method) ? active.get() : null);
        var state = new HashMap<String, Object>();
        var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
            case "getCycle", "getMonth" -> 1;
            case "getTimestamp" -> 1L;
            default -> null;
        });
        var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getCampaignUI" -> ui;
            case "getClock" -> clock;
            case "getPersistentData" -> state;
            case "getEconomy" -> economy;
            case "isPaused" -> true;
            default -> null;
        });
        var docked = new HashMap<String, MarketAPI>();
        var commissions = new PersonalCommissions(sector, "H", new CareerTransfers(state, "H"),
                (seat, port) -> docked.get(seat) == port);
        var board = board(state, commissions);
        CoopGuestMirrorHandle.publish("A", presence(system));
        CoopGuestMirrorHandle.publish("B", presence(otherSystem));
        var eastDialog = proxy(InteractionDialogAPI.class,
                (method, args) -> "getInteractionTarget".equals(method) ? east.getPrimaryEntity() : null);
        var westDialog = proxy(InteractionDialogAPI.class,
                (method, args) -> "getInteractionTarget".equals(method) ? west.getPrimaryEntity() : null);
        var aFlow = new CommissionContactFlow();
        var bFlow = new CommissionContactFlow();
        active.set(eastDialog);
        var submitA = submit(board, "A", "sign-east");
        assertTrue(aFlow.request(sector, "A", eastDialog, false, board.view("A"), () -> false, 0, submitA).contains("停靠"));
        assertTrue(aFlow.waiting());
        docked.put("A", east);
        var originalA = board.view("A").get(0);
        aFlow.advance(sector, "A", board.view("A"), 1, submitA);
        assertFalse(aFlow.waiting());
        assertEquals("hegemony", PersonalCommissions.forPlayer(sector, "A"));
        docked.put("B", west);
        active.set(westDialog);
        assertEquals("委任已生效", bFlow.request(sector, "B", westDialog, false, board.view("B"), () -> false, 2,
                submit(board, "B", "sign-west")));
        assertEquals("persean", PersonalCommissions.forPlayer(sector, "B"));
        assertEquals("", PersonalCommissions.forPlayer(sector, "H"));

        var resumed = new PersonalCommissions(sector, "H", new CareerTransfers(state, "H"));
        var restored = board(state, resumed);
        assertEquals("委任已生效", submit(restored, "A", "sign-east")
                .request(originalA, originalA.choices().get(0), eastDialog));
        assertTrue(new CommissionContactFlow().request(sector, "A", eastDialog, true, restored.view("A"), () -> false, 3,
                submit(restored, "A", "resign-east")).contains("变化"));
        active.set(eastDialog);
        assertEquals("已辞职", new CommissionContactFlow().request(sector, "A", eastDialog, true,
                restored.view("A"), () -> false, 4, submit(restored, "A", "resign-east")));
        assertEquals("", PersonalCommissions.forPlayer(sector, "A"));
        assertEquals("persean", PersonalCommissions.forPlayer(sector, "B"));
        assertEquals(1, CareerBoard.table(state, "commissionHistory").size());
    }

    private MarketAPI commissionPort(String id, String factionId, boolean other) {
        var relationship = proxy(RelationshipAPI.class, (method, args) -> "isAtWorst".equals(method));
        var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
            case "getId", "getDisplayName" -> factionId;
            case "getRelToPlayer" -> relationship;
            case "getCustomBoolean" -> true;
            default -> null;
        });
        var officer = proxy(PersonAPI.class, (method, args) -> switch (method) {
            case "getPostId" -> Ranks.POST_STATION_COMMANDER;
            case "getFaction" -> faction;
            default -> null;
        });
        return port(id, faction, officer, other, 1800);
    }

    private static CampaignFleetAPI presence(LocationAPI location) {
        return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
    }

    private static CareerBoard board(Map<String, Object> state, PersonalCommissions commissions) {
        return new CareerBoard(state, new CareerBoard.Actions() {
            @Override public List<CareerBoard.Card> view(String player) { return commissions.cards(player); }
            @Override public String execute(String player, CareerBoard.Card card, String option) {
                return commissions.execute(player, card, option);
            }
        });
    }

    private static CommissionContactFlow.Submit submit(CareerBoard board, String seat, String request) {
        return (card, choice, dialog) -> board.apply(seat, request, card.id(), card.revision(), choice.id());
    }
}

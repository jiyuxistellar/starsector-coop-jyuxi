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
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CommissionDockedMarketTest {
    private final SettingsAPI previous = Global.getSettings();
    private boolean eligible = true;
    private String docked = "orbital";
    private LocationAPI system, otherSystem;
    private MarketAPI port(String id, FactionAPI faction, PersonAPI issuer, boolean other, float x) {
        var entity = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> other ? otherSystem : system;
            case "getLocation" -> new Vector2f(x, 0);
            default -> null;
        });
        return proxy(MarketAPI.class, (name,args) -> switch(name) {
            case "getId" -> id;
            case "getPrimaryEntity" -> entity;
            case "getPeopleCopy" -> List.of(issuer);
            case "getFaction" -> faction;
            case "getFactionId" -> "hegemony";
            default -> null;
        });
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
}

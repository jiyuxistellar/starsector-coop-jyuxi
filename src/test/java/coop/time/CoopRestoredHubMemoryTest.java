package coop.time;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopRestoredHubMemoryTest {
    private static final String KEY = "$gaVIP_variation";
    private static final class RestoredHub extends BaseMissionHub {
        List<HubMission> available;
        int reads;
        RestoredHub(PersonAPI person) { super(person); }
        @Override public List<HubMission> getOfferedMissions() { reads++; return available; }
    }

    private final Map<String,Object> values = new HashMap<>();
    private final Map<String,Float> expiry = new HashMap<>();
    private final CoopBarDialogMemory guard = new CoopBarDialogMemory();
    private final SettingsAPI settings = Global.getSettings();
    private final FactoryAPI factory = Global.getFactory();
    private RestoredHub hub;
    private PersonAPI person;
    private InteractionDialogAPI dialog;
    private Map<String,MemoryAPI> memory;

    @BeforeEach void open() {
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(proxy(FactoryAPI.class, (m,a) ->
                m.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
        var local = proxy(MemoryAPI.class, (m,a) -> switch (m) {
            case "contains" -> values.containsKey(a[0]);
            case "get" -> values.get(a[0]);
            case "getExpire" -> expiry.getOrDefault(a[0], 0f);
            case "expire" -> { expiry.put((String)a[0], (Float)a[1]); yield null; }
            default -> null;
        });
        person = proxy(PersonAPI.class, (m,a) -> m.equals("getMemoryWithoutUpdate") ? local : null);
        hub = new RestoredHub(person);
        values.put(BaseMissionHub.KEY, hub);
        values.put(KEY,"BASIC");
        var entity = ApiProxies.memory(new HashMap<>());
        var market = proxy(MarketAPI.class,(m,a) -> null);
        var station = proxy(SectorEntityToken.class,(m,a) -> switch(m) {
            case "getMarket" -> market;
            case "getMemoryWithoutUpdate" -> entity;
            case "getActivePerson" -> person;
            default -> null;
        });
        var plugin = new RuleBasedInteractionDialogPluginImpl();
        dialog = proxy(InteractionDialogAPI.class,(m,a) -> switch(m) {
            case "getInteractionTarget" -> station;
            case "getPlugin" -> plugin;
            default -> null;
        });
        memory = Map.of(MemKeys.LOCAL,local,MemKeys.ENTITY,entity);
    }

    @AfterEach void close() {
        try { guard.clear(); }
        finally { Global.setFactory(factory); Global.setSettings(settings); }
    }

    private GADeliverVIP vip(PersonAPI p) {
        var mission = new GADeliverVIP();
        mission.setPersonOverride(p);
        mission.setMissionId("gaVIP");
        return mission;
    }

    @Test void coldContactWaitsForTheNativeOfferWithoutGeneratingIt() {
        int before = hub.reads;
        guard.update(dialog,memory,null);
        assertEquals(before + 1, hub.reads);
        assertNull(hub.available);
        assertTrue(expiry.isEmpty());
        hub.available = List.of(vip(person));
        guard.update(dialog,memory,null);
        assertEquals(-1f, expiry.get(KEY));
    }

    @Test void losingOffersDropsOnlyThisContactsPinsAndAllowsReopening() {
        hub.available = List.of(vip(person));
        guard.update(dialog,memory,null);
        assertEquals(-1f, expiry.get(KEY));
        hub.available = null;
        guard.update(dialog,memory,null);
        assertEquals(0f, expiry.get(KEY));
        assertEquals("BASIC",values.get(KEY));
        hub.available = List.of(vip(proxy(PersonAPI.class, (m,a) -> null)));
        guard.update(dialog,memory,null);
        assertEquals(0f, expiry.get(KEY));
        hub.available = List.of(vip(person));
        guard.update(dialog,memory,null);
        assertEquals(-1f, expiry.get(KEY));
        values.put(KEY,"KANTA");
        hub.available = null;
        guard.update(dialog,memory,null);
        assertEquals(-1f,expiry.get(KEY));
    }
}

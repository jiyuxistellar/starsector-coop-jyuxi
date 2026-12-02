package coop.newgame;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.compat.CoopNexWorldgenProfile;
import coop.config.CoopOptionsRegistry;
import coop.config.CoopOptionsStore;
import coop.seed.CoopSeedSync;
import coop.testing.GraphWorld301;
import coop.testing.NexWorldgen300;
import coop.testing.ProxyDefaults;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Real production capture entry, controlled native settings/common-file API and saved campaign
 * primitives. No complete game load, sockets or native renderer is claimed. */
class CoopWorldSetupPublisher302Test {
    private static final String TICKET="ab".repeat(32),NONCE="00".repeat(31)+"01";
    private static final List<String> KEYS=List.of(CoopOptionsRegistry.HOST_PORT,CoopOptionsRegistry.CONNECT_HOST,
            CoopOptionsRegistry.CONNECT_PORT,CoopOptionsRegistry.PASSWORD,CoopOptionsRegistry.PORT_MAPPING,
            CoopOptionsRegistry.RECONNECT_GRACE_SECONDS,CoopOptionsRegistry.MAX_GUESTS,CoopOptionsRegistry.NEW_GAME_SEED,
            CoopOptionsRegistry.SECTOR_SIZE,CoopOptionsRegistry.SECTOR_AGE,CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID);
    private final Map<String,String> previous=new LinkedHashMap<>();
    private SettingsAPI oldSettings;
    private SectorAPI oldSector;
    private GraphWorld301.World world;
    private JSONObject invitation;
    private boolean nex=true;
    private int inviteReads;

    @BeforeEach void before() throws Exception {
        oldSettings=Global.getSettings();oldSector=Global.getSector();
        for(String key:KEYS)previous.put(key,System.getProperty(key));
        System.setProperty(CoopOptionsRegistry.HOST_PORT,"7777");
        System.setProperty(CoopOptionsRegistry.CONNECT_HOST,"");System.setProperty(CoopOptionsRegistry.CONNECT_PORT,"");
        System.setProperty(CoopOptionsRegistry.PASSWORD,"fixture302-password");
        System.setProperty(CoopOptionsRegistry.PORT_MAPPING,"off");
        System.setProperty(CoopOptionsRegistry.RECONNECT_GRACE_SECONDS,"60");System.setProperty(CoopOptionsRegistry.MAX_GUESTS,"3");
        // Launch preferences intentionally differ: the offer must describe the loaded saved world.
        System.setProperty(CoopOptionsRegistry.NEW_GAME_SEED,"MN-1");
        System.setProperty(CoopOptionsRegistry.SECTOR_SIZE,"small");System.setProperty(CoopOptionsRegistry.SECTOR_AGE,"old");
        System.setProperty(CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID,"");
        invitation=new JSONObject().put("ticket",TICKET).put("port",7777)
                .put("passwordHash",CoopWorldSetupExchange.revision("fixture302-password"))
                .put("createdAt",System.currentTimeMillis());
        world=new GraphWorld301.World();world.seed="MN-302";world.campaign("fixture302-saved-campaign");
        world.saved.put(CoopWorldSettings.PERSISTENT_SECTOR_SIZE,"normal");
        world.saved.put(CoopWorldSettings.PERSISTENT_SECTOR_AGE,"mixed");
        world.saved.put(CoopNexWorldgenProfile.PROFILE_KEY,NexWorldgen300.profile().json());world.use();
        ModManagerAPI mods=(ModManagerAPI)Proxy.newProxyInstance(ModManagerAPI.class.getClassLoader(),new Class<?>[]{ModManagerAPI.class},
                (p,m,a)->m.getName().equals("isModEnabled")&&a[0].equals("nexerelin")?nex:ProxyDefaults.defaultValue(m.getReturnType()));
        SettingsAPI settings=(SettingsAPI)Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),new Class<?>[]{SettingsAPI.class},(p,m,a)->switch(m.getName()) {
            case "getColor" -> Color.WHITE;
            case "getModManager" -> mods;
            case "loadJSON" -> new JSONObject();
            case "fileExistsInCommon" -> false;
            case "readJSONFromCommon" -> {
                if(a[0].equals(CoopWorldSetupExchange.FILE)){inviteReads++;yield new JSONObject(invitation.toString());}
                yield new JSONObject();
            }
            default -> ProxyDefaults.defaultValue(m.getReturnType());
        });
        Global.setSettings(settings);CoopOptionsStore.system().reload();
    }
    @AfterEach void after() {
        for(var item:previous.entrySet())if(item.getValue()==null)System.clearProperty(item.getKey());else System.setProperty(item.getKey(),item.getValue());
        Global.setSettings(oldSettings);Global.setSector(oldSector);CoopOptionsStore.system().reload();
    }
    private static JSONObject offer(CoopWorldSetupExchange publisher) throws Exception {
        assertNotNull(publisher);
        String response=publisher.respond(CoopWorldSetupExchange.request(TICKET,NONCE));assertNotNull(response);
        return new JSONObject(CoopWorldSetupExchange.verify(TICKET,NONCE,response));
    }

    @Test void hostPublishesTheLoadedCampaignAndActualSavedNexProfileOnce() throws Exception {
        var captured=CoopWorldSetupPublisher.capture();var ready=offer(captured);
        assertTrue(ready.getBoolean("ready"));assertEquals(1,inviteReads);
        assertEquals(coop.build.CoopBuildInfo.VERSION,ready.getString("coreVersion"));
        assertEquals("MN-302",ready.getString("seed"));assertEquals("normal",ready.getString("sectorSize"));
        assertEquals("mixed",ready.getString("starAge"));assertEquals("fixture302-saved-campaign",ready.getString("campaignId"));
        assertEquals(NexWorldgen300.profile(),coop.config.CoopNexWorldgenData.decode(ready.getString("nexWorldgen")));
        // The server later reads only this immutable capture, never the changing Global or common file.
        world.seed="MN-999";world.campaign("later-world");world.saved.remove(CoopNexWorldgenProfile.PROFILE_KEY);
        Global.setSettings(null);Global.setSector(null);
        assertEquals(ready.toString(),offer(captured).toString());assertEquals(1,inviteReads);
    }
    @Test void aGuestNeverReadsOrPublishesAHostInvitation() {
        System.setProperty(CoopOptionsRegistry.HOST_PORT,"");System.setProperty(CoopOptionsRegistry.CONNECT_HOST,"host.example.net");
        System.setProperty(CoopOptionsRegistry.CONNECT_PORT,"7777");CoopOptionsStore.system().reload();
        assertNull(CoopWorldSetupPublisher.capture());assertEquals(0,inviteReads);
    }
    @Test void legacyNexWorldWithoutCreationHistoryRemainsExplicitlyUnready() throws Exception {
        world.saved.remove(CoopNexWorldgenProfile.PROFILE_KEY);world.saved.remove(CoopNexWorldgenProfile.KEY);
        var unready=offer(CoopWorldSetupPublisher.capture());assertFalse(unready.getBoolean("ready"));
        assertTrue(unready.getString("message").contains("旧档"));assertFalse(unready.has("nexWorldgen"));
    }
    @Test void wrongPortPasswordExpiredAndMalformedTicketsCannotCreateAPublisher() throws Exception {
        invitation.put("port",7778);assertNull(CoopWorldSetupPublisher.capture());invitation.put("port",7777);
        invitation.put("passwordHash",CoopWorldSetupExchange.revision("other-password"));assertNull(CoopWorldSetupPublisher.capture());
        invitation.put("passwordHash",CoopWorldSetupExchange.revision("fixture302-password"));
        invitation.put("createdAt",System.currentTimeMillis()-86400000L-1000L);assertNull(CoopWorldSetupPublisher.capture());
        invitation.put("createdAt",System.currentTimeMillis()).put("ticket","incomplete");assertNull(CoopWorldSetupPublisher.capture());
        invitation.put("ticket",TICKET);assertNotNull(CoopWorldSetupPublisher.capture(),"a refusal does not poison a corrected valid invitation");
    }
    @Test void vanillaWorldCanPublishWithoutInventingAnOptionalNexProfile() throws Exception {
        nex=false;world.saved.remove(CoopNexWorldgenProfile.PROFILE_KEY);world.saved.remove(CoopNexWorldgenProfile.KEY);
        var ready=offer(CoopWorldSetupPublisher.capture());assertTrue(ready.getBoolean("ready"));
        assertEquals("",ready.getString("nexWorldgen"));assertEquals("fixture302-saved-campaign",ready.getString("campaignId"));
    }
}

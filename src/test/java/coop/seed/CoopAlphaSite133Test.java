package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.testing.GraphWorld303;
import coop.testing.GraphWorld303.World;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class CoopAlphaSite133Test {
    private SettingsAPI priorSettings;
    private SectorAPI priorSector;

    @BeforeEach void saveGameContext() {
        priorSettings = Global.getSettings();
        priorSector = Global.getSector();
    }

    @AfterEach void restoreGameContext() {
        CoopWorldIdentityRegistry.invalidate();
        Global.setSettings(priorSettings);
        Global.setSector(priorSector);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.12.2d", "0.12.2D"})
    void nexCorrectsLoadedChineseSiteWithTheSameNetworkAddresses(String version) throws Exception {
        World host = world("unknown location", StarSystemType.NEBULA);
        World guest = world("未知地点", StarSystemType.DEEP_SPACE);
        guest.saved.put(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT, "old-stored-fingerprint");
        guest.campaign("existing-campaign");
        var hostIndex = load(host, version);
        var guestIndex = load(guest, version);
        var localRock = guest.sector.getEntityById("site_alpha");
        var remoteRock = host.sector.getEntityById("site_alpha");
        assertEquals(StarSystemType.NEBULA, guest.systems.get(1).getType());
        assertEquals("未知地点", guest.systems.get(1).getId());
        assertEquals(hostIndex.fingerprint(), guestIndex.fingerprint());
        assertEquals(guestIndex.fingerprint(), guest.saved.get(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT));
        assertEquals("existing-campaign", guest.campaign());
        assertSame(localRock, guestIndex.entity(hostIndex.entityKey(remoteRock)));
        assertSame(localRock.getStarSystem(), guestIndex.location(hostIndex.locationKey(remoteRock.getStarSystem())));
        assertEquals(guestIndex.fingerprint(), load(guest, version).fingerprint());
    }

    @Test void vanillaLocalizationsKeepDeepSpace() throws Exception {
        World english = world("unknown location", StarSystemType.DEEP_SPACE);
        World chinese = world("未知地点", StarSystemType.DEEP_SPACE);
        assertEquals(load(english, null).fingerprint(), load(chinese, null).fingerprint());
        assertEquals(StarSystemType.DEEP_SPACE, chinese.systems.get(1).getType());
    }

    @Test void unsupportedNexVersionKeepsDeepSpace() throws Exception {
        World chinese = world("未知地点", StarSystemType.DEEP_SPACE);
        load(chinese, "0.13.0");
        assertEquals(StarSystemType.DEEP_SPACE, chinese.systems.get(1).getType());
    }

    @ParameterizedTest
    @ValueSource(strings = {"anchor", "body", "tag", "radius", "extra", "other-system"})
    void incompatiblePhysicalInputsStillProduceDifferentWorlds(String change) throws Exception {
        World english = world("unknown location", StarSystemType.NEBULA);
        JSONObject changed = fixture("未知地点", StarSystemType.DEEP_SPACE);
        var alpha = changed.getJSONArray("systems").getJSONObject(1);
        var rock = alpha.getJSONArray("planets").getJSONObject(0);
        switch (change) {
            case "anchor" -> alpha.put("anchor", new JSONArray(List.of(4001, 2500)));
            case "body" -> rock.put("position", new JSONArray(List.of(1201, 300)));
            case "tag" -> alpha.put("tags", new JSONArray(List.of("theme_special", "theme_hidden")));
            case "radius" -> rock.put("radius", 151);
            case "extra" -> alpha.getJSONArray("planets").put(new JSONObject(rock.toString()).put("id", "extra").put("radius", 100));
            case "other-system" -> changed.getJSONArray("systems").getJSONObject(0).put("anchor", new JSONArray(List.of(2851, -11550)));
            default -> throw new AssertionError(change);
        }
        var other = new World(changed);
        assertNotEquals(load(english, "0.12.2d").fingerprint(), load(other, "0.12.2d").fingerprint());
    }

    private static World world(String id, StarSystemType type) throws Exception {
        return new World(fixture(id, type));
    }

    private static JSONObject fixture(String id, StarSystemType type) throws Exception {
        var data = GraphWorld303.minimal();
        var planet = new JSONObject().put("id", "site_alpha").put("type", "irradiated").put("radius", 150)
                .put("isStar", false).put("position", new JSONArray(List.of(1200, 300)));
        var system = new JSONObject().put("systemId", id).put("systemType", type.name())
                .put("anchor", new JSONArray(List.of(4000, 2500))).put("planets", new JSONArray().put(planet))
                .put("tags", new JSONArray(List.of("theme_special", "theme_hidden", "theme_unsafe")));
        data.getJSONArray("systems").put(system);
        return data;
    }

    private static CoopWorldIdentity.Index load(World world, String nexVersion) {
        var spec = GraphWorld303.api(ModSpecAPI.class, (name, args) -> name.equals("getVersion") ? nexVersion : null);
        var mods = GraphWorld303.api(ModManagerAPI.class, (name, args) -> switch (name) {
            case "isModEnabled" -> nexVersion != null && "nexerelin".equals(args[0]);
            case "getModSpec" -> "nexerelin".equals(args[0]) ? spec : null;
            default -> null;
        });
        Global.setSettings(GraphWorld303.api(SettingsAPI.class, (name, args) -> name.equals("getModManager") ? mods : null));
        world.use();
        CoopSeedSync.storeCurrentSectorFingerprint();
        return CoopWorldIdentityRegistry.currentOrNull(world.sector);
    }
}

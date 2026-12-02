package coop.campaign;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.career.CoopEncounterRounds;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopDefenderMarkerTest {
    private static final String SITE = "original-probe";
    private static final String TARGET = CoopExplorationDefenders.PREFIX + SITE;

    @Test
    void exactFinalizedSitePreservesSalvageAndClearsOnlyItsOriginalDormantLocalDefender() {
        var host = new World(53, "wolf");
        CoopEncounterRounds.seal(host.data, "round", "", "player", "player", Set.of("player"), Set.of(TARGET));
        CoopEncounterRounds.confirmCasualties(host.data, "round", "player", TARGET, 1, Set.of("member"));
        CoopEncounterRounds.confirmDefeat(host.data, "round", "player", TARGET, 1);
        CoopDefenderMarker.remember(host.sector, "round", TARGET, host.defender);
        String wire = CoopDefenderMarker.witnessed(host.sector).get(SITE);
        assertNotNull(wire);
        assertFalse(CoopDefenderMarker.finalized(host.sector, SITE, wire));
        CoopEncounterRounds.settleDefeatReturn(host.data, "round", "player", TARGET);
        assertFalse(CoopDefenderMarker.finalized(host.sector, SITE, wire));
        assertTrue(CoopExplorationDefenders.markDefeated(host.sector, TARGET, host.defender));
        assertTrue(CoopDefenderMarker.finalized(host.sector, SITE, wire));

        var guest = new World(53, "wolf");
        var otherSeed = new World(59, "wolf");
        var otherRoster = new World(53, "hammerhead");
        assertFalse(CoopDefenderMarker.apply(otherSeed.sector, SITE, wire));
        assertFalse(CoopDefenderMarker.apply(otherRoster.sector, SITE, wire));
        assertSame(otherRoster.defender, otherRoster.siteData.get("$defenderFleet"));
        guest.active = true;
        assertFalse(CoopDefenderMarker.apply(guest.sector, SITE, wire));
        assertSame(guest.defender, guest.siteData.get("$defenderFleet"));
        guest.active = false;
        assertTrue(CoopDefenderMarker.apply(guest.sector, SITE, wire));
        assertTrue(CoopDefenderMarker.apply(guest.sector, SITE, wire));
        assertEquals(Boolean.TRUE, guest.siteData.get("$defenderFleetDefeated"));
        assertFalse(guest.siteData.containsKey("$defenderFleet"));
        assertEquals("untouched-special", guest.siteData.get("$salvageSpecialData"));
        assertEquals(1, guest.removeScripts);
        assertTrue(CoopWorldDelta.Kind.DEFENDER_FINALIZED.hostOnly());
    }

    private static final class World {
        final Map<String, Object> data = new LinkedHashMap<>();
        final Map<String, Object> siteData = new LinkedHashMap<>();
        final CampaignFleetAPI defender;
        final SectorAPI sector;
        boolean active;
        int removeScripts;

        World(long seed, String hull) {
            var battle = proxy(BattleAPI.class, (method, args) -> null);
            var member = proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> "member";
                case "getHullId" -> hull;
                default -> null;
            });
            var fleetData = proxy(FleetDataAPI.class, (method, args) -> method.equals("getMembersListCopy") ? List.of(member) : null);
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "derelict" : null);
            var fleetMemory = memory(new LinkedHashMap<>(Map.of("$coopExplorationDefenderId", TARGET)));
            defender = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getFleetData" -> fleetData;
                case "getMemoryWithoutUpdate" -> fleetMemory;
                case "getFaction" -> faction;
                case "getBattle" -> active ? battle : null;
                default -> null;
            });
            siteData.put(MemFlags.SALVAGE_SEED, seed);
            siteData.put("$defenderFleet", defender);
            siteData.put("$hasDefenders", true);
            siteData.put("$salvageSpecialData", "untouched-special");
            var originMemory = memory(siteData);
            var token = new SectorEntityToken[1];
            var location = proxy(LocationAPI.class, (method, args) -> switch (method) {
                case "getId" -> "system";
                case "getAllEntities" -> List.of(token[0]);
                default -> null;
            });
            token[0] = proxy(CustomCampaignEntityAPI.class, (method, args) -> switch (method) {
                case "getId" -> SITE;
                case "hasTag" -> Tags.SALVAGEABLE.equals(args[0]);
                case "getCustomEntityType" -> "derelict_probe";
                case "getMemoryWithoutUpdate" -> originMemory;
                case "getContainingLocation" -> location;
                case "isAlive" -> true;
                case "removeScriptsOfClass" -> { removeScripts++; yield null; }
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> data;
                case "getEntityById" -> SITE.equals(args[0]) ? token[0] : null;
                case "getAllLocations" -> List.of(location);
                default -> null;
            });
        }

        private static MemoryAPI memory(Map<String, Object> state) {
            return proxy(MemoryAPI.class, (method, args) -> switch (method) {
                case "contains" -> state.containsKey(args[0]);
                case "get", "getFleet", "getLong" -> state.get(args[0]);
                case "getBoolean" -> Boolean.TRUE.equals(state.get(args[0]));
                case "set" -> { state.put((String) args[0], args[1]); yield null; }
                case "unset" -> { state.remove(args[0]); yield null; }
                default -> null;
            });
        }
    }
}

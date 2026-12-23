package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import coop.colony.CoopColonyProvenance;
import coop.combat.CoopBattleResult;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativePlanetkillerStartTest {
    private static final String A = "pk-captain-a", B = "pk-captain-b";
    private static final String NEXUS = "$core_pkNexus", TARGET = "original-remnant-nexus";
    private final SectorAPI beforeSector = Global.getSector();
    private final FactoryAPI beforeFactory = Global.getFactory();
    private final SettingsAPI beforeSettings = Global.getSettings();
    private Room room;

    @BeforeEach void before() throws Exception {
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> null));
        Global.setSettings(ApiProxies.whiteSettings());
        room = new Room();
        Global.setSector(room.sector);
        CoopGuestMirrorHandle.publish(A, room.actorA);
        CoopGuestMirrorHandle.publish(B, room.actorB);
    }

    @AfterEach void after() {
        if (room != null) {
            CoopGuestMirrorHandle.clearIfSame(A, room.actorA);
            CoopGuestMirrorHandle.clearIfSame(B, room.actorB);
        }
        Global.setSector(beforeSector);
        Global.setFactory(beforeFactory);
        Global.setSettings(beforeSettings);
    }

    @Test void nativePatherOfferUsesTheCaptainsColonyAndRegistersOneOriginalQuest() {
        var bad = room.request("wrong-commander", "TRUE");
        assertEquals("INELIGIBLE", NativePlanetkillerStart.acceptPather(room.sector, A, bad));
        var lead = room.request("base-commander", "LIE");
        assertEquals("INELIGIBLE", NativePlanetkillerStart.acceptPather(room.sector, B, lead));
        assertNull(room.global.get("$pk_ref"));
        assertEquals("ACCEPTED", NativePlanetkillerStart.acceptPather(room.sector, A, lead));
        assertEquals("ACCEPTED", NativePlanetkillerStart.acceptPather(room.sector, A, lead));
        assertEquals("TAKEN", NativePlanetkillerStart.acceptPather(room.sector, B, lead));
        var mission = room.assertOwnedMission(A, RecoverAPlanetkiller.Stage.GO_TO_NEXUS);
        assertTrue(room.global.getBoolean("$pk_startedAtPather"));
        assertFalse(room.global.getBoolean("$toldPathWillGiveThemPK"));
        assertTrue(mission.getData(RecoverAPlanetkiller.Stage.GO_TO_NEXUS).important.stream()
                .anyMatch(important -> important.entity == room.nexus));
        room.nexusAlive = false;
        mission.checkStageChangesAndTriggers(null, null);
        assertEquals(RecoverAPlanetkiller.Stage.RECOVER_PK, mission.getCurrentStage());
        NativePlanetkillerStart.resume(room.sector);
        assertSame(mission, room.assertOwnedMission(A, RecoverAPlanetkiller.Stage.RECOVER_PK));
    }

    @Test void unfinishedOrForeignBattleCannotClaimTheUniqueNexusLead() {
        var genuine = room.battle("delegated", A, TARGET);
        CoopEncounterRounds.seal(room.data, genuine.battleId(), "", A, A, Set.of(A, B), Set.of(TARGET));
        CoopEncounterRounds.confirmDefeat(room.data, genuine.battleId(), A, TARGET, 1000L);
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, genuine);
        NativePlanetkillerStart.resume(room.sector);
        assertNull(room.global.get("$pk_ref"));

        CoopEncounterRounds.settleDefeatReturn(room.data, genuine.battleId(), A, TARGET);
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, room.battle(genuine.battleId(), B, TARGET));
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, room.battle(genuine.battleId(), A, "other-nexus"));
        room.nexusAlive = false;
        NativePlanetkillerStart.resume(room.sector);
        assertNull(room.global.get("$pk_ref"));

        room.nexusAlive = true;
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, genuine);
        NativePlanetkillerStart.resume(room.sector);
        assertNull(room.global.get("$pk_ref"));
        room.nexusAlive = false;
        NativePlanetkillerStart.resume(room.sector);
        var original = room.assertOwnedMission(A, RecoverAPlanetkiller.Stage.RECOVER_PK);
        room.intel.remove(original);
        room.scripts.remove(original);
        NativePlanetkillerStart.resume(room.sector);
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, genuine);
        assertSame(original, room.assertOwnedMission(A, RecoverAPlanetkiller.Stage.RECOVER_PK));
        assertTrue(room.global.getBoolean("$pk_startedAtNexus"));
        assertTrue(room.global.getBoolean(NativePlanetkillerRelay.COORDINATES));
    }

    @Test void aSoloPermitBindsTheNexusLeadToThePermittedGuestAndSurvivesReplay() {
        NativePlanetkillerStart.beginGuestSolo(room.sector, "solo", B, TARGET);
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, room.battle("solo", A, TARGET));
        room.nexusAlive = false;
        NativePlanetkillerStart.resume(room.sector);
        assertNull(room.global.get("$pk_ref"));
        var proof = room.battle("solo", B, TARGET);
        NativePlanetkillerStart.recordGuestNexusVictory(room.sector, proof);
        NativePlanetkillerStart.resume(room.sector);
        assertNotNull(room.assertOwnedMission(B, RecoverAPlanetkiller.Stage.RECOVER_PK));
        assertEquals("TAKEN", NativePlanetkillerStart.acceptPather(room.sector, A, room.request("base-commander", "TRUE")));
    }

    private static final class Room {
        final Map<String, Object> data = new HashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI nexusMemory = ApiProxies.memory(new HashMap<>(Map.of(NEXUS, true)));
        final com.fs.starfarer.api.campaign.rules.MemoryAPI commanderMemory =
                ApiProxies.memory(new HashMap<>(Map.of(LuddicPathBaseIntel.PATHER_BASE_COMMANDER, true)));
        final com.fs.starfarer.api.campaign.rules.MemoryAPI colonyMemory = ApiProxies.memory(new HashMap<>());
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getId", "getName" -> "nexus-system";
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        boolean nexusAlive = true;
        final CampaignFleetAPI nexus = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId" -> TARGET;
            case "isAlive" -> nexusAlive;
            case "getContainingLocation", "getStarSystem" -> system;
            case "getMemoryWithoutUpdate" -> nexusMemory;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final CampaignFleetAPI actorA = actor(A), actorB = actor(B);
        final FactionAPI pather = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.LUDDIC_PATH : null);
        final PersonAPI commander = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> "base-commander";
            case "getFaction" -> pather;
            case "getMemoryWithoutUpdate" -> commanderMemory;
            default -> null;
        });
        final CommDirectoryEntryAPI entry = proxy(CommDirectoryEntryAPI.class, (name, args) ->
                name.equals("getEntryData") ? commander : null);
        final CommDirectoryAPI directory = proxy(CommDirectoryAPI.class, (name, args) -> switch (name) {
            case "getEntriesCopy" -> List.of(entry);
            case "getEntryForPerson" -> args[0] == commander ? entry : null;
            default -> null;
        });
        final SectorEntityToken station = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getId" -> "pather-base-entity";
            case "getMarket" -> marketIdentity();
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final MarketAPI baseMarket = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId" -> "pather-base";
            case "getFactionId" -> Factions.LUDDIC_PATH;
            case "isInEconomy" -> true;
            case "getPrimaryEntity" -> station;
            case "getCommDirectory" -> directory;
            default -> null;
        });
        final PersonAPI admin = proxy(PersonAPI.class, (name, args) -> null);
        final Industry suspicious = proxy(Industry.class, (name, args) -> name.equals("getPatherInterest") ? 4f : null);
        final MarketAPI colony = proxy(MarketAPI.class, (name, args) -> switch (name) {
            case "getId", "getName" -> "captain-a-colony";
            case "getFactionId" -> Factions.PLAYER;
            case "isInEconomy", "isPlayerOwned" -> true;
            case "getMemoryWithoutUpdate" -> colonyMemory;
            case "getAdmin" -> admin;
            case "getIndustries" -> List.of(suspicious);
            case "hasCondition" -> Conditions.PATHER_CELLS.equals(args[0]);
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
            case "getMarket" -> "pather-base".equals(args[0]) ? baseMarket : null;
            case "getMarketsCopy" -> List.of(colony, baseMarket);
            default -> null;
        });
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? 1000L : null);
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> data;
            case "getEconomy" -> economy;
            case "getEntityById" -> TARGET.equals(args[0]) ? nexus : null;
            case "getMemoryWithoutUpdate" -> global;
            case "getPlayerMemoryWithoutUpdate" -> global;
            case "getClock" -> clock;
            case "getScripts" -> scripts;
            case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
            case "getIntelManager" -> proxy(IntelManagerAPI.class, (method, values) -> {
                if ("addIntel".equals(method)) intel.add(values[0]);
                if (!"getIntel".equals(method)) return null;
                return values == null || values.length == 0 ? intel : intel.stream().filter(((Class<?>) values[0])::isInstance).toList();
            });
            default -> null;
        });

        Room() throws Exception {
            data.put(NEXUS, nexus);
            global.set(NEXUS, system.getId());
            CoopColonyProvenance.record(colony, A);
            var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafe.setAccessible(true);
            var base = (LuddicPathBaseIntel) ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(LuddicPathBaseIntel.class);
            NativeContactProductionLifecycleTest.field(LuddicPathBaseIntel.class, base, "market", baseMarket);
            NativeContactProductionLifecycleTest.field(LuddicPathBaseIntel.class, base, "baseCommander", commander);
            intel.add(base);
        }

        CampaignFleetAPI actor(String id) {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }

        MarketAPI marketIdentity() { return baseMarket; }

        NativePlanetkillerStart.PatherLead request(String speaker, String promise) {
            var lead = new NativePlanetkillerStart.PatherLead(UUID.randomUUID().toString(), "pather-base", speaker, promise);
            return NativePlanetkillerStart.PatherLead.read(CoopJson.parseObject(json(lead.wire())));
        }

        CoopBattleResult battle(String round, String owner, String target) {
            return new CoopBattleResult(round, owner, "WIN", 10, List.of(target), List.of());
        }

        RecoverAPlanetkiller assertOwnedMission(String actor, RecoverAPlanetkiller.Stage stage) {
            var mission = assertInstanceOf(RecoverAPlanetkiller.class, global.get("$pk_ref"));
            assertEquals(stage, mission.getCurrentStage());
            String id = NativeCareerMissions.savedIdentity(sector, mission);
            assertNotNull(id);
            assertEquals(actor, CareerBoard.table(data, "owners").get(id));
            assertEquals(1, intel.stream().filter(RecoverAPlanetkiller.class::isInstance).count());
            assertEquals(1, scripts.stream().filter(RecoverAPlanetkiller.class::isInstance).count());
            return mission;
        }
    }
}

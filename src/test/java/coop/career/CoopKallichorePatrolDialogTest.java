package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StoryPointActionDelegate;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.career.fixtures.CareerEngineFixture;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopKallichorePatrolDialogTest {
    @Test
    void originalCommsAcceptTheCallbackOfTheDisplayedPatrolOnly() {
        withCampaign(fixture -> {
            var received = new InteractionDialogAPI[1];
            var delegate = controlled(InteractionDialogPlugin.class, (method, args) -> {
                if (method.equals("init")) received[0] = (InteractionDialogAPI) args[0];
                return null;
            });
            var wrapper = new CoopFleetInteractionDialogWrapper(delegate, null);
            fixture.installed = wrapper;
            wrapper.init(fixture.dialog);
            var callback = received[0];
            assertNotNull(callback);
            assertNotSame(fixture.dialog, callback);
            assertFalse(fixture.blocked(callback, "OPEN"));
            assertFalse(fixture.blocked(callback, "gaKA_patrolLie5"));
            fixture.patrolMemory.set(CoopKallichorePatrol.OWNER, "guest-A");
            assertTrue(fixture.blocked(callback, "OPEN"));
            fixture.patrolMemory.unset(CoopKallichorePatrol.OWNER);
            fixture.current = fixture.newDialog(fixture.patrol);
            assertTrue(fixture.blocked(callback, "OPEN"));
        });
    }

    @Test
    void ownCurrentStockPatrolLeavesTheRealNativeStoryConfirmationAndItsFeeIntact() {
        withCampaign(fixture -> {
            assertFalse(fixture.blocked(fixture.dialog, "HAIL"));
            assertFalse(fixture.blocked(fixture.dialog, "OPEN"));
            assertFalse(fixture.blocked(fixture.dialog, "gaKA_patrol1"));
            assertFalse(fixture.blocked(fixture.dialog, "gaKA_patrolLie2"));
            assertFalse(fixture.blocked(fixture.dialog, "gaKA_patrolLie5"));
            assertTrue(SetStoryOption.set(fixture.dialog, 1, "gaKA_patrolLie", "gaKA_patrolLie", "general", "Patrol lie"));
            var confirmation = assertInstanceOf(SetStoryOption.BaseOptionStoryPointActionDelegate.class, fixture.confirmation);
            assertEquals(1, confirmation.getRequiredStoryPoints());
            assertEquals(0.75f, confirmation.getBonusXPFraction());
            assertEquals("Patrol lie", confirmation.getLogText());
            assertEquals("gaKA_patrolLie", fixture.storyOption);
            assertEquals(0, fixture.spent);
        });
    }

    @Test
    void wrongOwnerCannotOpenTheNativeStoryMenuOrReplayTheHostPlayerFlagAndRetreat() {
        withCampaign(fixture -> {
            fixture.patrolMemory.set(CoopKallichorePatrol.OWNER, "guest-A");
            assertTrue(fixture.blocked(fixture.dialog, "HAIL"));
            assertTrue(fixture.blocked(fixture.dialog, "OPEN"));
            assertTrue(fixture.blocked(fixture.dialog, "gaKA_patrol1"));
            assertTrue(fixture.blocked(fixture.dialog, "gaKA_patrolLie2"));
            assertTrue(fixture.blocked(fixture.dialog, "gaKA_patrolLie5"));
            assertFalse(fixture.blocked(fixture.dialog, "unrelated"));
            var optionMemory = controlled(MemoryAPI.class, (name, args) ->
                    name.equals("getString") && "$option".equals(args[0]) ? "gaKA_patrolLie5" : null);
            assertTrue(new CoopKallichorePatrolDialog().execute("fixture", fixture.dialog, Misc.tokenize("$local.option"),
                    Map.of(MemKeys.LOCAL, optionMemory)));
            assertNull(fixture.confirmation);
            assertEquals(0, fixture.spent);

            fixture.patrolMemory.unset(CoopKallichorePatrol.OWNER);
            CareerBoard.table(fixture.save, "owners").put("archive", "guest-A");
            assertTrue(fixture.blocked(fixture.dialog, "OPEN"));
            CareerBoard.table(fixture.save, "owners").put("archive", "H");
            fixture.memory.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            assertTrue(fixture.blocked(fixture.dialog, "gaKA_patrol1"));
        });
    }

    @Test
    void staleDialogOrAnotherFleetWithTheSameFlagIsNotTheOriginalStoryEncounter() {
        withCampaign(fixture -> {
            var stale = fixture.newDialog(fixture.patrol);
            assertTrue(fixture.blocked(stale, "OPEN"));
            assertTrue(fixture.blocked(stale, "gaKA_patrolLie5"));
            fixture.current = fixture.newDialog(fixture.fleet(fixture.patrolMemory, 0f));
            assertTrue(fixture.blocked(fixture.current, "HAIL"));
            assertTrue(fixture.blocked(fixture.current, "gaKA_patrol1"));
            fixture.current = fixture.dialog;
            fixture.mission.setCurrentStage(GAKallichore.Stage.RETRIEVE_ARCHIVE, null, null);
            assertTrue(fixture.blocked(fixture.dialog, "gaKA_patrolLie5"));
        });
    }

    private static void withCampaign(java.util.function.Consumer<Fixture> body) {
        FactoryAPI priorFactory = Global.getFactory();
        SettingsAPI priorSettings = Global.getSettings();
        SectorAPI priorSector = Global.getSector();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            Global.setSettings(proxy(SettingsAPI.class, Map.of("getColor", Color.WHITE, "getBonusXP", 0.75f)));
            body.accept(new Fixture());
        } finally {
            Global.setSector(priorSector);
            Global.setSettings(priorSettings);
            Global.setFactory(priorFactory);
        }
    }

    @Test void kaTwoOriginalPatrolObjectsSharingOneIdMustNotAuthorizeEither(){
        withCampaign(f->{
            f.patrolMemory.set(CoopKallichorePatrol.OWNER,"A");
            var mem=ApiProxies.memory(new HashMap<>());mem.set("$gaKA_patrol",true);mem.set(CoopKallichorePatrol.OWNER,"A");
            var twin=f.fleet(mem,0f);f.mission.makeImportant(twin,null,GAKallichore.Stage.RETURN_TO_ACADEMY);
            assertNull(CoopKallichorePatrol.originalPursuit(f.sector,"patrol"));
            assertEquals("",CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",true));
            assertNull(f.patrolMemory.get("$coopOriginalArchivePatrol"));
        });
    }

    @Test void sealedArchivePursuitKeepsItsOriginalMissionActorAndFleet() {
        withCampaign(f->{
            f.patrolMemory.set(CoopKallichorePatrol.OWNER,"A");
            assertEquals("",CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",false));
            String id=CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",true);
            assertFalse(id.isBlank());
            assertEquals(id,CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",false));
            assertEquals("",CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","B",true));
            f.save.put(NativeCareerMissions.REFERENCES,Map.of("archive",new GAKallichore()));
            assertEquals("",CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",false));
            f.save.put(NativeCareerMissions.REFERENCES,Map.of("archive",f.mission));
            f.patrolMemory.set("$coopOriginalArchivePatrol","replacement");
            assertNotEquals(id,CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",false));
            f.mission.setCurrentStage(GAKallichore.Stage.RETRIEVE_ARCHIVE,null,null);
            assertEquals("",CoopKallichorePatrol.delegatedIdentity(f.sector,"patrol","A",false));
        });
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI patrolMemory = ApiProxies.memory(new HashMap<>());
        final LocationAPI hyperspace = proxy(LocationAPI.class, Map.of());
        final CampaignFleetAPI patrol = fleet(patrolMemory, 0f);
        final CampaignFleetAPI actor = fleet(ApiProxies.memory(new HashMap<>()), 40f);
        final GAKallichore mission = new GAKallichore();
        final InteractionDialogAPI dialog = newDialog(patrol);
        InteractionDialogAPI current = dialog;
        InteractionDialogPlugin installed;
        int spent;
        String storyOption;
        StoryPointActionDelegate confirmation;
        final SectorAPI sector;

        Fixture() {
            var playerStats = controlled(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getStoryPoints" -> 2;
                case "spendStoryPoints" -> { spent += (Integer) args[0]; yield null; }
                default -> null;
            });
            var ui = controlled(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? current : null);
            sector = proxy(SectorAPI.class, Map.of("getMemoryWithoutUpdate", memory, "getPlayerFleet", actor,
                    "getPlayerStats", playerStats, "getCampaignUI", ui, "getPersistentData", save));
            Global.setSector(sector);
            patrolMemory.set("$gaKA_patrol", true);
            memory.set("$gaKA_ref", mission);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            save.put(NativeCareerMissions.REFERENCES, Map.of("archive", mission));
            CareerBoard.table(save, "owners").put("archive", "H");
            mission.makeImportant(patrol, null, GAKallichore.Stage.RETURN_TO_ACADEMY);
            mission.setCurrentStage(GAKallichore.Stage.RETURN_TO_ACADEMY, null, null);
        }

        boolean blocked(InteractionDialogAPI displayed, String entry) {
            return new CoopKallichorePatrolDialog().execute("fixture", displayed, Misc.tokenize(entry), Map.of());
        }

        CampaignFleetAPI fleet(MemoryAPI mem, float x) {
            return proxy(CampaignFleetAPI.class, Map.of("getId",x==0f?"patrol":"actor","getContainingLocation", hyperspace, "getLocation", new Vector2f(x, 0),
                    "isAlive", true, "getMemoryWithoutUpdate", mem));
        }

        InteractionDialogAPI newDialog(CampaignFleetAPI target) {
            var panel = controlled(OptionPanelAPI.class, (name, args) -> {
                if (name.equals("addOptionConfirmation") && args.length == 2) {
                    confirmation = (StoryPointActionDelegate) args[1];
                }
                return null;
            });
            return controlled(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> target;
                case "getPlugin" -> installed;
                case "getOptionPanel" -> panel;
                case "makeStoryOption" -> { storyOption = (String) args[0]; yield null; }
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return controlled(type, (name, args) -> values.get(name));
    }

    private static <T> T controlled(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            var value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}

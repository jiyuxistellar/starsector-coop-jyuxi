package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfigGen;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantThemeGenerator.RemnantStationInteractionConfigGen;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.CoopEncounterRounds;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.rewards.CoopSharedRewardService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.json.JSONException;
import org.json.JSONObject;

import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeRemnantSalvageTest {
    private static final String CONFIG = MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN;

    @BeforeAll static void initialize() throws Exception { CoopD11AMLateRewardTest.initialize(); }

    @Test void stockRemnantPostCallbackPersistsExactReportedCargoBeforePickerAndReleasesOnlyAfterReturn() throws JSONException {
        verifyPostCallback(false);
    }

    @Test void stockStandaloneStationPersistsAndRestoresTheSameNativeCargoUsingItsFleetId() throws JSONException {
        verifyPostCallback(true);
    }

    @Test void guestSeededSalvageDoesNotUseASeedAloneAsProofOfOriginalCargoInputs() {
        try (var world = new World()) {
            world.enemies = List.of(world.remnant);
            world.combined = world.remnant;
            assertFalse(CoopNativeRemnantSalvage.exactMirroredOpponent(world.remnant, world.context));
            world.memory.set(MemFlags.SALVAGE_SEED, -713L);
            assertFalse(CoopNativeRemnantSalvage.exactMirroredOpponent(world.remnant, world.context));
            world.enemies = List.of(world.remnant, world.player);
            assertFalse(CoopNativeRemnantSalvage.exactMirroredOpponent(world.remnant, world.context));
            world.enemies = List.of(world.remnant);
            world.combined = world.player;
            assertFalse(CoopNativeRemnantSalvage.exactMirroredOpponent(world.remnant, world.context));
        }
    }

    private static void verifyPostCallback(boolean standaloneStation) throws JSONException {
        try (var world = new World()) {
            var stock = standaloneStation ? world.standaloneStation() : world.stock;
            String target = world.remnant.getId();
            var host = world.session.localPlayerId();
            var players = Set.of(host, "A");
            var wrapper = new CoopRewardDialog(world.dialog);
            wrapper.scope = new CoopNativeRewardHooks.Scope(world.rewards, players);
            var observed = new ArrayList<FIDConfigGen>();
            CoopNativeRemnantSalvage.initialize(world.dialog, () -> observed.add((FIDConfigGen) world.memory.get(CONFIG)));
            assertSame(stock, world.memory.get(CONFIG));
            assertNotSame(stock, observed.get(0));
            var nativeConfig = observed.get(0).createConfig();
            assertTrue(nativeConfig.withSalvage);
            var battleContext = new BattleCreationContext(world.player, null, world.remnant, null);
            battleContext.aiRetreatAllowed = true;
            battleContext.objectivesAllowed = true;
            nativeConfig.delegate.battleContextCreated(wrapper, battleContext);
            assertFalse(battleContext.aiRetreatAllowed, "real Remnant delegate still controls native battle behavior");
            assertEquals(!standaloneStation, battleContext.objectivesAllowed);

            world.stacks.add(stack("supplies", 20));
            nativeConfig.delegate.postPlayerSalvageGeneration(wrapper, world.context, world.loot);
            assertEquals(1, world.stacks.size(), "only the actual bound native return may take cargo");
            CoopEncounterRounds.seal(world.save, "remnant-round", "", "A", host, players, Set.of(target));
            CoopEncounterRounds.confirmDefeat(world.save, "remnant-round", host, target, 31);
            CoopEncounterRounds.confirmCasualties(world.save, "remnant-round", host, target, 31, Set.of("disabled-ship"));
            world.rewards.bindRecoveryEncounter(world.battle, "remnant-round", players, "");
            world.rewards.inNativeEncounter(world.battle, "", () -> nativeConfig.delegate.postPlayerSalvageGeneration(wrapper, world.context, world.loot));
            assertTrue(world.stacks.isEmpty());
            assertEquals(1, world.nativeReports);
            var staged = world.savedPool();
            String token = staged.getString("id");
            assertEquals("STAGED", staged.getString("escrow"));
            assertEquals(target, staged.getString("nativeRemnantTarget"));
            assertEquals("remnant-round", staged.getString("nativeRemnantRound"));
            var roster = staged.getJSONArray("players");
            assertEquals(players, Set.of(roster.getString(0), roster.getString(1)));
            var items = staged.getJSONArray("items");
            assertEquals(2, items.length());
            assertEquals("supplies", items.getJSONObject(0).getString("data"));
            assertEquals("beta_core", items.getJSONObject(1).getString("data"));
            assertEquals(20, items.getJSONObject(0).getInt("quantity"));
            assertEquals(2, items.getJSONObject(1).getInt("quantity"));
            assertTrue(world.rewards.pendingPools().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> world.rewards.submitChoice(token, Set.of("cargo-0")));

            world.stacks.add(stack("fuel", 6));
            world.rewards.inNativeEncounter(world.battle, "", () -> nativeConfig.delegate.postPlayerSalvageGeneration(wrapper, world.context, world.loot));
            assertTrue(world.stacks.isEmpty());
            assertEquals(1, world.nativeReports);
            assertEquals(staged.toString(), world.savedPool().toString());
            assertTrue(world.sentTo.isEmpty());

            CoopEncounterRounds.settleDefeatReturn(world.save, "remnant-round", host, target);
            var stillUnsettled = new CoopSharedRewardService(world.net, world.session);
            stillUnsettled.tick();
            assertTrue(stillUnsettled.pendingPools().isEmpty());
            assertTrue(world.sentTo.isEmpty());

            CoopEncounterRounds.settleCasualtyReturn(world.save, "remnant-round", host, target);
            var afterInterruptedDialog = new CoopSharedRewardService(world.net, world.session);
            afterInterruptedDialog.tick();
            afterInterruptedDialog.tick();
            assertEquals("READY", world.savedPool().getString("escrow"));
            assertEquals(token, world.savedPool().getString("id"));
            assertEquals(token, afterInterruptedDialog.pendingPools().get(0).id());
            assertEquals("remnant-round", afterInterruptedDialog.pendingPools().get(0).round());
            assertEquals(Set.of("A"), Set.copyOf(world.sentTo));
            assertEquals(1, world.nativeReports, "restoration never replays native cargo generation or its listener");
        }
    }

    @Test void stationHookRequiresExactStockConfigRealFleetIdentityAndNoMarket() {
        try (var world = new World()) {
            var stock = world.standaloneStation();
            assertTrue(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
            world.registered = false;
            CoopNativeRemnantSalvage.initialize(world.dialog, () -> assertSame(stock, world.memory.get(CONFIG)));
            world.registered = true;
            var market = api(MarketAPI.class, (method, args) -> null);
            world.market = market;
            assertFalse(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
            CoopNativeRemnantSalvage.initialize(world.dialog, () -> assertSame(stock, world.memory.get(CONFIG)));
            world.market = null;
            world.memory.set(MemFlags.STATION_MARKET, market);
            assertFalse(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
            world.memory.unset(MemFlags.STATION_MARKET);
            world.memory.set(CoopMirrorTags.NPC_MIRROR_TAG, "shadow-of-other-fleet");
            assertFalse(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
            world.memory.unset(CoopMirrorTags.NPC_MIRROR_TAG);
            world.stationMode = false;
            assertFalse(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
            world.stationMode = true;
            world.targetId = "";
            assertFalse(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
            world.targetId = "real-mod-station";
            world.memory.set(CONFIG, new RemnantStationInteractionConfigGen() { });
            assertFalse(CoopSharedRewardService.isStockRemnantSalvageTarget(world.remnant));
        }
    }

    @Test void actualBlackSiteConfigurationDoesNotGenerateCargoAndIsNeverDecorated() {
        try (var world = new World()) {
            var stockBlackSite = new TTBlackSite.ZigFIDConfig();
            assertFalse(stockBlackSite.createConfig().withSalvage);
            world.memory.set(CONFIG, stockBlackSite);
            CoopNativeRemnantSalvage.initialize(world.dialog, () -> assertSame(stockBlackSite, world.memory.get(CONFIG)));
            assertSame(stockBlackSite, world.memory.get(CONFIG));
            assertFalse(world.save.containsKey("coop.sharedRewardPools.v1"));
        }
    }

    private static CargoStackAPI stack(String id, float quantity) {
        return api(CargoStackAPI.class, (method, args) -> switch (method) {
            case "getSize" -> quantity;
            case "getType" -> CargoAPI.CargoItemType.RESOURCES;
            case "getData", "getDisplayName" -> id;
            default -> null;
        });
    }

    private static final class World implements AutoCloseable {
        final SectorAPI prior = Global.getSector();
        final FactoryAPI priorFactory = Global.getFactory();
        final SettingsAPI priorSettings = Global.getSettings();
        final Map<String, Object> save = new HashMap<>();
        final RemnantFleetInteractionConfigGen stock = new RemnantFleetInteractionConfigGen();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>(Map.of(CONFIG, stock)));
        final List<CargoStackAPI> stacks = new ArrayList<>();
        final MutableValue credits = new MutableValue(0);
        final List<String> sentTo = new ArrayList<>();
        int nativeReports;
        boolean stationMode;
        boolean registered = true;
        String targetId = "native-remnant";
        MarketAPI market;
        final CargoAPI loot = api(CargoAPI.class, (method, args) -> switch (method) {
            case "getStacksCopy" -> new ArrayList<>(stacks);
            case "getCredits" -> credits;
            case "clear" -> { stacks.clear(); yield null; }
            default -> null;
        });
        final CampaignFleetAPI player = api(CampaignFleetAPI.class, (method, args) -> null);
        final FactionAPI faction = api(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.REMNANTS : null);
        final CampaignFleetAPI remnant = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getFaction" -> faction;
            case "getMemoryWithoutUpdate" -> memory;
            case "getId" -> targetId;
            case "isStationMode" -> stationMode;
            case "getMarket" -> market;
            default -> null;
        });
        final InteractionDialogAPI dialog = api(InteractionDialogAPI.class, (method, args) -> method.equals("getInteractionTarget") ? remnant : null);
        List<CampaignFleetAPI> enemies;
        CampaignFleetAPI combined;
        final BattleAPI battle = api(BattleAPI.class, (method, args) -> switch (method) {
            case "getNonPlayerSideSnapshot" -> enemies;
            case "getNonPlayerCombined" -> combined;
            default -> null;
        });
        final CoopSessionState session = new CoopSessionState();
        final CoopNetService net = new CoopNetService() {
            @Override public CoopConnectionRole role() { return CoopConnectionRole.HOST; }
            @Override public boolean isConnected() { return true; }
            @Override public boolean sendToPeerIfConnected(String peer, CoopMessages.Message message) { sentTo.add(peer); return true; }
        };
        final FleetEncounterContext context;
        final CoopSharedRewardService rewards;

        World() {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(api(FactoryAPI.class, (method, args) -> method.equals("createCargo") ? loot : null));
            Global.setSector(api(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> player;
                case "getEntityById" -> registered && targetId.equals(args[0]) ? remnant : null;
                case "reportEncounterLootGenerated" -> {
                    assertSame(loot, args[1]);nativeReports++;stacks.add(stack("beta_core", 2));yield null;
                }
                default -> null;
            }));
            context = new FleetEncounterContext() {
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.BATTLE_PLAYER_WIN; }
                @Override public boolean didPlayerWinLastEngagement() { return true; }
                @Override public CargoAPI getLoot() { return loot; }
            };
            context.setBattle(battle);
            session.startHost("Host");
            session.hostAcceptGuest(new CoopPlayerInfo("A", "A"), 2);
            session.hostAcceptGuest(new CoopPlayerInfo("B", "B"), 2);
            session.hostAcceptHandshake();
            session.hostAcceptHandshakeForPeer("B");
            rewards = new CoopSharedRewardService(net, session);
        }

        RemnantStationInteractionConfigGen standaloneStation() {
            stationMode = true;
            targetId = "native-standalone-station";
            var config = new RemnantStationInteractionConfigGen();
            memory.set(CONFIG, config);
            return config;
        }

        JSONObject savedPool() throws JSONException {
            var pools = (Map<?, ?>) save.get("coop.sharedRewardPools.v1");
            assertNotNull(pools);
            assertEquals(1, pools.size());
            return new JSONObject((String) pools.values().iterator().next());
        }

        @Override public void close() { Global.setSector(prior); Global.setFactory(priorFactory); Global.setSettings(priorSettings); }
    }
}

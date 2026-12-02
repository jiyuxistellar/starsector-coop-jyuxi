package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin.DerelictShipData;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.PerShipData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipCondition;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipRecoverySpecialData;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.net.CoopJson;
import coop.combat.CoopBattleResult;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import java.util.List;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import com.fs.starfarer.api.util.Misc;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiFunction;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopZigguratNativeHostVictoryTest {
    private SettingsAPI savedSettings;
    private SectorAPI savedSector;
    private Random savedRandom;

    @BeforeEach
    void loadNativeUtilitySettings() {
        savedSettings = Global.getSettings();
        savedSector = Global.getSector();
        Global.setSettings(proxy(SettingsAPI.class, Map.of("getColor", Color.WHITE)));
        savedRandom = StarSystemGenerator.random;
    }

    @AfterEach
    void restoreSettings() {
        Global.setSettings(savedSettings);
        Global.setSector(savedSector);
        StarSystemGenerator.random = savedRandom;
    }

    @Test
    void hostCountsTheActualCommittedGuestAndTheExactStockCallbackWreck() {
        Map<String, Object> save = new HashMap<>();
        var global = ApiProxies.memory(new HashMap<>());
        var sector = proxy(SectorAPI.class, Map.of("getPersistentData", save, "getMemoryWithoutUpdate", global));
        var alpha = proxy(LocationAPI.class, Map.of());
        var enemyMemory = ApiProxies.memory(new HashMap<>(Map.of("$ziggurat", true,
                MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new TTBlackSite.ZigFIDConfig())));
        var target = proxy(CampaignFleetAPI.class, Map.of("getId", "boss", "getContainingLocation", alpha,
                "getMemoryWithoutUpdate", enemyMemory));
        var hull = proxy(ShipHullSpecAPI.class, Map.of("getBaseHullId", "ziggurat"));
        var flagship = proxy(FleetMemberAPI.class, Map.of("getId", "flagship", "getHullSpec", hull,
                "getShipName", "TTS Xenorphica"));

        CoopEncounterRounds.seal(save, "round", "", "A", "H", Set.of("H", "A"), Set.of("boss"));
        CoopEncounterRounds.confirmDefeat(save, "round", "H", "boss", 42);
        CoopEncounterRounds.confirmCasualties(save, "round", "H", "boss", 42, Set.of("flagship"));
        assertNull(CoopZigguratVictory.bracketNativeCallback(sector, "round", target, "A"));
        CoopZigguratVictory.recordNativeHostDefeat(sector, "round", target, flagship, "H");
        assertNull(CoopZigguratVictory.bracketNativeCallback(sector, "round", target, "H"));
        assertNull(CoopZigguratVictory.bracketNativeCallback(sector, "round", target, "B"));
        var proof = CoopZigguratVictory.bracketNativeCallback(sector, "round", target, "A");
        assertNotNull(proof);

        var shipVariant = proxy(ShipVariantAPI.class, Map.of("getHullSpec", hull, "hasTag", true));
        var body = new PerShipData(shipVariant, ShipCondition.WRECKED, "TTS Xenorphica", null, 0);
        body.variantId = "ziggurat_Hull";
        var plugin = new DerelictShipEntityPlugin() {
            @Override public DerelictShipData getData() { return new DerelictShipData(body, false); }
        };
        var special = new ShipRecoverySpecialData(null);
        special.addShip(new PerShipData(shipVariant, ShipCondition.WRECKED, "TTS Xenorphica", null, 0));
        var wreckMemory = ApiProxies.memory(new HashMap<>(Map.of("$ziggurat", true,
                MemFlags.SALVAGE_SPECIAL_DATA, special)));
        var wreck = proxy(CustomCampaignEntityAPI.class, Map.of("getId", "native-wreck", "getContainingLocation", alpha,
                "getMemoryWithoutUpdate", wreckMemory, "getCustomEntityType", Entities.WRECK, "getCustomPlugin", plugin));
        CoopZigguratVictory.confirmNativeCallback(sector, proof, wreck);
        assertFalse(wreckMemory.contains(CoopZigguratVictory.REMOTE_OWNER));
        global.set(TTBlackSite.DEFEATED_ZIGGURAT_KEY, true);
        CoopZigguratVictory.confirmNativeCallback(sector, proof, wreck);
        CoopZigguratVictory.confirmNativeCallback(sector, proof, wreck);
        assertEquals("A", wreckMemory.get(CoopZigguratVictory.REMOTE_OWNER));
        assertEquals(CoopZigguratRecovery.memberId("boss"), special.ships.get(0).fleetMemberId);
        var records = CareerBoard.table(save, "zigguratVictories");
        assertEquals(1, records.size());
        assertEquals("native-wreck", CoopJson.parseObject(records.get("boss")).get("wreck"));
    }

    @Test
    void remoteWinUsesStockWreckCreationOnceAndOnlyWithExactCommittedCasualties() throws Exception {
        var f = new RemoteCampaign();
        f.defeat();
        f.victory();
        assertTrue(f.entities.isEmpty());
        CoopEncounterRounds.confirmCasualties(f.save, "remote", "A", "boss", 42, Set.of("flagship"));
        f.victory();
        f.victory();
        assertEquals(1, f.spawnCalls);
        var wreck = f.entities.get(0);
        assertTrue(CoopZigguratVictory.isExactNativeWreck(wreck));
        assertTrue(f.global.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY));
        assertTrue(Misc.isImportantForReason(wreck.getMemoryWithoutUpdate(), "ziggurat"));
        assertEquals("A", wreck.getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
        assertEquals(Set.of(Tags.SHIP_CAN_NOT_SCUTTLE, Tags.SHIP_UNIQUE_SIGNATURE), f.salvageTags);
        var salvage = assertInstanceOf(ShipRecoverySpecialData.class, Misc.getSalvageSpecial(wreck));
        assertTrue(salvage.notNowOptionExits);
        assertTrue(salvage.noDescriptionText);
        assertEquals(ShipCondition.WRECKED, salvage.ships.get(0).condition);
        assertEquals(CoopZigguratRecovery.memberId("boss"), salvage.ships.get(0).fleetMemberId);
        assertTrue(Math.abs(wreck.getLocation().x - f.flagshipPosition.x) <= 50f);
        assertTrue(Math.abs(wreck.getLocation().y - f.flagshipPosition.y) <= 50f);
    }

    @Test
    void permittedSoloGuestNeedsOneOriginalFlagshipAndAnExactFinalDestruction() throws Exception {
        var f = new RemoteCampaign();
        var live = f.reloadedSector(f.target);
        var won = new CoopBattleResult("solo", "C", "WIN", 5, List.of("boss"), List.of());
        CoopZigguratVictory.applyGuestSoloReturn(live, won);
        assertEquals(0, f.spawnCalls);
        CoopZigguratVictory.beginGuestSolo(live, "permit", "solo", "C", "boss");
        CoopZigguratVictory.beginGuestSolo(live, "permit", "replacement", "B", "boss");
        for (var invalid : List.of(
                new CoopBattleResult("solo", "B", "WIN", 5, List.of("boss"), List.of()),
                new CoopBattleResult("replacement", "B", "WIN", 5, List.of("boss"), List.of()),
                new CoopBattleResult("solo", "C", "LOSS", 5, List.of("boss"), List.of()),
                new CoopBattleResult("solo", "C", "WIN", 5, List.of("boss", "escort"), List.of()),
                new CoopBattleResult("solo", "C", "WIN", 5, List.of(), List.of(new CoopBattleResult.SurvivingFleet("boss", List.of()))))) {
            CoopZigguratVictory.applyGuestSoloReturn(live, invalid);
            assertNull(CoopEncounterRounds.defeat(f.save, "solo", "boss"));
        }
        CoopZigguratVictory.applyGuestSoloReturn(live, won);
        CoopZigguratVictory.applyGuestSoloReturn(live, won);
        assertEquals(1, f.spawnCalls);
        assertEquals("C", CoopZigguratVictory.provenOwner(f.save, "solo", "boss", "flagship"));
        assertTrue(CoopEncounterRounds.defeat(f.save, "solo", "boss").returnSettled());
        assertTrue(CoopEncounterRounds.casualties(f.save, "solo", "boss").returnSettled());
        assertEquals("C", f.entities.get(0).getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
    }

    @Test
    void laterReadbackCompletesTheSameNativeShellInsteadOfSpawningAgain() throws Exception {
        var f = new RemoteCampaign();
        f.defeat();
        CoopEncounterRounds.confirmCasualties(f.save, "remote", "A", "boss", 42, Set.of("flagship"));
        f.interruptRecovery = true;
        assertThrows(IllegalStateException.class, f::victory);
        var shell = f.entities.get(0);
        assertFalse(CoopZigguratVictory.isExactNativeWreck(shell));
        assertFalse(f.global.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY));
        var pending = CoopJson.parseObject(CareerBoard.table(f.save, "zigguratVictories").get("boss"));
        assertEquals(1L, pending.get("spawnStarted"));
        assertEquals("", pending.get("wreck"));
        f.interruptRecovery = false;
        shell.getMemoryWithoutUpdate().set(CoopZigguratVictory.REMOTE_OWNER, "B");
        f.victory();
        assertFalse(CoopZigguratVictory.isExactNativeWreck(shell));
        assertEquals("B", shell.getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
        shell.getMemoryWithoutUpdate().unset(CoopZigguratVictory.REMOTE_OWNER);
        f.victory();
        assertEquals(1, f.spawnCalls);
        assertSame(shell, f.entities.get(0));
        assertTrue(CoopZigguratVictory.isExactNativeWreck(shell));
        assertEquals("A", shell.getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
    }

    @Test
    void settledHostBlackSiteFinaleRestoresTheOriginalWreckAfterLosingTheNativeDialogAndTarget() throws Exception {
        var f = new RemoteCampaign();
        f.hostDefeat();
        var transfers = new CareerTransfers(f.save, "save");
        var assets = new CareerEntitlements(f.save, transfers, null);
        var reload = f.reloadedSector(null);
        CoopZigguratRecovery.offer(reload, assets, (owner, member) -> false, target -> false);
        assertTrue(f.entities.isEmpty(), "combat proofs alone cannot skip the authentic return barrier");
        CoopEncounterRounds.settleCasualtyReturn(f.save, "host-round", "H", "boss");
        CoopZigguratRecovery.offer(reload, assets, (owner, member) -> false, target -> false);
        assertTrue(f.entities.isEmpty(), "native casualty and defeat returns are separately required");
        CoopEncounterRounds.settleDefeatReturn(f.save, "host-round", "H", "boss");
        CoopZigguratRecovery.offer(reload, assets, (owner, member) -> false, target -> true);
        assertTrue(f.entities.isEmpty(), "the retained original encounter still owns its native menu");

        var replaced = f.reloadedSector(proxy(CampaignFleetAPI.class, Map.of("getId", "boss", "isAlive", true,
                "getContainingLocation", f.alpha, "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>()))));
        CoopZigguratRecovery.offer(replaced, assets, (owner, member) -> false, target -> false);
        assertTrue(f.entities.isEmpty(), "a replacement fleet cannot inherit the original scripted victory");
        Global.setSector(reload);
        CoopZigguratRecovery.offer(reload, assets, (owner, member) -> false, target -> false);
        CoopZigguratRecovery.offer(reload, assets, (owner, member) -> false, target -> false);
        assertEquals(1, f.spawnCalls);
        var wreck = f.entities.get(0);
        assertTrue(CoopZigguratVictory.isExactNativeWreck(wreck));
        assertTrue(f.global.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY));
        assertEquals("A", wreck.getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
        assertEquals(1, assets.cards("A").size());
        assertTrue(assets.cards("H").isEmpty());
        assertTrue(assets.cards("B").isEmpty());
        assertTrue(Math.abs(wreck.getLocation().x - f.flagshipPosition.x) <= 50f);
        assertTrue(Math.abs(wreck.getLocation().y - f.flagshipPosition.y) <= 50f);
    }

    @Test
    void aPartialDelegatedNativeWreckCanBeFinishedAfterTheOriginalBindingAndFleetAreGone() throws Exception {
        var f = new RemoteCampaign();
        f.defeat();
        CoopEncounterRounds.confirmCasualties(f.save, "remote", "A", "boss", 42, Set.of("flagship"));
        f.interruptRecovery = true;
        assertThrows(IllegalStateException.class, f::victory);
        var wreck = f.entities.get(0);
        assertFalse(CoopZigguratVictory.isExactNativeWreck(wreck));
        f.interruptRecovery = false;
        var reload = f.reloadedSector(null);
        CoopEncounterRounds.settleCasualtyReturn(f.save, "remote", "A", "boss");
        CoopEncounterRounds.settleDefeatReturn(f.save, "remote", "A", "boss");
        CoopZigguratVictory.resumeFinales(reload, target -> false);
        CoopZigguratVictory.resumeFinales(reload, target -> false);
        assertEquals(1, f.spawnCalls);
        assertSame(wreck, f.entities.get(0));
        assertTrue(CoopZigguratVictory.isExactNativeWreck(wreck));
        assertEquals("A", wreck.getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
        var salvage = assertInstanceOf(ShipRecoverySpecialData.class, Misc.getSalvageSpecial(wreck));
        assertEquals(CoopZigguratRecovery.memberId("boss"), salvage.ships.get(0).fleetMemberId);
    }

    @Test
    void resumedReadbackAdoptsTheWreckCreatedByTheActualStockLeaveDelegate() throws Exception {
        var f = new RemoteCampaign();
        f.hostDefeat();
        var loser = proxy(CampaignFleetAPI.class, Map.of("getId", "boss", "isEmpty", true,
                "getContainingLocation", f.alpha, "getMemoryWithoutUpdate", f.target.getMemoryWithoutUpdate(),
                "getLocation", f.flagshipPosition));
        var dialogTarget = new java.util.concurrent.atomic.AtomicReference<SectorEntityToken>(loser);
        var dialog = controlled(InteractionDialogAPI.class, (name, args) -> switch (name) {
            case "getInteractionTarget" -> dialogTarget.get();
            case "setInteractionTarget" -> {dialogTarget.set((SectorEntityToken) args[0]); yield null;}
            case "setPlugin" -> throw new IllegalStateException("interrupted after the stock wreck callback");
            default -> null;
        });
        var stock = new TTBlackSite.ZigFIDConfig().createConfig().delegate;
        assertThrows(IllegalStateException.class, () -> stock.notifyLeave(dialog));
        var nativeWreck = dialogTarget.get();
        assertEquals(1, f.spawnCalls);
        assertTrue(CoopZigguratVictory.isExactNativeWreck(nativeWreck));
        assertFalse(nativeWreck.getMemoryWithoutUpdate().contains(CoopZigguratVictory.REMOTE_OWNER));
        CoopEncounterRounds.settleCasualtyReturn(f.save, "host-round", "H", "boss");
        CoopEncounterRounds.settleDefeatReturn(f.save, "host-round", "H", "boss");
        CoopZigguratVictory.resumeFinales(f.reloadedSector(null), id -> false);
        assertEquals(1, f.spawnCalls);
        assertSame(nativeWreck, f.entities.get(0));
        assertEquals("A", nativeWreck.getMemoryWithoutUpdate().get(CoopZigguratVictory.REMOTE_OWNER));
        assertEquals("native-1", CoopJson.parseObject(CareerBoard.table(f.save, "zigguratVictories").get("boss")).get("wreck"));
    }

    private static final class RemoteCampaign {
        final Map<String, Object> save = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final ArrayList<CustomCampaignEntityAPI> entities = new ArrayList<>();
        final Set<Object> salvageTags = new HashSet<>();
        final Vector2f flagshipPosition = new Vector2f(1000f, -23f);
        final LocationAPI alpha;
        final CampaignFleetAPI target;
        final SectorAPI sector;
        int spawnCalls;
        boolean interruptRecovery;

        RemoteCampaign() throws Exception {
            var hull = proxy(ShipHullSpecAPI.class, Map.of("getBaseHullId", "ziggurat"));
            var salvageVariant = controlled(ShipVariantAPI.class, (name, args) -> switch (name) {
                case "getHullSpec" -> hull;
                case "addTag" -> { salvageTags.add(args[0]); yield null; }
                case "hasTag" -> salvageTags.contains(args[0]);
                default -> null;
            });
            var sourceVariant = controlled(ShipVariantAPI.class, (name, args) -> switch (name) {
                case "getHullSpec" -> hull;
                case "clone" -> {
                    if (interruptRecovery) throw new IllegalStateException("interrupted stock recovery preparation");
                    yield salvageVariant;
                }
                default -> null;
            });
            var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id", Entities.WRECK).put("stationRole", ""));
            Global.setSettings(proxy(SettingsAPI.class, Map.of("getColor", Color.WHITE, "getSpec", spec,
                    "getVariant", sourceVariant)));
            StarSystemGenerator.random = new Random(24L);
            alpha = controlled(LocationAPI.class, (name, args) -> switch (name) {
                case "getId" -> "real-alpha-site";
                case "getFleets" -> java.util.List.of();
                case "getCustomEntities" -> entities;
                case "addCustomEntity" -> stockShell(args);
                default -> null;
            });
            var flagship = proxy(FleetMemberAPI.class, Map.of("getId", "flagship", "getHullSpec", hull,
                    "getShipName", "TTS Xenorphica"));
            var enemyMemory = ApiProxies.memory(new HashMap<>(Map.of("$ziggurat", true,
                    MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN, new TTBlackSite.ZigFIDConfig())));
            var originalRoster = proxy(FleetDataAPI.class, Map.of("getMembersListCopy", List.of(flagship)));
            target = proxy(CampaignFleetAPI.class, Map.of("getId", "boss", "getFlagship", flagship, "getContainingLocation", alpha,
                    "getFleetData", originalRoster, "getMemoryWithoutUpdate", enemyMemory, "getLocation", flagshipPosition));
            var faction = proxy(FactionAPI.class, Map.of("pickRandomShipName", "initial stock generation"));
            sector = proxy(SectorAPI.class, Map.of("getPersistentData", save, "getMemoryWithoutUpdate", global,
                    "getFaction", faction));
            Global.setSector(sector);
        }

        CustomCampaignEntityAPI stockShell(Object[] args) {
            assertEquals(Entities.WRECK, args[2]);
            assertEquals(Factions.NEUTRAL, args[3]);
            var body = assertInstanceOf(DerelictShipData.class, args[4]);
            var plugin = new DerelictShipEntityPlugin() {
                @Override public DerelictShipData getData() { return body; }
            };
            var wreck = proxy(CustomCampaignEntityAPI.class, Map.of("getId", "native-" + ++spawnCalls,
                    "getCustomEntityType", Entities.WRECK, "getCustomPlugin", plugin, "getContainingLocation", alpha,
                    "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>()), "getLocation", new Vector2f(),
                    "getDetectedRangeMod", new StatBonus()));
            entities.add(wreck);
            return wreck;
        }

        void defeat() {
            CoopEncounterRounds.seal(save, "remote", "", "A", "A", Set.of("A", "B"), Set.of("boss"));
            CoopEncounterRounds.confirmDefeat(save, "remote", "A", "boss", 42);
        }

        void hostDefeat() {
            CoopEncounterRounds.seal(save, "host-round", "", "A", "H", Set.of("A", "H"), Set.of("boss"));
            CoopEncounterRounds.confirmCasualties(save, "host-round", "H", "boss", 42, Set.of("flagship"));
            CoopEncounterRounds.confirmDefeat(save, "host-round", "H", "boss", 42);
            CoopZigguratVictory.recordNativeHostDefeat(sector, "host-round", target, target.getFlagship(), "H");
        }

        SectorAPI reloadedSector(CampaignFleetAPI current) {
            var faction = proxy(FactionAPI.class, Map.of("pickRandomShipName", "initial stock generation"));
            var resumed = controlled(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getAllLocations" -> java.util.List.of(alpha);
                case "getClock" -> proxy(CampaignClockAPI.class, Map.of("getTimestamp", 77L));
                case "getEntityById" -> "boss".equals(args[0]) ? current
                        : entities.stream().filter(wreck -> args[0].equals(wreck.getId())).findFirst().orElse(null);
                case "getFaction" -> faction;
                default -> null;
            });
            Global.setSector(resumed);
            return resumed;
        }

        void victory() {
            CoopZigguratVictory.applyRemote(sector, "remote", "boss", target);
        }
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return controlled(type, (name, args) -> values.get(name));
    }

    private static <T> T controlled(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> {
                    var value = values.apply(method.getName(), args);
                    return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
                }));
    }
}

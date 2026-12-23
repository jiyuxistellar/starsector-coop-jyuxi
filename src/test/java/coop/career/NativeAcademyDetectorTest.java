package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Skills;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeAcademyDetectorTest {
    @Test
    void onlyExactNativeAcceptedCommissionReservesAndOnlyRecipientUsesStockAbilityGrant() throws ReflectiveOperationException {
        var previousFactory = Global.getFactory();
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            var room = new Room();
            var mission = new GADerelictArtifact();
            mission.setMissionId("gaDA");
            GADerelictArtifact.Stage stage = GADerelictArtifact.Stage.GO_TO_DERELCIT;
            var currentStage = BaseHubMission.class.getDeclaredField("currentStage");
            currentStage.setAccessible(true);
            Global.setSector(room.sector);

            room.global.set("$gaDA_ref", mission);
            NativeAcademyDetector.reserve(room.sector, room.entitlements, mission, "one", "guest", room.fleet);
            assertTrue(room.entitlements.cards("guest").isEmpty(), "A briefing offer is insufficient");
            currentStage.set(mission, stage);
            room.global.unset("$gaDA_ref");
            NativeAcademyDetector.reserve(room.sector, room.entitlements, mission, "one", "guest", room.fleet);
            assertTrue(room.entitlements.cards("guest").isEmpty(), "Another native mission instance is ineligible");

            room.global.set("$gaDA_ref", mission);
            room.sensors = true;
            NativeAcademyDetector.reserve(room.sector, room.entitlements, mission, "one", "guest", room.fleet);
            assertTrue(room.entitlements.cards("guest").isEmpty(), "The Sensors skill already provides this ability");

            room.sensors = false;
            NativeAcademyDetector.reserve(room.sector, room.entitlements, mission, "one", "guest", room.fleet);
            NativeAcademyDetector.reserve(room.sector, room.entitlements, mission, "one", "guest", room.fleet);
            assertTrue(room.entitlements.cards("host").isEmpty());
            var card = room.entitlements.cards("guest").get(0);
            assertEquals(1, room.entitlements.cards("guest").size());
            assertEquals("中微子探测器", card.title());
            room.entitlements.execute("guest", card, "CLAIM");

            var effect = room.transfers.pending("guest").get(0);
            assertEquals("REFUSED", room.transfers.apply("host", effect, room.fleet));
            assertEquals("WAIT", room.transfers.apply("guest", effect, proxy(CampaignFleetAPI.class, (m, a) -> null)));
            assertEquals("APPLIED", room.transfers.apply("guest", effect, room.fleet));
            assertEquals("APPLIED", new CareerTransfers(room.saved, "scope").apply("guest", effect, room.fleet));
            assertEquals(1, room.grants);
            assertEquals(Abilities.GRAVITIC_SCAN, room.bars.get(0).get(0).getAbilityId());
            assertTrue(room.player.getBoolean("$ability:" + Abilities.GRAVITIC_SCAN));
            room.transfers.acknowledge("guest", effect.id(), "APPLIED");
            room.entitlements.advance();
            assertTrue(room.entitlements.cards("guest").get(0).choices().isEmpty());

            assertThrows(IllegalArgumentException.class, () -> new CareerTransfers.Effect(
                    "other", "guest", NativeAcademyDetector.KIND, Abilities.TRANSVERSE_JUMP, "", 1));
        } finally {
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void anAbilityGainedFromTheSensorsSkillBeforeClaimDoesNotBecomePermanent() {
        var previousSector = Global.getSector();
        try {
            var room = new Room();
            room.sensors = true;
            Global.setSector(room.sector);
            var effect = new CareerTransfers.Effect("one", "guest", NativeAcademyDetector.KIND, Abilities.GRAVITIC_SCAN, "", 1);
            assertEquals("APPLIED", room.transfers.apply("guest", effect, room.fleet));
            assertTrue(room.abilities.isEmpty());
            assertEquals(0, room.grants);
        } finally {
            Global.setSector(previousSector);
        }
    }

    static final class Room {
        final Map<String, Object> saved = new HashMap<>();
        final HashSet<String> abilities = new HashSet<>();
        final HashSet<String> hullmods = new HashSet<>();
        final List<List<AbilitySlotAPI>> bars = new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI player = ApiProxies.memory(new HashMap<>());
        com.fs.starfarer.api.campaign.rules.RulesAPI rules;
        boolean sensors;
        boolean uiReady = true;
        int grants;
        int bar;
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (method, args) ->
                method.equals("getSkillLevel") && Skills.SENSORS.equals(args[0]) ? (sensors ? 1f : 0f) : null);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getCommanderStats" -> stats;
            case "hasAbility" -> Abilities.GRAVITIC_SCAN.equals(args[0])
                    && (sensors || abilities.contains(Abilities.GRAVITIC_SCAN));
            default -> null;
        });
        final CharacterDataAPI character = proxy(CharacterDataAPI.class, (method, args) -> switch (method) {
            case "getAbilities" -> abilities;
            case "getMemoryWithoutUpdate" -> player;
            case "addAbility" -> {
                grants++;
                abilities.add((String) args[0]);
                yield null;
            }
            default -> null;
        });
        final AbilitySlotsAPI slots = proxy(AbilitySlotsAPI.class, (method, args) -> switch (method) {
            case "getCurrBarIndex" -> bar;
            case "getCurrSlotsCopy" -> bars.get(bar);
            case "setCurrBarIndex" -> { bar = (int) args[0]; yield null; }
            default -> null;
        });
        final PersistentUIDataAPI ui = proxy(PersistentUIDataAPI.class, (method, args) ->
                method.equals("getAbilitySlotsAPI") ? slots : null);
        final com.fs.starfarer.api.campaign.FactionAPI faction = proxy(com.fs.starfarer.api.campaign.FactionAPI.class,
                (method, args) -> switch (method) {
                    case "knowsHullMod" -> hullmods.contains(args[0]);
                    case "addKnownHullMod" -> { hullmods.add((String) args[0]); yield null; }
                    default -> null;
                });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> saved;
            case "getRules" -> rules;
            case "getMemoryWithoutUpdate" -> global;
            case "getCharacterData" -> character;
            case "getPlayerFleet" -> fleet;
            case "getUIData" -> uiReady ? ui : null;
            case "getPlayerFaction" -> faction;
            default -> null;
        });
        final CareerTransfers transfers = new CareerTransfers(saved, "scope");
        final CareerEntitlements entitlements = new CareerEntitlements(saved, transfers, new NativeJanusConclusion(sector));

        Room() {
            for (int barIndex = 0; barIndex < 5; barIndex++) {
                var row = new ArrayList<AbilitySlotAPI>();
                for (int slotIndex = 0; slotIndex < 10; slotIndex++) {
                    String[] ability = {null, null};
                    row.add(proxy(AbilitySlotAPI.class, (method, args) -> switch (method) {
                        case "getAbilityId" -> ability[0];
                        case "getInHyperAbilityId" -> ability[1];
                        case "setInHyperAbilityId" -> { ability[1] = (String) args[0]; yield null; }
                        case "setAbilityId" -> { ability[0] = (String) args[0]; yield null; }
                        default -> null;
                    }));
                }
                bars.add(row);
            }
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}

package coop.fleet;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.fleets.AutoDespawnScript;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.util.Misc;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.CoopModPlugin;
import coop.campaign.CoopWorldWire299;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class CoopNativeFleetLootTest {
    private static final String CONFIG = MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN;
    private static final String SEED = MemFlags.SALVAGE_SEED;
    private static final String RECOVERED = "$aiCoreIdForRecovery";
    private static final String POSSIBLE = "$aiCoreIdForPossibleRecovery";
    private static final String ATTESTATION = "$coopNpcNativeLoot";

    @Test
    void ghostUsesExactNativeConfigPhaseSeedAndCaptainInputsBeforeTheNativeDialog() {
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(api(FactoryAPI.class, (name, args) -> name.equals("createPerson") ? new Captain().api : null));
            var host = new Fleet("original");
            host.memory.set(CONFIG, new RemnantFleetInteractionConfigGen());
            host.memory.set(SEED, Long.MIN_VALUE);
            var originalCaptain = new Captain();
            originalCaptain.api.setAICoreId("beta_core");
            originalCaptain.memory.set(RECOVERED, "alpha_core");
            originalCaptain.memory.set(POSSIBLE, "gamma_core");
            Misc.setUnremovable(originalCaptain.api, true);
            host.member.setCaptain(originalCaptain.api);
            host.variant.addTag("no_ai_core_drop");
            assertNull(CoopNativeFleetLoot.capture(host.api, "remnant", members("original")));
            host.memory.set("$fromGhost", true);
            host.scripts = List.of(new AutoDespawnScript(host.api));
            var descriptor = CoopNativeFleetLoot.capture(host.api, "remnant", members("original"));
            assertNotNull(descriptor);
            assertEquals(CoopNativeFleetLoot.Kind.REMNANT_GHOST, descriptor.kind());
            assertEquals(new CoopNativeFleetLoot.Officer("beta_core", "alpha_core", "gamma_core", true, true),
                    descriptor.officers().get("original"));
            var snapshot = snapshot("ghost", "remnant", "original", descriptor);
            var aliases = new CoopWorldWire299.Ids(UnaryOperator.identity(), UnaryOperator.identity(), id -> "remapped");
            var transported = CoopNpcFleetSnapshot.decode(CoopWorldWire299.npc(snapshot, aliases).encode());

            var mirror = new Fleet("clone");
            mirror.memory.set(CoopMirrorTags.NPC_MIRROR_TAG, "ghost");
            new CoopSeededMobileRemnant().apply(mirror.memory, transported.remnantSalvageSeed());
            CoopNativeFleetLoot.apply(mirror.api, transported, Map.of("clone", "original"));
            assertInstanceOf(RemnantFleetInteractionConfigGen.class, mirror.memory.get(CONFIG));
            assertEquals(Long.MIN_VALUE, mirror.memory.get(SEED));
            assertEquals("beta_core", mirror.member.getCaptain().getAICoreId());
            assertEquals("alpha_core", mirror.member.getCaptain().getMemoryWithoutUpdate().get(RECOVERED));
            assertEquals("gamma_core", mirror.member.getCaptain().getMemoryWithoutUpdate().get(POSSIBLE));
            assertTrue(Misc.isUnremovable(mirror.member.getCaptain()));
            assertTrue(mirror.variant.hasTag("no_ai_core_drop"));
            assertTrue(CoopNativeFleetLoot.exactOpponentInputs(battle(List.of(mirror.api), mirror.api), mirror.api));

            host.drops = List.of("native custom drop");
            assertNull(CoopNativeFleetLoot.capture(host.api, "remnant", members("original")));
            assertTrue(host.member.getCaptain().getMemoryWithoutUpdate().contains(RECOVERED));
        } finally {
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test
    void mixedNativeGroupUsesOnlyProvenOriginalFleetsAndTheActualSelectedCombinedSeed() {
        var first = new Fleet("remnant-mirror");
        var other = new Fleet("stock-mirror");
        var unrelated = new Fleet("unproved-mirror");
        first.memory.set(CoopMirrorTags.NPC_MIRROR_TAG, "first");
        other.memory.set(CoopMirrorTags.NPC_MIRROR_TAG, "other");
        first.memory.set(SEED, 37L);
        var firstInput = new CoopNativeFleetLoot(CoopNativeFleetLoot.Kind.SEEDED_REMNANT, 37L, Map.of());
        var otherInput = new CoopNativeFleetLoot(CoopNativeFleetLoot.Kind.STOCK, -2L, Map.of());
        var firstSnapshot = snapshot("first", "remnant", "first-ship", firstInput);
        var otherSnapshot = snapshot("other", "pirates", "other-ship", otherInput);
        CoopNativeFleetLoot.apply(first.api, firstSnapshot, Map.of("remnant-mirror", "first-ship"));
        CoopNativeFleetLoot.apply(other.api, otherSnapshot, Map.of("stock-mirror", "other-ship"));
        assertTrue(CoopNativeFleetLoot.exactOpponentInputs(battle(List.of(first.api, other.api), other.api), first.api));
        assertEquals(-2L, other.memory.get(SEED));
        assertFalse(CoopNativeFleetLoot.exactOpponentInputs(battle(List.of(first.api, other.api, unrelated.api), other.api), first.api));
        assertFalse(CoopNativeFleetLoot.exactOpponentInputs(battle(List.of(first.api, first.api), first.api), first.api));
        assertFalse(CoopNativeFleetLoot.exactOpponentInputs(battle(List.of(first.api, other.api), unrelated.api), first.api));
        CoopNativeFleetLoot.apply(other.api, otherSnapshot, Map.of("stock-mirror", "different-original"));
        assertFalse(CoopNativeFleetLoot.exactOpponentInputs(battle(List.of(first.api, other.api), other.api), first.api));
    }

    @Test
    void nativeXStreamLoadsTheOldRecordGraphAndTheNextSaveUsesStrings() {
        var xstream = new XStream(new DomDriver());
        xstream.setMode(XStream.ID_REFERENCES);
        xstream.aliasSystemAttribute("z", "id");
        xstream.aliasSystemAttribute("cl", "class");
        xstream.alias("ip", int.class);
        new CoopModPlugin().configureXStream(xstream);
        // This is the previous production JAR's XML, including Java 17's immutable-map encoding.
        var saved = xstream.fromXML("""
                <coop.fleet.CoopNativeFleetLoot_-Installed z="1">
                  <id>remnant-original</id>
                  <inputs z="2">
                    <kind>SEEDED_REMNANT</kind>
                    <seed>-19</seed>
                    <officers cl="java.util.ImmutableCollections$Map1" z="3" resolves-to="java.util.CollSer" serialization="custom">
                      <java.util.CollSer>
                        <default><tag>3</tag></default>
                        <ip>2</ip>
                        <string>remnant-ship</string>
                        <coop.fleet.CoopNativeFleetLoot_-Officer z="4">
                          <core>beta_core</core>
                          <recovery>alpha_core</recovery>
                          <possible>gamma_core</possible>
                          <unremovable>true</unremovable>
                          <noCore>true</noCore>
                        </coop.fleet.CoopNativeFleetLoot_-Officer>
                      </java.util.CollSer>
                    </officers>
                  </inputs>
                </coop.fleet.CoopNativeFleetLoot_-Installed>
                """);
        var mirror = new Fleet("mirror-ship");
        mirror.memory.set(CoopMirrorTags.NPC_MIRROR_TAG, "remnant-original");
        mirror.memory.set(SEED, -19L);
        mirror.memory.set(ATTESTATION, saved);
        mirror.member.setCaptain(new Captain().api);
        mirror.variant.addTag("no_ai_core_drop");
        mirror.captain.getMemoryWithoutUpdate().set(RECOVERED, "alpha_core");
        mirror.captain.getMemoryWithoutUpdate().set(POSSIBLE, "gamma_core");
        Misc.setUnremovable(mirror.captain, true);
        var battle = battle(List.of(mirror.api), mirror.api);
        assertTrue(CoopNativeFleetLoot.exactOpponentInputs(battle, mirror.api));

        var snapshot = snapshot("remnant-original", "remnant", "remnant-ship",
                new CoopNativeFleetLoot(CoopNativeFleetLoot.Kind.SEEDED_REMNANT, -19L, Map.of()));
        CoopNativeFleetLoot.apply(mirror.api, snapshot, Map.of("mirror-ship", "remnant-ship"));
        assertFalse(mirror.variant.hasTag("no_ai_core_drop"), "the old officer record supplied the prior tag");
        assertFalse(mirror.captain.getMemoryWithoutUpdate().contains(RECOVERED));
        assertFalse(mirror.captain.getMemoryWithoutUpdate().contains(POSSIBLE));
        assertFalse(Misc.isUnremovable(mirror.captain));
        var simple = Map.of("id", "remnant-original", "inputs", "SEEDED_REMNANT|-19");
        assertEquals(simple, mirror.memory.get(ATTESTATION));
        mirror.memory.set(ATTESTATION, xstream.fromXML(xstream.toXML(mirror.memory.get(ATTESTATION))));
        assertTrue(CoopNativeFleetLoot.exactOpponentInputs(battle, mirror.api));
    }

    private static List<CoopFleetSnapshot.Member> members(String id) {
        return List.of(new CoopFleetSnapshot.Member(id, "wolf", "wolf_Assault", "Ship", "", .5f, 1f));
    }

    private static CoopNpcFleetSnapshot snapshot(String id, String faction, String member, CoopNativeFleetLoot data) {
        return CoopNpcFleetSnapshot.create(id, faction, id, "loc", 0, 0, 0, 0, false, CoopSensorSync.Profile.UNKNOWN,
                "", members(member), false, data.remnantSeed(), data);
    }

    private static BattleAPI battle(List<CampaignFleetAPI> enemies, CampaignFleetAPI combined) {
        return api(BattleAPI.class, (name, args) -> switch (name) {
            case "getNonPlayerSideSnapshot" -> enemies;
            case "getNonPlayerCombined" -> combined;
            default -> null;
        });
    }

    private static final class Fleet {
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        ShipVariantAPI variant = makeVariant(new HashSet<>());
        List<?> scripts = List.of();
        List<?> drops = List.of();
        PersonAPI captain;
        final FleetMemberAPI member;
        final CampaignFleetAPI api;

        Fleet(String id) {
            member = api(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getVariant" -> variant;
                case "setVariant" -> { variant = (ShipVariantAPI) args[0]; yield null; }
                case "getCaptain" -> captain;
                case "setCaptain" -> { captain = (PersonAPI) args[0]; yield null; }
                default -> null;
            });
            var data = api(FleetDataAPI.class, (name, args) -> name.equals("getMembersListCopy") ? List.of(member) : null);
            api = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getEventListeners" -> List.of();
                case "getScripts" -> scripts;
                case "getDropRandom", "getDropValue" -> drops;
                case "getFleetData" -> data;
                case "isStationMode", "isPlayerFleet" -> false;
                default -> null;
            });
        }

        private static ShipVariantAPI makeVariant(HashSet<String> tags) {
            return api(ShipVariantAPI.class, (name, args) -> switch (name) {
                case "hasTag" -> tags.contains(args[0]);
                case "addTag" -> { tags.add((String) args[0]); yield null; }
                case "removeTag" -> { tags.remove(args[0]); yield null; }
                case "clone" -> makeVariant(new HashSet<>(tags));
                default -> null;
            });
        }
    }

    private static final class Captain {
        final Map<String, Object> flags = new HashMap<>();
        final MemoryAPI memory = api(MemoryAPI.class, (name, args) -> switch (name) {
            case "get" -> flags.get(args[0]);
            case "contains" -> flags.containsKey(args[0]);
            case "is" -> java.util.Objects.equals(flags.get(args[0]), args[1]);
            case "set" -> { flags.put((String) args[0], args[1]); yield null; }
            case "unset" -> { flags.remove(args[0]); yield null; }
            default -> null;
        });
        String core;
        final PersonAPI api = api(PersonAPI.class, (name, args) -> switch (name) {
            case "getAICoreId" -> core;
            case "isAICore" -> core != null;
            case "isDefault" -> false;
            case "setAICoreId" -> { core = (String) args[0]; yield null; }
            case "getMemoryWithoutUpdate", "getMemory" -> memory;
            default -> null;
        });
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> answer.apply(method.getName(), args)));
    }
}

package coop.combat;

import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import static coop.combat.CoopCombatPlayerFleetStress.BATTLE;
import static coop.combat.CoopCombatPlayerFleetStress.HOST;
import static coop.combat.CoopCombatPlayerFleetStress.PLAYERS;
import static coop.combat.CoopCombatPlayerFleetStress.SESSION;
import static coop.combat.CoopCombatPlayerFleetStress.START;
import static coop.combat.CoopCombatPlayerFleetStress.STEP;
import static coop.combat.CoopCombatPlayerFleetStress.api;
import static coop.combat.CoopCombatPlayerFleetStress.id;
import static org.junit.jupiter.api.Assertions.*;

/** Production capture/codec boundaries at the player's fleet sizes; no synthetic FPS assertion. */
class CoopCombatFairCaptureTest {
    @Test
    void auditedHeavyMinePresentationSurvivesTheActualDenseCaptureAndCodecPath() {
        var result=CoopCombatPlayerFleetStress.nativeMineTrace();
        assertEquals(64,result.captured());
        assertTrue(result.firstCaptureMs()<=198);
        assertTrue(result.captureGapMs()<=528);
        assertEquals(64,result.decoded());
        assertTrue(result.firstDecodedMs()<=198);
        assertTrue(result.stateChecks()>=64);
        assertTrue(result.problems().isEmpty(),result.problems().toString());
    }
    /** Test-owned observations include first discovery and the unvisited tail of the run. */
    private static final class Coverage {
        final Set<String> expected;
        final Function<CoopCombatAuthorityFrame.EntityState, String> key;
        final Map<String, Integer> first = new HashMap<>(), last = new HashMap<>();
        int maximumGap;

        Coverage(Collection<String> expected, Function<CoopCombatAuthorityFrame.EntityState, String> key) {
            this.expected = Set.copyOf(expected);
            this.key = key;
        }

        void accept(CoopCombatAuthorityFrame frame, int tick) {
            for (var entity : frame.entities()) {
                String value = key.apply(entity);
                if (!expected.contains(value)) continue;
                first.putIfAbsent(value, tick);
                Integer previous = last.put(value, tick);
                if (previous != null) maximumGap = Math.max(maximumGap, tick - previous);
            }
        }

        int firstMillis() {
            assertEquals(expected, first.keySet(), "every required entity must actually be captured");
            return first.values().stream().mapToInt(Integer::intValue).max().orElse(0) * STEP;
        }

        void assertWithin(int finalTick, int boundMillis, String lane) {
            int firstMillis = firstMillis();
            int tail = last.values().stream().mapToInt(tick -> finalTick - tick).max().orElse(finalTick);
            int worst = Math.max(firstMillis, Math.max(maximumGap, tail) * STEP);
            assertTrue(worst <= boundMillis,
                    () -> lane + " update gap " + worst + "ms exceeds " + boundMillis + "ms");
        }
    }

    private static Coverage hulls(CoopCombatPlayerFleetStress.Scene scene) {
        return new Coverage(scene.mainIds, CoopCombatAuthorityFrame.EntityState::entityId);
    }

    private static Coverage transients(CoopCombatPlayerFleetStress.Scene scene, String prefix) {
        return new Coverage(scene.specs.stream().filter(spec -> spec.startsWith(prefix)).toList(),
                CoopCombatAuthorityFrame.EntityState::specId);
    }

    private static void assertBounds(CoopCombatAuthorityFrame frame) {
        assertTrue(frame.entities().size() <= 256, "retain the entity protocol bound");
        assertTrue(frame.weapons().size() <= 512, "retain the weapon protocol bound");
        assertEquals(frame.entities().size(), frame.entities().stream().map(
                CoopCombatAuthorityFrame.EntityState::entityId).distinct().count(), "identity deduplication");
    }

    @TestFactory
    Collection<DynamicTest> playerSizedMixedAndHeavyScenesKeepCoverageAndCompleteRecovery() {
        return List.of(
                DynamicTest.dynamicTest("two players:49 mains", () -> standardScene(2, false)),
                DynamicTest.dynamicTest("four players:79 mains", () -> standardScene(4, false)),
                DynamicTest.dynamicTest("four players:1820 weapons and32152 armor cells",
                        () -> standardScene(4, true)));
    }

    private void standardScene(int players, boolean allCapitals) {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(players, allCapitals)) {
            assertEquals(players == 2 ? 49 : 79, scene.mains);
            var hulls = hulls(scene);
            var mines = transients(scene, "mine-");
            var missiles = transients(scene, "missile-");
            var bullets = transients(scene, "bullet-");
            for (int tick = 1; tick <= 120; tick++) {
                var frame = scene.frame(tick);
                assertBounds(frame);
                hulls.accept(frame, tick);
                mines.accept(frame, tick);
                missiles.accept(frame, tick);
                bullets.accept(frame, tick);
            }
            hulls.assertWithin(120, 198, "main hull");
            mines.assertWithin(120, 528, "mine");
            missiles.assertWithin(120, 528, "other missile");
            bullets.assertWithin(120, 1056, "ballistic");
            assertTrue(mines.firstMillis() <= 198, "initial mine visibility must meet198ms target");

            var pages = scene.recovery(120);
            var entities = new LinkedHashMap<String, CoopCombatAuthorityFrame.EntityState>();
            int weaponCount = 0, armorCells = 0;
            for (var input : pages) {
                assertBounds(input.frame());
                assertEquals(120, input.frame().authorityTick(), "one atomic recovery boundary");
                for (var entity : input.frame().entities()) {
                    assertNull(entities.put(entity.entityId(), entity), "recovery has no duplicate entities");
                }
                weaponCount += input.frame().weapons().size();
                armorCells += input.frame().shipStates().stream()
                        .mapToInt(ship -> ship.armorWidth() * ship.armorHeight()).sum();
            }
            assertEquals(scene.total, entities.size());
            for (String player : PLAYERS.subList(0, players)) {
                assertEquals(15, entities.values().stream()
                        .filter(entity -> entity.ownerPlayerId().equals(player)).count(),
                        "fifteen independently owned hulls for " + player);
            }
            if (allCapitals) {
                assertEquals(1820, weaponCount, "heavy profile must not become a small synthetic fixture");
                assertEquals(32152, armorCells, "heavy armor matrices must survive capture");
            }

            var sender = new CoopCombatEntityStream.Sender(SESSION, BATTLE, HOST);
            var baseline = sender.baseline(new CoopCombatEntityStream.Sender.Cursor(), pages, START + 120L * STEP);
            assertEquals(scene.total, baseline.entities());
            var packed = CoopCombatBaselineTransfer.pack(baseline.batches());
            var transfer = new CoopCombatBaselineTransfer(packed.parts().size(), packed.bytes(), packed.sha256());
            for (int part = packed.parts().size() - 1; part >= 0; part--) {
                transfer.part(part, packed.parts().get(part));
                transfer.part(part, packed.parts().get(part));
            }
            var receiver = new CoopCombatEntityStream.Receiver(SESSION, BATTLE, HOST);
            for (byte[] raw : transfer.finish()) receiver.acceptRaw(raw, START + 120L * STEP);
            assertTrue(receiver.dependenciesComplete());
            assertTrue(receiver.baselineComplete(scene.total), "full paged roster and dependencies must commit");
            assertNotNull(receiver.flush(START + 120L * STEP));
            assertEquals(weaponCount, receiver.completeLoadouts().values().stream().mapToInt(List::size).sum(),
                    "paging must retain the complete authenticated loadouts");
        }
    }

    @Test
    void listReorderingBirthsAndRemovalDoNotResetFairTraversalOrResurrectHulls() {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(4)) {
            var hulls = hulls(scene);
            var mines = transients(scene, "mine-");
            var missiles = transients(scene, "missile-");
            var bullets = transients(scene, "bullet-");
            var extraMines = new ArrayList<MissileAPI>();
            var extraBullets = new ArrayList<DamagingProjectileAPI>();
            ShipAPI added = null;
            int firstAdded = -1;
            String addedId = id(HOST, "enemy-spawn");
            for (int tick = 1; tick <= 180; tick++) {
                if (tick % 7 == 0) {
                    Collections.reverse(scene.ships);
                    Collections.reverse(scene.missiles);
                    Collections.reverse(scene.shots);
                }
                if (tick == 40) {
                    for (int n = 0; n < 64; n++) {
                        final int index = n;
                        var mine = api(MissileAPI.class, (name, args) ->
                                scene.projectile(name, index, "mine-mutable-" + index, true));
                        extraMines.add(mine);
                        scene.missiles.add(mine);
                        scene.shots.add(mine);
                    }
                    for (int n = 0; n < 256; n++) {
                        final int index = n;
                        var bullet = api(DamagingProjectileAPI.class, (name, args) ->
                                scene.projectile(name, index, "bullet-mutable-" + index, false));
                        extraBullets.add(bullet);
                        scene.shots.add(bullet);
                    }
                }
                if (tick == 50) {
                    scene.missiles.removeAll(extraMines);
                    scene.shots.removeAll(extraMines);
                    scene.shots.removeAll(extraBullets);
                }
                if (tick == 60) {
                    added = scene.ship("enemy-spawn", 3, false, false, 1);
                    scene.ships.add(added);
                }
                if (tick == 80) {
                    scene.retired.add("enemy-spawn");
                    scene.ships.remove(added);
                }
                if (tick == 90) scene.ships.add(added); // late native roster callback
                var frame = scene.frame(tick);
                assertBounds(frame);
                hulls.accept(frame, tick);
                mines.accept(frame, tick);
                missiles.accept(frame, tick);
                bullets.accept(frame, tick);
                for (var entity : frame.entities()) if (entity.entityId().equals(addedId)) {
                    if (tick >= 60 && tick < 80 && firstAdded < 0) firstAdded = tick;
                    if (tick >= 80) assertFalse(entity.alive(), "confirmed death survives late native callback");
                }
            }
            hulls.assertWithin(180, 198, "mutable main hull");
            mines.assertWithin(180, 528, "mutable mine");
            missiles.assertWithin(180, 528, "mutable missile");
            bullets.assertWithin(180, 1056, "mutable ballistic");
            assertTrue(firstAdded >= 60 && (firstAdded - 60 + 1) * STEP <= 198,
                    "new main hull must enter the bounded traversal");
        }
    }

    @Test
    void missilesPresentOnlyInNativeProjectileListKeepMissileIdentityAndFairCoverage() {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(4)) {
            scene.missiles.clear();
            var mines = transients(scene, "mine-");
            var missiles = transients(scene, "missile-");
            for (int tick = 1; tick <= 45; tick++) {
                var frame = scene.frame(tick);
                assertBounds(frame);
                mines.accept(frame, tick);
                missiles.accept(frame, tick);
                for (var entity : frame.entities()) {
                    if (entity.specId().startsWith("mine-") || entity.specId().startsWith("missile-")) {
                        assertEquals(CoopSharedCombatFrame.EntityKind.MISSILE, entity.kind(),
                                "native list choice must not change the transient entity kind");
                    }
                }
            }
            mines.assertWithin(45, 528, "projectile-list mine");
            missiles.assertWithin(45, 528, "projectile-list missile");
            assertTrue(mines.firstMillis() <= 198);
        }
    }

    @Test
    void additionalShortLivedMineBurstIsDiscoveredBeforeItsNativeLifetimeEnds() {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(4)) {
            for (int tick = 1; tick <= 30; tick++) {
                scene.tick = tick;
                scene.capture.observeProjectiles(scene.engine);
                scene.frame(tick);
            }
            var expected = new HashSet<String>();
            for (int n = 0; n < 64; n++) {
                final int index = n;
                String spec = "mine-burst-" + n;
                expected.add(spec);
                var mine = api(MissileAPI.class, (name, args) -> name.equals("isExpired")
                        ? scene.tick >= 41 : scene.projectile(name, index, spec, true));
                scene.missiles.add(mine);
                scene.shots.add(mine);
            }
            var burst = new Coverage(expected, CoopCombatAuthorityFrame.EntityState::specId);
            for (int tick = 31; tick <= 40; tick++) {
                scene.tick = tick;
                scene.capture.observeProjectiles(scene.engine);
                var frame = scene.frame(tick);
                assertBounds(frame);
                burst.accept(frame, tick - 30);
            }
            assertTrue(burst.firstMillis() <= 198,
                    "all64 additional mines must be visible within198ms of a330ms native lifetime");
        }
    }

    @TestFactory
    Collection<DynamicTest> legalLargeLoadoutsBorrowAcrossBothShipLanesWithoutPartialBlueprints() {
        var tests = new ArrayList<DynamicTest>();
        for (boolean fighter : new boolean[]{false, true}) for (int slots : new int[]{385, 512}) {
            tests.add(DynamicTest.dynamicTest((fighter ? "fighter" : "main") + "-" + slots,
                    () -> legalLargeLoadout(fighter, slots)));
        }
        return tests;
    }

    private void legalLargeLoadout(boolean fighter, int slots) {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(4)) {
            String member = "giant-" + fighter + "-" + slots;
            String giantId = fighter ? new CoopBattleEntityId(HOST, "engine-part:" + member).wireKey()
                    : id(HOST, member);
            var giant = scene.ship(member, 0, fighter, false, 1);
            giant.getAllWeapons().clear();
            for (int slot = 0; slot < slots; slot++) giant.getAllWeapons().add(scene.weapon(slot));
            scene.ships.add(giant);
            var seenMains = new HashSet<String>();
            var expectedFighters = scene.ships.stream().filter(ShipAPI::isFighter)
                    .map(ship -> new CoopBattleEntityId(HOST, "engine-part:" + ship.getId()).wireKey())
                    .collect(java.util.stream.Collectors.toSet());
            var seenFighters = new HashSet<String>();
            var controlled = new Coverage(Set.of(id(HOST, HOST + "-0")),
                    CoopCombatAuthorityFrame.EntityState::entityId);
            int completeLargePages = 0;
            for (int tick = 1; tick <= 60; tick++) {
                var frame = scene.frame(tick);
                assertBounds(frame);
                controlled.accept(frame, tick);
                for (var entity : frame.entities()) {
                    if (scene.mainIds.contains(entity.entityId())) seenMains.add(entity.entityId());
                    if (expectedFighters.contains(entity.entityId())) seenFighters.add(entity.entityId());
                    if (entity.entityId().equals(giantId)) {
                        assertEquals(slots, frame.weapons().stream()
                                .filter(weapon -> weapon.shipEntityId().equals(giantId)).count(),
                                "a legal large hull must carry its complete weapon page");
                        completeLargePages++;
                    }
                }
            }
            assertTrue(completeLargePages >= 2, "large hull must continue receiving complete pages");
            assertEquals(scene.mainIds, seenMains, "large pages must not permanently starve ordinary mains");
            assertEquals(expectedFighters, seenFighters,
                    "large complete weapon pages must leave continued progress for the fighter cohort");
            controlled.assertWithin(60, 198, "controlled flagship with legal large loadout");
            // Arbitrary giant-loadout mixtures have no generalized main-hull latency promise.
        }
    }

    @TestFactory
    Collection<DynamicTest> mainHullEntitySaturationLeavesAFairFighterLaneWithAndWithoutProjectiles() {
        return List.of(
                DynamicTest.dynamicTest("128 low-weapon mains with transient pressure",
                        () -> entitySaturatedScene(true)),
                DynamicTest.dynamicTest("256 low-weapon mains without transient pressure",
                        () -> entitySaturatedScene(false)));
    }

    private void entitySaturatedScene(boolean transientPressure) {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(4)) {
            int mainCount = transientPressure ? 128 : 256;
            for (int n = scene.mains; n < mainCount; n++) {
                String member = "low-weapon-main-" + n;
                scene.ships.add(scene.ship(member, 0, false, false, 1));
                scene.mainIds.add(id(HOST, member));
            }
            int ordinal = 0;
            for (var ship : scene.ships) {
                ship.getAllWeapons().clear();
                if (ship.isFighter() || ordinal++ % 2 == 0) ship.getAllWeapons().add(scene.weapon(0));
            }
            scene.missiles.clear();
            scene.shots.clear();
            scene.beams.clear();
            if (transientPressure) {
                var missile = api(MissileAPI.class, (name, args) ->
                        scene.projectile(name, 0, "missile-entity-saturation", true));
                scene.missiles.add(missile);
                scene.shots.add(missile);
                scene.shots.add(api(DamagingProjectileAPI.class, (name, args) ->
                        scene.projectile(name, 0, "bullet-entity-saturation", false)));
            }
            var fighterIds = scene.ships.stream().filter(ShipAPI::isFighter)
                    .map(ship -> new CoopBattleEntityId(HOST, "engine-part:" + ship.getId()).wireKey())
                    .toList();
            assertEquals(mainCount, scene.mainIds.size());
            assertEquals(128, fighterIds.size());
            var mains = hulls(scene);
            var fighters = new Coverage(fighterIds, CoopCombatAuthorityFrame.EntityState::entityId);
            String controlledId = id(HOST, HOST + "-0");
            for (int tick = 1; tick <= 18; tick++) {
                var frame = scene.frame(tick);
                assertBounds(frame);
                assertTrue(frame.entities().stream().anyMatch(entity -> entity.entityId().equals(controlledId)),
                        "the controlled flagship stays anchored despite zero-cost hull pressure");
                mains.accept(frame, tick);
                fighters.accept(frame, tick);
            }
            mains.assertWithin(18, 198, "entity-saturated main hull");
            fighters.assertWithin(18, 198, "entity-saturated fighter");
        }
    }

    @Test
    void unsupportedSixHundredWeaponHullCannotPretendToHaveACompleteRecoveryLoadout() {
        try (var scene = new CoopCombatPlayerFleetStress.Scene(4)) {
            var unsupported = scene.ship("unsupported-600", 0, false, false, 1);
            unsupported.getAllWeapons().clear();
            for (int slot = 0; slot < 600; slot++) unsupported.getAllWeapons().add(scene.weapon(slot));
            scene.ships.add(unsupported);
            String unsupportedId = id(HOST, "unsupported-600");
            var ordinary = new HashSet<String>();
            for (int tick = 1; tick <= 15; tick++) {
                var frame = scene.frame(tick);
                assertBounds(frame);
                assertTrue(frame.entities().stream().noneMatch(entity -> entity.entityId().equals(unsupportedId)),
                        "over-limit native loadout cannot become a truncated authenticated profile");
                frame.entities().stream().map(CoopCombatAuthorityFrame.EntityState::entityId)
                        .filter(scene.mainIds::contains).forEach(ordinary::add);
            }
            assertEquals(scene.mainIds, ordinary, "unsupported hull must not block other native hulls");
            var failure = assertThrows(IllegalStateException.class, () -> scene.recovery(15));
            assertTrue(failure.getMessage().contains("single hull exceeds recovery weapon page"),
                    "recovery must fail explicitly rather than silently dropping600weapon hull");
        }
    }
}

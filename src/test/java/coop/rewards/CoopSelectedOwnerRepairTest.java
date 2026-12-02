package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.campaign.fleet.FleetMemberStatus;
import coop.rewards.CoopRewardJson.ObjectValue;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Selected-owner restoration and transaction-boundary regressions.
 * Uses the production service and native FleetMemberStatus where it matters;
 * the crew-aware tracker proxy follows the shipped RepairTracker bytecode.
 */
class CoopSelectedOwnerRepairTest {
    enum RepairMode { COMPLETE, NO_OP, PARTIAL, THROW }

    static final class Ship {
        final AtomicReference<Float> hull = new AtomicReference<>(.6f);
        final AtomicReference<Float> rawCr = new AtomicReference<>(.6f);
        final AtomicReference<Float> crew = new AtomicReference<>(.5f);
        final AtomicReference<Float> historicalArmorDamage = new AtomicReference<>(20f);
        final AtomicBoolean armorDamaged = new AtomicBoolean(true);
        final AtomicReference<RepairMode> mode = new AtomicReference<>(RepairMode.COMPLETE);
        final AtomicInteger repairs = new AtomicInteger(), crWrites = new AtomicInteger();
        final AtomicReference<String> id;
        final FleetMemberStatusAPI status;
        final RepairTrackerAPI tracker;
        final FleetMemberAPI member;

        Ship(String identifier) {
            id = new AtomicReference<>(identifier);
            var base = ship();
            status = api(FleetMemberStatusAPI.class, (name, args) -> switch (name) {
                case "getHullFraction" -> hull.get();
                case "getNumStatuses" -> 1;
                case "getArmorDamageTaken" -> historicalArmorDamage.get();
                case "needsRepairs" -> hull.get() < .9999f || armorDamaged.get();
                case "setHullFraction" -> { hull.set(((Number) args[args.length - 1]).floatValue()); yield null; }
                case "resetDamageTaken" -> { historicalArmorDamage.set(0f); yield null; }
                case "repairFully", "repairFullyNoNewFighters" -> {
                    repairs.incrementAndGet();
                    if (mode.get() == RepairMode.THROW) throw new IllegalStateException("injected repair failure");
                    if (mode.get() == RepairMode.COMPLETE) { hull.set(1f); armorDamaged.set(false); }
                    if (mode.get() == RepairMode.PARTIAL) { hull.set(1f); }
                    yield null;
                }
                default -> null;
            });
            tracker = api(RepairTrackerAPI.class, (name, args) -> switch (name) {
                case "getCR" -> rawCr.get() * crew.get();
                case "getBaseCR" -> rawCr.get();
                case "getMaxCR" -> .7f;
                case "setCR" -> { crWrites.incrementAndGet(); rawCr.set((float) args[0]); yield null; }
                default -> null;
            });
            member = (FleetMemberAPI) Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),
                    new Class<?>[]{FleetMemberAPI.class}, (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) return switch (method.getName()) {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            default -> id.get();
                        };
                        return switch (method.getName()) {
                        case "getId", "getShipName" -> id.get();
                        case "setId", "setShipName" -> { id.set((String) args[0]); yield null; }
                        case "getStatus" -> status;
                        case "getRepairTracker" -> tracker;
                        default -> method.invoke(base, args);
                        };
                    });
        }
    }

    static ObjectValue savedPool(Rig r) {
        return new ObjectValue(((Map<?, ?>) r.host.saved.get("coop.sharedRewardPools.v1"))
                .values().iterator().next().toString());
    }

    static String firstItem(ObjectValue pool) {
        return pool.getJSONArray("items").getJSONObject(0).getString("id");
    }

    static String receipt(Rig r, ObjectValue pool) {
        Object stored = r.host.saved.get("coop.sharedRewardReceipts.v1");
        return stored instanceof Map<?, ?> rows ? (String) rows.get(pool.getString("id") + ":" + firstItem(pool)) : null;
    }

    static void chooseHost(Rig r, ObjectValue pool) {
        r.claim(r.hs.localPlayerId(), pool.getString("id"), Set.of(firstItem(pool)));
    }

    @Test void selectedOriginalRestoresRawCapPreservesCrewConstraintAndDoesNotTouchUnselectedHull() {
        try (var r = new Rig()) {
            var selected = new Ship("selected-original");
            var declined = new Ship("unselected-original");
            r.host.ships.addAll(List.of(selected.member, declined.member));
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "crew-case");
            var pool = savedPool(r);
            chooseHost(r, pool);
            assertEquals(1f, selected.hull.get());
            assertFalse(selected.armorDamaged.get());
            assertEquals(.7f, selected.rawCr.get(), "restore native cap, never write crew-adjusted CR as raw");
            assertEquals(.35f, selected.tracker.getCR());
            assertEquals(1, selected.crWrites.get(), "selected restoration includes native readiness");
            selected.crew.set(1f);
            assertEquals(.7f, selected.tracker.getCR(), "crew recovery reveals the restored native readiness");
            assertEquals(.6f, declined.hull.get());
            assertTrue(declined.armorDamaged.get());
            assertEquals(0, declined.repairs.get());
            assertEquals(List.of(selected.member, declined.member), r.host.ships);
        }
    }

    @Test void nativeArmorAndRepairableModulesRestoreWhilePermanentModuleAndVariantRemainUnchanged() throws Exception {
        try (var r = new Rig()) {
            var constructor = CoopD11EBRepairCompletionTest.class.getDeclaredMethod("nativeStatus", float[].class);
            constructor.setAccessible(true);
            var status = (FleetMemberStatus) constructor.invoke(null, (Object) new float[]{.6f, 0f, 0f});
            status.setDetached(1, true);
            status.setDetached(2, true);
            status.setPermaDetached(2, true);
            var armorField = status.getStatus(0).getClass().getDeclaredField("armorCellFractions");
            armorField.setAccessible(true);
            var damageField = status.getStatus(0).getClass().getDeclaredField("armorDamageTaken");
            damageField.setAccessible(true);
            var permanentArmor = new float[][]{{.1f, .2f}, {.3f, .4f}};
            for (int index = 0; index < 2; index++) {
                armorField.set(status.getStatus(index), new float[][]{{.25f, .5f}, {.1f, .3f}});
                damageField.setFloat(status.getStatus(index), 20f);
            }
            armorField.set(status.getStatus(2), permanentArmor);
            var base = new Ship("native-modular");
            var dmods = new LinkedHashSet<>(Set.of("damaged_drive_field"));
            var smods = new LinkedHashSet<>(Set.of("hardened_subsystems"));
            var variant = api(ShipVariantAPI.class, (name, args) -> switch (name) {
                case "getHullMods" -> dmods;
                case "getSMods" -> smods;
                default -> null;
            });
            var member = api(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId", "getShipName" -> "native-modular";
                case "getStatus" -> status;
                case "getRepairTracker" -> base.tracker;
                case "getVariant" -> variant;
                default -> null;
            });
            var originalVariant = member.getVariant();
            r.host.ships.add(member);
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "native-armor-case");
            var pool = savedPool(r);
            chooseHost(r, pool);
            for (int index = 0; index < 2; index++) {
                assertEquals(1f, status.getHullFraction(index));
                assertFalse(status.isDetached(index));
                assertNull(armorField.get(status.getStatus(index)), "check actual armor data, not history counters");
            }
            assertEquals(0f, status.getHullFraction(2));
            assertTrue(status.isDetached(2));
            assertTrue(status.isPermaDetached(2));
            assertSame(permanentArmor, armorField.get(status.getStatus(2)));
            assertTrue(status.needsRepairs(), "native aggregate still includes legitimate permanent loss");
            assertEquals("APPLIED", receipt(r, pool), "permanent loss must not make a correct repair fail forever");
            assertSame(originalVariant, member.getVariant());
            assertEquals(Set.of("damaged_drive_field"), dmods);
            assertEquals(Set.of("hardened_subsystems"), smods);
            assertEquals(1, base.crWrites.get());
        }
    }

    @Test void noOpRepairNeverBecomesAppliedAndCanFinishAfterServiceRecreation() {
        incompleteRepairCanFinish(RepairMode.NO_OP);
    }

    @Test void throwingRepairNeverBecomesAppliedAndCanFinishAfterServiceRecreation() {
        incompleteRepairCanFinish(RepairMode.THROW);
    }

    @Test void fullHullWithUnrepairedArmorCannotPassByClearingOnlyHistoricalCounters() {
        incompleteRepairCanFinish(RepairMode.PARTIAL);
    }

    @Test void sameInstanceRetriesOnlyAfterTheInjectedRetryDeadline() {
        try (var r = new Rig()) {
            var clock = new AtomicLong(1000);
            var rewards = new CoopSharedRewardService(r.hn, r.hs, clock::get);
            var original = new Ship("throttled-repair");
            original.mode.set(RepairMode.NO_OP);
            r.host.ships.add(original.member);
            rewards.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "retry-clock");
            var pool = savedPool(r);
            rewards.submitChoice(pool.getString("id"), Set.of(firstItem(pool)));
            assertEquals(1, original.repairs.get());
            original.mode.set(RepairMode.COMPLETE);
            rewards.tick();
            clock.set(1999); rewards.tick();
            assertEquals(1, original.repairs.get());
            assertNotEquals("APPLIED", receipt(r, pool));
            clock.set(2000); rewards.tick();
            assertEquals(2, original.repairs.get());
            assertEquals(1f, original.hull.get());
            assertEquals("APPLIED", receipt(r, pool));
        }
    }

    private static void incompleteRepairCanFinish(RepairMode firstMode) {
        try (var r = new Rig()) {
            var original = new Ship("incomplete-original");
            original.mode.set(firstMode);
            r.host.ships.add(original.member);
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "incomplete-case");
            var pool = savedPool(r);
            chooseHost(r, pool);
            assertNotEquals("APPLIED", receipt(r, pool), "repair must be verified before recording success");
            assertEquals(firstMode == RepairMode.PARTIAL ? 1f : .6f, original.hull.get());
            assertTrue(original.armorDamaged.get());
            original.mode.set(RepairMode.COMPLETE);
            // New instance avoids depending on a particular transient retry/backoff cadence.
            var resumed = new CoopSharedRewardService(r.hn, r.hs);
            resumed.tick();
            assertEquals(1f, original.hull.get());
            assertFalse(original.armorDamaged.get());
            assertEquals("APPLIED", receipt(r, pool));
            assertEquals(.7f, original.rawCr.get());
            assertSame(original.member, r.host.ships.get(0));
        }
    }

    @Test void completedRepairDoesNotHealDamageFromAFollowingEncounterOnReplayOrRestart() {
        try (var r = new Rig()) {
            var original = new Ship("completed-original");
            r.host.ships.add(original.member);
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "first-encounter");
            var pool = savedPool(r);
            chooseHost(r, pool);
            assertEquals("APPLIED", receipt(r, pool));
            int writes = original.repairs.get();
            original.hull.set(.4f);
            original.armorDamaged.set(true);
            r.h.tick();
            new CoopSharedRewardService(r.hn, r.hs).tick();
            assertEquals(.4f, original.hull.get());
            assertTrue(original.armorDamaged.get());
            assertEquals(writes, original.repairs.get());
        }
    }

    @Test void failedAssetNotificationNeverRollsBackAVerifiedAppliedRepair() {
        try (var r = new Rig()) {
            var original = new Ship("notification-failure");
            r.host.ships.add(original.member);
            r.h.setAssetsChanged(() -> { throw new IllegalStateException("injected notification failure"); });
            r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()), "notification-case");
            var pool = savedPool(r);
            chooseHost(r, pool);
            assertEquals(1f, original.hull.get());
            assertEquals("APPLIED", receipt(r, pool));
            int writes = original.repairs.get();
            original.hull.set(.4f);
            original.armorDamaged.set(true);
            new CoopSharedRewardService(r.hn, r.hs).tick();
            assertEquals(.4f, original.hull.get());
            assertEquals(writes, original.repairs.get(), "only a repair-phase failure is retryable");
        }
    }

    @Test void selectedOwnerCasualtyIsFullyRepairedBeforeAddAndKeepsCapturedRawCr() {
        ownerShipCase(false, false);
    }

    @Test void zeroRawCrIsPreservedAsARealValueRatherThanTreatedAsMissing() {
        ownerShipCase(false, false, 0f);
    }

    @Test void ownerCasualtyNoOpPreparationNeverAddsAnUnrepairedAssetAndCanRetry() {
        ownerShipCase(true, false);
    }

    @Test void ownerCasualtyThrowingPreparationNeverAddsAnUnrepairedAssetAndCanRetry() {
        ownerShipCase(false, true);
    }

    @Test void selectedEnemySalvageRetainsItsNativePartialRecoveryBehavior() {
        unselectedAndEnemyCase(false, true);
    }

    @Test void declinedOwnerRecoveryDoesNotRepairOrCreateAnyHull() {
        unselectedAndEnemyCase(true, false);
    }

    @Test void ownerRecoveryAddThatMutatesThenThrowsIsNeverMintedAgain() {
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try (var r = new Rig()) {
            var recovered = new Ship("add-then-throw");
            recovered.hull.set(.35f);
            r.host.snapshot.add(recovered.member);
            var created = new ArrayList<Ship>();
            var adds = new AtomicInteger();
            var data = api(FleetDataAPI.class, (name, args) -> switch (name) {
                case "getMembersListCopy" -> new ArrayList<>(r.host.ships);
                case "getSnapshot" -> new ArrayList<>(r.host.snapshot);
                case "removeFleetMember" -> { r.host.ships.remove(args[0]); yield null; }
                case "addFleetMember" -> {
                    adds.incrementAndGet();
                    r.host.ships.add((FleetMemberAPI) args[0]);
                    throw new IllegalStateException("injected failure after inventory mutation");
                }
                default -> null;
            });
            var fleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getFleetData" -> data;
                case "getCargo" -> r.host.cargo;
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> r.host.saved;
                default -> null;
            }));
            Global.setFactory(api(FactoryAPI.class, (name, args) -> {
                if (!name.equals("createFleetMember")) return null;
                var next = new Ship("new-instance");
                created.add(next);
                return next.member;
            }));
            Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
                case "createEmptyVariant" -> recovered.member.getVariant();
                case "getHullSpec" -> recovered.member.getHullSpec();
                case "getCurrentState" -> GameState.CAMPAIGN;
                default -> null;
            }));
            r.h.captureShips(List.of(recovered.member), r.host.ships::addAll, Set.of(r.hs.localPlayerId()));
            var pool = savedPool(r);
            r.h.submitChoice(pool.getString("id"), Set.of(firstItem(pool)));
            assertEquals(1, r.host.ships.size());
            assertEquals(1, adds.get());
            assertSame(created.get(0).member, r.host.ships.get(0));
            created.get(0).mode.set(RepairMode.NO_OP);
            created.get(0).hull.set(.4f);
            created.get(0).armorDamaged.set(true);
            new CoopSharedRewardService(r.hn, r.hs).tick();
            assertEquals("APPLYING", receipt(r, pool), "a failed reconciliation must preserve the consumed-add guard");
            r.host.ships.clear();
            new CoopSharedRewardService(r.hn, r.hs).tick();
            assertEquals(0, r.host.ships.size());
            assertEquals(1, adds.get(), "an uncertain add must not be blindly replayed");
            assertEquals(1, created.size(), "no new hull may be minted after an uncertain add");
        } finally {
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    @Test void firstDeliveryOfAnExistingOwnerHullCannotMintAfterIncompleteRepairAndRemoval() {
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try (var r = new Rig()) {
            var recovered = new Ship("already-returned-owner");
            r.host.snapshot.add(recovered.member);
            r.h.captureShips(List.of(recovered.member), r.host.ships::addAll, Set.of(r.hs.localPlayerId()));
            var pool = savedPool(r);
            var existing = new Ship("already-returned-owner");
            existing.mode.set(RepairMode.NO_OP);
            r.host.ships.add(existing.member);
            var minted = new AtomicInteger();
            Global.setFactory(api(FactoryAPI.class, (name, args) -> {
                if (!name.equals("createFleetMember")) return null;
                minted.incrementAndGet(); return new Ship("replacement").member;
            }));
            Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
                case "createEmptyVariant" -> recovered.member.getVariant();
                case "getHullSpec" -> recovered.member.getHullSpec();
                case "getCurrentState" -> GameState.CAMPAIGN;
                default -> null;
            }));
            chooseHost(r, pool);
            assertEquals("APPLYING", receipt(r, pool));
            r.host.ships.clear();
            new CoopSharedRewardService(r.hn, r.hs).tick();
            assertTrue(r.host.ships.isEmpty());
            assertEquals(0, minted.get());
            assertEquals("APPLYING", receipt(r, pool));
        } finally {
            Global.setFactory(oldFactory); Global.setSettings(oldSettings);
        }
    }

    private static void unselectedAndEnemyCase(boolean owner, boolean selected) {
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try (var r = new Rig()) {
            var recovered = new Ship(owner ? "declined-owner-casualty" : "enemy-salvage");
            recovered.hull.set(.35f);
            if (owner) r.host.snapshot.add(recovered.member);
            var unchosen = new Ship("unselected-neighbor");
            r.host.ships.add(unchosen.member);
            var created = new ArrayList<Ship>();
            Global.setFactory(api(FactoryAPI.class, (name, args) -> {
                if (!name.equals("createFleetMember")) return null;
                var next = new Ship("new-instance");
                created.add(next);
                return next.member;
            }));
            Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
                case "createEmptyVariant" -> recovered.member.getVariant();
                case "getHullSpec" -> recovered.member.getHullSpec();
                case "getCurrentState" -> GameState.CAMPAIGN;
                default -> null;
            }));
            var players = Set.of(r.hs.localPlayerId(), r.gs.localPlayerId());
            r.h.captureShips(List.of(recovered.member), r.host.ships::addAll, players);
            var pool = savedPool(r);
            r.claim(r.hs.localPlayerId(), pool.getString("id"), selected ? Set.of(firstItem(pool)) : Set.of());
            r.claim(r.gs.localPlayerId(), pool.getString("id"), Set.of());
            assertEquals(selected ? 2 : 1, r.host.ships.size());
            assertEquals(selected ? 1 : 0, created.size());
            if (selected) {
                assertEquals(.35f, created.get(0).hull.get());
                assertTrue(created.get(0).armorDamaged.get());
                assertEquals(0, created.get(0).repairs.get());
            }
            assertEquals(.35f, recovered.hull.get());
            assertEquals(0, recovered.repairs.get());
            assertEquals(.6f, unchosen.hull.get());
            assertTrue(unchosen.armorDamaged.get());
            assertEquals(0, unchosen.repairs.get());
        } finally {
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static void ownerShipCase(boolean noOp, boolean throwing) {
        ownerShipCase(noOp, throwing, .6f);
    }

    private static void ownerShipCase(boolean noOp, boolean throwing, float rawCr) {
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        try (var r = new Rig()) {
            var recovered = new Ship("owner-casualty");
            recovered.hull.set(.35f);
            recovered.rawCr.set(rawCr);
            r.host.snapshot.add(recovered.member);
            var mode = new AtomicReference<>(noOp ? RepairMode.NO_OP : throwing ? RepairMode.THROW : RepairMode.COMPLETE);
            var created = new ArrayList<Ship>();
            Global.setFactory(api(FactoryAPI.class, (name, args) -> {
                if (!name.equals("createFleetMember")) return null;
                var next = new Ship("new-instance");
                next.mode.set(mode.get());
                created.add(next);
                return next.member;
            }));
            Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
                case "createEmptyVariant" -> recovered.member.getVariant();
                case "getHullSpec" -> recovered.member.getHullSpec();
                case "getCurrentState" -> GameState.CAMPAIGN;
                default -> null;
            }));
            r.h.captureShips(List.of(recovered.member), r.host.ships::addAll, Set.of(r.hs.localPlayerId()));
            var pool = savedPool(r);
            assertTrue(pool.getJSONArray("items").getJSONObject(0).getBoolean("recoveryChoice"));
            chooseHost(r, pool);
            if (noOp || throwing) {
                assertTrue(r.host.ships.isEmpty(), "do not publish a failed prepared owner recovery");
                assertNotEquals("APPLIED", receipt(r, pool));
                mode.set(RepairMode.COMPLETE);
                new CoopSharedRewardService(r.hn, r.hs).tick();
            }
            assertEquals(1, r.host.ships.size());
            var delivered = created.stream().filter(value -> value.member == r.host.ships.get(0)).findFirst().orElseThrow();
            assertEquals("owner-casualty", delivered.member.getId());
            assertEquals(1f, delivered.hull.get());
            assertFalse(delivered.armorDamaged.get());
            assertEquals(Math.max(.7f, rawCr), delivered.rawCr.get(), "restore cap without reducing above-cap raw CR");
            assertEquals(Math.max(.7f, rawCr) * .5f, delivered.tracker.getCR());
            assertEquals("APPLIED", receipt(r, pool));
            int count = created.size();
            new CoopSharedRewardService(r.hn, r.hs).tick();
            assertEquals(1, r.host.ships.size());
            assertEquals(count, created.size(), "completed recovery must never be minted again");
        } finally {
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }
}

package coop.compat;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.EngagementOutcome;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.CoopMessages;
import coop.net.MissionTcpRoom312;
import coop.net.MissionTcpRoom312.End;
import coop.rewards.CoopSharedRewardService;
import coop.rewards.CoopSharedRewardService.RecoveryOwner;
import coop.testing.ApiProxies;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Actual TCP reward traffic, production native-option hooks and UI; native callbacks and hulls use API fixtures. */
class CoopRecoveryContinueTcp115Test {
    private static final String POOLS = "coop.sharedRewardPools.v1";
    private static final String RECEIPTS = "coop.sharedRewardReceipts.v1";

    @BeforeAll static void initializeNative() throws Exception {
        CoopD11AMLateRewardTest.initialize();
    }

    @TestFactory Collection<DynamicTest> hostContinuesRecoveryAndOnlyTheActualFightersCanChooseRepairs() {
        var tests = new ArrayList<DynamicTest>();
        for (int count = 2; count <= 4; count++) {
            int seats = count;
            for (int guest = 1; guest < seats; guest++) {
                int partner = guest;
                tests.add(DynamicTest.dynamicTest(seats + " seats H+" + "HABC".charAt(partner),
                        () -> recoveryAfterContinue(seats, partner)));
            }
        }
        return tests;
    }

    private static void recoveryAfterContinue(int count, int partner) throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try (var room = new MissionTcpRoom312(count)) {
            Global.setSettings(ApiProxies.whiteSettings());
            var worlds = new LinkedHashMap<End, World>();
            for (var end : room.ends) worlds.put(end, new World(end));
            var authority = worlds.get(room.host);
            var ally = worlds.get(room.ends.get(partner));
            var eligible = Set.of(authority.end.id(), ally.end.id());

            var mirrorMembers = new ArrayList<FleetMemberAPI>();
            var owners = new IdentityHashMap<FleetMemberAPI, RecoveryOwner>();
            for (var world : worlds.values()) {
                if (world == authority) continue;
                var mirror = new Hull("mirror:" + world.end.id());
                mirrorMembers.add(mirror.member);
                owners.put(mirror.member, new RecoveryOwner(world.end.id(), world.hull.id));
            }
            var mirrorFleet = api(CampaignFleetAPI.class, (method, args) ->
                    method.equals("getFleetData") ? fleetData(mirrorMembers) : null);
            var battle = api(BattleAPI.class, (method, args) -> switch (method) {
                case "getSeed" -> 115L;
                case "getPlayerSide", "getPlayerSideSnapshot" -> List.of(authority.fleet, mirrorFleet);
                default -> null;
            });

            authority.use();
            authority.rewards.setRecoveryOwner(owners::get);
            authority.battle = battle;
            authority.rewards.bindRecoveryEncounter(battle, "round-115", eligible, "");
            var window = new RecoveryWindow(authority, battle, mirrorMembers);
            window.continueRecovery(eligible);

            assertEquals(List.of(OptionId.RECOVERY_CONTINUE, OptionId.CONTINUE_LEAVE), window.actions,
                    "native continuation must generate and terminate cargo once");
            assertTrue(window.stacks.isEmpty());
            var repair = authority.findRepairPool();
            assertNotNull(repair, "RECOVERY_CONTINUE must create a repair pool before native cargo uncombines the fleets");
            String repairId = repair.getString("id");
            assertEquals(2, authority.pools().size(), "one repair pool and one material pool");
            assertEquals("round:round-115", repair.getString("repairEncounter"));
            var items = repair.getJSONArray("items");
            assertEquals(eligible, Set.of(items.getJSONObject(0).getString("fixedOwner"),
                    items.getJSONObject(1).getString("fixedOwner")));
            assertEquals(2, items.length());

            deliverUntil(room, worlds, () -> ally.pools().containsKey(repairId));
            for (var world : worlds.values()) {
                assertEquals(eligible.contains(world.end.id()), world.pools().containsKey(repairId));
                assertEquals(.2f, world.hull.readiness.get());
            }

            authority.chooseOwnRepair();
            assertEquals(.2f, authority.hull.readiness.get(), "one choice alone must not apply repair");
            assertEquals(.2f, ally.hull.readiness.get());
            ally.chooseOwnRepair();
            deliverUntil(room, worlds, () -> ally.hull.readiness.get() == .7f);
            for (var world : worlds.values()) {
                boolean participates = eligible.contains(world.end.id());
                assertEquals(participates ? .7f : .2f, world.hull.readiness.get(), world.end.id());
                assertEquals(participates ? 1 : 0, world.hull.repairCalls, world.end.id());
                assertEquals(participates ? "APPLIED" : null, world.receipt(repairId));
                assertEquals(List.of(world.hull.member), world.members, "no cloned hull in any other fleet");
            }

            window.continueRecovery(eligible);
            assertEquals(2, authority.pools().size(), "replayed same-round callback must not create new rewards");
            assertEquals(2, window.actions.size(), "already consumed callbacks cannot reopen native loot");
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private static void deliverUntil(MissionTcpRoom312 room, Map<End, World> worlds,
                                     BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 150 && !condition.getAsBoolean(); i++) {
            room.deliverRewards((end, message) -> {
                if (message.type() == CoopMessages.Type.REWARD_POOL) {
                    var world = worlds.get(end);
                    world.use();
                    world.rewards.handle(message);
                }
            });
            Thread.sleep(2);
        }
        assertTrue(condition.getAsBoolean(), "bounded production TCP reward delivery");
    }

    private static FleetDataAPI fleetData(List<FleetMemberAPI> members) {
        return api(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getMembersListCopy", "getSnapshot" -> new ArrayList<>(members);
            default -> null;
        });
    }

    private static final class Hull {
        final String id;
        final MutableValue readiness = new MutableValue(.2f);
        final FleetMemberAPI member;
        int repairCalls;

        Hull(String id) {
            this.id = id;
            var status = api(FleetMemberStatusAPI.class, (method, args) -> switch (method) {
                case "getHullFraction" -> 1f;
                case "repairFully" -> { repairCalls++; yield null; }
                default -> null;
            });
            var tracker = api(RepairTrackerAPI.class, (method, args) -> switch (method) {
                case "getBaseCR", "getCR" -> readiness.get();
                case "getMaxCR" -> .7f;
                case "setCR" -> { readiness.set((float) args[0]); yield null; }
                default -> null;
            });
            member = api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId", "getShipName" -> id;
                case "getStatus" -> status;
                case "getRepairTracker" -> tracker;
                default -> null;
            });
        }
    }

    private static final class World {
        final End end;
        final Hull hull;
        final List<FleetMemberAPI> members;
        final Map<String, Object> saved = new HashMap<>();
        final Map<String, Object> keys = new HashMap<>();
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final CoopSharedRewardService rewards;
        InteractionDialogPlugin shown;
        BattleAPI battle;

        World(End end) {
            this.end = end;
            hull = new Hull("original:" + end.id());
            members = List.of(hull.member);
            var data = fleetData(members);
            var credits = new MutableValue(0);
            var cargo = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCredits" -> credits;
                case "getStacksCopy" -> List.of();
                default -> null;
            });
            fleet = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                case "getBattle" -> battle;
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (method, args) -> {
                if (method.equals("clearOptions")) keys.clear();
                if (method.equals("addOption")) keys.put(args[1].toString(), args[1]);
                return null;
            });
            var text = api(TextPanelAPI.class, (method, args) -> null);
            var target = api(SectorEntityToken.class, (method, args) ->
                    method.equals("getId") ? "target-fleet" : null);
            dialog = api(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getTextPanel" -> text;
                case "getOptionPanel" -> panel;
                case "getInteractionTarget" -> target;
                case "getPlugin" -> shown;
                case "dismiss" -> { shown = null; yield null; }
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (method, args) -> switch (method) {
                case "getCurrentInteractionDialog" -> shown == null ? null : dialog;
                case "showInteractionDialog" -> {
                    shown = (InteractionDialogPlugin) args[0];
                    shown.init(dialog);
                    yield true;
                }
                default -> null;
            });
            sector = api(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> saved;
                case "getCampaignUI" -> ui;
                default -> null;
            });
            rewards = new CoopSharedRewardService(end.net, end.session);
        }

        void use() { Global.setSector(sector); }

        Map<?, ?> pools() { return (Map<?, ?>) saved.getOrDefault(POOLS, Map.of()); }

        JSONObject findRepairPool() throws Exception {
            for (var row : pools().values()) {
                var pool = new JSONObject(row.toString());
                if (pool.has("repairEncounter")) return pool;
            }
            return null;
        }

        String repairKey() { return "repair:" + end.id() + ":" + hull.id; }

        String receipt(String poolId) {
            return (String) ((Map<?, ?>) saved.getOrDefault(RECEIPTS, Map.of())).get(poolId + ":" + repairKey());
        }

        void chooseOwnRepair() {
            use();
            rewards.tick();
            assertNotNull(shown);
            assertEquals(List.of(repairKey()), keys.keySet().stream().filter(k -> k.startsWith("repair:")).toList());
            assertNotNull(keys.get("submit"));
            shown.optionSelected("维修本人", keys.get(repairKey()));
            shown.optionSelected("提交", keys.get("submit"));
        }
    }

    private static final class RecoveryWindow {
        final World authority;
        final List<Object> actions = new ArrayList<>();
        final List<CargoStackAPI> stacks = new ArrayList<>();
        final CoopD11BDRecoveryTest.Menu menu;

        RecoveryWindow(World authority, BattleAPI battle, List<FleetMemberAPI> mirrorMembers) {
            this.authority = authority;
            var credits = new MutableValue(0);
            var loot = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCredits" -> credits;
                case "getStacksCopy" -> new ArrayList<>(stacks);
                case "clear" -> { stacks.clear(); yield null; }
                default -> null;
            });
            Global.setFactory(api(FactoryAPI.class, (method, args) -> method.equals("createCargo") ? loot : null));
            var context = new FleetEncounterContext() {
                @Override public EngagementOutcome getLastEngagementOutcome() { return EngagementOutcome.values()[0]; }
                @Override public boolean didPlayerWinLastEngagement() { return true; }
                @Override public DataForEncounterSide getWinnerData() { return null; }
                @Override public DataForEncounterSide getLoserData() { return null; }
                @Override public DataForEncounterSide getDataFor(CampaignFleetAPI fleet) { return null; }
                @Override public CargoAPI getLoot() { return loot; }
            };
            context.setBattle(battle);
            menu = new CoopD11BDRecoveryTest.Menu(context, authority.fleet, null) {
                @Override public void optionSelected(String text, Object option) {
                    actions.add(option);
                    if (option == OptionId.RECOVERY_CONTINUE) {
                        stacks.add(api(CargoStackAPI.class, (method, args) -> switch (method) {
                            case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                            case "getData", "getDisplayName" -> "supplies";
                            case "getSize" -> 7f;
                            default -> null;
                        }));
                    }
                    if (option == OptionId.CONTINUE_LEAVE) {
                        mirrorMembers.clear();
                        authority.battle = null;
                    }
                }
            };
        }

        void continueRecovery(Set<String> eligible) {
            authority.use();
            // The second click models the stale loot option after the recovery callback already
            // went through the native leave. The production cargo guard must consume it.
            var option = actions.isEmpty() ? OptionId.RECOVERY_CONTINUE : OptionId.CONTINUE_LOOT;
            CoopNativeRewardHooks.run(menu, authority.dialog, authority.rewards, eligible,
                    option, "", () -> menu.optionSelected("继续", option));
        }
    }
}

package coop.career;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class NativeProcurementHandoffTest {
    private enum HostState { LAST_DAY, EXPIRED, REMOVED, REPLACED_MARKET, TRANSFERRED_MARKET }

    @Test
    void nativeLocalContractRestoresLegacySaveAndSettlesOnlyTheGuestWithTheGoods() throws Exception {
        runDelivery(HostState.LAST_DAY);
    }

    @Test
    void lateDebitReceiptReturnsExactlyTheOriginalGoodsWithoutPayout() throws Exception {
        runDelivery(HostState.EXPIRED);
    }

    @Test
    void removedNativeIntelKeepsThePendingIdentityUntilTheAcknowledgedRefund() throws Exception {
        runDelivery(HostState.REMOVED);
    }

    @Test
    void sameIdReplacementMarketCannotConsumeTheOriginalContractCargo() throws Exception {
        runDelivery(HostState.REPLACED_MARKET, true, true);
    }

    @Test
    void changeOfMarketGovernmentBeforeTheDebitReceiptKeepsTheOriginalDelivery() throws Exception {
        runDelivery(HostState.TRANSFERRED_MARKET, true, true);
    }

    @Test
    void remoteContactReceivesTheCargoAtItsOwnDockAfterReload() throws Exception {
        runDelivery(HostState.LAST_DAY, true, false);
    }

    @Test
    void barContractUsesItsOriginalRemoteRecipientAndPayment() throws Exception {
        runDelivery(HostState.LAST_DAY, true, true);
    }

    @Test
    void localBarContractKeepsTheGiverAsItsDeliveryContact() throws Exception {
        runDelivery(HostState.LAST_DAY, false, true);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = HostState.class, names = {"LAST_DAY", "EXPIRED", "REPLACED_MARKET"})
    void onlyOneActorCanReplaceAnOfflineCarrierBeforeCargoDebitStarts(HostState state) throws Exception {
        var beforeSector = Global.getSector();
        var beforeFactory = Global.getFactory();
        var beforeSettings = Global.getSettings();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            var host = new Room();
            Global.setSector(host.sector);
            var issuer = new Room("issuer-market", "issuer-contact");
            var mission = register(host, issuer, true, true);
            var transfers = new CareerTransfers(host.save, "host");
            var adapter = host.adapter(transfers);
            String offer = "PROCUREMENT_OFFER_HANDOFF", take = "PROCUREMENT_TAKE_HANDOFF", deliver = "PROCUREMENT_DELIVER_HANDOFF";
            String accepted = "已登记原生采购操作";
            assertEquals(accepted, adapter.act(mission, "procure", "host", host.fleet, "contract-market"::equals, offer));
            assertEquals(accepted, adapter.act(mission, "procure", "A", host.fleet, "contract-market"::equals, take));
            host.offline.add("A");
            adapter.advance(mission, "procure");
            assertNotEquals(accepted, adapter.act(mission, "procure", "B", host.fleet, "contract-market"::equals, take));
            host.now += 50;
            adapter = host.adapter(transfers);
            host.offline.remove("A");
            assertNotEquals(accepted, adapter.act(mission, "procure", "B", host.fleet, "contract-market"::equals, take));
            adapter.advance(mission, "procure");
            host.offline.add("A");
            adapter.advance(mission, "procure");
            assertNotEquals(accepted, adapter.act(mission, "procure", "B", host.fleet, "contract-market"::equals, take));
            host.now += 50;
            assertEquals(accepted, adapter.act(mission, "procure", "B", host.fleet, "contract-market"::equals, take));
            assertNotEquals(accepted, adapter.act(mission, "procure", "C", host.fleet, "contract-market"::equals, take));
            assertNotEquals(accepted, adapter.act(mission, "procure", "A", host.fleet, "contract-market"::equals, deliver));
            assertEquals(accepted, adapter.act(mission, "procure", "B", host.fleet, "contract-market"::equals, deliver));
            host.offline.add("B");
            adapter.advance(mission, "procure");
            host.now += 150;
            assertNotEquals(accepted, adapter.act(mission, "procure", "C", host.fleet, "contract-market"::equals, take));
            assertTrue(transfers.pending("C").isEmpty());
            var debit = transfers.pending("B").get(0);
            transfers.acknowledge("B", debit.id(), "APPLIED");
            if (state == HostState.EXPIRED) mission.getData(ProcurementMission.Stage.TALK_TO_PERSON).elapsed = 60.01f;
            if (state == HostState.REPLACED_MARKET) host.registeredMarket = new Room().market;
            adapter.advance(mission, "procure");
            if (state != HostState.LAST_DAY) {
                var refund = transfers.pending("B").get(0);
                assertEquals("COMMODITY", refund.kind());
                assertEquals(10, refund.quantity());
                assertTrue(transfers.pending("A").isEmpty());
                assertTrue(transfers.pending("C").isEmpty());
                assertFalse(NativeProcurementHandoff.routedPayout(host.sector, mission));
                transfers.acknowledge("B", refund.id(), "APPLIED");
                adapter.advance(mission, "procure");
                assertTrue(transfers.pending("B").isEmpty());
                return;
            }
            assertTrue(NativeProcurementHandoff.routedPayout(host.sector, mission));
            assertEquals(300, transfers.pending("B").get(0).quantity());
            assertTrue(transfers.pending("A").isEmpty());
            assertFalse(issuer.contactMemory.getBoolean("$proCom_completed"));
            assertEquals(List.of(issuer.contact, "independent"), host.reputationRecipients);
            assertEquals(1, issuer.potentialContactChecks);
        } finally {
            Global.setFactory(beforeFactory);
            Global.setSettings(beforeSettings);
            Global.setSector(beforeSector);
        }
    }

    @Test
    void missingNativeMissionRejectsOldProbeAndRuinsButtonsForHostAndGuest() {
        var room = new Room();
        var effects = new CareerTransfers(room.save, "host");
        var entitlements = new CareerEntitlements(room.save, effects, new NativeJanusConclusion(room.sector));
        var missions = new NativeCareerMissions(room.sector, "host", actor -> true, () -> 0L, () -> 30L,
                effects, entitlements, (actor, market) -> true);
        var row = CareerBoard.Card.of("closed", 2, "学院任务", "", "", "", "已结束", "old", List.of());
        for (String actor : List.of("host", "A")) {
            assertEquals("任务执行权、探测器或附近敌情已变化", missions.execute(actor, row, CoopAcademyProbe.INSPECT));
            assertEquals("交付人、学院停靠或原生任务状态已变化", missions.execute(actor, row, CoopAcademyProbe.REPORT));
            assertEquals("遗迹或任务归属已变化", missions.execute(actor, row, "RECOVER_DATA"));
            assertEquals("通讯中继范围或交付权已变化", missions.execute(actor, row, "TRANSMIT_DATA"));
            assertTrue(effects.pending(actor).isEmpty());
        }
        assertTrue(CareerBoard.table(room.save, "owners").isEmpty());
    }

    private static void runDelivery(HostState state) throws Exception {
        runDelivery(state, false, false);
    }

    private static void runDelivery(HostState state, boolean remote, boolean bar) throws Exception {
        var beforeSector = Global.getSector();
        var beforeFactory = Global.getFactory();
        var beforeSettings = Global.getSettings();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            var host = new Room();
            var issuer = remote ? new Room("issuer-market", "issuer-contact") : host;
            Global.setSector(host.sector);
            var mission = register(host, issuer, remote, bar);

            var effects = new CareerTransfers(host.save, "host");
            var adapter = host.adapter(effects);
            assertEquals("已登记原生采购操作", adapter.act(mission, "procure", "host", host.fleet, m -> true, "PROCUREMENT_OFFER_HANDOFF"));
            if (!remote && !bar) {
                var table = CareerBoard.table(host.save, "nativeProcurementHandoffs");
                var oldRow = coop.net.CoopJson.parseObject(table.get("procure"));
                oldRow.remove("giver");
                oldRow.remove("bar");
                oldRow.remove("absentSince");
                table.put("procure", coop.compat.CoopNexCommandLedger.json(oldRow));
            }
            adapter = host.adapter(effects);
            assertEquals("已登记原生采购操作", adapter.act(mission, "procure", "A", host.fleet, m -> true, "PROCUREMENT_TAKE_HANDOFF"));
            assertTrue(adapter.choices(mission, "procure", "B", host.fleet, m -> true).isEmpty());
            assertTrue(NativeProcurementHandoff.blocksStock(host.sector, mission));
            assertTrue(adapter.choices(mission, "procure", "A", host.fleet, m -> false).stream()
                    .noneMatch(option -> option.id().equals("PROCUREMENT_DELIVER_HANDOFF")));
            if (remote) {
                assertTrue(adapter.choices(mission, "procure", "A", host.fleet, "issuer-market"::equals).stream()
                        .noneMatch(option -> option.id().equals("PROCUREMENT_DELIVER_HANDOFF")));
                issuer.contactMemory.unset("$proCom_ref");
                assertTrue(adapter.choices(mission, "procure", "A", host.fleet, "contract-market"::equals).isEmpty());
                issuer.contactMemory.set("$proCom_ref", mission);
            }
            assertEquals("已登记原生采购操作", adapter.act(mission, "procure", "A", host.fleet,
                    "contract-market"::equals, "PROCUREMENT_DELIVER_HANDOFF"));
            var debit = effects.pending("A").get(0);
            assertEquals(-10, debit.quantity());
            assertEquals("contract-market", debit.payload());
            assertTrue(effects.pending("B").isEmpty());

            var guest = new Room();
            Global.setSector(guest.sector);
            var guestEffects = new CareerTransfers(guest.save, "guest");
            guest.dockId = "other-market";
            assertEquals("REFUSED", guestEffects.apply("A", debit, guest.fleet));
            assertEquals(14f, guest.supplies);
            guest.dockId = "contract-market";
            assertEquals("REFUSED", guestEffects.apply("B", debit, guest.fleet));
            assertEquals("APPLIED", guestEffects.apply("A", debit, guest.fleet));
            guest.dockId = "other-market";
            assertEquals("APPLIED", new CareerTransfers(guest.save, "guest").apply("A", debit, guest.fleet));
            assertEquals(4f, guest.supplies);
            Global.setSector(host.sector);
            mission.getData(ProcurementMission.Stage.TALK_TO_PERSON).elapsed = state == HostState.EXPIRED ? 60.01f : 60f;
            if (state == HostState.REPLACED_MARKET) host.registeredMarket = new Room().market;
            if (state == HostState.TRANSFERRED_MARKET) host.market.setFactionId("hegemony");
            NativeCareerMissions scanner = null;
            if (state == HostState.REMOVED) {
                host.visibleMission = null;
                var entitlements = new CareerEntitlements(host.save, effects, new NativeJanusConclusion(host.sector));
                scanner = new NativeCareerMissions(host.sector, "host", actor -> true, () -> 0L, () -> 0L,
                        effects, entitlements, (actor, market) -> true);
                scanner.scan();
                assertEquals("procure", NativeCareerMissions.savedIdentity(host.sector, mission));
                assertEquals(List.of(debit), effects.pending("A"));
            }
            effects.acknowledge("A", debit.id(), "APPLIED");
            if (scanner != null) scanner.scan();
            else host.adapter(effects).advance(mission, "procure");
            var settlement = effects.pending("A").get(0);
            boolean refund = state != HostState.LAST_DAY && state != HostState.TRANSFERRED_MARKET;
            if (refund) {
                assertEquals("COMMODITY", settlement.kind());
                assertEquals(10, settlement.quantity());
                assertEquals(ProcurementMission.Stage.TALK_TO_PERSON, mission.getCurrentStage());
            } else {
                assertEquals("CREDITS", settlement.kind());
                assertEquals(300, settlement.quantity());
                assertEquals(ProcurementMission.Stage.COMPLETED, mission.getCurrentStage());
                assertTrue(mission.isEnding());
                if (remote) assertFalse(issuer.contactMemory.getBoolean("$proCom_completed"));
                assertEquals(List.of(issuer.contact, "independent"), host.reputationRecipients);
                assertEquals(bar ? 1 : 0, issuer.potentialContactChecks);
                host.save.remove(NativeCareerMissions.REFERENCES);
                assertTrue(NativeProcurementHandoff.routedPayout(host.sector, mission));
            }
            assertEquals(14f, host.supplies);
            assertEquals(0f, host.credits.get());
            Global.setSector(guest.sector);
            assertEquals("APPLIED", guestEffects.apply("A", settlement, guest.fleet));
            assertEquals("APPLIED", new CareerTransfers(guest.save, "guest").apply("A", settlement, guest.fleet));
            assertEquals(refund ? 14f : 4f, guest.supplies);
            assertEquals(refund ? 0f : 300f, guest.credits.get());
            effects.acknowledge("A", settlement.id(), "APPLIED");
            assertTrue(effects.pending("A").isEmpty());
            if (scanner != null) {
                Global.setSector(host.sector);
                scanner.scan();
                assertNull(NativeCareerMissions.savedIdentity(host.sector, mission));
                assertFalse(host.contactMemory.getBoolean("$proCom_completed"));
            }
        } finally {
            Global.setFactory(beforeFactory);
            Global.setSettings(beforeSettings);
            Global.setSector(beforeSector);
        }
    }

    private static ProcurementMission register(Room host, Room issuer, boolean remote, boolean bar) throws Exception {
        var mission = new ProcurementMission();
        host.visibleMission = mission;
        mission.setMissionId("proCom");
        set(BaseHubMission.class, mission, "currentStage", ProcurementMission.Stage.TALK_TO_PERSON);
        set(BaseHubMission.class, mission, "personOverride", issuer.contact);
        set(BaseHubMission.class, mission, "isBarEvent", bar);
        set(ProcurementMission.class, mission, "variation", remote ? ProcurementMission.Variation.REMOTE : ProcurementMission.Variation.LOCAL);
        set(ProcurementMission.class, mission, "deliveryMarket", host.market);
        set(ProcurementMission.class, mission, "deliveryContact", host.contact);
        set(ProcurementMission.class, mission, "commodityId", "supplies");
        set(ProcurementMission.class, mission, "quantity", 10);
        set(ProcurementMission.class, mission, "pricePerUnit", 30);
        mission.setTimeLimit(ProcurementMission.Stage.FAILED, 60, null);
        mission.setSuccessStage(ProcurementMission.Stage.COMPLETED);
        mission.setRepFactionChangesLow();
        mission.setRepPersonChangesMedium();
        if (bar) mission.setGiverIsPotentialContactOnSuccess();
        mission.setStageOnMemoryFlag(ProcurementMission.Stage.COMPLETED, host.contact, "$proCom_completed");
        issuer.contactMemory.set("$proCom_ref", mission);
        host.contactMemory.set("$proCom_ref", mission);
        host.contactMemory.set("$proCom_needsCommodity", true);
        host.save.put(NativeCareerMissions.REFERENCES, new LinkedHashMap<>(Map.of("procure", mission)));
        return mission;
    }

    private static final class Room {
        final Map<String, Object> save = new HashMap<>();
        final Set<String> offline = new HashSet<>();
        final List<Object> reputationRecipients = new ArrayList<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI contactMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI dockMemory = ApiProxies.memory(new HashMap<>(Map.of("$tradeMode", "OPEN")));
        final MutableValue credits = new MutableValue();
        ProcurementMission visibleMission;
        String dockId;
        String marketFaction = "independent";
        float supplies = 14;
        int potentialContactChecks;
        long now = 100L;

        NativeProcurementHandoff adapter(CareerTransfers transfers) {
            return new NativeProcurementHandoff(sector, "host", transfers, actor -> !offline.contains(actor), () -> now, () -> 50L);
        }

        Room() {
            this("contract-market", "contract-contact");
        }

        Room(String dockId, String contactId) {
            this.dockId = dockId;
            contact = api(PersonAPI.class, (m,a) -> switch (m) {
                case "getMarket" -> market;
                case "getId" -> contactId;
                case "getFaction" -> faction;
                case "getMemoryWithoutUpdate" -> contactMemory;
                default -> null;
            });
        }

        final LocationAPI location = api(LocationAPI.class, (m,a) -> null);
        final CargoAPI cargo = api(CargoAPI.class, (m,a) -> switch (m) {
            case "getCredits" -> credits;
            case "getCommodityQuantity" -> supplies;
            case "removeCommodity" -> { supplies -= (Float) a[1]; yield null; }
            case "addCommodity" -> { supplies += (Float) a[1]; yield null; }
            default -> null;
        });
        final CampaignFleetAPI fleet = api(CampaignFleetAPI.class, (m,a) -> switch (m) {
            case "isAlive" -> true;
            case "getCargo" -> cargo;
            case "getFleetData" -> api(FleetDataAPI.class, (n,b) -> null);
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final SectorEntityToken target = api(SectorEntityToken.class, this::target);
        final CommDirectoryAPI directory = api(CommDirectoryAPI.class, (m,a) ->
                m.equals("getEntryForPerson") ? api(CommDirectoryEntryAPI.class, (n,b) -> null) : null);
        final MarketAPI market = api(MarketAPI.class, (m,a) -> switch (m) {
            case "getId" -> dockId;
            case "getFactionId" -> marketFaction;
            case "setFactionId" -> { marketFaction = (String)a[0]; yield null; }
            case "isInEconomy" -> true;
            case "getPrimaryEntity" -> target;
            case "getCommDirectory" -> directory;
            default -> null;
        });
        MarketAPI registeredMarket = market;
        final FactionAPI faction = api(FactionAPI.class, (m,a) -> switch (m) {
            case "getId" -> "independent";
            case "isPlayerFaction" -> { potentialContactChecks++; yield true; }
            default -> null;
        });
        final PersonAPI contact;
        final Object plugin = Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class}, (o,m,a) -> null);
        final InteractionDialogAPI dialog = api(InteractionDialogAPI.class, (m,a) -> switch (m) {
            case "getPlugin" -> plugin;
            case "getInteractionTarget" -> target;
            default -> null;
        });
        final CampaignUIAPI ui = api(CampaignUIAPI.class, (m,a) -> m.equals("getCurrentInteractionDialog") ? dialog : null);
        final IntelManagerAPI intel = api(IntelManagerAPI.class, (m,a) -> switch (m) {
            case "hasIntel" -> visibleMission != null && visibleMission == a[0];
            case "getIntel" -> visibleMission == null || a != null && !((Class<?>) a[0]).isInstance(visibleMission)
                    ? List.of() : List.of(visibleMission);
            default -> null;
        });
        final SectorAPI sector = api(SectorAPI.class, (m,a) -> switch (m) {
            case "getCampaignUI" -> ui;
            case "getIntelManager" -> intel;
            case "getPlayerFleet" -> fleet;
            case "getMemoryWithoutUpdate" -> global;
            case "getPersistentData" -> save;
            case "getEconomy" -> api(EconomyAPI.class, (n,b) -> "getMarket".equals(n) && registeredMarket.getId().equals(b[0]) ? registeredMarket : null);
            case "adjustPlayerReputation" -> {
                reputationRecipients.add(a[1]);
                yield new ReputationActionResponsePlugin.ReputationAdjustmentResult(0f);
            }
            default -> null;
        });

        private Object target(String name, Object[] args) {
            return switch (name) {
                case "getMarket" -> market;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getMemoryWithoutUpdate" -> dockMemory;
                default -> null;
            };
        }
    }

    private static void set(Class<?> owner, Object object, String name, Object value) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (method.getName().equals("equals")) return self == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(self);
            Object value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}

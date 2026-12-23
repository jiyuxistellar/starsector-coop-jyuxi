package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.group.FGDurationAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIActionStage;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import coop.colony.CoopColonyProvenance;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.BRIBE;
import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.COMPLY;
import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.RESIST;
import static org.junit.jupiter.api.Assertions.*;

class InspectionOrdersTest {
    @Test
    void nativeCrisisStatusReportsCurrentRaidTargetTimeVisibleFleetsAndTerminalOutcome() throws Exception {
        var f = new Fixture();
        var visible = raidRoute("Visible Task Force", true);
        var hidden = raidRoute("Undetected Task Force", false);
        var routes = new RouteManager() {
            @Override public List<RouteData> getRoutesForSource(String source) {
                return source.equals("raid-current") ? List.of(visible, hidden) : List.of();
            }
        };
        setNativeField(f.nativeIntel, "sid", "raid-current");
        f.nativeIntel.stage(0);
        var approaching = NativeCrisisStatus.inspect(f.nativeIntel, routes);
        assertEquals("colony", approaching.market());
        assertTrue(approaching.detail().contains("远征阶段 1"));
        assertTrue(approaching.detail().contains("20 天"));
        assertTrue(approaching.detail().contains("Visible Task Force"));
        assertFalse(approaching.detail().contains("Undetected Task Force"));
        f.nativeIntel.stage(3);
        f.nativeIntel.setOutcome(HegemonyInspectionIntel.HegemonyInspectionOutcome.BRIBED);
        var resolved = NativeCrisisStatus.inspect(f.nativeIntel, routes);
        assertTrue(resolved.detail().contains("BRIBED"));
        assertFalse(resolved.detail().contains("预计抵达"));
    }

    @Test
    void stockFleetGroupReportsExplicitMarketsAndOnlyItsCurrentNativeTiming() throws Exception {
        var previous = Global.getSector();
        Global.setSector(proxy(SectorAPI.class, name -> null));
        try {
            var group = new GenericRaidFGI(null);
            var params = new FGRaidAction.FGRaidParams();
            params.allowedTargets.add(crisisMarket("alpha", "Alpha Colony"));
            var raid = new FGRaidAction(params, 9f);
            setNativeField(group, "raidAction", raid);
            group.addAction(new FGDurationAction(3.5f), "approach");
            group.addAction(raid, GenericRaidFGI.PAYLOAD_ACTION);
            group.setSpawnedFleets(true);

            var approaching = NativeCrisisStatus.inspect(group, null);
            assertEquals("alpha", approaching.market());
            assertTrue(approaching.detail().contains("目标市场 Alpha Colony"));
            assertTrue(approaching.detail().contains("预计抵达还需 4 天"));
            assertFalse(approaching.detail().contains("进攻阶段剩余"));

            group.getActions().remove(0);
            params.allowedTargets.add(crisisMarket("beta", "Beta Colony"));
            var attacking = NativeCrisisStatus.inspect(group, null);
            assertEquals("", attacking.market());
            assertTrue(attacking.detail().contains("目标市场 Alpha Colony"));
            assertTrue(attacking.detail().contains("目标市场 Beta Colony"));
            assertTrue(attacking.detail().contains("进攻阶段剩余 9 天"));
            assertFalse(attacking.detail().contains("预计抵达还需"));

            params.allowAnyHostileMarket = true;
            assertFalse(NativeCrisisStatus.inspect(group, null).detail().contains("目标市场"));
        } finally {
            Global.setSector(previous);
        }
    }

    private static MarketAPI crisisMarket(String id, String name) {
        return (MarketAPI) Proxy.newProxyInstance(MarketAPI.class.getClassLoader(), new Class<?>[]{MarketAPI.class},
                (market, method, args) -> switch (method.getName()) {
                    case "getId" -> id;
                    case "getName" -> name;
                    case "isInEconomy" -> true;
                    case "hashCode" -> System.identityHashCode(market);
                    case "equals" -> market == args[0];
                    default -> null;
                });
    }

    private static RouteManager.RouteData raidRoute(String name, boolean visible) {
        return new RouteManager.RouteData("raid-current", null, 1L, null) {
            @Override public CampaignFleetAPI getActiveFleet() {
                return proxy(CampaignFleetAPI.class, method -> switch (method) {
                    case "getName" -> name;
                    case "isAlive" -> true;
                    case "isVisibleToPlayerFleet" -> visible;
                    default -> null;
                });
            }
        };
    }

    @Test
    void concurrentVotingPersistsAndOnlyHostCanExecuteEachNativeOrder() throws Exception {
        var f = new Fixture();
        assertEquals("检查命令提议已记录", f.submit("A", "new", "PROPOSE_RESIST"));
        assertEquals(COMPLY, f.nativeIntel.getOrders());
        assertEquals("可用操作已变化，请刷新", f.submit("B", "guest-approve", "APPROVE"));
        var before = f.card("B");
        assertEquals("检查命令投票已记录", f.submit("A", "vote-a", "VOTE_YES"));
        assertEquals(before.revision(), f.card("B").revision());
        assertEquals("检查命令投票已记录", f.apply("B", "vote-b", before, "VOTE_NO"));

        f.players.put("C", "Late joiner");
        assertFalse(f.card("C").choices().stream().anyMatch(c -> c.id().startsWith("VOTE_")));
        var host = f.card("host");
        assertTrue(host.detail().contains("赞成 1 / 反对 1"));
        assertEquals("已下达命令", f.apply("host", "approve", host, "APPROVE"));
        assertEquals(RESIST, f.nativeIntel.getOrders());
        assertEquals(1, f.nativeIntel.changes);
        assertEquals(0, f.nativeIntel.getInvestedCredits());

        f.reload();
        assertEquals("已下达命令", f.apply("host", "approve", host, "APPROVE"));
        assertEquals(1, f.nativeIntel.changes);
        assertEquals("检查命令提议已记录", f.submit("A", "comply", "PROPOSE_COMPLY"));
        assertEquals("已下达命令", f.submit("host", "approve-comply", "APPROVE"));
        assertEquals(COMPLY, f.nativeIntel.getOrders());
        assertEquals(2, f.nativeIntel.changes);
    }

    @Test
    void provenGuestColonyOwnerHandlesItsOwnInspectionAndTheNativeResultSurvivesReload() throws Exception {
        var f = new Fixture();
        CoopColonyProvenance.record(f.market, "A");
        assertEquals("检查命令提议已记录", f.submit("A", "guest-proposal", "PROPOSE_RESIST"));
        assertEquals("检查命令投票已记录", f.submit("B", "other-vote", "VOTE_YES"));
        assertEquals("可用操作已变化，请刷新", f.submit("B", "other-approval", "APPROVE"));
        assertEquals("可用操作已变化，请刷新", f.submit("host", "host-approval", "APPROVE"));
        var ownerCard = f.card("A");
        assertEquals("colony", ownerCard.target());
        assertEquals("已下达命令", f.apply("A", "guest-approval", ownerCard, "APPROVE"));
        assertEquals(RESIST, f.nativeIntel.getOrders());
        assertEquals(0, f.nativeIntel.getInvestedCredits());
        assertEquals(1, f.nativeIntel.changes);
        f.reload();
        assertEquals("已下达命令", f.apply("A", "guest-approval", ownerCard, "APPROVE"));
        assertEquals(1, f.nativeIntel.changes);
        assertEquals("检查命令提议已记录", f.submit("A", "guest-comply", "PROPOSE_COMPLY"));
        assertEquals("已下达命令", f.submit("A", "guest-approve-comply", "APPROVE"));
        assertEquals(COMPLY, f.nativeIntel.getOrders());
        assertEquals(2, f.nativeIntel.changes);
    }

    @Test
    void ownershipTransferInvalidatesThePendingVoteAndAColdReadCannotReuseTheOldApproval() throws Exception {
        var f = new Fixture();
        CoopColonyProvenance.record(f.market, "A");
        f.submit("A", "old-proposal", "PROPOSE_RESIST");
        var old = f.card("A");
        CoopColonyProvenance.record(f.market, "B");
        f.reload();
        f.orders.advance(f.live);
        assertEquals("可用操作已变化，请刷新", f.apply("A", "late", old, "APPROVE"));
        assertEquals("可用操作已变化，请刷新", f.submit("B", "inherit", "APPROVE"));
        assertEquals(COMPLY, f.nativeIntel.getOrders());
        assertEquals("检查命令提议已记录", f.submit("B", "new-owner-proposal", "PROPOSE_RESIST"));
        assertEquals("已下达命令", f.submit("B", "new-owner-approval", "APPROVE"));
        assertEquals(RESIST, f.nativeIntel.getOrders());
        assertEquals(1, f.nativeIntel.changes);
    }

    @Test
    void lateApprovalCannotOverrideBribeArrivalOrColonyReplacement() throws Exception {
        for (String interruption : List.of("bribe", "arrival", "ownership", "replacement", "hostility", "stage", "end")) {
            var f = new Fixture();
            f.submit("A", "new", "PROPOSE_RESIST");
            var before = f.card("host");
            switch (interruption) {
                case "bribe" -> {
                    f.nativeIntel.changeFromNativeUi(BRIBE);
                    f.nativeIntel.setInvestedCredits(20_000);
                }
                case "arrival" -> f.nativeIntel.setEnteredSystem(true);
                case "ownership" -> f.playerOwned = false;
                case "replacement" -> f.market = f.market("colony");
                case "hostility" -> f.hostile = true;
                case "stage" -> f.nativeIntel.stage(1);
                case "end" -> f.live = Map.of();
            }
            f.orders.advance(f.live);
            assertEquals("可用操作已变化，请刷新", f.apply("host", "approve", before, "APPROVE"), interruption);
            var rows = CareerBoard.table(f.save, "inspectionProposals");
            assertTrue(rows.values().iterator().next().contains("\"state\":\"STALE\""), interruption);
            assertEquals(0, f.nativeIntel.changes, interruption);
            if (interruption.equals("bribe")) assertEquals(20_000, f.nativeIntel.getInvestedCredits());
        }
    }

    @Test
    void nativeOrderReadbackRecoversInterruptedApprovalWithoutReplaying() throws Exception {
        var f = new Fixture();
        f.submit("A", "new", "PROPOSE_RESIST");
        f.nativeIntel.afterNativeApply = () -> { throw new IllegalStateException("interrupted after setter"); };
        var prior = f.card("host");
        assertThrows(IllegalStateException.class, () -> f.apply("host", "approve", prior, "APPROVE"));
        f.reload();
        f.orders.advance(f.live);
        assertEquals("已下达命令", f.card("host").state());
        assertEquals(RESIST, f.nativeIntel.getOrders());
        assertEquals(1, f.nativeIntel.changes);
    }

    @Test
    void careerChannelRejectsWrongLeaseThenRoutesNativeProposalAndHostApproval() throws Exception {
        var marketFixture = new Fixture();
        var memory = proxy(MemoryAPI.class, name -> null);
        var market = marketFixture.market;
        var economy = proxy(EconomyAPI.class, name -> switch (name) {
            case "getMarket" -> market;
            case "getMarketsCopy" -> List.of(market);
            default -> null;
        });
        var engine = unsafe();
        var nativeIntel = (HegemonyInspectionIntel) engine.allocateInstance(HegemonyInspectionIntel.class);
        var action = (HIActionStage) engine.allocateInstance(HIActionStage.class);
        setNativeField(nativeIntel, "target", market);
        setNativeField(nativeIntel, "from", marketFixture.market("source"));
        setNativeField(nativeIntel, "action", action);
        setNativeField(nativeIntel, "faction", marketFixture.nativeIntel.getFaction());
        setNativeField(nativeIntel, "stages", java.util.Arrays.asList(null, null, null, action));
        setNativeField(nativeIntel, "failStage", -1);
        nativeIntel.setOrders(COMPLY);
        List<IntelInfoPlugin> entries = new ArrayList<>();
        entries.add(nativeIntel);
        var manager = (IntelManagerAPI) Proxy.newProxyInstance(IntelManagerAPI.class.getClassLoader(),
                new Class<?>[] {IntelManagerAPI.class}, (receiver, method, arguments) -> switch (method.getName()) {
                    case "getIntel" -> arguments == null ? List.copyOf(entries)
                            : entries.stream().filter(((Class<?>) arguments[0])::isInstance).toList();
                    case "addIntel" -> { entries.add((IntelInfoPlugin) arguments[0]); yield null; }
                    default -> null;
                });
        var sector = proxy(SectorAPI.class, name -> switch (name) {
            case "getEconomy" -> economy;
            case "getPersistentData" -> marketFixture.save;
            case "getIntelManager" -> manager;
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
        var session = new CoopSessionState();
        session.startHost("host");
        session.adoptLocalPlayerId("host");
        session.hostAcceptGuest(new CoopPlayerInfo("A", "Guest A"), 3);
        String sessionId = session.hostAcceptHandshakeForPeer("A");
        session.recordHostSeedLockOfferForPeer("A", 1, "seed", "fingerprint");
        assertTrue(session.confirmPeerSeedLock("A"));
        String lease = sessionId + "|" + session.peerRegistry().peerSessionId("A");
        var sequence = new AtomicLong();
        var network = proxy(CoopMessageTransport.class, name -> switch (name) {
            case "role" -> CoopConnectionRole.HOST;
            case "isPeerConnected", "sendToPeerIfConnected" -> true;
            case "nextSeq" -> sequence.incrementAndGet();
            default -> null;
        });
        var clock = new AtomicLong(10_000);
        var channel = new CareerChannel(network, session, () -> clock.addAndGet(2_000), () -> true, () -> sector);
        var previous = Global.getSector();
        Global.setSector(sector);
        try {
            channel.tick();
            var initial = nativeInspectionCard(channel);
            channel.handle(propose(initial, sessionId, "wrong", "invalid-lease"));
            assertTrue(CareerBoard.table(marketFixture.save, "inspectionProposals").isEmpty());
            channel.handle(propose(initial, sessionId, lease, "valid-lease"));
            assertEquals(1, CareerBoard.table(marketFixture.save, "inspectionProposals").size());
            channel.tick();
            var approval = nativeInspectionCard(channel);
            channel.request(approval, approval.choices().stream().filter(c -> c.id().equals("APPROVE")).findFirst().orElseThrow());
            assertEquals(RESIST, nativeIntel.getOrders());
        } finally {
            Global.setSector(previous);
        }
    }

    private static CoopMessages.Message propose(CareerBoard.Card card, String session, String lease, String request) {
        String payload = CoopNexCommandLedger.json(Map.of("kind", "ACT", "lease", lease, "request", request,
                "id", card.id(), "revision", card.revision(), "choice", "PROPOSE_RESIST"));
        return CoopMessages.career(session, 1, 1, payload).withSenderId("A");
    }

    private static CareerBoard.Card nativeInspectionCard(CareerChannel channel) {
        return channel.cards().stream().filter(c -> c.id().startsWith(InspectionOrders.CARD_PREFIX)).findFirst().orElseThrow();
    }

    private static void setNativeField(Object owner, String name, Object value) throws Exception {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(owner, value);
                return;
            } catch (NoSuchFieldException absent) {
                // Continue in the superclass.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static sun.misc.Unsafe unsafe() throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (sun.misc.Unsafe) field.get(null);
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, String> players = new LinkedHashMap<>(Map.of("host", "Host", "A", "A", "B", "B"));
        boolean playerOwned = true;
        boolean hostile;
        MarketAPI market = market("colony");
        final SectorAPI sector;
        final NativeInspection nativeIntel;
        Map<String, ?> live;
        InspectionOrders orders;
        CareerBoard board;

        Fixture() throws Exception {
            var economy = proxy(EconomyAPI.class, name -> name.equals("getMarket") ? market : null);
            var manager = proxy(IntelManagerAPI.class, name -> null);
            sector = proxy(SectorAPI.class, name -> switch (name) {
                case "getEconomy" -> economy;
                case "getPersistentData" -> save;
                case "getIntelManager" -> manager;
                default -> null;
            });
            var faction = proxy(FactionAPI.class, name -> switch (name) {
                case "getId" -> Factions.HEGEMONY;
                case "isHostileTo" -> hostile;
                default -> null;
            });
            var engine = unsafe();
            nativeIntel = (NativeInspection) engine.allocateInstance(NativeInspection.class);
            nativeIntel.initialize(market, market("source"), faction, (HIActionStage) engine.allocateInstance(HIActionStage.class));
            live = Map.of("raid1", nativeIntel);
            reload();
        }

        MarketAPI market(String id) {
            var system = proxy(StarSystemAPI.class, name -> null);
            var entity = proxy(SectorEntityToken.class, name -> name.equals("getId") ? id + "-entity" : null);
            var memory = ApiProxies.memory(new LinkedHashMap<>());
            return proxy(MarketAPI.class, name -> switch (name) {
                case "isInEconomy" -> true;
                case "isPlanetConditionMarketOnly" -> false;
                case "getId" -> id;
                case "getFactionId" -> Factions.PLAYER;
                case "getPrimaryEntity" -> entity;
                case "getStarSystem" -> system;
                case "isPlayerOwned" -> playerOwned;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
        }

        void reload() {
            orders = new InspectionOrders(sector, "host", () -> players);
            board = new CareerBoard(save, new CareerBoard.Actions() {
                public List<CareerBoard.Card> view(String player) { return orders.cards(player, live); }
                public String execute(String player, CareerBoard.Card card, String choice) {
                    return orders.act("raid1", player, choice, live.get("raid1"));
                }
            });
        }

        CareerBoard.Card card(String player) { return board.view(player).get(0); }
        String submit(String actor, String request, String choice) { return apply(actor, request, card(actor), choice); }
        String apply(String actor, String request, CareerBoard.Card card, String choice) {
            return board.apply(actor, request, card.id(), card.revision(), choice);
        }
    }

    private static final class NativeInspection extends HegemonyInspectionIntel {
        private int changes;
        private Runnable afterNativeApply;

        NativeInspection(MarketAPI from, MarketAPI target) { super(from, target, 20); }

        void initialize(MarketAPI market, MarketAPI origin, FactionAPI attacker, HIActionStage invasion) {
            target = market;
            from = origin;
            action = invasion;
            faction = attacker;
            orders = COMPLY;
            failStage = -1;
            stages = java.util.Arrays.asList(null, null, null, action);
        }

        @Override public void setOrders(AntiInspectionOrders choice) {
            super.setOrders(choice);
            changes++;
            if (afterNativeApply != null) afterNativeApply.run();
        }
        @Override public boolean isHidden() { return false; }
        @Override public float getETA() { return 20f; }
        void changeFromNativeUi(AntiInspectionOrders choice) { super.setOrders(choice); }
        void stage(int stage) { currentStage = stage; }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Function<String, Object> values) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            Object value = values.apply(method.getName());
            if (value == null && method.getReturnType() == boolean.class) return false;
            if (value == null && method.getReturnType() == int.class) return 0;
            if (value == null && method.getReturnType() == float.class) return 0f;
            if (value == null && method.getReturnType() == long.class) return 0L;
            return value;
        });
    }
}

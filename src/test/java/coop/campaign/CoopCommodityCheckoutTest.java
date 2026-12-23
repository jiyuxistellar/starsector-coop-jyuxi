package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopCommodityCheckoutTest {
    private final SectorAPI previousSector = Global.getSector();
    private final FactoryAPI previousFactory = Global.getFactory();

    @AfterEach void restore() {
        Global.setSector(previousSector);
        Global.setFactory(previousFactory);
    }

    @ParameterizedTest @ValueSource(strings = {Submarkets.SUBMARKET_OPEN, Submarkets.SUBMARKET_BLACK})
    void onlyOneWholeCheckoutFitsAndTheOtherBuyerRecoversTheOriginalNetOnReconnect(String shop) {
        var room = new Room(shop);
        var a = room.first;
        var b = room.second;
        var host = room.host;
        a.nativeTrade(Map.of("supplies",4f,"fuel",3f),Map.of(),-100f);
        b.nativeTrade(Map.of("supplies",2f,"fuel",1f),Map.of("ore",3f),-70f);
        room.forward(a,host);
        room.forward(b,host);
        var replies = host.net.take();
        room.deliver(firstTo(replies,a),a);
        assertEquals(Map.of("supplies",1f,"fuel",4f,"ore",10f), host.world.shelf.amounts);
        assertEquals(400f,a.world.hold.wallet.get());
        assertEquals(430f,b.world.hold.wallet.get());
        assertEquals(2f,b.world.hold.amounts.get("supplies"));
        assertEquals(17f,b.world.hold.amounts.get("ore"));

        // The second request lost the answer while disconnected. Both endpoints rebuild their
        // controllers from the same saved market and player receipts before retrying the checkout.
        room.host = host.reload();
        room.second = b.reload();
        host = room.host;
        b = room.second;
        Global.setSector(b.world.sector);
        b.rep.tickMarketSyncGate();
        room.forward(b,host);
        var reopened = firstTo(host.net.take(),b);
        room.deliver(reopened,b);
        room.deliver(reopened,b);
        assertEquals(Map.of("supplies",0f,"fuel",0f,"ore",20f),b.world.hold.amounts);
        assertEquals(500f,b.world.hold.wallet.get());
        assertEquals(Map.of("supplies",1f,"fuel",4f,"ore",10f),host.world.shelf.amounts);
        Global.setSector(b.world.sector);
        b.rep.tickMarketSyncGate();
        assertTrue(b.net.take().isEmpty());

        b.rep.onPlayerOpenedMarket(b.world.market,false);
        room.forward(b,host);
        room.deliver(firstTo(host.net.take(),b),b);
        assertEquals(host.world.shelf.amounts,b.world.shelf.amounts);
        assertEquals(500f,b.world.hold.wallet.get());

        b.nativeTrade(Map.of(),Map.of("ore",4f),80f);
        room.forward(b,host);
        room.deliver(firstTo(host.net.take(),b),b);
        b.nativeTrade(Map.of("supplies",1f),Map.of("ore",1f),10f);
        room.forward(b,host);
        room.deliver(firstTo(host.net.take(),b),b);
        a.nativeTrade(Map.of(),Map.of("fuel",1f),25f);
        room.forward(a,host);
        room.deliver(firstTo(host.net.take(),a),a);
        assertEquals(Map.of("supplies",0f,"fuel",5f,"ore",15f),host.world.shelf.amounts);
        assertEquals(590f,b.world.hold.wallet.get());
        assertEquals(425f,a.world.hold.wallet.get());
    }

    @ParameterizedTest @ValueSource(strings = {Submarkets.SUBMARKET_OPEN, Submarkets.SUBMARKET_BLACK})
    void oneNativeStockWriteFailingRestoresEveryOtherCommodityAndTheWholeGuestDebit(String shop) {
        var room = new Room(shop);
        var a = room.first;
        var host = room.host;
        host.world.shelf.limitSupplyRemoval = 1f;
        a.nativeTrade(Map.of("supplies",4f,"fuel",3f),Map.of("ore",6f),-70f);
        room.forward(a,host);
        var failure = firstTo(host.net.take(),a);
        room.deliver(failure,a);
        room.deliver(failure,a);
        assertEquals(Map.of("supplies",5f,"fuel",7f,"ore",10f),host.world.shelf.amounts);
        assertEquals(Map.of("supplies",0f,"fuel",0f,"ore",20f),a.world.hold.amounts);
        assertEquals(500f,a.world.hold.wallet.get());
    }

    private static ColonyRecoveryFixtures298.Wire firstTo(List<ColonyRecoveryFixtures298.Wire> messages, End end) {
        return messages.stream().filter(wire -> end.session.localPlayerId().equals(wire.to())).findFirst().orElseThrow();
    }

    static final class Room {
        End host;
        final End first;
        End second;

        Room(String shop) {
            Global.setFactory(proxy(FactoryAPI.class,(m,a) -> "createCargo".equals(m) ? cargoStacks(Map.of()) : null));
            var authority = new CoopSessionState(coop.testing.TestSessions.sequencedIds("lobby","H","session"));
            authority.startHost("H");
            host = new End(authority,new World(shop));
            first = join(host,"A",shop);
            second = join(host,"B",shop);
            authority.recordSeedLock(71,"seed","world");
        }

        private static End join(End host, String actor, String shop) {
            var guest = new CoopSessionState(() -> actor);
            guest.startGuest(actor);
            host.session.hostAcceptGuest(new CoopPlayerInfo(actor,actor),3);
            String sessionId = host.session.hostAcceptHandshakeForPeer(actor);
            var peer = host.session.peerRegistry().find(actor).orElseThrow();
            host.session.peerRegistry().recordSeedLock(actor,71,"seed","world");
            guest.guestAcceptLobby(host.session.provisionalLobbyId(),new CoopPlayerInfo("H","H"));
            guest.guestAcceptHandshake(sessionId,peer.peerSessionId());
            guest.recordSeedLock(71,"seed","world");
            var end = new End(guest,new World(shop));
            host.net.connectedPeerIds.add(actor);
            end.net.connectedPeerIds.add("H");
            return end;
        }

        void forward(End from, End to) {
            var messages = from.net.take();
            assertEquals(1,messages.size());
            deliver(messages.get(0),to);
        }

        void deliver(ColonyRecoveryFixtures298.Wire wire, End to) {
            Global.setSector(to.world.sector);
            to.rep.handle(wire.message());
        }
    }

    static final class End {
        final CoopSessionState session;
        final World world;
        final ColonyRecoveryFixtures298.Transport net;
        final CoopCampaignReplicator rep;

        End(CoopSessionState session, World world) {
            this.session = session;
            this.world = world;
            var role = "H".equals(session.localPlayerId()) ? CoopConnectionRole.HOST : CoopConnectionRole.GUEST;
            net = new ColonyRecoveryFixtures298.Transport(role,session.localPlayerId(),2);
            rep = new CoopCampaignReplicator(net,session,() -> 15000L);
        }

        End reload() {
            var restored = new End(session,world);
            restored.net.connectedPeerIds.addAll(net.connectedPeerIds);
            return restored;
        }

        void nativeTrade(Map<String,Float> bought, Map<String,Float> sold, float creditDelta) {
            Global.setSector(world.sector);
            bought.forEach((id,quantity) -> {
                world.shelf.subtract(id,quantity);
                world.hold.add(id,quantity);
            });
            sold.forEach((id,quantity) -> {
                world.shelf.add(id,quantity);
                world.hold.subtract(id,quantity);
            });
            world.hold.wallet.add(creditDelta);
            var sale = new PlayerMarketTransaction(world.market,world.shop,null);
            sale.setBought(cargoStacks(bought));
            sale.setSold(cargoStacks(sold));
            sale.setCreditValue(creditDelta);
            rep.onPlayerMarketTransaction(sale);
        }
    }

    private static CargoAPI cargoStacks(Map<String,Float> amounts) {
        var stacks = amounts.entrySet().stream().map(row -> proxy(CargoStackAPI.class,(m,a) -> switch (m) {
            case "isCommodityStack" -> true;
            case "getCommodityId" -> row.getKey();
            case "getSize" -> row.getValue();
            default -> null;
        })).toList();
        return proxy(CargoAPI.class,(m,a) -> "getStacksCopy".equals(m) ? stacks : null);
    }

    static final class World {
        final Stock shelf = new Stock(Map.of("supplies",5f,"fuel",7f,"ore",10f));
        final Stock hold = new Stock(Map.of("supplies",0f,"fuel",0f,"ore",20f));
        final Map<String,Object> save = new LinkedHashMap<>();
        final SubmarketAPI shop;
        final MarketAPI market;
        final SectorAPI sector;

        World(String shopId) {
            var port = proxy(SectorEntityToken.class,(m,a) -> "getId".equals(m) ? "test-port" : null);
            shop = proxy(SubmarketAPI.class,(m,a) -> switch (m) {
                case "getSpecId" -> shopId;
                case "getCargo","getCargoNullOk" -> shelf.cargo;
                default -> null;
            });
            market = proxy(MarketAPI.class,(m,a) -> switch (m) {
                case "getId" -> "test-market";
                case "getPrimaryEntity" -> port;
                case "isInEconomy" -> true;
                case "hasSubmarket" -> shopId.equals(a[0]);
                case "getSubmarket" -> shopId.equals(a[0]) ? shop : null;
                case "getSubmarketsCopy" -> List.of(shop);
                default -> null;
            });
            var economy = proxy(EconomyAPI.class,(m,a) -> "getMarket".equals(m) && "test-market".equals(a[0]) ? market : null);
            var player = proxy(CampaignFleetAPI.class,(m,a) -> "getCargo".equals(m) ? hold.cargo : null);
            sector = proxy(SectorAPI.class,(m,a) -> switch (m) {
                case "getEconomy" -> economy;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> player;
                default -> null;
            });
        }
    }

    static final class Stock {
        final Map<String,Float> amounts = new LinkedHashMap<>();
        final MutableValue wallet = new MutableValue(500f);
        float limitSupplyRemoval = Float.MAX_VALUE;
        final CargoAPI cargo = proxy(CargoAPI.class,(m,a) -> switch (m) {
            case "getCredits" -> wallet;
            case "getStacksCopy" -> cargoStacks(amounts).getStacksCopy();
            case "getCommodityQuantity" -> amounts.getOrDefault(a[0],0f);
            case "addCommodity" -> { add((String)a[0],(float)a[1]); yield null; }
            case "removeCommodity" -> { subtract((String)a[0],(float)a[1]); yield null; }
            default -> null;
        });

        Stock(Map<String,Float> amounts) { this.amounts.putAll(amounts); }
        void add(String id, float quantity) { amounts.merge(id,quantity,Float::sum); }
        void subtract(String id, float quantity) {
            add(id,-Math.min(quantity,"supplies".equals(id) ? limitSupplyRemoval : Float.MAX_VALUE));
        }
    }
}

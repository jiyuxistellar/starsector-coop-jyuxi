package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.MilitarySubmarketPlugin;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.TestSessions;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopMilitarySupplyCheckoutTest {
    private static final String PORT = "station";
    private static final String SHOP = Submarkets.GENERIC_MILITARY;
    private static final String SUPPLIES = Commodities.SUPPLIES;
    private static final String MARINES = Commodities.MARINES;
    private final SectorAPI oldSector = Global.getSector();
    private final SettingsAPI oldSettings = Global.getSettings();
    private final FactoryAPI oldFactory = Global.getFactory();

    @AfterEach
    void restoreGlobals() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
    }

    @Test
    void samePortFiltersEachGuestsShelfAndResignationSurvivesLostReplyAndNewLease() throws Exception {
        var config = new JSONObject(Map.of("builtInFactions", new JSONArray(), "natoAlphabet", new JSONArray()));
        var allianceNames = new JSONObject("{\"namesByAlignment\":{},\"prefixes\":{\"common\":[]},\"staticNames\":{}}");
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getMergedJSONForMod" -> "exerelin_config.json".equals(args[0]) ? config : allianceNames;
            case "getMergedSpreadsheetDataForMod" -> new JSONArray();
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (method, args) ->
                method.equals("createCargo") ? new Stock(Map.of()).cargo : null));
        var room = new Room();
        var a = room.join("A", new World());
        var b = room.join("B", new World());
        room.host.session.recordSeedLock(71, "seed", "world");
        room.host.world.commission("A", "navy");
        room.host.world.commission("B", "other");

        room.dock(a);
        assertEquals(12f, a.world.shelf.get(SUPPLIES));
        assertEquals(6f, a.world.shelf.get(MARINES));
        room.leave(a);
        room.dock(b);
        assertEquals(12f, b.world.shelf.get(SUPPLIES));
        assertEquals(0f, b.world.shelf.get(MARINES));
        room.settle(b, b.confirm(Map.of(SUPPLIES, 2f), -20f));
        assertEquals(2f, b.world.hold.get(SUPPLIES));
        assertEquals(480f, b.world.hold.wallet.get());
        room.leave(b);

        room.dock(a);
        room.settle(a, a.confirm(Map.of(SUPPLIES, 3f, MARINES, 2f), -50f));
        assertEquals(450f, a.world.hold.wallet.get());
        assertEquals(7f, room.host.world.shelf.get(SUPPLIES));
        assertEquals(4f, room.host.world.shelf.get(MARINES));
        assertEquals(7f, b.world.shelf.get(SUPPLIES));
        assertEquals(0f, b.world.shelf.get(MARINES));

        // The last native checkout was still in flight when this commission ended.
        var inFlight = a.confirm(Map.of(SUPPLIES, 1f, MARINES, 1f), -25f);
        room.host.world.resign("A");
        room.host.receive(inFlight);
        var lostReply = room.host.net.take();
        assertEquals(1, lostReply.size());
        assertEquals("A", lostReply.get(0).to());
        assertEquals(7f, room.host.world.shelf.get(SUPPLIES));
        assertEquals(4f, room.host.world.shelf.get(MARINES));
        String oldLease = room.host.session.peerRegistry().find("A").orElseThrow().peerSessionId();
        assertTrue(room.host.session.removePeer("A"));
        room.host = room.host.reload();
        a = room.join("A", a.world);
        assertNotEquals(oldLease, room.host.session.peerRegistry().find("A").orElseThrow().peerSessionId());
        a.use();
        a.rep.tickMarketSyncGate();
        room.settle(a, a.onlySend());
        assertEquals(450f, a.world.hold.wallet.get());
        assertEquals(3f, a.world.hold.get(SUPPLIES));
        assertEquals(2f, a.world.hold.get(MARINES));
        assertEquals("other", coop.career.PersonalCommissions.forPlayer(room.host.world.sector, "B"));

        room.dock(a);
        assertEquals(7f, a.world.shelf.get(SUPPLIES));
        assertEquals(0f, a.world.shelf.get(MARINES));
        room.leave(a);
        room.dock(b);
        assertEquals(7f, b.world.shelf.get(SUPPLIES));
        assertEquals(0f, b.world.shelf.get(MARINES));
        room.settle(b, b.confirm(Map.of(SUPPLIES, 1f), -10f));
        assertEquals(3f, b.world.hold.get(SUPPLIES));
        assertEquals(470f, b.world.hold.wallet.get());
        assertEquals(6f, room.host.world.shelf.get(SUPPLIES));
        assertEquals(4f, room.host.world.shelf.get(MARINES));
    }

    private static final class Room {
        final Map<String, End> guests = new LinkedHashMap<>();
        End host;

        Room() throws Exception {
            var session = new CoopSessionState(TestSessions.sequencedIds("lobby", "host", "room",
                    "lease-a", "lease-b", "lease-a-after"));
            session.startHost("Host");
            session.adoptLocalPlayerId("host");
            host = new End(session, new World(), CoopConnectionRole.HOST);
        }

        End join(String actor, World world) {
            var session = new CoopSessionState(() -> actor);
            session.startGuest(actor);
            host.session.hostAcceptGuest(new CoopPlayerInfo(actor, actor), 2);
            String room = host.session.hostAcceptHandshakeForPeer(actor);
            var lease = host.session.peerRegistry().find(actor).orElseThrow().peerSessionId();
            host.session.peerRegistry().recordSeedLock(actor, 71, "seed", "world");
            session.guestAcceptLobby(host.session.provisionalLobbyId(), new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake(room, lease);
            session.recordSeedLock(71, "seed", "world");
            var guest = new End(session, world, CoopConnectionRole.GUEST);
            host.net.connectedPeerIds.add(actor);
            guest.net.connectedPeerIds.add("host");
            guests.put(actor, guest);
            return guest;
        }

        void dock(End guest) {
            guest.use();
            guest.rep.onPlayerOpenedMarket(guest.world.market, false);
            settle(guest, guest.onlySend());
        }

        void leave(End guest) {
            guest.use();
            guest.rep.onPlayerClosedMarket(guest.world.market);
        }

        void settle(End guest, CoopMessages.Message request) {
            host.receive(request);
            var replies = host.net.take();
            assertEquals(1, replies.stream().filter(wire -> guest.net.local.equals(wire.to())).count());
            for (var reply : replies) guests.get(reply.to()).receive(reply.message());
        }
    }

    private static final class End {
        final CoopSessionState session;
        final World world;
        final ColonyRecoveryFixtures298.Transport net;
        final CoopCampaignReplicator rep;

        End(CoopSessionState session, World world, CoopConnectionRole role) {
            this.session = session;
            this.world = world;
            net = new ColonyRecoveryFixtures298.Transport(role, session.localPlayerId(), 2);
            rep = new CoopCampaignReplicator(net, session, () -> 15000L);
        }

        End reload() {
            var end = new End(session, world, net.role());
            end.net.connectedPeerIds.addAll(net.connectedPeerIds);
            return end;
        }

        void use() {
            Global.setSector(world.sector);
        }

        void receive(CoopMessages.Message message) {
            use();
            rep.handle(message);
        }

        CoopMessages.Message onlySend() {
            var sent = net.take();
            assertEquals(1, sent.size());
            return sent.get(0).message();
        }

        CoopMessages.Message confirm(Map<String, Float> bought, float credits) {
            use();
            bought.forEach((id, quantity) -> {
                world.shelf.add(id, -quantity);
                world.hold.add(id, quantity);
            });
            world.hold.wallet.add(credits);
            var transaction = new PlayerMarketTransaction(world.market, world.shop, null);
            transaction.setBought(new Stock(bought).cargo);
            transaction.setCreditValue(credits);
            rep.onPlayerMarketTransaction(transaction);
            return onlySend();
        }
    }

    private static final class World {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, String> commissions = new LinkedHashMap<>();
        final Stock shelf = new Stock(Map.of(SUPPLIES, 12f, MARINES, 6f));
        final Stock hold = new Stock(Map.of());
        final SubmarketAPI shop;
        final MarketAPI market;
        final SectorAPI sector;

        World() throws Exception {
            save.put("coop.career.commissions.v1", commissions);
            var player = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.PLAYER : null);
            var navy = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "navy";
                case "getRelationshipLevel" -> RepLevel.COOPERATIVE;
                case "getCustomBoolean" -> Factions.CUSTOM_OFFERS_COMMISSIONS.equals(args[0]);
                default -> null;
            });
            var tag = proxy(CommoditySpecAPI.class, (method, args) ->
                    method.equals("getTags") ? java.util.Set.of(Commodities.TAG_MILITARY) : null);
            var port = proxy(SectorEntityToken.class, (method, args) -> method.equals("getId") ? PORT : null);
            SubmarketAPI[] marketShop = {null};
            market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> PORT;
                case "getPrimaryEntity" -> port;
                case "getFaction" -> navy;
                case "isInEconomy" -> true;
                case "hasSubmarket" -> SHOP.equals(args[0]);
                case "getSubmarket" -> SHOP.equals(args[0]) ? marketShop[0] : null;
                case "getSubmarketsCopy" -> List.of(marketShop[0]);
                case "getCommoditiesCopy" -> List.of();
                case "getCommodityData" -> proxy(CommodityOnMarketAPI.class, (query, values) -> switch (query) {
                    case "getCommodity" -> tag;
                    case "isPersonnel" -> MARINES.equals(args[0]);
                    default -> null;
                });
                default -> null;
            });
            var nativePolicy = nativeMilitaryPlugin();
            shop = marketShop[0] = proxy(SubmarketAPI.class, (method, args) -> switch (method) {
                case "getSpecId" -> SHOP;
                case "getFaction" -> navy;
                case "getMarket" -> market;
                case "getPlugin" -> nativePolicy;
                case "getCargo", "getCargoNullOk" -> shelf.cargo;
                default -> null;
            });
            nativePolicy.init(shop);
            nativePolicy.setCargo(shelf.cargo);
            nativePolicy.setSinceSWUpdate(0);
            var economy = proxy(EconomyAPI.class, (method, args) ->
                    method.equals("getMarket") && PORT.equals(args[0]) ? market : null);
            var fleet = proxy(CampaignFleetAPI.class, (method, args) -> method.equals("getCargo") ? hold.cargo : null);
            var clock = proxy(CampaignClockAPI.class, (method, args) -> null);
            var memory = ApiProxies.memory(new LinkedHashMap<>());
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getFaction" -> Factions.PLAYER.equals(args[0]) ? player : "navy".equals(args[0]) ? navy : null;
                case "getPlayerFaction" -> player;
                case "getEconomy" -> economy;
                case "getClock" -> clock;
                case "getPlayerFleet" -> fleet;
                case "getMemoryWithoutUpdate" -> memory;
                case "getPersistentData" -> save;
                default -> null;
            });
        }

        void commission(String player, String faction) {
            commissions.put(player, CoopNexCommandLedger.json(Map.of("player", player, "faction", faction)));
        }

        void resign(String player) {
            commissions.remove(player);
        }

        private static MilitarySubmarketPlugin nativeMilitaryPlugin() throws ReflectiveOperationException {
            try {
                return (MilitarySubmarketPlugin) Class.forName("exerelin.campaign.submarkets.Nex_MilitarySubmarketPlugin")
                        .getConstructor().newInstance();
            } catch (ClassNotFoundException vanilla) {
                return new MilitarySubmarketPlugin();
            }
        }
    }

    private static final class Stock {
        final Map<String, Float> quantities = new LinkedHashMap<>();
        final MutableValue wallet = new MutableValue(500f);
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getCredits" -> wallet;
            case "getCommodityQuantity" -> get((String) args[0]);
            case "getStacksCopy" -> quantities.entrySet().stream().filter(row -> row.getValue() > 0)
                    .map(row -> proxy(CargoStackAPI.class, (query, values) -> switch (query) {
                        case "isCommodityStack" -> true;
                        case "getCommodityId", "getData" -> row.getKey();
                        case "getSize" -> row.getValue();
                        default -> null;
                    })).toList();
            case "addCommodity" -> { add((String) args[0], (float) args[1]); yield null; }
            case "removeCommodity" -> { add((String) args[0], -(float) args[1]); yield null; }
            default -> null;
        });

        Stock(Map<String, Float> quantities) {
            this.quantities.putAll(quantities);
        }

        float get(String id) {
            return quantities.getOrDefault(id, 0f);
        }

        void add(String id, float amount) {
            quantities.merge(id, amount, Float::sum);
        }
    }
}

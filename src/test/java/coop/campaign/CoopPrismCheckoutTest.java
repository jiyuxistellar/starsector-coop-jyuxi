package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopNexMarketCompat;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.TestSessions;
import exerelin.campaign.submarkets.PrismMarket;
import exerelin.utilities.NexConfig;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopPrismCheckoutTest {
    private static final String SHOP = CoopNexMarketCompat.PRISM_ID;
    private static final String WING = "coop_rare_wing";
    private static final String HULL = "coop_rare_hull";
    private static final String WEAPON = "coop_rare_weapon";
    private static final String NEW_WING = "coop_next_wing";

    @Test void competingNativePrismCheckoutsRefundTheLosingBatchAndPreserveNextMonthsShelf() throws Exception {
        var priorSector = Global.getSector();
        var priorSettings = Global.getSettings();
        var priorFactory = Global.getFactory();
        var nativeEntries = new JSONArray().put(new JSONObject().put("id", WING))
                .put(new JSONObject().put("id", HULL)).put(new JSONObject().put("id", NEW_WING));
        var config = new JSONObject("{\"builtInFactions\":[\"neutral\"],\"MagicLib\":{\"bounty_board_enabled\":false}}");
        Global.setSettings(proxy(SettingsAPI.class,(method,args) -> switch (method) {
            case "getColor" -> Color.WHITE;
            case "getAllFighterWingSpecs" -> List.of();
            case "getMergedJSON", "getMergedJSONForMod", "loadJSON" -> config;
            case "getMergedSpreadsheetDataForMod" -> PrismMarket.IBB_FILE.equals(args[1]) ? nativeEntries : new JSONArray();
            case "getModManager" -> proxy(ModManagerAPI.class,(m,a) -> null);
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class,(method,args) -> "createCargo".equals(method) ? new Stock().cargo : null));
        int ships = NexConfig.prismNumShips, bosses = NexConfig.prismNumBossShips;
        boolean renew = NexConfig.prismRenewBossShips;
        try {
            NexConfig.prismNumShips = 0;
            NexConfig.prismNumBossShips = 3;
            NexConfig.prismRenewBossShips = false;
            var state = new CoopSessionState(TestSessions.sequencedIds("lobby","H","session"));
            state.startHost("Host");
            var host = new End(state,new Port("listing"));
            var a = join(host,"A");
            var b = join(host,"B");
            state.recordSeedLock(11,"seed","world");
            a.buy(true,false,WING,-250f);
            b.buy(true,true,WING,-270f);
            var first = onlyRequest(a,host);
            var accepted = host.net.take();
            deliverTo(accepted,a);
            deliverTo(accepted,b);
            assertEquals(List.of(HULL,WING),history(host));
            assertEquals(1,host.port.shelf.weapons.get(WEAPON));
            assertEquals(0,host.port.shelf.fighters.get(WING));
            assertTrue(host.port.shelf.ships.isEmpty());
            onlyRequest(b,host);
            host.net.take(); // The first refund reply is lost before B reconnects.

            host = host.reload();
            b = b.reload();
            b.select();
            b.rep.tickMarketSyncGate();
            onlyRequest(b,host);
            var refund = host.net.take();
            deliverTo(refund,b);
            deliverTo(refund,b);
            assertEquals(500f,b.port.hold.wallet.get());
            assertEquals(0,b.port.hold.fighters.get(WING));
            assertEquals(0,b.port.hold.weapons.get(WEAPON));
            assertTrue(b.port.hold.ships.isEmpty());
            assertEquals(List.of(HULL,WING),history(b));
            assertEquals(250f,a.port.hold.wallet.get());
            assertEquals(1,a.port.hold.ships.size());
            assertEquals(1,a.port.hold.fighters.get(WING));
            assertEquals(1,receipts(a).size());
            assertTrue(receipts(a).get(0).contains("\"kind\":\"FIGHTER_CHIP\""));
            assertTrue(receipts(b).isEmpty());

            host.select();
            host.rep.handle(first.message());
            host.net.take();
            host.port.prism.setSinceLastCargoUpdate(31f);
            host.port.prism.updateCargoPrePlayerInteraction();
            assertEquals(0,host.port.shelf.fighters.get(WING));
            assertTrue(host.port.shelf.ships.isEmpty());
            assertEquals(1,host.port.shelf.fighters.get(NEW_WING));
            assertEquals(List.of(HULL,WING),history(host));
        } finally {
            NexConfig.prismNumShips = ships;
            NexConfig.prismNumBossShips = bosses;
            NexConfig.prismRenewBossShips = renew;
            Global.setFactory(priorFactory);
            Global.setSettings(priorSettings);
            Global.setSector(priorSector);
        }
    }

    private static List<String> history(End end) {
        return CoopNexMarketCompat.decodeHistory(CoopNexMarketCompat.captureHistory(end.port.market));
    }

    private static List<String> receipts(End end) {
        return end.port.save.values().stream().filter(Map.class::isInstance).map(Map.class::cast)
                .flatMap(map -> ((Map<?,?>)map).values().stream()).filter(String.class::isInstance)
                .map(String.class::cast).filter(row -> row.contains("\"source\":\"MARKET\"")).toList();
    }

    private static ColonyRecoveryFixtures298.Wire onlyRequest(End from,End host) {
        var requests = from.net.take();
        assertEquals(1,requests.size());
        var wire = requests.get(0);
        assertEquals("COMMODITY_CHECKOUT",CoopMessages.payload(wire.message()).requiredString("kind"));
        host.select();
        host.rep.handle(wire.message());
        return wire;
    }

    private static void deliverTo(List<ColonyRecoveryFixtures298.Wire> wires,End who) {
        who.select();
        wires.stream().filter(wire -> who.state.localPlayerId().equals(wire.to())).forEach(wire -> who.rep.handle(wire.message()));
    }

    private static End join(End host,String actor) {
        var state = new CoopSessionState(() -> actor);
        state.startGuest(actor);
        host.state.hostAcceptGuest(new CoopPlayerInfo(actor,actor),2);
        var session = host.state.hostAcceptHandshakeForPeer(actor);
        var peer = host.state.peerRegistry().find(actor).orElseThrow();
        host.state.peerRegistry().recordSeedLock(actor,11,"seed","world");
        state.guestAcceptLobby(host.state.provisionalLobbyId(),new CoopPlayerInfo("H","Host"));
        state.guestAcceptHandshake(session,peer.peerSessionId());
        state.recordSeedLock(11,"seed","world");
        var end = new End(state,new Port(CoopMemberIds.wireId("H","listing")));
        host.net.connectedPeerIds.add(actor);
        end.net.connectedPeerIds.add("H");
        return end;
    }

    private record End(CoopSessionState state, Port port, ColonyRecoveryFixtures298.Transport net, CoopCampaignReplicator rep) {
        End(CoopSessionState state,Port port) {
            this(state,port,new ColonyRecoveryFixtures298.Transport("H".equals(state.localPlayerId())
                    ? CoopConnectionRole.HOST : CoopConnectionRole.GUEST,state.localPlayerId(),2));
        }

        private End(CoopSessionState state,Port port,ColonyRecoveryFixtures298.Transport net) {
            this(state,port,net,new CoopCampaignReplicator(net,state,() -> 15_000L));
        }

        void select() { Global.setSector(port.sector); }

        End reload() {
            var fresh = new End(state,port);
            fresh.net.connectedPeerIds.addAll(net.connectedPeerIds);
            return fresh;
        }

        void buy(boolean ship,boolean weapon,String wing,float fee) {
            select();
            var sale = new PlayerMarketTransaction(port.market,port.shop,null);
            var bought = new Stock();
            if (ship) {
                var vessel = port.shelf.ships.remove(0);
                port.hold.ships.add(vessel);
                sale.getShipsBought().add(new PlayerMarketTransaction.ShipSaleInfo(vessel,200f));
            }
            if (wing != null) {
                port.shelf.fighters.merge(wing,-1,Integer::sum);
                port.hold.fighters.merge(wing,1,Integer::sum);
                bought.fighters.put(wing,1);
            }
            if (weapon) {
                port.shelf.weapons.merge(WEAPON,-1,Integer::sum);
                port.hold.weapons.merge(WEAPON,1,Integer::sum);
                bought.weapons.put(WEAPON,1);
            }
            port.hold.wallet.add(fee);
            sale.setBought(bought.cargo);
            sale.setCreditValue(fee);
            port.prism.reportPlayerMarketTransaction(sale);
            rep.onPlayerMarketTransaction(sale);
        }
    }

    private static final class Port {
        final Map<String,Object> save = new LinkedHashMap<>();
        final Stock shelf = new Stock();
        final Stock hold = new Stock();
        final PrismMarket prism = new PrismMarket();
        final MarketAPI market;
        final SubmarketAPI shop;
        final SectorAPI sector;

        Port(String memberId) {
            shelf.fighters.put(WING,1);
            shelf.weapons.put(WEAPON,1);
            var hull = proxy(ShipHullSpecAPI.class,(m,a) -> "getBaseHullId".equals(m) ? HULL : null);
            shelf.ships.add(proxy(FleetMemberAPI.class,(m,a) -> switch (m) {
                case "getId" -> memberId;
                case "getHullId" -> HULL;
                case "getHullSpec" -> hull;
                default -> null;
            }));
            var shops = new ArrayList<SubmarketAPI>();
            market = proxy(MarketAPI.class,(m,a) -> switch (m) {
                case "getId", "getName" -> "prism";
                case "isInEconomy" -> true;
                case "hasSubmarket" -> SHOP.equals(a[0]);
                case "getSubmarket" -> SHOP.equals(a[0]) ? shops.get(0) : null;
                case "getSubmarketsCopy" -> List.copyOf(shops);
                default -> null;
            });
            shop = proxy(SubmarketAPI.class,(m,a) -> switch (m) {
                case "getSpecId" -> SHOP;
                case "getPlugin" -> prism;
                case "getCargo", "getCargoNullOk" -> shelf.cargo;
                case "getMarket" -> market;
                default -> null;
            });
            shops.add(shop);
            prism.init(shop);
            prism.setCargo(shelf.cargo);
            var econ = proxy(EconomyAPI.class,(m,a) -> "getMarket".equals(m) && "prism".equals(a[0]) ? market : null);
            var fleet = proxy(CampaignFleetAPI.class,(m,a) -> switch (m) {
                case "getCargo" -> hold.cargo;
                case "getFleetData" -> hold.roster;
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class,(m,a) -> null);
            sector = proxy(SectorAPI.class,(m,a) -> switch (m) {
                case "getEconomy" -> econ;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet;
                case "getAllWeaponIds" -> List.of();
                case "getClock" -> clock;
                default -> null;
            });
        }
    }

    private static final class Stock {
        final Map<String,Integer> fighters = new LinkedHashMap<>();
        final Map<String,Integer> weapons = new LinkedHashMap<>();
        final List<FleetMemberAPI> ships = new ArrayList<>();
        final MutableValue wallet = new MutableValue(500f);
        final FleetDataAPI roster = proxy(FleetDataAPI.class,(m,a) -> switch (m) {
            case "getMembersListCopy" -> List.copyOf(ships);
            case "getNumMembers" -> ships.size();
            case "removeFleetMember" -> { ships.remove(a[0]); yield null; }
            case "addFleetMember" -> { ships.add((FleetMemberAPI)a[0]); yield null; }
            default -> null;
        });
        final CargoAPI cargo = proxy(CargoAPI.class,(m,a) -> switch (m) {
            case "getCredits" -> wallet;
            case "getMothballedShips" -> roster;
            case "getStacksCopy" -> stacks();
            case "getFighters" -> counts(fighters);
            case "getWeapons" -> counts(weapons);
            case "getNumFighters" -> fighters.getOrDefault(a[0],0);
            case "getNumWeapons" -> weapons.getOrDefault(a[0],0);
            case "addFighters" -> { fighters.merge((String)a[0],(int)a[1],Integer::sum); yield null; }
            case "removeFighters" -> { fighters.merge((String)a[0],-(int)a[1],Integer::sum); yield null; }
            case "addWeapons" -> { weapons.merge((String)a[0],(int)a[1],Integer::sum); yield null; }
            case "removeWeapons" -> { weapons.merge((String)a[0],-(int)a[1],Integer::sum); yield null; }
            default -> null;
        });

        private static List<CargoAPI.CargoItemQuantity<String>> counts(Map<String,Integer> items) {
            return items.entrySet().stream().filter(row -> row.getValue() > 0)
                    .map(row -> new CargoAPI.CargoItemQuantity<>(row.getKey(),row.getValue())).toList();
        }

        private List<CargoStackAPI> stacks() {
            var found = new ArrayList<CargoStackAPI>();
            for (var row : counts(fighters)) found.add(stack(row,true));
            for (var row : counts(weapons)) found.add(stack(row,false));
            return found;
        }

        private static CargoStackAPI stack(CargoAPI.CargoItemQuantity<String> row,boolean fighter) {
            return proxy(CargoStackAPI.class,(m,a) -> switch (m) {
                case "getSize" -> (float)row.getCount();
                case "isFighterWingStack" -> fighter;
                case "isWeaponStack" -> !fighter;
                case "getFighterWingSpecIfWing" -> proxy(FighterWingSpecAPI.class,(n,b) -> "getId".equals(n) ? row.getItem() : null);
                case "getWeaponSpecIfWeapon" -> proxy(WeaponSpecAPI.class,(n,b) -> "getWeaponId".equals(n) ? row.getItem() : null);
                default -> null;
            });
        }
    }
}

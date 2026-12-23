package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class LegacyLockerClaimsTest {
    @Test
    void theSharedCountAndEarlierSeatsReduceUnattributedStockBeforeAnyoneClaimsAgain() {
        float host = 75.25f;
        float reservedA = LegacyLockerClaims.excess(100f, host, 0f);
        float reservedB = LegacyLockerClaims.excess(100f, host, reservedA);
        float reservedC = LegacyLockerClaims.excess(122f, host, reservedA + reservedB);
        assertEquals(24.75f, reservedA);
        assertEquals(0f, reservedB);
        assertEquals(22f, reservedC);
        assertEquals(122f, host + reservedA + reservedB + reservedC);
        assertEquals(0f, LegacyLockerClaims.excess(Float.NaN, host, 0f));
        assertEquals(0f, LegacyLockerClaims.excess(1f, 1f, 0f));
        assertEquals(0f, LegacyLockerClaims.excess(1f, 0f, 1f));
    }

    @Test void hostAllocatesOnlyTheActualOverlapAndFourSeatsCannotReplayIt() {
        var previous=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var f=new Shared();
            var guests=List.of(new Guest("A",f.market),new Guest("B",f.market),new Guest("C",f.market));
            var board=f.board();
            for (var guest:guests) {
                f.observe(board,guest);
                request(board,guest.id);
            }
            assertEquals(10f,f.stock.amount);
            var a=approve(board,"A");
            for (String wrong:List.of("A","B","C")) board.execute(wrong,a,"APPROVE_SHARED_STOCK");
            assertEquals(10f,f.stock.amount);
            board.execute("H",a,"APPROVE_SHARED_STOCK");
            board.execute("H",a,"APPROVE_SHARED_STOCK");
            assertEquals(3.75f,f.stock.amount);
            assertEquals(1,f.stock.removals);
            var order=f.transfers.pending("A").get(0);
            for (String wrong:List.of("H","B","C")) f.transfers.acknowledge(wrong,order.id(),"APPLIED");
            assertEquals("PENDING",f.transfers.status(order.id()));
            board=f.board();
            board.advance();
            assertTrue(board.cards("H").stream().anyMatch(card->card.state().contains("待本人领取")));
            var owner=guests.get(0);
            Global.setSector(owner.sector);
            for (String wrong:List.of("H","B","C")) assertEquals("REFUSED",owner.transfers().apply(wrong,order,owner.fleet));
            assertEquals("APPLIED",owner.transfers().apply("A",order,owner.fleet));
            assertEquals("APPLIED",owner.transfers().apply("A",order,owner.fleet));
            assertEquals(6.25f,owner.hold.amount);
            f.transfers.acknowledge("A",order.id(),"APPLIED");
            board.advance();
            assertEquals(3.75f,f.stock.amount);

            var last=guests.get(2);
            f.observe(board,last);
            assertTrue(approve(board,"C").choices().stream().noneMatch(c->"APPROVE_SHARED_STOCK".equals(c.id())));
            board.execute("H",approve(board,"C"),"DECLINE_SHARED_STOCK");
            request(board,"C");
            board.execute("H",approve(board,"C"),"APPROVE_SHARED_STOCK");
            assertEquals(0f,f.stock.amount);
            var lost=f.transfers.pending("C").get(0);
            last.saved.remove("coop.colony.sealedLocalStock.v1");
            Global.setSector(last.sector);
            assertEquals("REFUSED",last.transfers().apply("C",lost,last.fleet));
            f.transfers.acknowledge("C",lost.id(),"REFUSED");
            board=f.board();
            board.advance();
            board.advance();
            assertEquals(3.75f,f.stock.amount);
            assertEquals(1,f.stock.additions);
            assertEquals(0f,last.hold.amount);

            var second=guests.get(1);
            f.observe(board,second);
            board.execute("H",approve(board,"B"),"DECLINE_SHARED_STOCK");
            request(board,"B");
            var live=approve(board,"B");
            f.docked.remove("B");
            board.execute("H",live,"APPROVE_SHARED_STOCK");
            assertEquals(3.75f,f.stock.amount);
            f.docked.add("B");
            board.execute("H",approve(board,"B"),"APPROVE_SHARED_STOCK");
            var owed=f.transfers.pending("B").get(0);
            Global.setSector(second.sector);
            assertEquals("APPLIED",second.transfers().apply("B",owed,second.fleet));
            f.transfers.acknowledge("B",owed.id(),"APPLIED");
            board.advance();
            f.observe(board,second);
            assertTrue(board.cards("B").get(0).choices().isEmpty());
            assertEquals(10f,f.stock.amount+guests.stream().map(g->g.hold.amount).reduce(0f,Float::sum));
        } finally { Global.setSector(previous); Global.setSettings(settings); }
    }

    @Test void theSameRawHullNumberInThreeSavesDoesNotBlockEitherOriginalOwner() {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var shared = new Shared();
        var a = new Guest("A", shared.market);
        var b = new Guest("B", shared.market);
        var hostHull = legacyHull("hound");
        var aHull = legacyHull("wolf");
        var bHull = legacyHull("lasher");
        shared.stock.ships.add(hostHull);
        a.archive.ships.add(aHull);
        b.archive.ships.add(bHull);
        a.archive.amount = 0;
        b.archive.amount = 0;
        CoopGuestMirrorHandle.publish("A", a.fleet);
        CoopGuestMirrorHandle.publish("B", b.fleet);
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var claims = shared.board();
            shared.observe(claims, a);
            var aCard = claims.cards("A").get(0);
            assertTrue(aCard.choices().stream().anyMatch(c -> "COLLECT_EXCESS".equals(c.id())));
            claims.execute("A", aCard, "COLLECT_EXCESS");
            var aOrder = shared.transfers.pending("A").get(0);
            Global.setSector(a.sector);
            assertEquals("APPLIED", a.transfers().apply("A", aOrder, a.fleet));
            assertEquals("APPLIED", a.transfers().apply("A", aOrder, a.fleet));
            assertTrue(a.archive.ships.isEmpty());
            assertSame(aHull, a.hold.ships.get(0));

            // B returns while A's receipt is still in flight and A's raw local hull is active.
            var reloadedClaims = shared.board();
            shared.observe(reloadedClaims, b);
            var bCard = reloadedClaims.cards("B").get(0);
            assertTrue(bCard.choices().stream().anyMatch(c -> "COLLECT_EXCESS".equals(c.id())));
            reloadedClaims.execute("B", bCard, "COLLECT_EXCESS");
            var bOrder = shared.transfers.pending("B").get(0);
            Global.setSector(b.sector);
            assertEquals("REFUSED", b.transfers().apply("B", aOrder, b.fleet));
            assertEquals("APPLIED", b.transfers().apply("B", bOrder, b.fleet));
            assertTrue(b.archive.ships.isEmpty());
            assertSame(bHull, b.hold.ships.get(0));
            shared.transfers.acknowledge("A", aOrder.id(), "APPLIED");
            shared.transfers.acknowledge("B", bOrder.id(), "APPLIED");
            assertEquals(List.of(hostHull), shared.stock.ships);
            assertEquals(1, a.hold.ships.size());
            assertEquals(1, b.hold.ships.size());
            assertTrue(shared.transfers.pending("A").isEmpty());
            assertTrue(shared.transfers.pending("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", a.fleet);
            CoopGuestMirrorHandle.clearIfSame("B", b.fleet);
            Global.setSector(previous);
            Global.setSettings(settings);
        }
    }

    private static FleetMemberAPI legacyHull(String hull) {
        return proxy(FleetMemberAPI.class, (key, args) -> switch (key) {
            case "getId" -> "08ab";
            case "getHullId" -> hull;
            case "getShipName" -> "Hope";
            default -> null;
        });
    }

    private static void request(LegacyLockerClaims board,String guest) {
        var card=board.cards(guest).get(0);
        assertTrue(card.choices().stream().anyMatch(c->LegacyLockerAllocations.ASK.equals(c.id())));
        board.execute(guest,card,LegacyLockerAllocations.ASK);
    }

    private static CareerBoard.Card approve(LegacyLockerClaims board,String guest) {
        return board.cards("H").stream().filter(card->card.detail().startsWith(guest+" · ")).findFirst().orElseThrow();
    }

    private static final class Stock {
        float amount;
        int removals,additions;
        final CargoAPI cargo;
        final List<FleetMemberAPI> ships = new ArrayList<>();
        final FleetDataAPI roster = proxy(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getMembersListCopy" -> List.copyOf(ships);
            case "addFleetMember" -> { ships.add((FleetMemberAPI) args[0]); yield null; }
            case "removeFleetMember" -> { ships.remove(args[0]); yield null; }
            default -> null;
        });
        Stock(float amount) {
            this.amount=amount;
            var stack=proxy(CargoStackAPI.class,(key,args)->switch(key) {
                case "isCommodityStack" -> true;
                case "getCommodityId" -> "supplies";
                case "getSize" -> this.amount;
                default -> null;
            });
            cargo=proxy(CargoAPI.class,(key,args)->switch(key) {
                case "getStacksCopy" -> this.amount>0f?List.of(stack):List.of();
                case "getMothballedShips" -> roster;
                case "getQuantity" -> "supplies".equals(args[1])?this.amount:0f;
                case "removeItems" -> { this.amount-=(Float)args[2]; removals++; yield true; }
                case "addItems" -> { this.amount+=(Float)args[2]; additions++; yield null; }
                default -> null;
            });
        }
    }

    private static final class Shared {
        final Map<String,Object> saved=new HashMap<>();
        final Set<String> docked=new HashSet<>(Set.of("A","B","C"));
        final Stock stock=new Stock(10f);
        final CareerTransfers transfers=new CareerTransfers(saved,"room");
        final SectorAPI sector;
        final MarketAPI market;
        Shared() {
            var plugin=new StoragePlugin();
            plugin.setCargo(stock.cargo);
            var locker=proxy(SubmarketAPI.class,(key,args)->switch(key) {
                case "getPlugin" -> plugin;
                case "getCargo" -> plugin.getCargo();
                default -> null;
            });
            market=proxy(MarketAPI.class,(key,args)->switch(key) {
                case "getId", "getName" -> "colony";
                case "isInEconomy", "isPlayerOwned" -> true;
                case "getSubmarket" -> locker;
                default -> null;
            });
            var economy=proxy(EconomyAPI.class,(key,args)->"getMarket".equals(key) && "colony".equals(args[0])?market:null);
            sector=proxy(SectorAPI.class,(key,args)->switch(key) {
                case "getEconomy" -> economy;
                case "getPersistentData" -> saved;
                default -> null;
            });
        }
        LegacyLockerClaims board() {
            return new LegacyLockerClaims(sector,"campaign","H",new CareerTransfers(saved,"room"),(actor,port)->"colony".equals(port) && docked.contains(actor));
        }
        void observe(LegacyLockerClaims board,Guest guest) {
            var packet=new HashMap<String,Object>();
            LegacyLockerClaims.write(guest.sector,guest.id,"campaign",0,packet);
            board.observe(guest.id,packet);
        }
    }

    private static final class Guest {
        final String id;
        final Map<String,Object> saved=new HashMap<>();
        final Stock archive=new Stock(6.25f);
        final Stock hold=new Stock(0f);
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        Guest(String id,MarketAPI market) {
            this.id=id;
            String token=UUID.randomUUID().toString();
            saved.put("coop.colony.sealedLocalStock.v1",Map.of(token,List.of(market.getId(),archive.cargo)));
            saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
            saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,id);
            var dock=proxy(SectorEntityToken.class,(key,args)->switch(key) {
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> memory(new HashMap<>(Map.of("$tradeMode","OPEN")));
                default -> null;
            });
            var rules=Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),new Class<?>[]{RuleBasedDialog.class,InteractionDialogPlugin.class},
                    (self,method,args)->null);
            var dialog=proxy(InteractionDialogAPI.class,(key,args)->switch(key) {
                case "getPlugin" -> rules;
                case "getInteractionTarget" -> dock;
                default -> null;
            });
            var ui=proxy(CampaignUIAPI.class,(key,args)->"getCurrentInteractionDialog".equals(key)?dialog:null);
            fleet=proxy(CampaignFleetAPI.class,(key,args)->switch(key) {
                case "getCargo" -> hold.cargo;
                case "getFleetData" -> hold.roster;
                default -> null;
            });
            sector=proxy(SectorAPI.class,(key,args)->switch(key) {
                case "getCampaignUI" -> ui;
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> saved;
                default -> null;
            });
        }
        CareerTransfers transfers() { return new CareerTransfers(saved,"room"); }
    }
}

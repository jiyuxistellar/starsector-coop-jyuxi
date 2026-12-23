package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class DwellerSpecimenTransfersTest {
    private static final Map<String, String> SEATS = Map.of("H", "H", "A", "A", "B", "B", "C", "C");
    private static final String SUBSTRATE = "shrouded_substrate";

    @Test
    void everyDistinctPairMovesOneExistingItemAcrossDisconnectAndReplay() {
        for (String sender : SEATS.keySet()) for (String receiver : SEATS.keySet()) {
            if (sender.equals(receiver)) continue;
            var saved = new HashMap<String, Object>();
            var tx = new CareerTransfers(saved, "room");
            var senders = new CareerTransfers(new HashMap<>(), "room");
            var receivers = new CareerTransfers(new HashMap<>(), "room");
            var reserve = new AtomicInteger(1);
            var delivered = new AtomicInteger();
            var source = fleet(reserve);
            var destination = fleet(delivered);
            var orders = new DwellerSpecimenTransfers(saved, tx, () -> SEATS, SEATS::containsKey);
            var card = orders.cards(sender).stream().filter(it -> SUBSTRATE.equals(it.target())).findFirst().orElseThrow();
            var choice = card.choices().stream().filter(it -> it.label().endsWith(" " + receiver)).findFirst().orElseThrow();
            assertTrue(orders.execute(sender, card, choice.id()).contains("已登记"));
            assertFalse(orders.execute(sender, card, choice.id()).contains("已登记"));
            var debit = tx.pending(sender).get(0);
            assertTrue(tx.pending(receiver).isEmpty());
            assertEquals("REFUSED", senders.apply(receiver, debit, source));
            tx.acknowledge(receiver, debit.id(), "APPLIED");
            orders.advance();
            assertTrue(tx.pending(receiver).isEmpty());
            assertEquals("APPLIED", senders.apply(sender, debit, source));
            assertEquals("APPLIED", senders.apply(sender, debit, source));
            assertEquals(0, reserve.get());
            tx.acknowledge(sender, debit.id(), "APPLIED");
            orders.advance();
            orders = new DwellerSpecimenTransfers(saved, tx, () -> SEATS, SEATS::containsKey);
            orders.advance();
            var arriving = tx.pending(receiver).get(0);
            for (String seat : SEATS.keySet()) if (!seat.equals(receiver)) assertTrue(tx.pending(seat).isEmpty());
            assertEquals("APPLIED", receivers.apply(receiver, arriving, destination));
            assertEquals("APPLIED", receivers.apply(receiver, arriving, destination));
            assertEquals(1, delivered.get());
            tx.acknowledge(receiver, arriving.id(), "APPLIED");
            orders.advance();
            assertTrue(tx.pending(receiver).isEmpty());
        }
    }

    @Test
    void refusalWithoutOriginalItemCannotCreateOne() {
        var saved = new HashMap<String, Object>();
        var tx = new CareerTransfers(saved, "room");
        var orders = new DwellerSpecimenTransfers(saved, tx, () -> SEATS, SEATS::containsKey);
        var card = orders.cards("H").stream().filter(it -> SUBSTRATE.equals(it.target())).findFirst().orElseThrow();
        orders.execute("H", card, card.choices().get(0).id());
        var debit = tx.pending("H").get(0);
        assertEquals("REFUSED", tx.apply("H", debit, fleet(new AtomicInteger())));
        tx.acknowledge("H", debit.id(), "REFUSED");
        orders.advance();
        for (var seat : List.of("A", "B", "C")) assertTrue(tx.pending(seat).isEmpty());
    }

    @Test
    void eachOfTheFourSpecimensCanReturnToItsOriginalSenderAfterARejectedDelivery() {
        for (String item:List.of(SUBSTRATE,"shrouded_mantle","shrouded_lens","shrouded_thunderhead")) {
            for (String sender:SEATS.keySet()) for (String receiver:SEATS.keySet()) {
                if (sender.equals(receiver)) continue;
                var saved=new HashMap<String,Object>();
                var book=new CareerTransfers(saved,"room");
                var transfers=new DwellerSpecimenTransfers(saved,book,()->SEATS,SEATS::containsKey);
                var offer=transfers.cards(sender).stream().filter(row->item.equals(row.target())).findFirst().orElseThrow();
                String choice=offer.choices().stream().filter(row->row.label().endsWith(" "+receiver)).findFirst().orElseThrow().id();
                transfers.execute(sender,offer,choice);
                var debit=book.pending(sender).get(0);
                var reserved=new AtomicInteger(1);
                var stock=fleet(item,reserved);
                assertEquals("APPLIED",book.apply(sender,debit,stock));
                book.acknowledge(sender,debit.id(),"APPLIED");
                transfers.advance();
                var arrival=book.pending(receiver).get(0);
                book.acknowledge(receiver,arrival.id(),"REFUSED");
                transfers.advance();
                var sourceCard=transfers.cards(sender).stream().filter(row->"交接待核对".equals(row.state())).findFirst().orElseThrow();
                var targetCard=transfers.cards(receiver).stream().filter(row->"交接待核对".equals(row.state())).findFirst().orElseThrow();
                assertEquals(List.of("RECHECK"),targetCard.choices().stream().map(CareerBoard.Choice::id).toList());
                assertFalse(transfers.execute(receiver,sourceCard,"RETURN").contains("提交"));
                transfers.execute(sender,sourceCard,"RETURN");
                new DwellerSpecimenTransfers(saved,book,()->SEATS,SEATS::containsKey).advance();
                var refund=book.pending(sender).get(0);
                assertTrue(refund.id().endsWith(".specimen.refund"));
                assertEquals("APPLIED",book.apply(sender,refund,stock));
                assertEquals("APPLIED",book.apply(sender,refund,stock));
                assertEquals(1,reserved.get());
                assertTrue(book.pending(receiver).isEmpty());
            }
        }
    }

    @Test void reconnectingWithTwoCopiesOfAStockSpecimenCannotReplayItsDebitOrItsDelivery() {
        for (String item : List.of(SUBSTRATE,"shrouded_mantle","shrouded_lens","shrouded_thunderhead")) {
            var world = new HashMap<String,Object>();
            var host = new CareerTransfers(world,"room");
            var orders = new DwellerSpecimenTransfers(world,host,() -> SEATS,SEATS::containsKey);
            var card = orders.cards("A").stream().filter(row -> item.equals(row.target())).findFirst().orElseThrow();
            String choice = card.choices().stream().filter(value -> value.label().endsWith(" B")).findFirst().orElseThrow().id();
            orders.execute("A",card,choice);
            var debit = host.pending("A").get(0);
            String debitTicket = (String)host.transport(debit).get("assetAuthority");
            var oldSender = new HashMap<String,Object>();
            var left = new AtomicInteger(2);
            assertEquals("APPLIED",new CareerTransfers(oldSender,"room").applyHosted("A",debit,debitTicket,fleet(item,left)));
            assertEquals(1,left.get());
            assertTrue(host.pending("B").isEmpty());

            var sender = readArchive(oldSender,"A");
            assertEquals("APPLIED",new CareerTransfers(sender,"room").applyHosted("A",debit,debitTicket,fleet(item,left)));
            assertEquals(1,left.get());
            assertEquals(1,host.acceptCheckpoint("A",CareerAssetCheckpoint.portableLedger(savedSector(sender),"A")));
            orders = new DwellerSpecimenTransfers(world,host,() -> SEATS,SEATS::containsKey);
            orders.advance();
            var grant = host.pending("B").get(0);
            String grantTicket = (String)host.transport(grant).get("assetAuthority");
            var oldReceiver = new HashMap<String,Object>();
            var owned = new AtomicInteger(2);
            assertEquals("APPLIED",new CareerTransfers(oldReceiver,"room").applyHosted("B",grant,grantTicket,fleet(item,owned)));
            var receiver = readArchive(oldReceiver,"B");
            assertEquals("APPLIED",new CareerTransfers(receiver,"room").applyHosted("B",grant,grantTicket,fleet(item,owned)));
            assertEquals(3,owned.get());
            assertEquals(1,host.acceptCheckpoint("B",CareerAssetCheckpoint.portableLedger(savedSector(receiver),"B")));
            orders.advance();
            assertTrue(host.pending("B").isEmpty());
            assertTrue(host.pending("C").isEmpty());
        }
    }

    private static Map<String,Object> readArchive(Map<String,Object> before,String player) {
        var assets = CareerAssetCheckpoint.validate(CareerAssetCheckpoint.portableLedger(savedSector(before),player),player);
        var restored = new HashMap<String,Object>();
        CareerAssetCheckpoint.prepareRestore(savedSector(restored),player,assets).run();
        return restored;
    }

    private static SectorAPI savedSector(Map<String,Object> save) {
        return proxy(SectorAPI.class,(method,args) -> "getPersistentData".equals(method) ? save : null);
    }

    private static CampaignFleetAPI fleet(AtomicInteger count) {return fleet(SUBSTRATE,count);}

    private static CampaignFleetAPI fleet(String item, AtomicInteger count) {
        var cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getQuantity" -> {
                assertEquals(CargoAPI.CargoItemType.SPECIAL, args[0]);
                assertEquals(item, ((SpecialItemData) args[1]).getId());
                yield (float) count.get();
            }
            case "removeItems" -> { count.addAndGet(-((Float) args[2]).intValue()); yield true; }
            case "addSpecial" -> { count.addAndGet(((Float) args[1]).intValue()); yield null; }
            default -> null;
        });
        var roster = proxy(FleetDataAPI.class, (name, args) -> null);
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getFleetData" -> roster;
            case "getCargo" -> cargo;
            default -> null;
        });
    }
}

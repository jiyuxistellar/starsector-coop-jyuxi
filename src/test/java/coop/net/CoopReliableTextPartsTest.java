package coop.net;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CoopReliableTextPartsTest {
    @Test void oversizedMarketStockAndArchiveAssembleIndependentlyForThreeGuests() {
        var read = new CoopReliableTextParts();
        var stock = "船舰、改装和库存📦".repeat(64_000);
        var next = new AtomicLong();
        var a = new ArrayList<CoopMessages.Message>();
        var b = new ArrayList<CoopMessages.Message>();
        var market = CoopMessages.marketSnapshot("session",next.incrementAndGet(),0,"market","storage",1,stock);
        var archive = CoopMessages.guestSnapshot("session",next.incrementAndGet(),0,stock);
        assertTrue(CoopReliableTextParts.send(market,next::incrementAndGet,a::add));
        assertTrue(CoopReliableTextParts.send(archive,next::incrementAndGet,b::add));
        assertTrue(a.size() > 2 && b.size() > 2);
        for (int i = 0; i < a.size(); i++) {
            var frame = CoopMessages.encode(a.get(i));
            assertTrue(CoopMessages.utf8Length(frame) < CoopNetService.MAX_FRAME_BYTES);
            for (String guest : new String[]{"A","B","C"}) {
                var complete = read.accept("market-" + guest, CoopMessages.decode(frame), i);
                if (i == a.size()-1) assertEquals(stock, CoopMessages.requiredPayloadString(complete,"stock"));
                else assertNull(complete);
            }
            var segment = read.accept("archive-A",b.get(i),i);
            if (i == b.size()-1) assertEquals(stock,CoopMessages.requiredPayloadString(segment,"body"));
            else assertNull(segment);
        }
        for (var duplicate : a) assertNull(read.accept("market-B",duplicate,100));
    }

    @Test void old64MiBBoundaryNowAcceptsAWholeCompressedSnapshot() {
        var writer = new AtomicLong(50);
        var source = new CoopMessages.Message(CoopMessages.Type.MARKET_SNAPSHOT, "session", 50, 0,
                "x".repeat(64 * 1024 * 1024 + 1), "H");
        var packets = new ArrayList<CoopMessages.Message>();
        assertTrue(CoopReliableTextParts.send(source,writer::incrementAndGet,packets::add));
        assertTrue(packets.size()<4);
        var reader=new CoopReliableTextParts();
        CoopMessages.Message complete=null;
        for (var packet:packets) complete=reader.accept("H",packet,1);
        assertNotNull(complete);
        assertTrue(source.payloadJson().equals(complete.payloadJson()));
        assertEquals(50,complete.seq());
    }

    @Test void aPartialSnapshotCanBeReplacedWithoutPublishingTheOldPieces() {
        var read = new CoopReliableTextParts();
        var old = new ArrayList<CoopMessages.Message>();
        var next = new AtomicLong(101);
        CoopReliableTextParts.send(CoopMessages.guestSnapshot("session",101,0,"柜".repeat(600_000)),next::incrementAndGet,old::add);
        assertNull(read.accept("A",old.get(0),1));
        assertNull(read.accept("A",old.get(2),2));
        var newer = CoopMessages.guestSnapshot("session",next.incrementAndGet(),0,"newer complete");
        assertEquals(newer,read.accept("A",newer,3));
        for (var delayed : old) assertNull(read.accept("A",delayed,4));
    }

    @Test void anOlderSmallSnapshotAtThreeSecondsCannotCancelTheNewerFleetArchive() {
        var reader = new CoopReliableTextParts();
        var large = CoopMessages.guestSnapshot("session", 50, 0, "舰船、军官和改装📦".repeat(54_000)).withSenderId("A");
        var sequence = new AtomicLong(50);
        var parts = new ArrayList<CoopMessages.Message>();
        assertTrue(CoopReliableTextParts.send(large, sequence::incrementAndGet, parts::add));
        assertTrue(parts.size() > 2);
        assertNull(reader.accept("A|current", parts.get(0), 0));

        var walletOnly = CoopMessages.guestSnapshot("session", 49, 0, "earlier wallet").withSenderId("A");
        var otherGuest = CoopMessages.guestSnapshot("session", 50, 0, "different guest").withSenderId("B");
        assertEquals(walletOnly, reader.accept("A|current", walletOnly, 3000));
        assertEquals(otherGuest, reader.accept("B|current", otherGuest, 3000));
        assertEquals(walletOnly, reader.accept("A|expired", walletOnly, 3000));
        for (int i = 1; i < parts.size() - 1; i++) {
            assertNull(reader.accept("A|current", parts.get(i), 3000 + i));
        }
        var complete = reader.accept("A|current", parts.get(parts.size() - 1), 3050);
        assertNotNull(complete, "The newer archive must still finish after the earlier small payload");
        assertTrue(large.equals(complete), "The arriving archive must keep the newer sequence and complete payload");
        for (var part : parts) assertNull(reader.accept("A|current", part, 3100));
    }
}

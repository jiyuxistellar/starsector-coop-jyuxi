package coop.career;

import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.career.DebrisDeviceReturnTest.FINAL;
import static coop.save.CoopGuestSnapshotStore.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real loopback framing and production channel. Controlled sessions, engine substitutes and initial saves. */
class DebrisReturnTcpTest extends DebrisTcpHarness {
    private final DebrisDeviceReturnTest fixture;
    DebrisReturnTcpTest() { fixture=new DebrisDeviceReturnTest(); f=fixture.f; }
    @BeforeEach void open() throws Exception { fixture.setup(); }
    @AfterEach void close() throws Exception { try { closeRoom(); } finally { fixture.close(); } }

    @ParameterizedTest @ValueSource(ints={2,3})
    void originalReturnsThroughTheOwnerCardAndReuploads(int seats) throws Exception {
        fixture.interrupt();
        var blank = fixture.moved(3);
        var large = blank.capture(902);
        // Deterministic padding in a summary field to force the archive path above the CAREER cap.
        large.setPlayerName("Z".repeat(318000));
        assertTrue(rememberComplete(f.host,large));
        String before = f.archived("B").encodeBody();
        var a = connect(seats);
        request(a);
        waitFor(() -> !CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        var packets = parts(a);
        assertTrue(packets.size()>=4);
        int maximum = packets.stream().mapToInt(m -> CoopMessages.utf8Length(m.payloadJson())).max().orElseThrow();
        assertTrue(maximum <= 180000);
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
        assertTrue(channel(a).cards().stream().noneMatch(c -> c.id().equals(DebrisReturnTransfer.SLOT)));
        assertEquals(1,f.rolls.get());
        var uploaded = f.a.capture(990);
        uploaded.setSessionId(a.session.sessionId());
        assertTrue(a.net.sendToPeerIfConnected(room.host.id(),
                CoopMessages.guestSnapshot(a.session.sessionId(),a.net.nextSeq(),room.now.get(),uploaded.encodeBody())));
        waitFor(() -> f.archived("A").getCapturedAtMillis()==990);
        assertTrue(CoopDebrisFence.confirmedImage(f.host,f.archived("A")));
        assertEquals(before,f.archived("B").encodeBody());
        if (seats==3) assertTrue(parts(room.ends.get(2)).isEmpty());
        f.coldRead();
        var clean = f.new Guest("A",false);
        clean.restore(f.archived("A"));
        assertEquals(FINAL,clean.hold.goods);
        assertTrue(clean.cards().isEmpty());
        System.out.println("B16 TCP seats="+seats+" operation="+f.ticket.id()+" parts="+packets.size()
                +" max="+maximum+" reupload=990 nativeCalls="+f.rolls.get()+" goods="+new TreeMap<>(clean.hold.goods));
    }

    @Test void anotherPlayerCannotPullTheOriginalOwnersOperation() throws Exception {
        fixture.moved(3);
        var a = connect(3);
        var b = room.ends.get(2);
        var request = new LinkedHashMap<String,Object>();
        request.put("lease",b.session.sessionId()+"|"+b.session.peerSessionId());
        request.put("request",UUID.randomUUID().toString());
        request.put("kind",CareerFleetRecovery.PULL);
        request.put("offset",0);
        request.put("slot",DebrisReturnTransfer.SLOT);
        request.put("stamp",f.ticket.id());
        assertTrue(b.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(b.session.sessionId(),
                b.net.nextSeq(),room.now.get(),coop.compat.CoopNexCommandLedger.json(request))));
        waitFor(() -> !parts(b).isEmpty());
        var msg = CoopJson.parseObject(parts(b).get(0).payloadJson());
        assertTrue(msg.containsKey("error"));
        assertFalse(msg.containsKey("part"));
        assertTrue(parts(a).isEmpty());
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
    }

    @Test void originalDebitCanFinishBeforeAnyOtherDeviceConfirms() throws Exception {
        var a = connect(2);
        request(a);
        waitFor(() -> !CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(3,f.a.cards().size());
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f),f.a.hold.goods);
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(1,f.rolls.get());
    }

    @Test void missingProofThenHostRepairAndGuestRetry() throws Exception {
        fixture.moved(3);
        var original = f.proofs().remove(f.ticket.id());
        var a = connect(3);
        request(a);
        waitFor(() -> !parts(a).isEmpty());
        assertTrue(channel(a).notice().contains("补证"),channel(a).notice());
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        Global.setSector(worlds.get(room.host));
        var host = channel(room.host);
        var card = host.cards().stream().filter(c -> c.id().equals(DebrisEvidence.PREFIX+f.ticket.id()))
                .findFirst().orElseThrow();
        host.request(card,card.choices().get(0));
        assertEquals(original,f.proofs().get(f.ticket.id()));
        request(a);
        waitFor(() -> !CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(FINAL,f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
        assertTrue(parts(room.ends.get(2)).isEmpty());
        assertEquals(1,f.rolls.get());
        System.out.println("B16 TCP missing then verified backup; guest retry succeeded "+f.ticket.id());
    }
}

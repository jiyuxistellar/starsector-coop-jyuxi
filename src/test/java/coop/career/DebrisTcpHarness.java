package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.*;
import coop.save.*;
import java.util.*;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** All socket tests share the same authenticated room, pump and user card driver. */
abstract class DebrisTcpHarness {
    DebrisHostJournalTest f;
    void closeRoom() throws Exception { if (room!=null) room.close(); }
    final Map<MissionTcpRoom312.End,SectorAPI> worlds = new LinkedHashMap<>();
    MissionTcpRoom312 room;

    void waitFor(BooleanSupplier done) throws Exception {
        var drain = CoopNetPump.class.getDeclaredMethod("drainInbound");
        drain.setAccessible(true);
        for (int i=0;i<400;i++) {
            room.io();
            for (var entry : worlds.entrySet()) {
                Global.setSector(entry.getValue());
                drain.invoke(entry.getKey().pump);
            }
            room.io();
            if (done.getAsBoolean()) return;
            Thread.sleep(3);
        }
        for (var end : room.ends)
            System.out.println("B16 endpoint="+end.id()+" received="+end.net.received.stream().map(m -> m.type().name()).toList()
                    +" notice="+channel(end).notice());
        fail("loopback did not settle");
    }

    static CareerChannel channel(MissionTcpRoom312.End end) throws Exception {
        var field = CoopNetPump.class.getDeclaredField("careerChannel");
        field.setAccessible(true);
        return (CareerChannel)field.get(end.pump);
    }

    MissionTcpRoom312.End connect(int seats) throws Exception {
        f.host.put("coop.campaignId","campaign");
        var host = Global.getSector();
        room = new MissionTcpRoom312(seats == 2 ? List.of("A") : List.of("A","B"),"seed");
        var a = room.ends.get(1);
        worlds.put(room.host,host);
        worlds.put(a,f.a.sector);
        if (seats == 3) worlds.put(room.ends.get(2),f.b.sector);
        for (var end : room.ends.subList(1,seats)) {
            room.host.net.sendToPeerIfConnected(end.id(),CoopMessages.ping(room.host.session.sessionId(),
                    room.host.net.nextSeq(),room.now.get()));
        }
        waitFor(() -> a.net.isPeerConnected(room.host.id()));
        Global.setSector(f.a.sector);
        channel(a).accepted(null);
        return a;
    }

    void request(MissionTcpRoom312.End actor) throws Exception {
        Global.setSector(worlds.get(actor));
        var channel = channel(actor);
        var card = channel.cards().stream().filter(c -> c.id().equals(DebrisReturnTransfer.SLOT)).findFirst().orElseThrow();
        channel.request(card,card.choices().get(0));
        assertTrue(channel.notice().contains("正在取回"),channel.notice());
    }

    static List<CoopMessages.Message> parts(MissionTcpRoom312.End actor) {
        return actor.net.received.stream().filter(m -> m.type()==CoopMessages.Type.CAREER
                && CareerFleetRecovery.PART.equals(CoopJson.parseObject(m.payloadJson()).get("kind"))).toList();
    }

}

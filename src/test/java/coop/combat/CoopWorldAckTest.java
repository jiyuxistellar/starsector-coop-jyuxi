package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedReceipt.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopWorldAckTest {
    @Test void dropRequeryAfterRotationAndReplayReadOnly() {
        var f=new CoopDelegatedGrace11Test();
        f.before();
        try {
            var r=f.r;
            var local=new LinkedHashMap<String,Object>();
            var guest=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?local:null);
            var host=Global.getSector();
            var msg=CoopMessages.battleResult(r.h.session.sessionId(),1,1,f.first,r.a.id(),"WIN",1,"matched")
                    .withSenderId(r.a.id());
            assertFalse(r.h.co.campaignResultAllowed(msg));
            f.closeFirst();
            assertTrue(r.h.co.campaignResultAllowed(msg));
            Global.setSector(guest);
            r.a.co.rememberReport(msg);
            assertTrue(table(local,WAIT).containsKey(f.first));
            Global.setSector(host);
            r.h.co.worldApplied(msg);
            assertEquals(1,f.releases.get());
            var first=r.h.net.wire.stream().map(w->w.m()).filter(m->"WORLD_RECEIPT".equals(
                    CoopMessages.payload(m).optionalString("action",""))).findFirst().orElseThrow();
            r.h.net.wire.clear();
            assertFalse(r.h.co.campaignResultAllowed(CoopMessages.battleResult(msg.sessionId(),2,2,f.first,
                    r.a.id(),"WIN",1,"other").withSenderId(r.a.id())));
            assertTrue(r.h.net.wire.isEmpty());
            assertEquals(1,table(r.saved,KEY).size());
            var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
            String image=xs.toXML(table(r.saved,KEY));
            var cold=new LinkedHashMap<String,Object>();
            cold.put(KEY,xs.fromXML(image));
            var restored=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?cold:null);
            CoopMultiplayerLifecycle285Test.renew(r,r.a);
            Global.setSector(guest);
            r.a.co.handle(first);
            assertTrue(table(local,WAIT).containsKey(f.first));
            r.a.net.wire.clear();
            r.a.co.queryWorldReceipts(4000);
            Global.setSector(restored);
            var recovered=new CoopDelegatedBattleCoordinator(r.h.net,r.h.session,r.now::get,r.h);
            for(var w:r.a.net.wire) recovered.handle(w.m());
            assertEquals(1,r.h.net.wire.size());
            var finalAck=r.h.net.wire.get(0).m();
            assertEquals(image,xs.toXML(table(cold,KEY)));
            Global.setSector(guest);
            r.a.co.handle(finalAck);r.a.co.handle(finalAck);
            assertTrue(table(local,WAIT).isEmpty());
            assertEquals(1,table(local,GOT).size());
            assertEquals(1,r.h.settled);
            assertEquals(1,f.releases.get());
            System.out.println("WORLD_ACK battle="+f.first+" submitted="+signature(msg)+" firstLost=true leaseRotated=true requery=true duplicateAck=true");
        } finally {f.after();}
    }
}

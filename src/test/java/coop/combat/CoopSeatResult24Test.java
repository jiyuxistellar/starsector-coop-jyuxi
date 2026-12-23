package coop.combat;

import coop.net.CoopMessages;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopSeatResult24Test {
    @Test void expiringBMustNotTurnAsFirstEndIntoABannerReplay() {
        try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            r.h.session.recordSeedLock(123,"seed","fp");
            var host=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new CoopSharedPauseCoordinator());
            String sid=r.h.session.sessionId(),a=r.a.id(),b=r.b.id();
            String first=CoopBattleIdentity.createId(sid,a,5667);
            for(String sender:java.util.List.of(a,b)){
                String id=sender.equals(a)?first:CoopBattleIdentity.createId(sid,b,544);
                host.handle(CoopMessages.battleBegin(sid,1,1,id,sender,"Corvus","Enemy","npc",
                        CoopMessages.BattleKind.PLAYER).withSenderId(sender));
                assertTrue(host.isRemotePlayerInCombat(sender));
            }
            r.h.session.removePeer(b);
            r.h.net.connected.remove(b);
            var end=CoopMessages.battleEnd(sid,1775,3,first,a,"WIN").withSenderId(a);
            host.handle(end);
            assertFalse(host.isRemotePlayerInCombat(a));
            assertTrue(host.isRemotePlayerInCombat(b));
            host.handle(end);
            assertFalse(host.isRemotePlayerInCombat(a));
            assertTrue(host.isRemotePlayerInCombat(b));
        }
    }
}

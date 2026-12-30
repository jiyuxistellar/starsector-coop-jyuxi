package coop.combat;

import java.util.*;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The original H/A/B campaign coordinator fixture. No tactical engine or scene exit is invented. */
public final class CoopCancelledReplicaCut implements AutoCloseable {
    private final Rig r=new Rig(3);
    private final String battle;
    public final CoopBattleBridge host,owner;
    public final String player,session,lease;
    public final Map<String,Object> saved;
    public CoopCancelledReplicaCut() throws Exception{
        player=r.b.id();session=r.h.session.sessionId();lease=r.b.session.peerSessionId();saved=r.saved;
        host=CoopD11BQPursuitTest.fresh(r.h,r);owner=CoopD11BQPursuitTest.fresh(r.b,r);
        set(host,"delegated",r.h.co);set(owner,"delegated",r.b.co);
        battle=r.invite();r.action(battle,r.b,ACCEPT);r.action(battle,r.a,START);r.deliver(r.h,r.b);
        r.h.net.connected.remove(r.a.id());
        r.now.set(2000);r.h.co.tick(null);
        r.now.set(61999);r.h.co.tick(null);assertTrue(cancellations(r).isEmpty());
        assertTrue(host.needsOriginalSceneForSave());
        r.now.set(63000);r.h.co.tick(null);r.now.set(64000);r.h.co.tick(null);r.deliver(r.h,r.b);
        assertTrue(r.b.co.faulted());r.b.co.localClosed();
        assertTrue(owner.needsOriginalSceneForSave());
    }
    public void acknowledge(){
        r.b.co.cancelledSceneReturned(battle);r.deliver(r.b,r.h);
        assertEquals(0,r.h.settled);
    }
    @SuppressWarnings("unchecked")
    public void pendingSurvivors() throws Exception {
        ((Map<String,Set<String>>)get(r.b.co,"pendingSurvivors")).put(battle,Set.of("npc"));
    }
    public void close(){r.close();}
}

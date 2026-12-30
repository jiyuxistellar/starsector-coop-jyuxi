package coop.combat;

import coop.net.*;
import coop.net.MissionTcpRoom312.End;
import java.util.*;

public final class N09ReviewDriver {
    // Original host commit is durable, but its first world receipt was lost.
    public static String missedReceipt(Map<String,Object> host, Map<String,Object> guest, End actor) {
        String sid = actor.session.sessionId();
        String battle = CoopBattleIdentity.createId(sid,actor.id(),300);
        var result = new CoopBattleResult(battle,actor.id(),"WIN",3,List.of("npc"),List.of());
        var report = CoopMessages.battleResult(sid,actor.net.nextSeq(),10000,battle,actor.id(),"WIN",3,
                result.encodeBody()).withSenderId(actor.id());
        CoopDelegatedReceipt.await(guest,report,actor.id());
        CoopDelegatedReceipt.seal(host,report);
        return battle;
    }
    public static void ask(CoopBattleBridge bridge,long now) throws Exception {
        var method=CoopBattleBridge.class.getDeclaredMethod("delegation");
        method.setAccessible(true);
        ((CoopDelegatedBattleCoordinator)method.invoke(bridge)).queryWorldReceipts(now);
    }
}

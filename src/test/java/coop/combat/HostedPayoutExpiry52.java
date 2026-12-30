package coop.combat;

import coop.session.CoopSessionState;
import java.util.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

/** Drives the room lease and committed roster used by the payout tests. */
public final class HostedPayoutExpiry52 {
    private final CoopBattleTransition scene;
    private final CoopHostedParticipation seats;
    private final CoopSessionState session;
    private final String host;
    private long now;
    public HostedPayoutExpiry52(CoopSessionState s,String round,Set<String> guests,long start){
        session=s;host=s.localPlayerId();now=start;
        scene=new CoopBattleTransition(s.sessionId(),"st1."+round,round,host,guests,start);
        scene.apply(OFFER,host,"",start);
        for(String id:guests)scene.apply(ACCEPT,id,"",start);
        scene.apply(START,host,"",start);
        for(String id:guests)scene.apply(SCENE_READY,id,"",start);
        scene.apply(COMMIT,host,"",start);
        seats=new CoopHostedParticipation(scene,s);
    }
    public String deploy(String id,String member){
        var key=new CoopBattleEntityId(id,member).wireKey();
        seats.observed(key);
        return key;
    }
    public void expire(String id){
        now+=60000;
        var lease=session.peerRegistry().find(id).orElseThrow().peerSessionId();
        seats.lost(session.sessionId(),id,lease,now);
        assertTrue(seats.tick(session,who->!id.equals(who),now-1).isEmpty());
        var expired=seats.tick(session,who->!id.equals(who),now);
        assertEquals(Map.of(id,false),expired);
        assertTrue(scene.expireActiveParticipant(id,now,expired.get(id)));
        assertTrue(scene.committedRound().rewardPlayers().contains(id));
    }
    public Set<String> win(String active){
        assertEquals(Set.of(active),scene.participantPlayerIds());
        scene.apply(RETURN_BEGIN,host,"WIN",++now);
        scene.apply(RETURN_READY,active,"",++now);
        scene.apply(RETURN_COMMIT,host,"",++now);
        assertTrue(scene.returnedVictory());
        assertEquals(CoopBattleTransition.Phase.CLOSED,scene.phase());
        return scene.committedRound().rewardPlayers();
    }
}

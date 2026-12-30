package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedLease55Test {
    @ParameterizedTest @ValueSource(strings={"starting","active","otherEngine","over","departed"})
    void onlyTheLiveOriginalAuthorityCanReplayCommitAfterRenewedReady(String cut)throws Exception {
        var before=Global.getCombatEngine();
        try(var p=new CoopCombatPause280Test.DelegatedParty(2,false,x->{})){
            var r=p.room;var a=p.bridges.get(r.a);
            String id=p.battle,h=r.a.id(),b=r.b.id();
            r.action(id,r.b,ACCEPT);r.action(id,r.a,START);r.action(id,r.b,SCENE_READY);
            var local=new CoopBattleTransition(r.a.session.sessionId(),"st1."+id,id,h,b,1);
            local.apply(CoopBattleTransition.Action.OFFER,h,"",1);local.apply(CoopBattleTransition.Action.ACCEPT,b,"",1);
            local.apply(CoopBattleTransition.Action.START,h,"",1);local.apply(CoopBattleTransition.Action.SCENE_READY,b,"",1);
            set(a,"sharedBattleTransition",local);set(a,"localBattleId",id);
            var engine=p.engines.get(r.a);
            Global.setCombatEngine(engine.api);
            if(!cut.equals("starting")){
                // A sent COMMIT before B's link went away, but H has not accepted that COMMIT.
                local.apply(CoopBattleTransition.Action.COMMIT,h,"",1);
                set(a,"localBattleActive",true);set(a,"sawCombatFrame",true);set(a,"localBattleSharesTransition",true);
                call(a,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine.api,h);
            }
            r.h.net.wire.clear();r.a.net.wire.clear();
            r.h.co.observeDrop(r.h.session.sessionId(),b,r.b.session.peerSessionId(),60001);
            CoopMultiplayerLifecycle285Test.renew(r,r.b);
            r.now.set(1200);r.h.co.tick(null);p.deliver();
            assertEquals(r.b.session.peerSessionId(),r.a.co.binding().leases().get(b));
            if(cut.equals("starting")){
                assertEquals(Set.of(b),local.waitingForScene());return;
            }
            if(cut.equals("otherEngine"))Global.setCombatEngine(p.engines.get(r.b).api);
            if(cut.equals("over"))engine.over=true;
            if(cut.equals("departed"))set(a,"localBattleActive",false);
            r.a.net.wire.clear();
            r.action(id,r.b,SCENE_READY);p.deliver();
            var commits=r.a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION
                    &&CoopMessages.parseBattleTransition(m).action()==COMMIT).toList();
            assertEquals(cut.equals("active")?1:0,commits.size());
            if(cut.equals("active")){
                assertTrue(r.h.co.relayControl(commits.get(0)));
                assertEquals(1,CoopTransferWrite52Test.forwards(r));
            }
        } finally {Global.setCombatEngine(before);}
    }
}

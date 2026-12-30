package coop.combat;

import coop.net.*;
import coop.session.CoopSessionState;
import java.util.*;
import static coop.testing.CoopBattleStreamTestFields.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

/** A live hosted transition and the same engine binding as the combat entry tests. */
public final class CoopDeploymentReplayFixture {
    private final CoopCombatDeploymentEntry281Test.Scene scene = new CoopCombatDeploymentEntry281Test.Scene();
    private final CoopSharedDeploymentRuntime runtime;
    private final CoopBattleTransition phase;
    private final String owner,host,sid;
    public CoopDeploymentReplayFixture(CoopNetPump pump, CoopNetService service, CoopSessionState state, String owner) throws Exception {
        this.owner=owner;
        host=state.localPlayerId();
        sid=state.sessionId();
        var bridge=(CoopBattleBridge)get(pump,"battleBridge");
        phase=new CoopBattleTransition(sid,"tr","deploy",host,Set.of(owner),1);
        phase.apply(OFFER,host,"",1);
        phase.apply(ACCEPT,owner,"",1);
        phase.apply(START,host,"",1);
        phase.apply(SCENE_READY,owner,"",1);
        phase.apply(COMMIT,host,"",1);
        assertEquals(CoopBattleTransition.Phase.ACTIVE,phase.phase());
        set(bridge,"sharedBattleTransition",phase);
        set(bridge,"localBattleActive",true);
        set(bridge,"localBattleSharesTransition",true);
        set(bridge,"sawCombatFrame",true);
        scene.local(new HashMap<>());
        runtime=new CoopSharedDeploymentRuntime(service,state,(engine,text)->{});
        var member=CoopD11DTDeploymentPoolTest.member("mirror",40);
        var key=new CoopBattleEntityId(owner,"ship").wireKey();
        assertTrue(runtime.prepare(scene.engine,"deploy",true,host,Set.of(owner,host),ship->null,k->k.equals(key)?member:null));
        set(bridge,"deploymentRuntime",runtime);
    }
    public void returning(){
        phase.apply(RETURN_BEGIN,host,"WIN",2);
        assertTrue(phase.phase().returnPending());
    }
    public CoopMessages.Message request(String action,long seq){
        String payload=new org.json.JSONObject(Map.of("action",action,"members",List.of("ship"),
                "battleId","deploy","nonce","intent-"+seq)).toString();
        return new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,sid,seq,100,payload,owner);
    }
    public int spawns(){return scene.spawns;}
    public float dp(){return runtime.pool.remaining();}
    public int plans()throws Exception{return ((Map<?,?>)get(runtime,"plans")).size();}
}

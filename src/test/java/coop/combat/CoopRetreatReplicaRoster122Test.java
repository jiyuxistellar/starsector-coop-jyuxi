package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import coop.net.CoopMessages;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static coop.combat.CoopBattleTransition.Action.ACCEPT;
import static coop.combat.CoopBattleTransition.Action.COMMIT;
import static coop.combat.CoopBattleTransition.Action.OFFER;
import static coop.combat.CoopBattleTransition.Action.SCENE_READY;
import static coop.combat.CoopBattleTransition.Action.START;
import static coop.combat.CoopD11BTAllySurvivalTest.api;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A regular replica's OFFER contains only the authority and its own admission. */
class CoopRetreatReplicaRoster122Test {
    @TestFactory Stream<DynamicTest> onlyThisScenesAuthenticatedLedgerMakesAnotherGuestCount() {
        return IntStream.rangeClosed(3,4).mapToObj(seats -> DynamicTest.dynamicTest(seats+" seats", () -> {
            try (var rig=new CoopDelegatedBattleCoordinatorTest.Rig()) {
                var members=List.of(rig.h,rig.a,rig.b,rig.c).subList(0,seats);
                String authority=rig.h.id(),local=rig.a.id(),survivor=members.get(seats-1).id();
                String session=rig.h.session.sessionId(),battleId="replica-retreat";
                var hostScene=new CoopD11DTRuntimeTest.Scene(members);
                hostScene.local(rig.h);
                var host=new CoopSharedDeploymentRuntime(rig.h.net,rig.h.session);
                var all=members.stream().map(CoopDelegatedBattleCoordinatorTest.End::id)
                        .collect(java.util.stream.Collectors.toSet());
                host.tick(hostScene.engine,battleId,true,authority,all,hostScene::key,hostScene::resolve,100);
                var state=rig.h.net.wire.stream().map(wire->wire.m())
                        .filter(m->m.type()==CoopMessages.Type.DEPLOYMENT_POOL
                                &&"STATE".equals(new CoopCombatSyncJson(m.payloadJson()).optString("action")))
                        .findFirst().orElseThrow();

                var ally=api(ShipAPI.class,Map.of("isAlive",true,"isAlly",true));
                var engine=api(CombatEngineAPI.class,Map.of("getShips",List.of(ally)));
                var foreign=api(CombatEngineAPI.class,Map.of("getShips",List.of(ally)));
                var replica=new CoopSharedDeploymentRuntime(rig.a.net,rig.a.session);
                assertTrue(replica.prepare(engine,battleId,false,authority,Set.of(authority,local),s->null,id->null));
                var battle=pairwiseTransition(session,battleId,authority,local);

                assertFalse(CoopCombatAllySurvival.suppressReminder(engine,local,battle,
                        replica.replicaLedgerPlayers(engine,battleId),ship->survivor));
                var forged=new CoopMessages.Message(state.type(),state.sessionId(),state.seq(),state.sentAtMillis(),
                        state.payloadJson(),survivor);
                replica.handle(forged,101);
                assertFalse(CoopCombatAllySurvival.suppressReminder(engine,local,battle,
                        replica.replicaLedgerPlayers(engine,battleId),ship->survivor));

                replica.handle(state,102);
                assertTrue(CoopCombatAllySurvival.suppressReminder(engine,local,battle,
                        replica.replicaLedgerPlayers(engine,battleId),ship->survivor),
                        "the authority is down and a different admitted guest still fights");
                assertFalse(CoopCombatAllySurvival.suppressReminder(engine,local,battle,
                        replica.replicaLedgerPlayers(foreign,battleId),ship->survivor));
                assertFalse(CoopCombatAllySurvival.suppressReminder(engine,local,battle,
                        replica.replicaLedgerPlayers(engine,"other-battle"),ship->survivor));
                assertFalse(CoopCombatAllySurvival.suppressReminder(engine,local,battle,
                        replica.replicaLedgerPlayers(engine,battleId),ship->"not-admitted"));
                assertTrue(host.replicaLedgerPlayers(hostScene.engine,battleId).isEmpty());

                replica.clear();
                assertTrue(replica.prepare(engine,"other-battle",false,authority,Set.of(authority,local),s->null,id->null));
                replica.handle(state,103);
                assertTrue(replica.replicaLedgerPlayers(engine,"other-battle").isEmpty(),
                        "the previous battle's ledger does not carry into this one");
            }
        }));
    }

    private static CoopBattleTransition pairwiseTransition(String session,String battle,String authority,String local) {
        var model=new CoopBattleTransition(session,"transition",battle,authority,local,0L);
        model.apply(OFFER,authority,"",1L);
        model.apply(ACCEPT,local,"",2L);
        model.apply(START,authority,"",3L);
        model.apply(SCENE_READY,local,"",4L);
        model.apply(COMMIT,authority,"",5L);
        return model;
    }
}

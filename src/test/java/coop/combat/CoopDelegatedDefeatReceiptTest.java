package coop.combat;

import coop.net.CoopMessages;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedDefeatReceiptTest {
    @Test
    void rejectsUncommittedRoundWrongTargetReplicaAndStaleLease() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String battle = room.invite();
            send(room, battle, room.a, "npc", room.a.session.peerSessionId());
            assertFalse(journal(room).containsKey(battle + ":targetDefeated"));

            room.active(battle);
            send(room, battle, room.a, "third-party-fleet", room.a.session.peerSessionId());
            send(room, battle, room.b, "npc", room.b.session.peerSessionId());
            send(room, battle, room.a, "npc", "superseded-lease");
            assertFalse(journal(room).containsKey(battle + ":targetDefeated"));

            send(room, battle, room.a, "npc", room.a.session.peerSessionId());
            assertEquals("npc", journal(room).get(battle + ":targetDefeated"));
            assertEquals(0, room.h.settled);
        }
    }

    @Test
    void duplicateProofAfterLostAcknowledgementCannotReplaceTheOriginalProof() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String battle = room.invite();
            room.active(battle);
            room.a.co.reportTargetDefeat(battle, "npc");
            room.deliver(room.a, room.h);
            assertEquals("npc", journal(room).get(battle + ":targetDefeated"));
            assertTrue(room.h.net.wire.removeIf(row -> "ROUND_DEFEAT_ACK".equals(action(row.m()))));
            room.now.addAndGet(1001);
            room.a.co.tick(null);
            assertTrue(room.a.net.wire.stream().anyMatch(row -> "ROUND_DEFEAT".equals(action(row.m()))));
            room.deliver(room.a, room.h);
            room.deliver(room.h, room.a);
            room.now.addAndGet(1001);
            room.a.co.tick(null);
            assertTrue(room.a.net.wire.stream().noneMatch(row -> "ROUND_DEFEAT".equals(action(row.m()))));

            room.action(battle, room.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            room.loss(battle);
            room.action(battle, room.b, CoopMessages.BattleTransitionAction.RETURN_READY);
            room.action(battle, room.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(1, room.h.settled);
            assertEquals("npc", journal(room).get(battle + ":targetDefeated"));
        }
    }

    @Test
    void authenticatedPartialProofRetriesWithoutMarkingTheFleetDestroyed() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String battle = room.invite();
            room.active(battle);
            room.a.co.reportTargetDefeat(battle, "npc", false, Set.of("wanted-original"));
            var report = room.a.net.wire.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m)
                    .filter(message -> "ROUND_CASUALTIES".equals(action(message))).findFirst().orElseThrow();
            room.h.co.handle(new CoopMessages.Message(report.type(), report.sessionId(), report.seq(),
                    report.sentAtMillis(), report.payloadJson(), room.b.id()));
            assertEquals(0, room.h.casualtyReports);

            room.deliver(room.a, room.h);
            assertEquals(Set.of("wanted-original"), room.h.casualtyMembers);
            assertEquals(1, room.h.casualtyReports);
            assertFalse(journal(room).containsKey(battle + ":targetDefeated"));
            assertTrue(room.h.net.wire.removeIf(row -> "ROUND_DEFEAT_ACK".equals(action(row.m()))));

            room.now.addAndGet(1001);
            room.a.co.tick(null);
            room.deliver(room.a, room.h);
            room.deliver(room.h, room.a);
            assertEquals(1, room.h.casualtyReports);
            room.now.addAndGet(1001);
            room.a.co.tick(null);
            assertTrue(room.a.net.wire.stream().noneMatch(row -> "ROUND_CASUALTIES".equals(action(row.m()))));
        }
    }

    @Test
    void totalDefeatAlsoCarriesTheKnownExactMembersToOtherCampaignObjectives() {
        try (var room = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String battle = room.invite();
            room.active(battle);
            var members = Set.of("flagship-original", "escort-original");
            room.a.co.reportTargetDefeat(battle, "npc", true, members);
            room.deliver(room.a, room.h);
            assertEquals("npc", journal(room).get(battle + ":targetDefeated"));
            assertEquals(members, room.h.casualtyMembers);
            assertEquals(1, room.h.casualtyReports);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"lateFirst","lateConflict","lateExact","latePartial",
            "sealedWithoutPersistence","noAlly","staleWing","noPair","latePair","faultFirst","faultExact"})
    void f47ARejectedFactCannotBeAcknowledgedAsAnAppliedOne(String cut) throws Exception {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String id=rig.invite();rig.active(id);
            var room=((Map<?,?>)CoopDelegatedBattleCoordinatorTest.get(rig.h.co,"rooms")).get(id);
            rig.h.net.wire.clear();rig.a.net.wire.clear();
            boolean seen=Set.of("lateConflict","lateExact","faultExact").contains(cut);
            var proof=new CoopPursuitDamage(Set.of("lost"),Map.of("live",new CoopPursuitDamage.Ship(400,500)));
            if(seen){
                rig.a.co.reportTargetDefeat(id,"npc",false,Set.of("lost"));
                rig.deliver(rig.a,rig.h);assertEquals(1,rig.h.casualtyReports);
                assertTrue(rig.h.net.wire.removeIf(w->"ROUND_DEFEAT_ACK".equals(action(w.m()))));
            }
            if(cut.equals("sealedWithoutPersistence")){
                rig.a.co.reportPartialSurvivor(id,proof);
                rig.deliver(rig.a,rig.h);
                assertNotNull(CoopDelegatedBattleCoordinatorTest.get(room,"partialSurvivor"));
                rig.action(id,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
                rig.loss(id);rig.action(id,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
                rig.action(id,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            }
            rig.h.net.wire.clear();rig.a.net.wire.clear();
            if(cut.startsWith("fault")||cut.equals("staleWing"))CoopDelegatedBattleCoordinatorTest.set(room,"fault","injected");
            else if(!cut.startsWith("no"))CoopDelegatedBattleCoordinatorTest.set(room,"campaignEnded",true);
            var frame=new java.util.LinkedHashMap<String,String>();
            frame.put("battle",id);frame.put("lease",rig.a.session.peerSessionId());
            frame.put("action","ROUND_CASUALTIES");frame.put("target","npc");
            frame.put("casualties",CoopCombatEngineReplica.pack(Set.of(cut.equals("lateConflict")?"other":"lost")));
            switch(cut){
                case "latePartial","sealedWithoutPersistence"->{frame.put("action","PARTIAL_SURVIVOR");frame.put("damage",proof.wire());}
                case "noPair","latePair"->{
                    var hash=CoopPursuitDamage.fingerprint(proof.survivors());
                    var wing=new CoopEncounterTargetHolds.PursuitWing("wing",hash,hash);
                    var pair=new CoopPursuitPair(java.util.List.of(wing),proof.survivors().keySet(),proof,Map.of());
                    frame.put("action","PURSUIT_PAIR");frame.put("pair",pair.wire());
                }
                case "noAlly"->{frame.put("action","NATIVE_ALLY_OUTCOME");frame.put("ally","unknown");}
                case "staleWing"->{
                    CoopDelegatedBattleCoordinatorTest.set(room,"frozenWings",Set.of("wing"));
                    frame.put("action","PURSUIT_WING_CASUALTIES");frame.put("wing","wing");
                    frame.put("losses",CoopCombatStringListCodec.pack(Set.of("wing-loss")));
                }
            }
            rig.h.co.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,rig.h.session.sessionId(),
                    71,rig.now.get(),new JSONObject(frame).toString(),rig.a.id()));
            boolean accepted=rig.h.net.wire.stream().anyMatch(w->action(w.m()).endsWith("_ACK"));
            assertEquals(cut.endsWith("Exact"),accepted,cut);
            assertEquals(seen?1:0,rig.h.casualtyReports);
        }
    }

    private static void send(CoopDelegatedBattleCoordinatorTest.Rig room, String battle,
                             CoopDelegatedBattleCoordinatorTest.End sender, String target, String lease) {
        String body = new JSONObject(Map.of("action", "ROUND_DEFEAT", "battle", battle, "target", target,
                "lease", lease)).toString();
        room.h.co.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE, room.h.session.sessionId(),
                1, room.now.get(), body, sender.id()));
    }

    private static String action(CoopMessages.Message message) {
        return message.type() == CoopMessages.Type.DELEGATED_BATTLE
                ? CoopMessages.payload(message).requiredString("action") : "";
    }

    private static Map<?,?> journal(CoopDelegatedBattleCoordinatorTest.Rig room) {
        return (Map<?,?>) room.saved.get("coop.delegatedBattleJournal.v1");
    }
}

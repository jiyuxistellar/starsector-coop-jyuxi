package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopCombatPause280Test.session;
import static coop.combat.CoopCombatPause280Test.transition;
import static org.junit.jupiter.api.Assertions.*;

class CoopSharedPvEEntryTest {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();

    @BeforeEach void setup() { settings.setup(); }
    @AfterEach void restore() { settings.reset(); }

    @Test void twoGuestsSteerTheirOwnSameNamedHullInTheHostsOneCommittedBattle() throws Exception {
        try (var party = new CoopCombatPause280Test.Party(3)) {
            String authority = party.room.h.id();
            var guests = Set.of(party.room.a.id(),party.room.b.id());
            assertTrue(CoopBattleIdentity.belongsTo(party.battle,party.room.h.session.sessionId(),authority));
            for (var bridge:party.bridges.values()) assertCommitted(bridge,party.battle,authority,guests);
            var controls = new Ships(party.host(),party.battle,authority,guests);
            controls.input(party.room.a.id(),party.room.a.session.peerSessionId(),1,1,party.battle);
            controls.input(party.room.b.id(),party.room.b.session.peerSessionId(),1,-1,party.battle);
            controls.input(party.room.c.id(),party.room.c.session.peerSessionId(),1,1,party.battle);
            controls.advance();
            assertEquals(List.of(ShipCommand.ACCELERATE),controls.throttle(party.room.a.id()));
            assertEquals(List.of(ShipCommand.ACCELERATE_BACKWARDS),controls.throttle(party.room.b.id()));
            assertSame(controls.hulls.get(authority).nativeAI,controls.hulls.get(authority).ai);
        }
    }

    @Test void guestLedSameSceneUsesTheActualDelegatedRosterAndTheSecondGuestSteersInIt() throws Exception {
        try (var party = new CoopCombatPause280Test.DelegatedParty(2)) {
            var leader = party.room.a;
            var wing = party.room.b;
            var source = party.bridges.get(leader);
            assertEquals(Set.of(leader.id(),wing.id()),leader.co.binding().players());
            assertEquals(leader.co.binding().battleId(),wing.co.binding().battleId());
            assertTrue(CoopBattleIdentity.belongsTo(party.battle,leader.session.sessionId(),leader.id()));
            assertCommitted(source,party.battle,leader.id(),Set.of(wing.id()));
            assertCommitted(party.bridges.get(wing),party.battle,leader.id(),Set.of(wing.id()));
            assertNull(party.room.h.co.binding());
            assertNull(transition(party.bridges.get(party.room.c)));

            var controls = new Ships(source,party.battle,leader.id(),Set.of(wing.id()));
            controls.input(wing.id(),wing.session.peerSessionId(),1,-1,"unrelated-battle");
            controls.advance();
            assertTrue(controls.throttle(wing.id()).isEmpty());
            controls.input(wing.id(),wing.session.peerSessionId(),2,1,party.battle);
            controls.advance();
            assertEquals(List.of(ShipCommand.ACCELERATE),controls.throttle(wing.id()));
            assertSame(controls.hulls.get(leader.id()).nativeAI,controls.hulls.get(leader.id()).ai);
        }
    }

    private static void assertCommitted(CoopBattleBridge bridge,String battle,String authority,Set<String> guests) throws Exception {
        var current = transition(bridge);
        assertEquals(battle,current.battleId());
        assertEquals(authority,current.authorityPlayerId());
        assertEquals(CoopBattleTransition.Phase.ACTIVE,current.phase());
        assertEquals(guests,current.committedParticipantPlayerIds());
    }

    private static final class Ships {
        private final CoopBattleBridge bridge;
        private final String battle;
        private final Map<String,CoopCombatInputFlow306Test.Hull> hulls = new LinkedHashMap<>();
        private final CombatEngineAPI engine;

        Ships(CoopBattleBridge bridge,String battle,String authority,Set<String> guests) {
            this.bridge=bridge;
            this.battle=battle;
            hulls.put(authority,new CoopCombatInputFlow306Test.Hull(entity(authority)));
            guests.forEach(player->hulls.put(player,new CoopCombatInputFlow306Test.Hull(entity(player))));
            Map<ShipAPI,String> identities = new java.util.IdentityHashMap<>();
            hulls.forEach((owner,hull)->identities.put(hull.ship,entity(owner)));
            bridge.setCombatEntityMapper(identities::get);
            engine=api(CombatEngineAPI.class,(key,args)->switch (key) {
                case "getShips" -> hulls.values().stream().map(hull->hull.ship).toList();
                case "getPlayerShip" -> hulls.get(authority).ship;
                case "isEntityInPlay" -> identities.containsKey(args[0]);
                default -> null;
            });
        }

        private static String entity(String owner) { return new CoopBattleEntityId(owner,"same-fleet-member").wireKey(); }

        void input(String actor,String lease,long sequence,float throttle,String round) throws Exception {
            bridge.enqueueCombatInput(actor,new CoopCombatInputCommand(session(bridge).sessionId(),round,actor,lease,sequence,100,
                    entity(actor),throttle,0,0,0,-1,false,false,""),100);
        }

        void advance() throws Exception {
            var apply = CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs",CombatEngineAPI.class,long.class,String.class);
            apply.setAccessible(true);
            apply.invoke(bridge,engine,100L,battle);
            for (var hull:hulls.values()) if (hull.ai!=null) hull.ai.advance(.01f);
        }

        List<ShipCommand> throttle(String actor) {
            return hulls.get(actor).commands.stream().filter(command->command==ShipCommand.ACCELERATE
                    || command==ShipCommand.ACCELERATE_BACKWARDS).toList();
        }
    }
}

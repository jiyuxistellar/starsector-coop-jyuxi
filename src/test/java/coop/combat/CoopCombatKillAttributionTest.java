package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.EngagementResultForFleetAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.List;
import java.util.Set;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatKillAttributionTest {
    @Test void nativeCallbackPairAndCampaignCasualtyShareOneExactMember() {
        var rig = new Rig();
        var previous = Global.getCombatEngine();
        try {
            Global.setCombatEngine(rig.engine);
            var at = new Vector2f(10, 20);
            // Invoke the two native dispatchers exactly as RC8 Ship.applyDamage does.
            CombatListenerUtil.modifyDamageTaken(rig.projectile, rig.enemy, null, at, false);
            rig.hitpoints = 0f;
            CombatListenerUtil.reportDamageApplied(rig.enemy, rig.attacker, rig.enemy, rig.damage(50f));
            rig.capture.cleanup(rig.engine);

            var exact = CoopRoundDefeatProof.casualties(rig.battle, rig.victory, rig.fleet);
            assertEquals(Set.of(rig.member), exact);
            assertEquals(new CoopBattleEntityId("B", "actual-ship"),
                    rig.capture.provenKills("round", exact).get(rig.member));
            assertTrue(rig.capture.provenKills("other-round", exact).isEmpty());
            assertTrue(rig.capture.provenKills("round", Set.of(member("enemy"))).isEmpty());
        } finally {
            rig.capture.cleanup(rig.engine);
            Global.setCombatEngine(previous);
        }
    }

    @Test void noBorrowedSourceNoChipHitAndNoUnpairedOrRepeatHulkDamage() {
        var rig = new Rig();
        var wrong = rig.ship("unrelated", null, false);
        rig.strike(rig.projectile, wrong, 0f, 50f);
        assertTrue(rig.capture.provenKills("round", Set.of(rig.member)).isEmpty());

        rig.hitpoints = 50f;
        rig.strike(rig.projectile, rig.attacker, 0f, 1f);
        assertTrue(rig.capture.provenKills("round", Set.of(rig.member)).isEmpty());

        ((DamageListener) rig.listener).reportDamageApplied(rig.attacker, rig.enemy, rig.damage(50f));
        rig.strike(rig.projectile, rig.attacker, 0f, 50f);
        assertTrue(rig.capture.provenKills("round", Set.of(rig.member)).isEmpty());

        rig.hitpoints = 50f;
        rig.capture.trackKillSources(ship -> null);
        rig.strike(rig.projectile, rig.attacker, 0f, 50f);
        assertTrue(rig.capture.provenKills("round", Set.of(rig.member)).isEmpty());
    }

    private static FleetMemberAPI member(String id) {
        return api(FleetMemberAPI.class, (method, args) -> method.equals("getId") ? id : null);
    }

    private static final class Rig {
        Object listener;
        float hitpoints = 50f;
        final FleetMemberAPI member = member("enemy");
        final ShipAPI attacker = ship("actual-ship", member("actual-ship"), false);
        final ShipAPI enemy = ship("enemy", member, true);
        final CampaignFleetAPI fleet = api(CampaignFleetAPI.class, (method, args) -> null);
        final BattleAPI battle = api(BattleAPI.class, (method, args) -> switch (method) {
            case "getNonPlayerSideSnapshot" -> List.of(fleet);
            case "getSourceFleet" -> args[0] == member ? fleet : null;
            default -> null;
        });
        final EngagementResultForFleetAPI loser = api(EngagementResultForFleetAPI.class,
                (method, args) -> method.equals("getDisabled") ? List.of(member) : null);
        final EngagementResultAPI victory = api(EngagementResultAPI.class, (method, args) -> switch (method) {
            case "didPlayerWin" -> true;
            case "getLoserResult" -> loser;
            default -> null;
        });
        final DamagingProjectileAPI projectile = api(DamagingProjectileAPI.class, (method, args) -> switch (method) {
            case "getSource" -> attacker;
            case "getLocation" -> new Vector2f();
            default -> null;
        });
        final CombatListenerManagerAPI listeners = api(CombatListenerManagerAPI.class, (method, args) -> switch (method) {
            case "addListener" -> { listener = args[0]; yield null; }
            case "removeListener" -> { listener = null; yield null; }
            case "hasListener" -> listener == args[0];
            case "getListeners" -> ((Class<?>) args[0]).isInstance(listener) ? List.of(listener) : List.of();
            default -> null;
        });
        final CombatEngineAPI engine = api(CombatEngineAPI.class, (method, args) -> switch (method) {
            case "getShips" -> List.of(attacker, enemy);
            case "getMissiles", "getProjectiles", "getBeams" -> List.of();
            case "getPlayerShip" -> attacker;
            case "getListenerManager" -> listeners;
            default -> null;
        });
        final CoopCombatAuthorityCapture capture = new CoopCombatAuthorityCapture();

        Rig() {
            capture.trackKillSources(ship -> ship == attacker ? new CoopBattleEntityId("B", "actual-ship").wireKey() : null);
            capture.capture(engine, "session", "round", "H", 1, null);
        }

        ShipAPI ship(String id, FleetMemberAPI member, boolean opposing) {
            var hull = api(ShipHullSpecAPI.class, (method, args) -> method.equals("getHullId") ? "wolf" : null);
            return api(ShipAPI.class, (method, args) -> switch (method) {
                case "getId", "getFleetMemberId" -> id;
                case "getFleetMember" -> member;
                case "getHullSpec" -> hull;
                case "getOwner" -> opposing ? 1 : 0;
                case "getHitpoints" -> opposing ? hitpoints : 150f;
                case "getLocation", "getVelocity" -> new Vector2f();
                case "getListeners" -> List.of();
                case "isHulk" -> opposing && hitpoints <= 0f;
                default -> null;
            });
        }

        ApplyDamageResultAPI damage(float amount) {
            return api(ApplyDamageResultAPI.class, (method, args) -> method.equals("getDamageToHull") ? amount : null);
        }

        void strike(Object previous, Object current, float finalHp, float amount) {
            ((DamageTakenModifier) listener).modifyDamageTaken(previous, enemy, null, new Vector2f(), false);
            hitpoints = finalHp;
            ((DamageListener) listener).reportDamageApplied(current, enemy, damage(amount));
        }
    }
}

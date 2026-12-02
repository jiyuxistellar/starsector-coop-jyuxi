package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import coop.campaign.CoopNativeHullCaptain;
import coop.campaign.CoopNativeShipVariant;
import coop.fleet.CoopHullCondition;
import coop.fleet.CoopNativeHullCondition;
import coop.net.CoopJson;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** The portable subset of the one exact Ziggurat original, reconstructed off-roster and verified. */
record NativeDiktatHullProof(String name, String variant, CoopHullCondition condition, String commander,
                              int owner, String personality, String sprite, Float spriteX, Float spriteY,
                              CoopNativeHullCaptain.BattleProfile battleCaptain) {
    NativeDiktatHullProof {
        CareerBoard.word(name, 256);
        CareerBoard.word(variant, 18_000);
        CareerBoard.word(commander, 6_000);
        if (personality != null) CareerBoard.word(personality, 120);
        if (sprite != null) CareerBoard.word(sprite, 320);
        if (!"ziggurat".equals(condition.baseHullId()) || owner < -1 || owner > 1
                || (spriteX == null) != (spriteY == null) || spriteX != null && (!validSize(spriteX) || !validSize(spriteY)))
            throw new IllegalArgumentException("invalid native Ziggurat descriptor");
        if (battleCaptain != null) {
            var alias = CoopNativeHullCaptain.Snapshot.decode(commander).orElseThrow();
            if (!condition.memberId().equals(alias.memberId()) || !battleCaptain.describes(alias))
                throw new IllegalArgumentException("Ziggurat battle captain does not match the surrendered hull");
        }
    }

    static NativeDiktatHullProof capture(FleetMemberAPI member, Function<FleetMemberAPI, String> captain) {
        return capture(member, captain.apply(member), null);
    }

    static NativeDiktatHullProof capture(FleetMemberAPI member, String captain, CoopNativeHullCaptain.BattleProfile battleCaptain) {
        var proof = CoopNativeHullCondition.capture(member);
        var size = member.getOverrideSpriteSize();
        return new NativeDiktatHullProof(member.getShipName(), CoopNativeShipVariant.capture(member.getVariant()), proof,
                captain, member.getOwner(), member.getPersonalityOverride(), member.getSpriteOverride(),
                size == null ? null : size.x, size == null ? null : size.y, battleCaptain);
    }

    String encode() {
        var parts = new ArrayList<>(List.of(battleCaptain == null ? 1 : 2, name, variant, condition.encode(), commander,
                owner, optional(personality), optional(sprite), spriteX == null ? "" : Float.toHexString(spriteX),
                spriteY == null ? "" : Float.toHexString(spriteY)));
        if (battleCaptain != null) parts.add(battleCaptain.encode());
        return json(parts);
    }

    static NativeDiktatHullProof decode(String encoded) {
        if (!(CoopJson.parse(CareerBoard.word(encoded, 48_000)) instanceof List<?> parts))
            throw new IllegalArgumentException("unsupported native Ziggurat descriptor");
        boolean legacy = parts.size() == 10 && Long.valueOf(1).equals(parts.get(0));
        if (!legacy && (parts.size() != 11 || !Long.valueOf(2).equals(parts.get(0))))
            throw new IllegalArgumentException("unsupported native Ziggurat descriptor");
        var result = new NativeDiktatHullProof((String) parts.get(1), (String) parts.get(2),
                CoopHullCondition.decode((String) parts.get(3)).orElseThrow(), (String) parts.get(4),
                Math.toIntExact((Long) parts.get(5)), nullable((String) parts.get(6)), nullable((String) parts.get(7)),
                size((String) parts.get(8)), size((String) parts.get(9)),
                legacy ? null : CoopNativeHullCaptain.BattleProfile.decode((String) parts.get(10)));
        if (!result.encode().equals(encoded)) throw new IllegalArgumentException("noncanonical native Ziggurat descriptor");
        return result;
    }

    FleetMemberAPI materializeBattleCandidate(CoopNativeHullCaptain.Snapshot alias) {
        if (battleCaptain == null) return null;
        return materialize(alias.memberId(),
                (ship, raw) -> CoopNativeHullCaptain.installBattleCaptain(ship, alias, battleCaptain),
                (ship, raw) -> CoopNativeHullCaptain.matchesBattleCaptain(ship, alias, battleCaptain));
    }

    FleetMemberAPI materialize(String memberId, BiPredicate<FleetMemberAPI, String> installCaptain,
                               BiPredicate<FleetMemberAPI, String> verifyCaptain) {
        if (!memberId.equals(condition.memberId())) return null;
        var fitted = CoopNativeShipVariant.materialize(variant, condition.baseHullId());
        var member = Global.getFactory().createFleetMember(FleetMemberType.SHIP, fitted);
        if (member == null || member.getFleetData() != null || !CoopNativeShipVariant.matches(member.getVariant(), variant)) return null;
        member.setId(memberId);
        member.setShipName(name);
        member.setOwner(owner);
        member.setPersonalityOverride(personality);
        member.setSpriteOverride(sprite);
        if (spriteX != null) member.setOverrideSpriteSize(new Vector2f(spriteX, spriteY));
        if (!installCaptain.test(member, commander)) return null;
        CoopNativeHullCondition.install(member, condition);
        return matches(member, verifyCaptain) ? member : null;
    }

    boolean matches(FleetMemberAPI member, BiPredicate<FleetMemberAPI, String> verifyCaptain) {
        var size = member.getOverrideSpriteSize();
        return name.equals(member.getShipName()) && owner == member.getOwner()
                && Objects.equals(personality, member.getPersonalityOverride()) && Objects.equals(sprite, member.getSpriteOverride())
                && Objects.equals(spriteX, size == null ? null : size.x) && Objects.equals(spriteY, size == null ? null : size.y)
                && CoopNativeShipVariant.matches(member.getVariant(), variant)
                && verifyCaptain.test(member, commander) && CoopNativeHullCondition.matches(member, condition);
    }

    private static String optional(String value) { return value == null ? "" : value; }
    private static String nullable(String value) { return value.isEmpty() ? null : value; }
    private static Float size(String value) { return value.isEmpty() ? null : Float.parseFloat(value); }
    private static boolean validSize(float value) { return Float.isFinite(value) && value > 0f && value <= 16_384f; }
}

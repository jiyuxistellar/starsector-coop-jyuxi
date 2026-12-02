package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.compat.CoopNativeAllianceVoteHook;
import exerelin.campaign.alliances.AllianceVoter;
import exerelin.campaign.alliances.AllianceVoter.VoteResult;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class NexNativeAutomaticVoteProof {
    public static void main(String[] args) throws Exception {
        ClassLoader loader = NexNativeAutomaticVoteProof.class.getClassLoader();
        install(loader);
        var fixtureType = java.util.Arrays.stream(NexCollectivePeaceTest.class.getDeclaredClasses())
                .filter(type -> "Fixture".equals(type.getSimpleName())).findFirst().orElseThrow();
        var constructor = fixtureType.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object fixture = constructor.newInstance();
        SectorAPI sector = (SectorAPI) field(fixtureType, "sector").get(fixture);
        var diplomacy = (NexCollectiveDiplomacy) field(fixtureType, "nativeDiplomacy").get(fixture);
        var events = (List<?>) field(fixtureType, "eventVotes").get(fixture);
        var clock = new AtomicLong(100L);
        var ledger = new NexAutomaticAllianceBallots(sector, "H", () -> Set.of("H", "A", "B", "C"),
                () -> true, clock::get, diplomacy);
        ledger.attach();
        AllianceVoter.allianceVote("member-a", "rival", true);
        if (!events.isEmpty()) throw new AssertionError("Native vote committed before eligible client response");
        if (!ledger.cards("A").isEmpty() || !ledger.cards("C").isEmpty()) {
            throw new AssertionError("The native origin and unrelated players must keep their original voting behavior");
        }
        var card = ledger.cards("B").get(0);
        if (card.choices().size() != 3) throw new AssertionError("B is eligible for its faction vote");
        ledger.act("B", card, "NO");
        ledger.advance();
        ledger.advance();
        if (events.size() != 1) throw new AssertionError("Exactly one native result must publish: " + events.size());
        Object intel = events.get(0);
        var result = (VoteResult) field(intel.getClass(), "result").get(intel);
        if (result.success || !Set.of("member-a").equals(result.yesVotes)
                || !Set.of("member-b").equals(result.noVotes)) {
            throw new AssertionError("Original Nex vote collector did not consume the exact represented faction");
        }
        ledger.release();
        System.out.println("PASS stock NPC call deferred, B NO combined with native origin YES, stock tie published once");
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void install(ClassLoader loader) throws ReflectiveOperationException {
        var method = CoopNativeAllianceVoteHook.class.getDeclaredMethod("install", ClassLoader.class);
        method.setAccessible(true);
        method.invoke(null, loader);
    }
}

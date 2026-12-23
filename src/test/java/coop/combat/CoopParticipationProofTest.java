package coop.combat;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopParticipationProofTest {
    static String outcome(String round,String owner,boolean lost,boolean live) {
        var proof=new CoopAllyBattleOutcome(owner,lost?List.of("lost"):List.of(),
                live?List.of(new CoopAllyBattleOutcome.Survivor("late",1f,.7f)):List.of());
        return CoopMessages.allyBattleResult("s",1,2,"shared:"+round+":"+owner,"A",proof).payloadJson();
    }
    @Test void tenFourteenAndLateEntry() {
        for (boolean dead:List.of(false,true)) for(boolean live:List.of(false,true)) {
            var result=CoopDelegatedBattleCoordinator.witnessedShips("r","A","pilot",Map.of("B",outcome("r","B",dead,live)));
            assertEquals(dead||live,result.containsKey("B"));
            assertTrue(result.containsKey("A"));
        }
        assertEquals(Set.of("B"),CoopDelegatedBattleCoordinator.witnessedShips("r","A","",
                Map.of("B",outcome("r","B",true,false))).keySet());
    }
    @Test void wrongOwnerAndPriorRoundFail() {
        assertThrows(IllegalArgumentException.class,()->CoopDelegatedBattleCoordinator.witnessedShips("r","A","pilot",
                Map.of("B",outcome("old","B",true,false))));
        assertThrows(IllegalArgumentException.class,()->CoopDelegatedBattleCoordinator.witnessedShips("r","A","pilot",
                Map.of("B",outcome("r","C",true,false))));
    }
    @Test void originalWinners10() {
        // 05 index, receipt file 10, host line, seat and item. Recheck entitlement only.
        var original=List.of(
                "358545 A credits",
                "392747 A repair",
                "392748 A repair",
                "401788 A ship-74e8",
                "401789 B ship-79ab",
                "418728 A ship-773e",
                "418729 B ship-7741",
                "418730 A ship-7743",
                "446560 A cargo-0",
                "446561 B cargo-1",
                "446562 A cargo-2",
                "446563 B cargo-3",
                "446564 B cargo-4",
                "446565 B cargo-5",
                "446566 B cargo-6",
                "446567 B cargo-7",
                "446568 B cargo-8",
                "446569 B cargo-9");
        var effective=CoopDelegatedBattleCoordinator.witnessedShips("r","A","a",Map.of("B",outcome("r","B",true,true)));
        var rejected=original.stream().filter(x->!effective.containsKey(x.split(" ")[1])).map(x->x.split(" ")[2]).toList();
        assertEquals(List.of(),rejected);
    }
    @Test void originalWinners14() {
        // 05 index, receipt file 14, host line, seat and item. Recheck entitlement only.
        var original=List.of(
                "293013 B credits",
                "305458 A repair",
                "378054 A ship-74e8",
                "378055 A ship-74ea",
                "384306 A ship-773b",
                "384307 A ship-773e",
                "384308 B ship-7741",
                "384309 A ship-7743",
                "393279 A cargo-0",
                "393280 B cargo-1",
                "393281 A cargo-10",
                "393282 A cargo-11",
                "393283 A cargo-12",
                "393284 A cargo-13",
                "393285 A cargo-14",
                "393286 A cargo-15",
                "393287 A cargo-2",
                "393288 A cargo-3",
                "393289 A cargo-4",
                "393290 A cargo-5",
                "393291 A cargo-6",
                "393292 A cargo-7",
                "393293 A cargo-8",
                "393294 A cargo-9");
        var effective=CoopDelegatedBattleCoordinator.witnessedShips("r","A","a",Map.of("B",outcome("r","B",false,false)));
        var rejected=original.stream().filter(x->!effective.containsKey(x.split(" ")[1])).map(x->x.split(" ")[2]).toList();
        assertEquals(List.of("credits","ship-7741","cargo-1"),rejected);
    }
}

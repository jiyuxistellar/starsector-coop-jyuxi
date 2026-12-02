package coop.combat;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed wire fixtures also run against the original JAR before extracting the pure codec. */
class CoopCombatDeploymentList306Test {
    private static CoopCombatInputCommand input(String packed) {
        return new CoopCombatInputCommand("s", "b", "p", "lease", 1, 1,
                new CoopBattleEntityId("p", "ship").wireKey(), 0, 0, 0, 0, -1,
                false, false, "", false, 0, 0, packed, false, false);
    }

    @Test void utf8AndPunctuationKeepExactUnpaddedUrlBase64Format() {
        var members = List.of("a", "B/2", "舰船");
        String golden = "YQ,Qi8y,6Iiw6Ii5";
        assertEquals(golden, CoopCombatEngineReplica.pack(members));
        assertEquals(members, CoopCombatEngineReplica.unpack(golden));
        var command = input("").withDeployment(members);
        assertEquals(golden, command.deployedMembers());
        assertEquals(command, CoopCombatInputCommand.decodeBody(command.encodeBody()));
    }

    @Test void legacyEmptyAndTrailingEntriesKeepTheirOriginalMeaning() {
        assertEquals(List.of(), CoopCombatEngineReplica.unpack(null));
        assertEquals(List.of(), CoopCombatEngineReplica.unpack(""));
        assertEquals("YQ,,Yg,", CoopCombatEngineReplica.pack(List.of("a", "", "b", "")));
        assertEquals(List.of("a", "", "b", ""), CoopCombatEngineReplica.unpack("YQ,,Yg,"));
        assertEquals("YQ,,Yg,", input("YQ,,Yg,").deployedMembers());
    }

    @Test void inputStillAllowsTwelveMembersAndRejectsThirteen() {
        assertEquals(12, CoopCombatEngineReplica.unpack(input("").withDeployment(java.util.Collections.nCopies(12, "a")).deployedMembers()).size());
        assertThrows(IllegalArgumentException.class,
                () -> input("").withDeployment(java.util.Collections.nCopies(13, "a")));
    }

    @Test void malformedAndOversizeInputListsStillFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> input("%%%"));
        assertThrows(IllegalArgumentException.class, () -> input("A"));
        assertThrows(IllegalArgumentException.class, () -> input("YQ".repeat(257)));
        assertThrows(IllegalArgumentException.class, () -> input("").withDeployment(List.of("a".repeat(385))));
    }
}

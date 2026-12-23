package coop.save;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DebrisLineageTest {
    @Test void sameHeadOnAnotherBranchDoesNotProveAncestry() {
        var before = new CoopAssetRevision.Revision("a",List.of("root","head"));
        assertFalse(new CoopAssetRevision.Revision("b",List.of("other","head","end")).follows(before));
        assertFalse(new CoopAssetRevision.Revision("b",List.of("root","head")).follows(before));
        assertTrue(new CoopAssetRevision.Revision("b",List.of("root","head","end")).follows(before));
    }

    @Test void repeatedTokenIsInvalidEvenWhenInventoryHashMatches() {
        String id = UUID.randomUUID().toString();
        String hash = coop.handshake.CoopChecksum.sha256Text("{}");
        var wire = Map.of("inventory",hash,"path",List.of(id,id));
        assertThrows(IllegalArgumentException.class,() -> CoopAssetRevision.verified(wire,Map.of()));
    }
}

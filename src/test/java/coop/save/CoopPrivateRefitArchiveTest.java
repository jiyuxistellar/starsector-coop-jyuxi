package coop.save;

import coop.campaign.CoopShipDetail;
import coop.fleet.CoopShipLoadout;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPrivateRefitArchiveTest {
    private static final String ID="d2a8", OWNER="p1", HULL="enforcer_default_D";

    private static CoopGuestSnapshot prize(String member, String hull, String variant, String owner) throws Exception {
        var snapshot=new CoopGuestSnapshot();
        snapshot.setPlayerId(OWNER);
        snapshot.setCampaignId("room");
        snapshot.setSeedString("seed");
        snapshot.setCapturedAtMillis(8);
        snapshot.setCredits(123);
        snapshot.setShips(List.of(new CoopGuestSnapshot.Ship(ID,HULL,"","prize","",.2f,.3f,"","","")));
        var detail=new CoopShipDetail(member,"prize",variant,hull,.2f,0,0,List.of(),List.of(),List.of(),
                List.of(),List.of(),Map.of(),Map.of());
        var checkpoint=Map.of("version",2,"revision",0,"owner",owner,"checkpoint","","carry","0",
                "receipts",Map.of(),"unpaid",Map.of());
        snapshot.setFleetImage(CoopGuestFleetImage.pack(Map.of("flagship",ID,"credits","123.0","cargo",Map.of(),
                "assetCheckpoint",checkpoint,"ships",Map.of(ID,Map.of("refit",detail.encode())))));
        return snapshot;
    }

    private static CoopGuestSnapshotRecoveryExecutor.Status check(CoopGuestSnapshot s) {
        Map<String,Object> map=new HashMap<>();
        map.put(CoopGuestSnapshotStore.PERSISTENT_KEY,s);
        var context=new CoopGuestSnapshotRecoveryExecutor.Context(OWNER,"room","seed",10);
        return CoopGuestSnapshotRecoveryExecutor.prepare(map,context).status();
    }

    @Test void recoveryPreviewRecognizesMemberBoundPrivateRefitWithoutChangingSummary() throws Exception {
        String id=CoopShipLoadout.privateVariantId(ID);
        assertEquals("coop_fit_e1c54618-3460-394f-aa07-464b3575d502",id);
        var saved=prize(ID,HULL,id,OWNER);
        var wire=saved.encodeBody();
        var restored=CoopGuestSnapshot.decodeBody(wire);
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.READY,check(restored));
        assertEquals(wire,restored.encodeBody());
    }

    @Test void blankStockIdNeverExcusesMissingProofOrAnotherOwnersShip() throws Exception {
        var bad=CoopGuestSnapshotRecoveryExecutor.Status.INVALID_PAYLOAD;
        String id=CoopShipLoadout.privateVariantId(ID);
        var saved=prize(ID,HULL,id,OWNER);
        saved.setFleetImage("");
        assertEquals(bad,check(saved));
        saved.setFleetImage("corrupt");
        assertEquals(bad,check(saved));
        assertEquals(bad,check(prize(ID,HULL,id,"other")));
        assertEquals(bad,check(prize("other",HULL,id,OWNER)));
        assertEquals(bad,check(prize(ID,"other",id,OWNER)));
        assertEquals(bad,check(prize(ID,HULL,CoopShipLoadout.privateVariantId("other"),OWNER)));
        assertEquals(bad,check(prize(ID,HULL,"unverified",OWNER)));
    }
}

package coop.career;
import coop.save.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static coop.testing.ApiProxies.proxy;
public final class ForceArchiveFixture {
    private final CareerAssetCheckpointTest.Assets player;
    public ForceArchiveFixture(String actor,AtomicInteger points) {
        player=new CareerAssetCheckpointTest.Assets(actor,180);
        player.playerStats=proxy(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,(method,args)->switch(method) {
            case "getLevel"->2;
            case "getStoryPoints"->points.get();
            case "getSkillsCopy"->List.of();
            default->null;
        });
    }
    public CoopGuestFleetImage.ForceImage transientRoster(String session,long seq){
        var snap=CoopGuestSnapshotFactory.capture(player.sector,session,player.owner,"owner","campaign","seed",seq);
        var regular=CoopGuestFleetImage.forceImage(snap);
        snap.setFleetImage("");
        var frame=Objects.requireNonNull(CoopGuestFleetImage.paymentEvidence(player.sector,snap));
        var copy=CoopGuestSnapshot.decodeBody(snap.encodeBody());
        org.junit.jupiter.api.Assertions.assertTrue(CoopGuestFleetImage.paymentOnly(copy));
        org.junit.jupiter.api.Assertions.assertEquals(regular.other(),frame.other());
        org.junit.jupiter.api.Assertions.assertEquals(regular.revision(),frame.revision());
        org.junit.jupiter.api.Assertions.assertEquals(frame,CoopGuestFleetImage.forceImage(copy));
        return frame;
    }
    public CoopGuestSnapshot snapshot(String session,long seq) {
        return CoopGuestSnapshotFactory.capture(player.sector,session,player.owner,"owner","campaign","seed",seq);
    }
    public CoopGuestFleetImage.ForceImage frame(String session,long seq) {
        var snap=CoopGuestSnapshotFactory.capture(player.sector,session,player.owner,"owner","campaign","seed",seq);
        var copy=CoopGuestSnapshot.decodeBody(snap.encodeBody());
        return java.util.Objects.requireNonNull(CoopGuestFleetImage.forceImage(copy));
    }
}

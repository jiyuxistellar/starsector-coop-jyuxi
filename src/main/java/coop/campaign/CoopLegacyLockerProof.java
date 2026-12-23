package coop.campaign;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import coop.compat.CoopNexCommandLedger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Legacy cargo has no origin receipt. Only an exact set of origin-qualified, uncrewed hulls can prove shared stock. */
final class CoopLegacyLockerProof {
    private static final CoopStoredShipDetails SHIPS=new CoopStoredShipDetails(CoopLegacyLockerProof.class);
    private CoopLegacyLockerProof() {}
    static String digest(String planet,String market,String owner,CargoAPI cargo,FleetDataAPI roster) {
        if(owner==null || owner.isBlank() || cargo==null || roster==null || cargo.getCredits()==null || cargo.getCredits().get()!=0f)return "";
        var stacks=cargo.getStacksCopy();
        if(stacks==null || stacks.stream().anyMatch(s->s==null || s.getSize()!=0f))return "";
        var members=roster.getMembersListCopy();if(members==null || members.isEmpty() || members.size()>512)return "";
        var hulls=new TreeMap<String,Object>();
        for(var member:members) {
            if(member==null || member.getId()==null || member.getId().isBlank() || member.getStatus()==null || member.getVariant()==null
                    || member.getCaptain()!=null && !member.getCaptain().isDefault())return "";
            var tracker=member.getRepairTracker();var detail=SHIPS.captureShipDetail(member);
            if(tracker==null || detail==null || !tracker.isMothballed())return "";
            String id=CoopMemberIds.wireId(owner,member.getId());
            if(!CoopMemberIds.isCoopId(id) || !Float.isFinite(tracker.getCRPriorToMothballing()) || !Float.isFinite(tracker.getBaseCR()))return "";
            String refit=detail.withMemberId(id).encode();
            var row=List.of(refit,Objects.toString(member.getVariant().getOriginalVariant(),""),member.getVariant().getTags().stream().sorted().toList(),
                    Float.toString(tracker.getCRPriorToMothballing()),Boolean.toString(tracker.isCrashMothballed()));
            if(hulls.putIfAbsent(id,row)!=null)return "";
        }
        try {
            byte[] bytes=CoopNexCommandLedger.json(List.of(planet,market,hulls)).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
}

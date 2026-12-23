package coop.combat;

import com.fs.starfarer.api.Global;
import coop.net.CoopMessages;
import java.util.*;
import static coop.handshake.CoopChecksum.sha256Text;
import static coop.compat.CoopNexCommandLedger.json;

/** Keep the marker on the original native fleet. A replacement at the same market has no right to it. */
final class CoopStationProof {
    static final String KEY="$coopDelegatedStationOperation";
    private CoopStationProof() {}
    static String arm(CoopStationAuthorityState.Anchor anchor) {
        var memory=anchor.fleet().getMemoryWithoutUpdate();
        String nonce=UUID.randomUUID().toString();
        memory.set(KEY,nonce);
        if (!nonce.equals(memory.get(KEY))) throw new IllegalStateException("空间站原操作无法核实");
        return version(anchor);
    }
    static String version(CoopStationAuthorityState.Anchor anchor) {
        if (anchor==null || !(anchor.fleet().getMemoryWithoutUpdate().get(KEY) instanceof String token)
                || token.isBlank() || anchor.fleet().getBattle()!=null) return "";
        return sha256Text(json(List.of(token,anchor.market().getId(),anchor.fleet().getId(),
                anchor.member().getId(),anchor.state().fingerprint())));
    }
    static boolean valid(Map<String,Object> row,CoopMessages.Message msg) {
        try {
            var raw=CoopMessages.payload(msg).optionalString("stationReceiptV1","");
            if (!(row.get("station") instanceof String body)) return raw.isEmpty();
            var before=CoopStationAuthorityState.State.parse(body);
            var result=CoopWorldEvidence.result(msg);
            if (!before.target().equals(row.get("target"))) return false;
            if (result.destroyedFleetIds().contains(before.target())) return raw.isEmpty() && "WIN".equals(result.outcome());
            var receipt=CoopStationAuthorityState.Receipt.parse(raw);
            var matches=result.survivingFleets().stream().filter(f->before.target().equals(f.coopFleetId())).toList();
            return matches.size()==1 && matches.get(0).members().size()==1
                    && before.hull().equals(matches.get(0).members().get(0).hullId())
                    && receipt.round().equals(row.get("battle")) && receipt.lease().equals(row.get("returnLease"))
                    && before.fingerprint().equals(receipt.baseline()) && before.acceptsDamage(receipt.after());
        } catch(RuntimeException invalid) {return false;}
    }
    static CoopBattleResultReconciler.StationReconcile prepare(Map<String,Object> row,CoopBattleResult result,
            CoopEncounterTargetHolds holds,java.util.function.Consumer<String> written) {
        String target=(String)row.get("target");
        String encounter=(String)row.get("encounter");
        var msg=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),(String)row.get("actor"));
        var original=CoopStationAuthorityState.read(Global.getSector(),target);
        if (!CoopWorldEvidence.APPLYING.equals(row.get("state")) || !valid(row,msg)
                || !CoopWorldEvidence.result(msg).equals(result)
                || !version(original).equals(row.get("version")) || holds.heldByAnother(encounter,target)
                || !result.battleId().equals(CoopDelegatedReceipt.table(Global.getSector().getPersistentData(),CoopWorldEvidence.INDEX).get(target))
                || CoopEncounterTargetHolds.pendingOutsideWorldJournal(Global.getSector(),target,null))
            throw new IllegalStateException("空间站委托原件、占用或战损已经变化");
        if (result.destroyedFleetIds().contains(target)) {
            var save=Global.getSector().getPersistentData();
            if (!(save.get("coop.delegatedBattleJournal.v1") instanceof Map<?,?> journal)
                    || !target.equals(journal.get(result.battleId()+":targetDefeated")))
                throw new IllegalStateException("缺少同轮空间站全毁记录");
            return null;
        }
        var receipt=CoopStationAuthorityState.Receipt.parse(CoopMessages.payload(msg).requiredString("stationReceiptV1"));
        return new CoopBattleResultReconciler.StationReconcile(target,()->{
            var fresh=CoopStationAuthorityState.read(Global.getSector(),target);
            if (!original.sameOriginal(fresh) || !version(fresh).equals(row.get("version"))
                    || holds.heldByAnother(encounter,target) || !fresh.write(receipt.after())) return false;
            written.accept(target);return true;
        });
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import coop.save.*;
import coop.seed.CoopSeedSync;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.career.DebrisFleetBinding.require;

/**
 * For first-visit operations do not rely on an extra engine object reference crossing XStream.
 * A save pairs one immutable observation with a nonce on the original terrain. Matching names,
 * client state and timeouts cannot reconstruct this evidence. Old registrations keep their pins.
 */
public final class DebrisVisitSave {
    private DebrisVisitSave() {}
    static final String OBS="coop.career.debrisVisitSaves.v1";
    private static final String COLD="coop.career.debrisDetachedAfterLoad.v1";
    static final String PINS="coop.career.debrisJournalPins.v1";
    private static final String OPS="coop.career.debrisOperations.v1";
    static String marker(String id) { return "$coopB16saved_"+id; }

    @SuppressWarnings("unchecked")
    private static Map<String,DebrisFieldTerrainPlugin> pins(Map<String,Object> save) {
        return (Map<String,DebrisFieldTerrainPlugin>)save.computeIfAbsent(PINS,ignored->new LinkedHashMap<>());
    }
    private static DebrisHostJournal.Ticket identity(Map<String,Object> save,String id,Map<String,Object> row) {
        var key=(List<?>)CoopJson.parse((String)row.get("ticket"));
        var t=new DebrisHostJournal.Ticket((String)save.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID),
                (String)save.get(DebrisHostRecovery.BRANCH),(String)row.get("owner"),(String)key.get(4),(String)key.get(5),id);
        require(t.binding().equals(row.get("ticket")) && t.site().equals(row.get("site"))
                && t.branch().equals(row.get("branchPinned")) && row.containsKey("visitDigest")
                && Set.of("PREPARED","RECONCILING").contains(row.get("state")));
        return t;
    }
    private static DebrisFieldTerrainPlugin locate(SectorAPI sector,DebrisHostJournal.Ticket t) {
        return DebrisFirstVisit.resolve(CoopWorldIdentityRegistry.resolveLocation(sector,t.location()),t.field());
    }
    private static String stamp(Map<String,Object> save,DebrisHostJournal.Ticket t,String raw,
                                DebrisFieldTerrainPlugin terrain,String nonce) {
        var image=DebrisLocalVisit.image(save,t);
        require(t.owner().equals(image.getPlayerId()) && t.campaign().equals(image.getCampaignId())
                && nonce.equals(UUID.fromString(nonce).toString()));
        return CoopChecksum.sha256Text(json(List.of("B16/terrain-save/1",nonce,t.binding(),raw,
                CoopDebrisArchive.fingerprint(image),SharedDebrisSalvage.cursor(terrain,false).wire(),
                Float.toHexString(terrain.getParams().baseDensity),DebrisNativeSource.signature(terrain))));
    }

    /** The immutable operation already contains its original result hash. Never bless replacement loot here. */
    public static void before(SectorAPI sector) {
        if (sector==null) return;
        var save=sector.getPersistentData();
        if (!(save.get(OPS) instanceof Map<?,?> ops) || !(save.get(PINS) instanceof Map<?,?> current)
                || current.isEmpty()) return;
        for (var id:new ArrayList<>(current.keySet())) {
            if (!(id instanceof String key) || !(ops.get(id) instanceof String raw)) continue;
            try {
                var row=CoopDebrisFence.checked(raw);
                if (!row.containsKey("visitDigest")) continue;
                // A callback can fail after the terminal write and before the runtime pin is removed.
                if (Set.of("ABORTED","COMMITTED").contains(row.get("state"))) {
                    pins(save).remove(key);
                    continue;
                }
                var obs=CareerBoard.table(save,"debrisVisitSaves");
                var terrain=pins(save).get(key);
                require(!obs.containsKey(key));
                var t=identity(save,key,row);
                require(terrain!=null && terrain==locate(sector,t));
                String nonce=UUID.randomUUID().toString();
                var witness=stamp(save,t,raw,terrain,nonce);
                var memory=terrain.getEntity().getMemoryWithoutUpdate();
                memory.set(marker(key),nonce);
                require(nonce.equals(memory.get(marker(key))));
                obs.put(key,witness);
                require(save.get(OBS)==obs && witness.equals(obs.get(key)));
                pins(save).remove(key);
                require(!pins(save).containsKey(key));
            } catch (RuntimeException | LinkageError ex) {
                // The normal save veto restores earlier pins. Never publish a live
                // terrain reference in place of its authenticated cold witness.
                throw new IllegalStateException("B16 cannot attest to saved terrain. Retaining order "+key,ex);
            }
        }
    }

    /** A direct reference in a loaded game is never a substitute for the saved witness. */
    public static void loaded(SectorAPI sector) {
        if (sector==null) return;
        var save=sector.getPersistentData();
        if (!(save.get(OPS) instanceof Map<?,?> ops)) return;
        if (save.get(PINS) instanceof Map<?,?> table) for (var id:new ArrayList<>(table.keySet())) {
            if (ops.get(id) instanceof String raw && raw.contains("\"visitDigest\"")) table.remove(id);
        }
        // Only a cold read, never a save callback on the live calculating stack, can
        // certify interruption. Keep the exact operation hash until owner authentication.
        save.remove(COLD);
        if (save.get(OBS) instanceof Map<?,?> obs) {
            var awaiting=new LinkedHashMap<String,String>();
            for (var key:obs.keySet()) {
                if (!(key instanceof String id) || !(ops.get(id) instanceof String raw)) continue;
                try {
                    var row=CoopDebrisFence.checked(raw);
                    if ("PREPARED".equals(row.get("state")) && "GUEST".equals(row.get("paired"))
                            && Set.of("NOT_STARTED","CALCULATING_DETACHED").contains(row.get("native"))
                            && id.equals(identity(save,id,row).id()))
                        awaiting.put(id,CoopChecksum.sha256Text(raw));
                } catch (RuntimeException malformed) { /* never release a damaged input */ }
            }
            if (!awaiting.isEmpty()) save.put(COLD,awaiting);
        }
        restore(sector);
    }

    static boolean coldDetached(Map<String,Object> save,String id,String raw) {
        return save.get(COLD) instanceof Map<?,?> cold && CoopChecksum.sha256Text(raw).equals(cold.get(id))
                && save.get(PINS) instanceof Map<?,?> pins && pins.get(id) instanceof DebrisFieldTerrainPlugin
                && !(save.get(OBS) instanceof Map<?,?> obs && obs.containsKey(id));
    }
    static void retired(Map<String,Object> save,String id) {
        if (save.get(COLD) instanceof Map<?,?> cold) cold.remove(id);
    }

    /** Idempotent after a successful or failed save. Retry at authenticated sync when the world index exists. */
    public static void restore(SectorAPI sector) {
        if (sector==null) return;
        var save=sector.getPersistentData();
        if (!(save.get(OBS) instanceof Map<?,?> obs) || obs.isEmpty()
                || !(save.get(OPS) instanceof Map<?,?> ops)) return;
        for (var item:new ArrayList<>(obs.entrySet())) {
            if (!(item.getKey() instanceof String id) || !(ops.get(id) instanceof String raw)) continue;
            try {
                var row=CoopDebrisFence.checked(raw);
                var t=identity(save,id,row);
                var terrain=locate(sector,t);
                var memory=terrain.getEntity().getMemoryWithoutUpdate();
                var nonce=(String)memory.get(marker(id));
                require(stamp(save,t,raw,terrain,nonce).equals(item.getValue()));
                var table=pins(save);
                require(!table.containsKey(id) || table.get(id)==terrain);
                table.put(id,terrain);
                require(save.get(PINS)==table && table.get(id)==terrain);
                obs.remove(id);
                require(!obs.containsKey(id));
                memory.unset(marker(id));
            } catch (RuntimeException | LinkageError mismatch) {
                // Keep the exact save observation. No reset, fallback by id, debit, refund or second roll.
            }
        }
    }
}

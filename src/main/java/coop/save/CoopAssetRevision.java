package coop.save;

import coop.handshake.CoopChecksum;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Each personal asset keeps its own lineage across capture, save and recovery. */
enum CoopAssetRevision {
    CARGO("coop.recovery.cargoRevision."), WALLET("coop.recovery.walletRevision."),
    PROGRESS("coop.recovery.progressRevision.");

    private final String prefix;

    CoopAssetRevision(String prefix) {this.prefix=prefix;}

    record Revision(String inventory, List<String> path) {
        String head() {return path.get(path.size()-1);}
        Map<String,Object> wire() {return Map.of("inventory",inventory,"path",path);}
        boolean follows(Revision earlier) {
            int before=earlier.path().size();
            return path.size()>=before && path.subList(0,before).equals(earlier.path())
                    && (path.size()>before || inventory.equals(earlier.inventory()));
        }
        boolean describes(Object value) {return inventory.equals(digest(value));}
    }

    private String key(String player) {return prefix+CoopChecksum.sha256Text(player);}

    private static String digest(Object inventory) {
        return CoopChecksum.sha256Text(json(inventory));
    }

    private static Revision read(Object raw) {
        if (raw==null) return null;
        if (!(raw instanceof Map<?,?> row) || !(row.get("inventory") instanceof String inventory)
                || !inventory.matches("[0-9a-f]{64}") || !(row.get("path") instanceof List<?> path) || path.isEmpty())
            throw new IllegalArgumentException("货舱版本归档无效");
        var tokens=new ArrayList<String>(path.size());
        var seen=new java.util.HashSet<String>();
        for (Object value:path) {
            if (!(value instanceof String token) || !seen.add(token) || token.length()!=36 || !UUID.fromString(token).toString().equals(token))
                throw new IllegalArgumentException("货舱版本编号无效");
            tokens.add(token);
        }
        return new Revision(inventory,List.copyOf(tokens));
    }

    static Revision verified(Object raw,Object inventory) {
        var revision=read(raw);
        if (revision!=null && !revision.inventory().equals(digest(inventory)))
            throw new IllegalArgumentException("货舱版本与实物不一致");
        return revision;
    }

    Revision current(Map<String,Object> save,String player) {return read(save.get(key(player)));}

    String identity(Map<String,Object> save,String player) {
        if (save!=null && save.get(key(player)) instanceof Map<?,?> row
                && row.get("path") instanceof List<?> path && !path.isEmpty()
                && path.get(path.size()-1) instanceof String head) return head;
        return "";
    }

    // Campaign thread. A local capture is the only authority for a transition
    // after load. A copied map, an installed archive or a new sector has none.
    private record Observed(java.lang.ref.WeakReference<Map<String,Object>> data,
                            String owner, Revision previous, Revision current) {}
    private Observed lastCapture;
    Revision observedParent(Map<String,Object> data,String owner,Revision current) {
        var seen=lastCapture;
        return seen!=null && seen.data.get()==data && seen.owner.equals(owner) && seen.current.equals(current)
                ? seen.previous : null;
    }

    Revision record(Map<String,Object> save,String player,Object inventory,boolean pristine) {
        var prior=current(save,player);
        String hash=digest(inventory);
        if (prior==null && pristine) return null;
        if (prior!=null && prior.inventory().equals(hash)) return prior;
        var path=new ArrayList<String>();
        if (prior!=null) path.addAll(prior.path());
        path.add(UUID.randomUUID().toString());
        var now=new Revision(hash,List.copyOf(path));
        install(save,player,now);
        if (this==CARGO && prior!=null)
            lastCapture=new Observed(new java.lang.ref.WeakReference<>(save),player,prior,now);
        return now;
    }

    void install(Map<String,Object> save,String player,Revision revision) {
        if (this==CARGO) lastCapture=null;
        if (revision==null) save.remove(key(player));
        else save.put(key(player),revision.wire());
    }
}

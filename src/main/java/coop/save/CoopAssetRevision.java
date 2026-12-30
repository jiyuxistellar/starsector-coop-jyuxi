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
    // The amount is transient and is never proof by itself. A consumer must
    // still reconstruct every stack and match its original revision.
    record Capture(Revision revision,String supplies) {}
    private static Capture measured(Revision now,Object inventory) {
        String key=CoopDebrisArchive.key(com.fs.starfarer.api.impl.campaign.ids.Commodities.SUPPLIES);
        if(inventory instanceof Map<?,?> map) {
            if(!map.containsKey(key))return new Capture(now,"0.0");
            if(map.get(key) instanceof String amount)return new Capture(now,amount);
        }
        return new Capture(now,"");
    }
    private record Observed(java.lang.ref.WeakReference<Map<String,Object>> data,
                            String owner, Revision previous, Revision current, List<Capture> history) {}
    private Observed lastCapture;
    Revision observedParent(Map<String,Object> data,String owner,Revision current) {
        var seen=lastCapture;
        return seen!=null && seen.data.get()==data && seen.owner.equals(owner) && seen.current.equals(current)
                ? seen.previous : null;
    }

    // Volatile, per-sector evidence. Never reconstruct a capture by matching
    // amounts, and invalidate on archive install or on a different owner.
    List<Capture> observedSince(Map<String,Object> data,String owner,Revision current,int depth) {
        var seen=lastCapture;
        if (observedParent(data,owner,current)==null) return List.of();
        var h=seen.history;
        for(int i=0;i<h.size();i++) if(h.get(i).revision().path().size()==depth) return h.subList(i,h.size());
        return List.of();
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
        var captures=new ArrayList<Capture>();
        if (this==CARGO && prior!=null) {
            if(observedParent(save,player,prior)!=null) captures.addAll(lastCapture.history);
            else captures.add(new Capture(prior,""));
            if(captures.size()>=64) captures.remove(0);
            captures.add(measured(now,inventory));
        }
        install(save,player,now);
        if(this==CARGO && Boolean.getBoolean("coop.cutAudit"))
            coop.util.CoopCutTrace.change("B16_CAPTURE",player,()->{
                var cargo=(Map<?,?>)inventory;
                return "depth="+now.path().size()+" revision="+now.head()+" inventory="+now.inventory()
                        +" prior="+(prior==null?"-":prior.head())+" supplies="+measured(now,inventory).supplies()
                        +" machine="+cargo.get(CoopDebrisArchive.key("heavy_machinery"))
                        +" crew="+cargo.get(CoopDebrisArchive.key("crew"))
                        +" fuel="+cargo.get(CoopDebrisArchive.key("fuel"));
            });
        if (!captures.isEmpty())
            lastCapture=new Observed(new java.lang.ref.WeakReference<>(save),player,prior,now,List.copyOf(captures));
        return now;
    }

    void install(Map<String,Object> save,String player,Revision revision) {
        if (this==CARGO) lastCapture=null;
        // Do not advance PRE_SUPPLY, advertise a capture or complete an archive
        // restore until this exact head (including its lineage) is readable.
        var slot=key(player);
        if (revision==null) {
            save.remove(slot);
            if (save.containsKey(slot)) throw new IllegalStateException("个人资产版本未能移除");
        } else {
            var expected=revision.wire();
            save.put(slot,expected);
            if (!expected.equals(save.get(slot))) throw new IllegalStateException("个人资产版本写后核对失败");
        }
    }
}

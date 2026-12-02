package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.*;
import java.util.function.Supplier;

/** Sector-persisted native identity references; counters never reuse a retired ID. */
public final class CoopNexStableIds {
    private CoopNexStableIds() { }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> refs(SectorAPI sector,String domain) {
        Object value=sector.getPersistentData().get("coop.nex.intelRefs."+domain);
        if(value==null){value=new LinkedHashMap<String,Object>();sector.getPersistentData().put("coop.nex.intelRefs."+domain,value);}
        if(!(value instanceof Map))throw new IllegalStateException("invalid Nex identity store");
        return (Map<String,Object>)value;
    }
    public static synchronized String id(SectorAPI sector,Object intel,String domain,Supplier<String> fallback) {
        if(sector==null||sector.getPersistentData()==null)return fallback.get();
        Map<String,Object> refs=refs(sector,domain);
        for(var e:refs.entrySet())if(e.getValue()==intel)return e.getKey();
        if(refs.size()>=4096)throw new IllegalStateException("Nex identity cap");
        String key="coop.nex.intelSeq."+domain;Object old=sector.getPersistentData().get(key);
        if(old!=null&&(!(old instanceof Long)||(Long)old<0))throw new IllegalStateException("invalid Nex counter");
        long seq=Math.incrementExact(old==null?0:(Long)old);
        String id=domain+"-"+String.format(java.util.Locale.ROOT,"%016X",seq);
        sector.getPersistentData().put(key,seq);refs.put(id,intel);return id;
    }
    public static synchronized void prune(SectorAPI sector,String domain,Set<Object> live) {
        if(sector!=null&&sector.getPersistentData()!=null)refs(sector,domain).values().removeIf(v->!live.contains(v));
    }
}

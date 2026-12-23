package coop.combat;

import java.util.*;

/** A page of the local native deployment. This is only a request for the existing
 * authority deployer. It must never be used as evidence for rewards or ship losses. */
final class CoopDeploymentReport {
    private static final int LIMIT=12, WIRE_LIMIT=512;
    private List<String> selected=List.of();
    private String observedEpoch="";
    private long observedAt,observedBase;
    private int cursor;

    void sample(List<String> ids,String epoch,long base,long now){
        if(epoch.isEmpty() || ids.isEmpty() || ids.size()>256){clear();return;}
        if(!epoch.equals(observedEpoch)||base!=observedBase||!selected.equals(ids))cursor=0;
        observedAt=now;observedEpoch=epoch;observedBase=base;selected=List.copyOf(ids);
    }

    void clear(){selected=List.of();cursor=0;observedEpoch="";}

    void attach(CoopCombatSyncJson report,String epoch,long base,long now){
        if(selected.isEmpty()||!observedEpoch.equals(epoch)||base!=observedBase
                ||now<observedAt||now-observedAt>1000)return;
        var page=new ArrayList<String>();int bytes=0;
        // Independent cursor: sampling the periodic UDP cursor at 1 Hz can starve later hulls.
        for(int i=0;i<selected.size()&&page.size()<LIMIT;i++){
            String id=selected.get(cursor);
            if(id.isBlank()||id.length()>128){clear();return;}
            int cost=CoopCombatStringListCodec.pack(List.of(id)).length()+(page.isEmpty()?0:1);
            if(bytes+cost>WIRE_LIMIT)break;
            page.add(id);bytes+=cost;cursor=(cursor+1)%selected.size();
        }
        if(!page.isEmpty())report.put("deploymentBase",base)
                .put("deploymentPage",CoopCombatStringListCodec.pack(page));
    }

    static List<String> page(CoopCombatSyncJson data,long base){
        if(!(data.opt("deploymentPage") instanceof String raw)||raw.isEmpty()||raw.length()>WIRE_LIMIT
                ||!(data.opt("deploymentBase") instanceof Number n)||!Long.toString(base).equals(n.toString()))
            return List.of();
        try{
            var ids=CoopCombatStringListCodec.unpack(raw);
            if(ids.size()>LIMIT||ids.stream().anyMatch(x->x.isBlank()||x.length()>128)
                    ||new HashSet<>(ids).size()!=ids.size()||!raw.equals(CoopCombatStringListCodec.pack(ids)))return List.of();
            return List.copyOf(ids);
        }catch(IllegalArgumentException badPage){return List.of();}
    }
}

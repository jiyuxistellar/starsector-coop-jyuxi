package coop.combat;

import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * H records an authenticated choice, never a live engine, menu or lease.
 * One replacement transfers both occupancy and the only admissible child.
 * Readers of an earlier save-cut implementation fail its domain comparison.
 */
public final class CoopFreeSoloLedger {
    public static final String KEY="coop.soloFreeChoices.v1";
    private static final String PERMITS="coop.rewardBattlePermits.v1";
    private static final String SELECTED="SELECTED",ENTERED="ENTERED",SETTLED="SETTLED";
    private CoopFreeSoloLedger() {}
    public static String version(String build) {
        return CoopFreeSoloChoice.enabled()?build+"+soloFreeV1":build;
    }
    private static void check(boolean ok) {
        if(!ok) throw new IllegalStateException("免费追击原单与战役、原席或入场凭据不一致，请保留旧档。");
    }
    private static String hash(String s) {return CoopChecksum.sha256Text(s);}
    private static String text(Map<String,?> data,String key) {
        if(data.get(key) instanceof String s && !s.isBlank())return s;
        throw new IllegalStateException("免费追击凭据缺少 "+key);
    }
    private static String branch(Map<String,Object> data,String room,String host) {
        return hash(json(List.of(text(data,"coop.campaignId"),text(data,"coop.seedString"),room,host)));
    }
    @SuppressWarnings("unchecked")
    private static Map<String,String> table(Map<String,Object> data) {
        if(data==null || !data.containsKey(KEY))return Map.of();
        if(!(data.get(KEY) instanceof Map<?,?> t) || t.isEmpty())throw new IllegalStateException("免费追击凭据表损坏");
        return (Map<String,String>)t;
    }
    private static CoopFreeSoloChoice ticket(Map<String,String> r) {
        return new CoopFreeSoloChoice(text(r,"parent"),text(r,"binding"),text(r,"owner"),text(r,"target"),
                text(r,"version"),text(r,"member"),text(r,"operation"),text(r,"child"),text(r,"menu"));
    }
    private static Map<String,String> read(Map<String,Object> data,String parent,String raw) {
        check(raw!=null && raw.length()>64 && raw.startsWith(hash(raw.substring(64))));
        var r=new TreeMap<String,String>();
        CoopJson.parseObject(raw.substring(64)).forEach((k,v)->r.put(k,(String)v));
        var order=ticket(r);
        String room=text(r,"room"),host=text(r,"host");
        check("1".equals(r.get("v")) && parent.equals(order.parent()) && !parent.equals(order.child())
                && !host.equals(order.owner()) && CoopBattleIdentity.belongsTo(parent,room,order.owner())
                && CoopBattleIdentity.belongsTo(order.child(),room,order.owner())
                && UUID.fromString(order.operation()).toString().equals(order.operation())
                && UUID.fromString(order.menu()).toString().equals(order.menu())
                && "PURSUE".equals(r.get("option")) && "WIN".equals(r.get("outcome"))
                && branch(data,room,host).equals(r.get("branch")) && text(data,"coop.campaignId").equals(r.get("campaign"))
                && Long.parseLong(text(r,"deadline"))>0 && Long.parseLong(text(r,"sequence"))>=0);
        for(String k:List.of("binding","version","permit","source"))check(text(r,k).matches("[0-9a-f]{64}"));
        var entry=r.get("entry");
        switch(text(r,"state")) {
            case SELECTED -> check(parent.equals(r.get("occupied")) && "".equals(entry) && "".equals(r.get("settled")));
            case ENTERED -> check(order.child().equals(r.get("occupied")) && order.child().equals(entry)
                    && "".equals(r.get("settled")));
            case SETTLED -> check("".equals(r.get("occupied")) && ("".equals(entry) && parent.equals(r.get("settled"))
                    || order.child().equals(entry) && order.child().equals(r.get("settled"))));
            default -> throw new IllegalStateException("未知的免费追击状态");
        }
        return r;
    }
    private static Map<String,String> find(Map<String,Object> data,String parent) {
        String raw=table(data).get(parent);
        return raw==null?Map.of():read(data,parent,raw);
    }
    private static void save(Map<String,Object> data,Map<String,String> r) {
        String parent=r.get("parent"),body=json(r),raw=hash(body)+body;
        check(read(data,parent,raw).equals(r));
        var next=new LinkedHashMap<>(table(data));
        next.put(parent,raw);
        data.put(KEY,next);
        check(raw.equals(table(data).get(parent)));
    }
    private static boolean permitMatches(Map<String,Object> data,Map<String,String> r) {
        if(!(data.get(PERMITS) instanceof Map<?,?> all))return false;
        for(var e:all.entrySet()) {
            if(!(e.getKey() instanceof String id) || !hash(id).equals(r.get("permit")))continue;
            try {
                var p=new org.json.JSONObject((String)e.getValue());
                var players=p.getJSONArray("players");
                return id.equals(p.getString("id")) && r.get("host").equals(p.getString("authority"))
                        && r.get("room").equals(p.getString("soloStockSession")) && p.getString("battle").isEmpty()
                        && r.get("target").equals(p.getString("target")) && r.get("owner").equals(p.getString("producer"))
                        && players.length()==1 && r.get("owner").equals(players.getString(0))
                        && p.getBoolean("participantsSealed") && p.getBoolean("settlementReady");
            } catch(org.json.JSONException invalid){return false;}
        }
        return false;
    }
    /** Validate the whole cut, including the original entitlement. No fallback to an empty extension. */
    public static boolean verifyArchive(Map<String,Object> data) {
        var ids=new HashSet<String>();var targets=new HashSet<String>();var operations=new HashSet<String>();
        for(var e:table(data).entrySet()) {
            var r=read(data,e.getKey(),e.getValue());
            check(ids.add(e.getKey()) && ids.add(r.get("child")) && operations.add(r.get("operation")));
            if(SETTLED.equals(r.get("state")))continue;
            check(CoopFreeSoloChoice.enabled() && SELECTED.equals(r.get("state"))
                    && targets.add(r.get("target")) && permitMatches(data,r)
                    && !CoopGuestForce.exists(data,e.getKey()));
        }
        return !targets.isEmpty();
    }
    static boolean select(Map<String,Object> data,CoopGuestForce.Scope scope,CoopFreeSoloChoice order,
                          long deadline,String host,String lease,long sequence) {
        if(!CoopFreeSoloChoice.enabled() || !order.valid(scope) || sequence<0 || lease==null || lease.isBlank())return false;
        for(var e:table(data).entrySet()) {
            var row=read(data,e.getKey(),e.getValue());
            var old=ticket(row);
            if(!SETTLED.equals(row.get("state")) && old.target().equals(order.target())
                    || old.operation().equals(order.operation()) || old.menu().equals(order.menu())
                    || row.get("permit").equals(hash(scope.permit()))
                    || !Collections.disjoint(List.of(order.parent(),order.child()),List.of(old.parent(),old.child())))return false;
        }
        var r=new TreeMap<String,String>();
        r.put("v","1");r.put("room",scope.session());r.put("host",host);r.put("campaign",text(data,"coop.campaignId"));
        r.put("branch",branch(data,scope.session(),host));r.put("binding",order.binding());r.put("permit",hash(scope.permit()));
        r.put("owner",order.owner());r.put("parent",order.parent());r.put("target",order.target());r.put("version",order.version());
        r.put("member",order.member());r.put("outcome","WIN");r.put("menu",order.menu());r.put("option","PURSUE");
        r.put("operation",order.operation());r.put("child",order.child());r.put("deadline",Long.toString(deadline));
        r.put("state",SELECTED);r.put("occupied",order.parent());r.put("entry","");r.put("settled","");
        r.put("source",hash(lease));r.put("sequence",Long.toString(sequence));
        if(!permitMatches(data,r))return false;
        save(data,r);return true;
    }
    static boolean selected(Map<String,Object> data,CoopFreeSoloChoice order,long deadline) {
        var r=find(data,order.parent());
        return SELECTED.equals(r.get("state")) && order.equals(ticket(r))
                && Long.toString(deadline).equals(r.get("deadline")) && permitMatches(data,r);
    }
    static boolean enter(Map<String,Object> data,CoopFreeSoloChoice order,long deadline) {
        if(!CoopFreeSoloChoice.enabled() || !selected(data,order,deadline))return false;
        var r=find(data,order.parent());
        r.put("state",ENTERED);r.put("occupied",order.child());r.put("entry",order.child());
        save(data,r);return true;
    }
    static boolean held(Map<String,Object> data,String target) {
        if(target==null || target.isBlank())return false;
        String literal="\"target\":"+json(target);
        for(var e:table(data).entrySet()) {
            if(!e.getValue().contains(literal))continue;
            var r=read(data,e.getKey(),e.getValue());
            if(target.equals(r.get("target")) && !SETTLED.equals(r.get("state")))return true;
        }
        return false;
    }
    static boolean recorded(Map<String,Object> data,String round) {
        for(var e:table(data).entrySet()) {
            if(e.getKey().equals(round) || e.getValue().contains("\"child\":"+json(round))
                    && round.equals(read(data,e.getKey(),e.getValue()).get("child")))return true;
        }
        return false;
    }
    // A cold load may answer only with history. Never hand back an actionable SELECTED.
    static String history(Map<String,Object> data,CoopFreeSoloChoice order,String actor) {
        var r=find(data,order.parent());
        if(r.isEmpty() || !actor.equals(r.get("owner")) || !ticket(r).equals(order))return "DENIED";
        return r.get("entry").isEmpty()?"EXPIRED":"ENTERED";
    }
    static boolean laterParent(Map<String,Object> data,CoopBattleResult result,String lease,long sequence,String version) {
        var r=find(data,result.battleId());
        return SELECTED.equals(r.get("state")) && result.engagingPlayerId().equals(r.get("owner"))
                && "WIN".equals(result.outcome()) && result.involvedFleetIds().equals(List.of(r.get("target")))
                && version.equals(r.get("version")) && permitMatches(data,r) && hash(lease).equals(r.get("source"))
                && sequence>Long.parseLong(r.get("sequence"));
    }
    static void settle(Map<String,Object> data,CoopFreeSoloChoice order,String round) {
        var r=find(data,order.parent());
        check(order.equals(ticket(r)) && permitMatches(data,r));
        // A put may have completed before its caller saw an exception. Only
        // accept a readback for this precise terminal round, never its sibling.
        if(SETTLED.equals(r.get("state"))) {
            check(round.equals(r.get("settled")));
            return;
        }
        check(round.equals(r.get("occupied")));
        r.put("state",SETTLED);r.put("occupied","");r.put("settled",round);
        save(data,r);
    }
}

package coop.combat;

import coop.net.CoopJson;
import coop.net.CoopMessages;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.net.CoopMessages.Type.*;

/** Original encounter v1. Neither the wire request nor the receipt is a fresh fleet invitation. */
record CoopFreeSoloChoice(String parent, String binding, String owner, String target,
                          String version, String member, String operation, String child, String menu) {
    static final String CAP = "soloFreeV1";
    static boolean enabled() { return Boolean.parseBoolean(System.getProperty("coop.soloFreeV1","true")); }
    static CoopMessages.Message mark(CoopMessages.Message begin, CoopFreeSoloChoice ticket, String lease) {
        var fields = new LinkedHashMap<>(CoopJson.parseObject(begin.payloadJson()));
        fields.put(CAP,"1");
        if (ticket != null) fields.put("soloFreeEntry",ticket.fields("ENTRY",lease));
        return new CoopMessages.Message(begin.type(),begin.sessionId(),begin.seq(),begin.sentAtMillis(),json(fields));
    }

    static CoopFreeSoloChoice offer(CoopGuestForce.Scope scope,String version) {
        return new CoopFreeSoloChoice(scope.round(),scope.binding(),scope.owner(),scope.target(),version,"","","","");
    }

    CoopFreeSoloChoice choose(String ship,String next,String revision) {
        return new CoopFreeSoloChoice(parent,binding,owner,target,version,ship,UUID.randomUUID().toString(),next,revision);
    }

    boolean matches(CoopGuestForce.Scope scope) {
        return scope!=null && parent.equals(scope.round()) && binding.equals(scope.binding())
                && owner.equals(scope.owner()) && target.equals(scope.target()) && version.matches("[0-9a-f]{64}");
    }
    boolean valid(CoopGuestForce.Scope scope) {
        if (!matches(scope) || member.isBlank() || member.length()>512 || parent.equals(child)
                || !CoopBattleIdentity.belongsTo(child,scope.session(),owner)) return false;
        try { return UUID.fromString(operation).toString().equals(operation) && UUID.fromString(menu).toString().equals(menu); }
        catch(IllegalArgumentException malformed){return false;}
    }
    private Map<String,String> fields(String action, String lease) {
        return Map.ofEntries(Map.entry(CAP,"1"),Map.entry("action",action),Map.entry("parent",parent),
                Map.entry("binding",binding),Map.entry("owner",owner),Map.entry("target",target),
                Map.entry("version",version),Map.entry("member",member),Map.entry("operation",operation),
                Map.entry("child",child),Map.entry("lease",lease),Map.entry("option","PURSUE"),
                Map.entry("menu",menu),Map.entry("availability","enabled-free"));
    }
    CoopMessages.Message menuOffer(String session,String lease,long seq,long now) {
        return new CoopMessages.Message(BATTLE_INVITE_REQUEST,session,seq,now,json(fields("OFFER",lease)));
    }
    CoopMessages.Message wire(String session, String action,String lease,long seq,long now) {
        return new CoopMessages.Message(Set.of("SELECT","QUERY").contains(action)
                ? BATTLE_INVITE_REQUEST : BATTLE_INVITE_DECLINE,session,seq,now,json(fields(action,lease)));
    }
    static CoopFreeSoloChoice read(CoopMessages.Payload p,String lease) {
        if (lease==null || lease.isBlank() || !lease.equals(p.requiredString("lease"))
                || !"1".equals(p.requiredString(CAP)) || !"PURSUE".equals(p.requiredString("option"))
                || !"enabled-free".equals(p.requiredString("availability")) || p.raw().size()!=14) throw new IllegalArgumentException("free solo scope");
        p.requiredString("action");
        return new CoopFreeSoloChoice(p.requiredString("parent"),p.requiredString("binding"),p.requiredString("owner"),
                p.requiredString("target"),p.requiredString("version"),p.requiredString("member"),
                p.requiredString("operation"),p.requiredString("child"),p.requiredString("menu"));
    }
    boolean matchesEntry(CoopMessages.Payload begin,String lease) {
        return "1".equals(begin.optionalString(CAP,""))
                && fields("ENTRY",lease).equals(begin.raw().get("soloFreeEntry"));
    }
}

package coop.newgame;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.json.JSONObject;

/** Immutable read-only preparation offer. Never admits a player or changes game state. */
public final class CoopWorldSetupExchange {
    public static final String FILE="coop_world_invite.json";
    public static final int MAX_BYTES=65536;
    private final String ticket,payload;
    public CoopWorldSetupExchange(String ticket,String payload) {
        if(!validTicket(ticket))throw new IllegalArgumentException("Invalid preparation invitation");
        json(payload);
        try{if(new JSONObject().put("payload",payload).toString().getBytes(StandardCharsets.UTF_8).length>MAX_BYTES-256)throw new IllegalArgumentException("Preparation envelope exceeds limit");}
        catch(org.json.JSONException e){throw new IllegalArgumentException(e);}
        this.ticket=ticket;this.payload=payload;
    }
    public static boolean validTicket(String ticket){return ticket!=null&&ticket.matches("[a-f0-9]{64}");}
    public static String revision(String payload){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    public static String request(String ticket,String nonce){
        if(!validTicket(ticket)||!validTicket(nonce))throw new IllegalArgumentException("Invalid preparation request");
        try{return new JSONObject().put("coopWorldSetup",1).put("nonce",nonce).put("proof",proof(ticket,"request\n"+nonce)).toString();}
        catch(Exception e){throw new IllegalArgumentException("Invalid preparation request",e);}
    }
    public String respond(String request){
        try{
            var q=json(request);String nonce=q.getString("nonce");
            if(q.getInt("coopWorldSetup")!=1||!validTicket(nonce)||!equal(q.getString("proof"),proof(ticket,"request\n"+nonce)))return null;
            return new JSONObject().put("coopWorldSetup",1).put("nonce",nonce).put("payload",payload)
                    .put("proof",proof(ticket,"response\n"+nonce+"\n"+payload)).toString();
        }catch(Exception e){return null;}
    }
    public static String verify(String ticket,String nonce,String response){
        try{
            if(!validTicket(ticket)||!validTicket(nonce))throw new IllegalArgumentException();
            var r=json(response);String payload=r.getString("payload");json(payload);
            if(r.getInt("coopWorldSetup")!=1||!nonce.equals(r.getString("nonce"))
                    ||!equal(r.getString("proof"),proof(ticket,"response\n"+nonce+"\n"+payload)))throw new IllegalArgumentException();
            return payload;
        }catch(Exception e){throw new IllegalArgumentException("房主开局配置校验失败，请重新获取",e);}
    }
    private static JSONObject json(String raw){
        if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw new IllegalArgumentException("Preparation payload exceeds limit");
        try{return new JSONObject(raw);}catch(Exception e){throw new IllegalArgumentException("Invalid preparation JSON",e);}
    }
    private static String proof(String ticket,String text)throws Exception{
        // RFC 2104 with SHA-256; use the sandbox-supported MessageDigest API.
        byte[] key=HexFormat.of().parseHex(ticket),inner=new byte[64],outer=new byte[64];
        java.util.Arrays.fill(inner,(byte)0x36);java.util.Arrays.fill(outer,(byte)0x5c);
        for(int i=0;i<key.length;i++){inner[i]^=key[i];outer[i]^=key[i];}
        var sha=MessageDigest.getInstance("SHA-256");sha.update(inner);
        byte[] first=sha.digest(text.getBytes(StandardCharsets.UTF_8));sha.update(outer);
        return HexFormat.of().formatHex(sha.digest(first));
    }
    private static boolean equal(String a,String b){return a!=null&&b!=null&&MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));}
}

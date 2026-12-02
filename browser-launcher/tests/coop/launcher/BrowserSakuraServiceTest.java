package coop.launcher;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

public final class BrowserSakuraServiceTest {
    private static int checks;
    private static void yes(boolean v,String message){checks++;if(!v)throw new AssertionError(message);}
    private static void rejects(Checked c,String message)throws Exception{boolean rejected=false;try{c.run();}catch(Exception expected){rejected=true;}yes(rejected,message);}
    interface Checked{void run()throws Exception;}
    private static JSONObject cfg()throws Exception{return new JSONObject().put("publicHost","relay.example.net").put("publicPort",45678).put("localPort",7777).put("tcpTunnel","12").put("udpTunnel","13");}
    private static JSONArray pair()throws Exception{return new JSONArray().put(new JSONObject().put("id",12).put("type","tcp").put("node",9).put("status",0).put("local_ip","127.0.0.1").put("local_port",7777).put("remote","45678")).put(new JSONObject().put("id",13).put("type","udp").put("node",9).put("status",0).put("local_ip","127.0.0.1").put("local_port",7777).put("remote","45678"));}
    public static void main(String[] args)throws Exception{
        Path tmp=Files.createTempDirectory("sakura-service-");
        String token="opaque:$`!+=/._-";
        try(BrowserSakuraService service=new BrowserSakuraService(tmp);BrowserRoomService room=new BrowserRoomService()){
            yes(!service.config().getBoolean("tokenPresent"),"no persisted token by default");
            service.save(new JSONObject(cfg().toString()).put("token",token));
            yes(service.config().getBoolean("tokenPresent"),"token retained only in service memory");
            yes(!service.config().has("token"),"config never returns token");
            String saved=Files.readString(tmp.resolve("sakura/connection.json"));yes(!saved.contains(token)&&!saved.contains("token"),"configuration has no token field");
            try(BrowserSakuraService restarted=new BrowserSakuraService(tmp)){yes(!restarted.config().getBoolean("tokenPresent"),"restart requires fresh token");yes(restarted.config().getInt("localPort")==7777,"nonsecret fields persist");}
            BrowserSakuraService.validateToken(token);yes(true,"opaque token punctuation accepted");
            rejects(()->BrowserSakuraService.validateToken("bad\nsecret"),"reject controls");
            rejects(()->BrowserSakuraService.validateToken("x".repeat(4097)),"token bounded");
            BrowserSakuraService.validate(cfg(),true);yes(true,"local and public port may differ");
            rejects(()->BrowserSakuraService.validate(new JSONObject(cfg().toString()).put("publicHost","https://relay.example.net/"),true),"host not URL");
            rejects(()->BrowserSakuraService.validate(new JSONObject(cfg().toString()).put("publicHost","x; touch /tmp/x"),true),"host no shell or whitespace");
            rejects(()->BrowserSakuraService.validate(new JSONObject(cfg().toString()).put("udpTunnel","12"),true),"separate tunnels");
            rejects(()->BrowserSakuraService.validate(new JSONObject(cfg().toString()).put("tcpTunnel","0"),true),"positive tunnel id");
            rejects(()->BrowserSakuraService.validate(new JSONObject(cfg().toString()).put("tcpTunnel","2147483648"),true),"bounded tunnel id");
            BrowserSakuraService.validatePair(pair(),cfg());yes(true,"real paired fields accepted");
            for(String key:List.of("node","local_port","local_ip","remote","type","status")){
                JSONArray bad=pair();bad.getJSONObject(1).put(key,switch(key){case "node"->10;case "local_port"->9999;case "local_ip"->"192.0.2.1";case "remote"->"45679";case "type"->"etcp";default->2;});
                rejects(()->BrowserSakuraService.validatePair(bad,cfg()),"reject mismatched "+key);
            }
            rejects(()->BrowserSakuraService.validatePair(new JSONArray(),cfg()),"pair IDs must exist under account");
            room.save(new JSONObject().put("confirm",true).put("connectionMode","sakura").put("role","host").put("port",7777).put("seed","MN-123").put("portMapping","auto"));
            yes(room.config().getString("portMapping").equals("off"),"server enforces mapping off");
            JSONObject invite=service.invite(room.config(),room);yes(invite.getString("invite").startsWith("coopsakura://"),"explicit provider invitation");
            JSONObject parsed=BrowserSakuraService.parse(new JSONObject().put("invite",invite.getString("invite")),room);
            yes(parsed.getString("connectionMode").equals("sakura"),"parse selects Sakura");
            yes(parsed.getString("host").equals("relay.example.net")&&parsed.getInt("port")==45678,"guest connects public endpoint");
            yes(room.config().getInt("port")==7777,"invite preserves host local port");
            String payload=new String(Base64.getUrlDecoder().decode(invite.getString("invite").substring(13)),java.nio.charset.StandardCharsets.UTF_8);
            yes(!payload.contains(token)&&!payload.contains("tcpTunnel")&&!payload.contains("udpTunnel"),"invite excludes account credentials and tunnel IDs");
            rejects(()->BrowserSakuraService.parse(new JSONObject().put("invite","coopsakura://invalid"),room),"malformed invite rejects");
            JSONObject legacy=new JSONObject().put("connectionMode","steam").put("role","host").put("port",9999);
            BrowserTransportSettings transport=new BrowserTransportSettings(tmp,legacy);yes(transport.config().getString("connectionMode").equals("steam"),"old Steam selection migrates");
            transport.remember(room.config());BrowserTransportSettings reloaded=new BrowserTransportSettings(tmp,legacy);
            room.restoreTransport(reloaded.config());yes(room.config().getString("connectionMode").equals("sakura"),"Sakura survives refresh and restart");
            yes(room.config().getInt("port")==7777,"Sakura role and local port restore");
            Files.writeString(tmp.resolve("transport.json"),"invalid");yes(new BrowserTransportSettings(tmp,legacy).config().getString("connectionMode").equals("direct"),"optional corruption leaves direct usable");
            service.save(new JSONObject().put("clearToken",true));yes(!service.config().getBoolean("tokenPresent"),"explicit memory token clearing");
        }
        BrowserSakuraService closed=new BrowserSakuraService(Files.createTempDirectory("sakura-closed-"));closed.close();closed.close();
        rejects(()->closed.save(cfg()),"closed service rejects late settings callbacks");rejects(()->closed.prepare(tmp),"closed service rejects late prepare before network");rejects(()->closed.ensurePrepared(tmp),"closed service cannot resurrect helper");rejects(()->closed.attach(ProcessHandle.current().pid()),"closed service rejects late game handoff");
        Path bad=Files.createTempDirectory("sakura-optional-bad-");Files.writeString(bad.resolve("sakura"),"not a directory");
        try(BrowserSakuraService optional=new BrowserSakuraService(bad);BrowserSteamService steam=new BrowserSteamService(tmp,bad)){
            yes(!optional.config().getBoolean("available"),"optional provider failure is visible");yes(steam.config().getString("connectionMode").equals("direct"),"bad Sakura directory keeps old provider usable");
            rejects(()->optional.save(cfg()),"unavailable provider fails closed");yes(optional.log().contains("不可用"),"unavailable log is honest");
        }
        byte[] bytes="verified fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        BrowserSakuraClient.Release release=new BrowserSakuraClient.Release("windows_amd64",bytes.length,hash);Path target=tmp.resolve("fixture.exe");
        BrowserSakuraClient.promote(new ByteArrayInputStream(bytes),target,release);yes(Arrays.equals(Files.readAllBytes(target),bytes),"verified download atomically promoted");
        rejects(()->BrowserSakuraClient.promote(new ByteArrayInputStream("wrong".getBytes()),target,release),"bad size fails");
        yes(Arrays.equals(Files.readAllBytes(target),bytes),"failed download preserves old executable");
        byte[] wrong=bytes.clone();wrong[0]^=1;rejects(()->BrowserSakuraClient.promote(new ByteArrayInputStream(wrong),target,release),"same-size wrong hash fails");
        rejects(()->BrowserSakuraClient.promote(new ByteArrayInputStream(new byte[bytes.length+1]),target,release),"oversize download bounded");
        try(var list=Files.list(tmp)){yes(list.noneMatch(p->p.getFileName().toString().contains(".download-")),"failure removes partial downloads");}
        if(!BrowserPlatform.currentPlatform().equals("windows")){Path link=tmp.resolve("link.exe");Files.createSymbolicLink(link,target);rejects(()->BrowserSakuraClient.verify(link,release),"symlink executable rejected");}
        if(!BrowserPlatform.currentPlatform().equals("windows")){Path baseLink=Files.createTempDirectory("sakura-state-link-");Files.createSymbolicLink(baseLink.resolve("sakura"),tmp);try(BrowserSakuraService unavailable=new BrowserSakuraService(baseLink)){yes(!unavailable.config().getBoolean("available"),"symlink optional state fails only provider");rejects(()->unavailable.save(cfg()),"unsafe state cannot be written");}}
        String originalOs=System.getProperty("os.name");try{System.setProperty("os.name","unsupported-fixture");rejects(BrowserSakuraClient::current,"unsupported platform fails closed");}finally{System.setProperty("os.name",originalOs);}
        yes(BrowserSakuraClient.RELEASES.size()==4,"four pinned platforms");
        for(BrowserSakuraClient.Release r:BrowserSakuraClient.RELEASES){yes(r.uri().getScheme().equals("https")&&r.uri().getHost().equals("nya.globalslb.net"),"official immutable download");yes(r.sha256().matches("[a-f0-9]{64}"),"pinned SHA256");}
        System.out.println("PASS "+checks+" assertions");
    }
}

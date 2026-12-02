package coop.launcher;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.regex.*;
import org.json.JSONObject;

/** Actual loopback HTTP API, without an account, native game or public tunnel. */
public final class BrowserSakuraHttpTest {
    private static int checks;private static void yes(boolean v,String m){checks++;if(!v)throw new AssertionError(m);}
    private static final class Game implements BrowserGameOperations {
        final Path root;boolean running,failLaunch;
        String sakuraTarget;
        public JSONObject launchSakuraGuest(String host,int port) {
            sakuraTarget=coop.config.CoopSakuraGuestRoute.endpoint(host,port);
            return launch();
        }
        Game(Path root){this.root=root;}
        public JSONObject status()throws Exception{return new JSONObject().put("root",root.toString()).put("statusComplete",true).put("process",new JSONObject().put("running",running));}
        public JSONObject progress(){return new JSONObject();}public JSONObject verify(){return new JSONObject();}public JSONObject logs(int n){return new JSONObject();}public JSONObject roomStatus(){return new JSONObject();}public JSONObject detect(String p){return new JSONObject();}public JSONObject install(boolean optional){return new JSONObject();}public JSONObject rollback(){return new JSONObject();}public JSONObject launch(){if(failLaunch)throw new IllegalStateException("native launch fixture failure");return new JSONObject();}public JSONObject openLogFolder(){return new JSONObject();}public JSONObject exportLogs(boolean save){return new JSONObject();}
    }
    private static final class OwnedProcess extends Process {
        boolean alive=true,destroyed;
        public java.io.OutputStream getOutputStream(){return java.io.OutputStream.nullOutputStream();}public java.io.InputStream getInputStream(){return java.io.InputStream.nullInputStream();}public java.io.InputStream getErrorStream(){return java.io.InputStream.nullInputStream();}
        public int waitFor(){return 0;}public boolean waitFor(long timeout,java.util.concurrent.TimeUnit unit){return !alive;}public int exitValue(){if(alive)throw new IllegalThreadStateException();return 0;}public boolean isAlive(){return alive;}public void destroy(){destroyed=true;alive=false;}public Process destroyForcibly(){destroy();return this;}
    }
    private static OwnedProcess ownedFixture(BrowserBridge bridge,Path state)throws Exception {
        java.lang.reflect.Field provider=BrowserBridge.class.getDeclaredField("sakura");provider.setAccessible(true);Object service=provider.get(bridge);OwnedProcess process=new OwnedProcess();
        java.lang.reflect.Field helper=BrowserSakuraService.class.getDeclaredField("supervisor");helper.setAccessible(true);helper.set(service,process);
        java.lang.reflect.Field nonce=BrowserSakuraService.class.getDeclaredField("nonce");nonce.setAccessible(true);nonce.set(service,java.util.UUID.randomUUID().toString());
        java.lang.reflect.Field control=BrowserSakuraService.class.getDeclaredField("control");control.setAccessible(true);control.set(service,state.resolve("sakura/glue-fixture.properties"));return process;
    }
    private static final class Session implements AutoCloseable {
        final BrowserBridge bridge;final HttpClient client=HttpClient.newHttpClient();final String origin;String cookie="",csrf="";
        Session(Path base,Game game,boolean badSakura)throws Exception {
            Path state=base.resolve("state"),payload=base.resolve("payload"),web=base.resolve("web");Files.createDirectories(state);Files.createDirectories(payload);Files.createDirectories(web);Files.writeString(web.resolve("index.html"),"<html><head></head><body></body></html>");
            if(badSakura)Files.writeString(state.resolve("sakura"),"not-directory");
            bridge=new BrowserBridge(payload,state,web,0,game);origin=bridge.url();Thread t=new Thread(()->{try{bridge.serve();}catch(Exception ignored){}},"sakura-http-test");t.setDaemon(true);t.start();
            String html=request("/",null,false).body();Matcher m=Pattern.compile("name=\"coop-local-pairing\" content=\"([^\"]+)\"").matcher(html);yes(m.find(),"same-origin pairing nonce provided");
            HttpResponse<String> paired=request("/api/v1/session",new JSONObject().put("code",m.group(1)),false);yes(paired.statusCode()==200,"normal local authentication");cookie=paired.headers().firstValue("set-cookie").orElseThrow().split(";",2)[0];csrf=new JSONObject(paired.body()).getString("csrf");
        }
        HttpResponse<String> request(String path,JSONObject body,boolean auth)throws Exception {
            HttpRequest.Builder b=HttpRequest.newBuilder(URI.create(origin+path)).timeout(java.time.Duration.ofSeconds(10));if(auth)b.header("Cookie",cookie);
            if(body==null)b.GET();else{b.header("Origin",origin).header("Content-Type","application/json");if(auth)b.header("X-Coop-CSRF",csrf);b.POST(HttpRequest.BodyPublishers.ofString(body.toString()));}return client.send(b.build(),HttpResponse.BodyHandlers.ofString());
        }
        JSONObject get(String path)throws Exception{HttpResponse<String> r=request("/api/v1/"+path,null,true);yes(r.statusCode()==200,"GET "+path);return new JSONObject(r.body());}
        JSONObject post(String path,JSONObject body)throws Exception{HttpResponse<String> r=request("/api/v1/"+path,body,true);yes(r.statusCode()==200,"POST "+path+": "+r.body());return new JSONObject(r.body());}
        public void close()throws Exception{bridge.close();}
    }
    public static void main(String[] args)throws Exception {
        Path base=Files.createTempDirectory("sakura-http-");Path root=base.resolve("game");Files.createDirectories(root);Game game=new Game(root);String secret="opaque-memory-only-key";
        try(Session s=new Session(base,game,false)){
            yes(s.get("room/config").getString("connectionMode").equals("direct"),"old direct default unchanged");
            yes(!s.get("sakura/config").has("token"),"HTTP GET excludes credentials");
            HttpResponse<String> denied=s.request("/api/v1/sakura/config",new JSONObject().put("token",secret).put("confirm",true),false);yes(denied.statusCode()!=200,"Sakura config requires existing authenticated session and CSRF");
            JSONObject setup=new JSONObject().put("confirm",true).put("publicHost","relay.example.net").put("publicPort",45678).put("localPort",7777).put("tcpTunnel","12").put("udpTunnel","13").put("token",secret);
            JSONObject saved=s.post("sakura/config",setup);yes(saved.getBoolean("tokenPresent")&&!saved.has("token"),"POST response acknowledges memory token without value");
            JSONObject host=new JSONObject().put("confirm",true).put("connectionMode","sakura").put("role","host").put("port",7777).put("seed","MN-456").put("portMapping","auto");s.post("room/config",host);
            JSONObject restored=s.get("room/config");yes(restored.getString("connectionMode").equals("sakura")&&restored.getInt("port")==7777,"mode survives status refresh");yes(restored.getString("portMapping").equals("off"),"server-side UPnP disabled");
            String options=Files.readString(root.resolve("saves/common/coop_options.json.data"));yes(options.contains("7777")&&!options.contains("45678"),"host native configuration contains local port, not public port");
            String invite=s.post("sakura/invite",host).getString("invite");JSONObject parsed=s.post("sakura/parse",new JSONObject().put("invite",invite));yes(parsed.getString("host").equals("relay.example.net")&&parsed.getInt("port")==45678,"real API invite roundtrip uses public endpoint");yes(!invite.contains(secret),"invite excludes token");
            HttpResponse<String> noConfirm=s.request("/api/v1/sakura/install",new JSONObject(),true);yes(noConfirm.statusCode()==409,"download requires explicit UI action confirmation");
            game.running=true;yes(s.request("/api/v1/sakura/config",setup,true).statusCode()==409,"game running blocks token/settings changes");yes(s.request("/api/v1/sakura/stop",new JSONObject().put("confirm",true),true).statusCode()==409,"game running blocks helper stop");game.running=false;
            OwnedProcess switched=ownedFixture(s.bridge,base.resolve("state"));
            s.post("room/config",new JSONObject(host.toString()).put("connectionMode","direct"));yes(switched.destroyed,"switching provider stops exactly owned Sakura process");
yes(s.get("room/config").getString("connectionMode").equals("direct"),"return to direct survives refresh");
            OwnedProcess legacySwitch=ownedFixture(s.bridge,base.resolve("state"));
            s.post("steam/config",new JSONObject().put("confirm",true).put("connectionMode","steam"));yes(legacySwitch.destroyed,"legacy mode endpoint also stops Sakura helper");
yes(s.get("room/config").getString("connectionMode").equals("steam"),"legacy Steam mode endpoint still restores selection");
            s.post("room/config",host);OwnedProcess launchFailure=ownedFixture(s.bridge,base.resolve("state"));game.failLaunch=true;
            yes(s.request("/api/v1/game/launch",new JSONObject().put("confirm",true),true).statusCode()==409,"native launch failure remains error");yes(launchFailure.destroyed,"native launch failure cleans owned client");game.failLaunch=false;
            JSONObject guest=new JSONObject(host.toString()).put("role","guest").put("host","relay.example.net").put("port",45678);
            s.post("room/config",guest);
            s.post("game/launch",new JSONObject().put("confirm",true));
            yes("45678@relay.example.net".equals(game.sakuraTarget),"guest launch uses selected Sakura endpoint");
            game.sakuraTarget=null;
            s.post("room/config",new JSONObject(guest.toString()).put("connectionMode","direct"));
            s.post("game/launch",new JSONObject().put("confirm",true));
            yes(game.sakuraTarget==null,"same endpoint through direct mode uses original launch");
            yes(!Files.readString(base.resolve("state/sakura/connection.json")).contains(secret),"HTTP token absent from persistent settings");
        }
        Path optional=Files.createTempDirectory("sakura-http-unavailable-");try(Session s=new Session(optional,new Game(root),true)){
            yes(!s.get("sakura/config").getBoolean("available"),"bad optional provider is visibly unavailable");yes(s.get("room/config").getString("connectionMode").equals("direct"),"unavailable Sakura does not stop original direct API");yes(s.get("status").has("game"),"original status API still works");
        }
        System.out.println("PASS "+checks+" assertions");
    }
}

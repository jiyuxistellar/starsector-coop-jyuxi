package coop.launcher;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.json.JSONObject;

/** Real config files and real invitation parser; no Steam session is simulated as accepted. */
public final class BrowserSteamServiceTest {
    static int checks;
    static void yes(boolean v,String m){checks++;if(!v)throw new AssertionError(m);}
    interface Work {void run() throws Exception;}
    static void refuses(Work w) throws Exception {checks++;try{w.run();}catch(Exception e){return;}throw new AssertionError("expected refusal");}
    static final String HOST="76561198000000001", GUEST="76561198000000002", KEY="ab".repeat(32);
    static JSONObject settings() throws Exception {return new JSONObject().put("confirm",true).put("peer",HOST).put("allowed",GUEST).put("roomKey",KEY);}
    static String invite(String host,String peer) throws Exception {
        String ordinary=CoopInvite.format(host,7777,"MN-278","secret","normal","mixed","");
        String json=new JSONObject().put("version",1).put("invite",ordinary).put("peer",peer).put("roomKey",KEY).toString();
        return "coopsteam://"+Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
    public static void main(String[] args) throws Exception {
        Path home=Files.createTempDirectory("coop-steam-home-"), state=Files.createTempDirectory("coop-steam-state-");
        try(var service=new BrowserSteamService(home,state);var room=new BrowserRoomService()){
            yes(service.config().getString("connectionMode").equals("direct"),"default direct");
            yes(!service.config().getBoolean("running"),"not falsely running");
            service.save(settings().put("allowed",GUEST+", 76561198000000003"));
            yes(service.config().getString("allowed").equals(GUEST+",76561198000000003"),"allowed whitespace normalized before native launch");
            service.save(settings());service.mode("steam");
            try(var reloaded=new BrowserSteamService(home,state)){
                yes(reloaded.config().getString("roomKey").equals(KEY),"shared room key persisted");
                yes(reloaded.config().getString("connectionMode").equals("steam"),"mode persisted");
            }
            refuses(()->service.save(settings().put("confirm",false)));
            refuses(()->service.save(settings().put("peer","garbage")));
            refuses(()->service.save(settings().put("allowed",GUEST+","+GUEST)));
            refuses(()->service.save(settings().put("allowed",GUEST+",76561198000000003,76561198000000004,76561198000000005")));
            refuses(()->service.save(settings().put("roomKey","bad")));
            yes(service.config().getString("roomKey").equals(KEY),"invalid update preserves config");
            refuses(()->service.launchProperties(room.config()));
            JSONObject parsed=BrowserSteamService.parse(new JSONObject().put("invite",invite(HOST,HOST)),room);
            yes(parsed.getString("connectionMode").equals("steam"),"explicit steam invite mode");
            yes(parsed.getJSONObject("steam").getString("peer").equals(HOST),"host identity");
            yes(parsed.getString("seed").equals("MN-278"),"real game seed retained");
            yes(parsed.getString("password").equals("secret"),"original game password retained");
            refuses(()->BrowserSteamService.parse(new JSONObject().put("invite",invite(HOST,GUEST)),room));
            refuses(()->BrowserSteamService.parse(new JSONObject().put("invite","coopsteam://bad"),room));
            Path game=Files.createTempDirectory("coop-steam-game-");
            Path options=game.resolve("saves/common/coop_options.json.data");Files.createDirectories(options.getParent());
            Files.writeString(options,"{\"coop.hostPort\":\"\",\"coop.connectHost\":\"192.168.1.77\",\"coop.connectPort\":\"8888\",\"unowned\":\"retained\"}");
            room.setGameRoot(game);
            room.save(new JSONObject().put("confirm",true).put("connectionMode","steam").put("role","host").put("port",7777));
            JSONObject written=new JSONObject(Files.readString(options));
            yes(written.getString("coop.connectHost").equals("192.168.1.77"),"Steam host preserves direct guest address");
            yes(written.getString("coop.connectPort").equals("8888"),"Steam preserves direct port");
            yes(written.getString("unowned").equals("retained"),"unknown config preserved");
            room.save(new JSONObject().put("confirm",true).put("connectionMode","steam").put("role","guest").put("host",""));
            room.beforeLaunch();
            yes(new JSONObject(Files.readString(options)).getString("coop.connectHost").equals("192.168.1.77"),"Steam launch does not overwrite direct address");
            room.save(new JSONObject().put("confirm",true).put("connectionMode","direct").put("role","guest").put("host","192.168.1.88").put("port",9999));
            yes(new JSONObject(Files.readString(options)).getString("coop.connectHost").equals("192.168.1.88"),"direct save still works");
            Path badState=Files.createTempDirectory("coop-steam-bad-config-");Files.createDirectories(badState.resolve("steam"));
            Files.writeString(badState.resolve("steam/connection.json"),"not json");
            try(var bad=new BrowserSteamService(home,badState)){
                yes(bad.config().getString("connectionMode").equals("direct"),"invalid optional Steam config leaves direct usable");
                yes(bad.config().getString("lastMessage").contains("隔离"),"Steam config failure stays visible");
                bad.save(settings());
                yes(bad.config().getString("peer").equals(HOST),"explicit Steam save repairs invalid config");
            }
            System.out.println("PASS "+checks+" assertions (Steam settings and invitations; no real Steam or native game accepted)");
        }
    }
}

package coop.launcher;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONObject;

/** Standalone integration checks using the production launcher helpers/JARs. No game simulation. */
public final class BrowserRoomServiceTest {
    private static int assertions;
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("coop-browser-room-");
        try (BrowserRoomService service = new BrowserRoomService()) {
            check(service.config().getBoolean("preview"),"no game is preview");
            JSONObject draft = new JSONObject("{\"role\":\"host\",\"port\":7777,\"seed\":\"MN-42\",\"host\":\"127.0.0.1\",\"confirm\":true}");
            check(service.save(draft).getBoolean("preview"),"preview does not claim persisted success");
            check(!Files.exists(temp.resolve("saves")),"preview does not write game directories");
            reject(() -> service.save(new JSONObject("{\"confirm\":false}")),"save requires confirmation");
            reject(() -> service.save(new JSONObject("{\"confirm\":true,\"seed\":\"MN-99999999999999999999999999999999999\"}")),"seed uses game validator");
            JSONObject invite = service.invite(new JSONObject());
            JSONObject guest = service.parse(new JSONObject().put("invite",invite.getString("invite")));
            check(guest.getString("role").equals("guest") && guest.getString("seed").equals("MN-42"),"existing invite protocol round trips");
            reject(() -> service.parse(new JSONObject().put("invite",invite.getString("invite").replace("MN-42","MN-43"))),"world checksum rejects edited invite");
            Path options = temp.resolve("saves/common/coop_options.json.data");
            Files.createDirectories(options.getParent());
            Files.writeString(options,"{\"coop.partnerColor\":\"#abcdef\",\"coop.hostPort\":\"7777\",\"coop.newGameSeed\":\"MN-44\",\"coop.debug.wiretap\":\"true\"}");
            service.setGameRoot(temp);
            JSONObject configured = service.config();
            check(!configured.getBoolean("preview"),"registered game root is not preview");
            service.save(new JSONObject("{\"confirm\":true,\"role\":\"guest\",\"host\":\"localhost\",\"port\":7778,\"seed\":\"MN-45\",\"password\":\"secret\",\"options\":{\"coop.debug.wiretap\":\"false\"}}"));
            JSONObject written = new JSONObject(Files.readString(options));
            check(written.getString("coop.partnerColor").equals("#abcdef"),"unknown settings preserved");
            check(written.getString(CoopLauncherConfig.HOST_PORT).isEmpty(),"host role is explicitly cancelled");
            check(written.getString(CoopLauncherConfig.CONNECT_PORT).equals("7778"),"guest role persisted");
            check(written.getString("coop.debug.wiretap").equals("false"),"developer options migrated with whitelist");
            check(Files.exists(options.resolveSibling("coop_options.json.data.browser-backup")),"settings backup created");
            service.save(new JSONObject().put("confirm",true).put("options",new JSONObject().put(CoopLauncherConfig.COMBAT_SYNC_WORKERS,"true")));
            check(new JSONObject(Files.readString(options)).getString(CoopLauncherConfig.COMBAT_SYNC_WORKERS).equals("true"),"worker checkbox persists to actual game common JSON");
            check(service.config().getJSONObject("options").getString(CoopLauncherConfig.COMBAT_SYNC_WORKERS).equals("true"),"worker checkbox reloads from persisted game settings");
            service.beforeLaunch();
            check(new JSONObject(Files.readString(options)).getString(CoopLauncherConfig.COMBAT_SYNC_WORKERS).equals("true"),"worker choice survives launch preparation");

            reject(() -> service.save(new JSONObject("{\"confirm\":true,\"options\":{\"java.command\":\"evil\"}}")),"arbitrary configuration keys refused");
            reject(() -> service.save(new JSONObject("{\"confirm\":true,\"advanced\":{\"java.command\":\"evil\"}}")),"internal advanced alias also rejects unknown keys");
            reject(() -> service.save(new JSONObject("{\"confirm\":true,\"options\":{\"coop.debug.wiretap\":\"arbitrary\"}}")),"registry rejects invalid developer values");
            String before = Files.readString(options);
            service.setGameRunningSupplier(() -> true);
            reject(() -> service.save(new JSONObject("{\"confirm\":true}")),"running game configuration cannot change");
            check(Files.readString(options).equals(before),"running game rejection leaves file intact");
            service.setGameRunningSupplier(() -> false);
            Files.writeString(options,"not valid json");
            reject(() -> service.save(new JSONObject("{\"confirm\":true}")),"unreadable config refused");
            check(Files.readString(options).equals("not valid json"),"unreadable config never overwritten");
            Files.writeString(options,before);
            JSONObject adopt = new JSONObject("{\"confirm\":true,\"campaignId\":\"campaign-id\",\"adoptCampaign\":true}");
            service.save(adopt);
            check(!new JSONObject(Files.readString(options)).has(CoopLauncherConfig.ADOPT_CAMPAIGN_ID),"dangerous one-shot consent not written until launch");
            service.beforeLaunch();
            check(new JSONObject(Files.readString(options)).getString(CoopLauncherConfig.ADOPT_CAMPAIGN_ID).equals("true"),"explicit one-shot consent written for launch");
            service.afterLaunchFailed();
            check(!new JSONObject(Files.readString(options)).has(CoopLauncherConfig.ADOPT_CAMPAIGN_ID),"failed launch clears one-shot consent");
            Path outside = Files.createTempFile("coop-outside-", ".txt");
            Files.delete(options);
            Files.createSymbolicLink(options,outside);
            reject(() -> service.save(new JSONObject("{\"confirm\":true}")),"symlinked options refused");
            check(Files.size(outside)==0,"outside file untouched");
            Files.delete(options); Files.delete(outside);
            try (CoopLauncherProbe.HostListener listener = CoopLauncherProbe.HostListener.open(0,"0.2.63",InetAddress.getLoopbackAddress())) {
                JSONObject result = service.diagnose(new JSONObject().put("role","guest").put("host","127.0.0.1").put("port",listener.port()));
                check(result.getBoolean("launcherAnswered"),"actual loopback TCP protocol answered");
                check(result.getBoolean("udpEchoed"),"actual loopback UDP protocol echoed");
                check(result.getBoolean("probeOnly"),"preflight never claims gameplay room");
            }
        } finally {
            try (var paths = Files.walk(temp)) { for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
        }
        System.out.println("BrowserRoomServiceTest: " + assertions + " assertions passed (real filesystem + loopback preflight; no game/multiplayer claim)");
    }
    private static void check(boolean value,String what) { assertions++; if(!value) throw new AssertionError(what); }
    private static void reject(Throwing action,String what) throws Exception { assertions++; try { action.run(); } catch(Exception expected) { return; } throw new AssertionError(what); }
    private interface Throwing { void run() throws Exception; }
}

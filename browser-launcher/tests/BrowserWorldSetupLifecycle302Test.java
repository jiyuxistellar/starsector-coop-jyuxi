package coop.launcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import org.json.JSONObject;

/** Bounded persistence/lifecycle checks for preparation waiting. No network/game processes. */
public final class BrowserWorldSetupLifecycle302Test {
    private static final String TICKET="ab".repeat(32),HOST="host.example.net";
    private static final int PORT=7777;
    private static int assertions;
    private static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    @FunctionalInterface interface Checked {void run()throws Exception;}
    private static void refused(Checked action,String message)throws Exception{
        assertions++;try{action.run();}catch(IllegalStateException|IllegalArgumentException expected){return;}throw new AssertionError(message);
    }
    private static String offer()throws Exception {
        return new JSONObject().put("ready",true).put("coreVersion","0.2.102").put("seed","MN-302")
                .put("sectorSize","normal").put("starAge","mixed").put("campaignId","fixture302-lifecycle")
                .put("nexWorldgen","").put("nexRequired",false).toString();
    }
    private static BrowserRoomService service(Path root)throws Exception {
        var room=new BrowserRoomService("0.2.102",(host,port,ticket)->offer());room.setGameRoot(root);return room;
    }
    private static Path root(Path temporary,String name)throws Exception {
        Path root=temporary.resolve(name);Files.createDirectories(root.resolve("saves/common"));
        Files.writeString(root.resolve("saves/common/coop_options.json.data"),"{\"unowned\":\"retained\"}");return root;
    }
    private static void waiting(BrowserRoomService room)throws Exception {
        room.save(new JSONObject().put("confirm",true).put("role","guest").put("host",HOST).put("port",PORT)
                .put("worldTicket",TICKET).put("seed","MN-1").put("sectorSize","small").put("starAge","old"));
    }
    private static void confirm(BrowserRoomService room)throws Exception {
        var value=room.fetchWorldSetup(HOST,PORT);check(value.getBoolean("ready"),"controlled offer is ready");
        room.confirmWorldSetup(HOST,PORT,value.getString("revision"));
        check(room.config().getBoolean("worldReadyConfirmed"),"explicit confirmation succeeds");
    }
    private static void restartWaitsForANewConfirmation(Path temporary)throws Exception {
        Path root=root(temporary,"restart");
        try(var room=service(root)){waiting(room);confirm(room);room.beforeLaunch();}
        check(Files.isRegularFile(root.resolve("saves/common/coop_world_wait.json.data")),"waiting record persists across service lifetime");
        try(var restored=service(root)){
            var config=restored.config();
            check(config.getString("worldTicket").equals(TICKET),"restart restores the invitation so another link is unnecessary");
            check(config.getString("seed").equals("MN-302"),"restart retains the fetched world description");
            check(!config.getBoolean("worldReadyConfirmed"),"restart must not restore an old confirmation");
            check(config.getString("worldSetupRevision").isEmpty(),"restart has no freshly offered revision");
            refused(restored::beforeLaunch,"restored waiting cannot generate a world without fresh confirmation");
            confirm(restored);restored.beforeLaunch();
        }
    }
    private static void canceledWaitRemainsCanceledAfterRestart(Path temporary)throws Exception {
        Path root=root(temporary,"cancel");
        try(var room=service(root)){waiting(room);confirm(room);room.cancelWorldSetup();}
        try(var restored=service(root)){
            var config=restored.config();
            check(config.getBoolean("worldCanceled"),"restart restores the cancellation gate");
            check(config.getString("worldTicket").isEmpty(),"canceled invitation is not silently reused");
            check(!config.getBoolean("worldReadyConfirmed"),"canceled consent cannot return on restart");
            refused(restored::beforeLaunch,"cancellation cannot fall back to launching a stale legacy configuration");
            waiting(restored);
            check(!restored.config().getBoolean("worldCanceled"),"saving an explicit new invitation releases the canceled state");
            refused(restored::beforeLaunch,"the new invitation still requires its own confirmation");
            confirm(restored);restored.beforeLaunch();
        }
    }
    private static void gameRootsDoNotShareAnInvitationOrConsent(Path temporary)throws Exception {
        Path first=root(temporary,"root-first"),second=root(temporary,"root-second");
        try(var room=service(first)){
            waiting(room);confirm(room);room.setGameRoot(second);
            check(room.config().getString("worldTicket").isEmpty(),"another game root never inherits the old root's invitation");
            check(!room.config().getBoolean("worldReadyConfirmed"),"another game root never inherits the old root's confirmation");
            room.setGameRoot(first);
            check(room.config().getString("worldTicket").equals(TICKET),"returning to the old root restores only its waiting invitation");
            check(!room.config().getBoolean("worldReadyConfirmed"),"returning to a root still requires fresh confirmation");
            refused(room::beforeLaunch,"a root switch cannot reuse the previous process authorization");
        }
    }
    private static void waitingPersistenceCannotRestoreDestructiveOneShotConsent(Path temporary)throws Exception {
        Path root=root(temporary,"adopt-consent");Path options=root.resolve("saves/common/coop_options.json.data");
        try(var room=service(root)){
            waiting(room);confirm(room);
            room.save(new JSONObject().put("confirm",true).put("adoptCampaign",true));
            room.beforeLaunch();
            check(new JSONObject(Files.readString(options)).optString(CoopLauncherConfig.ADOPT_CAMPAIGN_ID).equals("true"),"explicit consent applies to the requested launch");
            room.afterLaunchFailed();
            check(!new JSONObject(Files.readString(options)).has(CoopLauncherConfig.ADOPT_CAMPAIGN_ID),"failed launch clears the native one-shot option");
        }
        try(var restored=service(root)){
            check(!restored.config().optBoolean("adoptCampaign",false),"waiting-file restoration must not revive consent to discard guest progress");
            check(!restored.config().getBoolean("worldReadyConfirmed"),"progress consent and preparation confirmation are both fresh-session decisions");
            confirm(restored);restored.beforeLaunch();
            check(!new JSONObject(Files.readString(options)).has(CoopLauncherConfig.ADOPT_CAMPAIGN_ID),"a later confirmed preparation cannot silently re-enable old destructive consent");
        }
    }
    private static void corruptWaitingRestoreCannotFallBackToAGeneratableWorld(Path temporary)throws Exception {
        Path root=root(temporary,"corrupt-waiting");
        try(var room=service(root)){waiting(room);}
        Files.writeString(root.resolve("saves/common/coop_world_wait.json.data"),"{broken waiting data");
        try(var restored=new BrowserRoomService("0.2.102",(host,port,ticket)->offer())) {
            boolean rejected=false;
            try{restored.setGameRoot(root);}catch(Exception invalidWaiting){rejected=true;}
            check(rejected,"corrupt waiting data is reported rather than presented as a ready invitation");
            refused(restored::beforeLaunch,"a failed waiting restore must close the generation gate");
            // The bridge calls setGameRoot again on subsequent requests. Its same-root shortcut
            // must not erase the failure and permit a legacy launch with the waiting token lost.
            try{restored.setGameRoot(root);}catch(Exception stillInvalid){/* A repeated explicit refusal is safe. */}
            refused(restored::beforeLaunch,"retrying the same root cannot bypass corrupt waiting state");
        }
    }
    public static void main(String[] args)throws Exception {
        Path temporary=Files.createTempDirectory("coop-world-lifecycle302-");
        try{restartWaitsForANewConfirmation(temporary);canceledWaitRemainsCanceledAfterRestart(temporary);
            gameRootsDoNotShareAnInvitationOrConsent(temporary);waitingPersistenceCannotRestoreDestructiveOneShotConsent(temporary);corruptWaitingRestoreCannotFallBackToAGeneratableWorld(temporary);
        }finally{try(var files=Files.walk(temporary)){for(var file:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);}}
        System.out.println("PASS "+assertions+" assertions (waiting restart/cancel/root isolation and one-shot consent; native gameplay unverified)");
    }
}

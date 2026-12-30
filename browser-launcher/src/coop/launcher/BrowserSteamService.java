package coop.launcher;

import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Owns only the optional external Steam process. Never implements game state or rewards. */
final class BrowserSteamService implements AutoCloseable {
    private final Path home, state, settings;
    private JSONObject config;
    private Process helper;
    private long attachedGame;
    private String steamId = "", message = "尚未检测 Steam。";
    private int localPort;
    private boolean settingsInvalid;
    BrowserSteamService(Path home, Path state) throws Exception {
        this(home, state, false);
    }
    BrowserSteamService(Path home, Path state, boolean explicit) throws Exception {
        this.home = home.toRealPath(); this.state = state.resolve("steam");
        if (explicit) BrowserDataDirectory.checkDirectory(this.state);
        else {
            Files.createDirectories(this.state);
            if (Files.isSymbolicLink(this.state)) throw new IOException("Steam 状态目录不能为符号链接。");
            try { Files.setPosixFilePermissions(this.state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")); }
            catch (UnsupportedOperationException ignored) { }
        }
        settings = this.state.resolve("connection.json");
        config = new JSONObject().put("connectionMode","direct").put("peer","").put("allowed","").put("roomKey","").put("appId",480).put("role","host").put("port",7777);
        JSONObject defaults=new JSONObject(config.toString());
        try {
            if (Files.exists(settings, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(settings) || Files.size(settings)>8192) throw new IOException("配置类型或大小无效");
                JSONObject saved = new JSONObject(Files.readString(settings));
                for (String key : List.of("connectionMode","peer","allowed","roomKey","role","port")) if (saved.has(key)) config.put(key,saved.get(key));
                validate(config, false); normalizeAllowed(config);
            }
        } catch(Exception invalid) {
            config=defaults; settingsInvalid=true;
            message="Steam 配置无法读取，已隔离；直连可继续使用。请重新填写并保存 Steam 配置。";
        }
    }
    synchronized JSONObject config() throws Exception {
        return new JSONObject(config.toString()).put("steamId",steamId).put("running",helper!=null&&helper.isAlive())
                .put("lastMessage",message).put("localPort",localPort);
    }
    synchronized JSONObject save(JSONObject request) throws Exception {
        if (!request.optBoolean("confirm",false)) throw new IllegalArgumentException("保存 Steam 设置需要确认。");
        guardGame();
        JSONObject next = new JSONObject(config.toString());
        for (String key : List.of("peer","allowed","roomKey","connectionMode","role","port")) if(request.has(key)) next.put(key,String.valueOf(request.get(key)).trim());
        validate(next,false); normalizeAllowed(next);
        if (Files.isSymbolicLink(settings)) throw new IOException("Steam 配置文件不能为符号链接。");
        if(settingsInvalid&&Files.isRegularFile(settings,LinkOption.NOFOLLOW_LINKS))Files.copy(settings,state.resolve("connection-invalid-"+UUID.randomUUID()+".json"));
        CoopAtomicFiles.writeAtomically(settings,next.toString(2).getBytes(StandardCharsets.UTF_8));
        config=next; settingsInvalid=false; stop(); return config();
    }
    private static void normalizeAllowed(JSONObject value) throws Exception {
        String raw=value.optString("allowed","");
        value.put("allowed",raw.isBlank()?"":String.join(",",Arrays.stream(raw.split(",")).map(String::trim).toList()));
    }
    static void validate(JSONObject value, boolean required) throws Exception {
        if(value.has("role")&&!Set.of("host","guest").contains(value.getString("role")))throw new IllegalArgumentException("Steam 角色无效。");
        if(value.has("port")&&(value.getInt("port")<1||value.getInt("port")>65535))throw new IllegalArgumentException("Steam 游戏端口无效。");
        if (!Set.of("direct","steam").contains(value.optString("connectionMode","direct"))) throw new IllegalArgumentException("连接方式无效。");
        String peer=value.optString("peer",""); if(!peer.isEmpty()) validId(peer);
        Set<String> ids=new HashSet<>();
        String raw=value.optString("allowed","");
        if(!raw.isBlank())for(String id:raw.split(",",-1)){validId(id.trim());if(!ids.add(id.trim()))throw new IllegalArgumentException("Steam 受邀账号不能重复。");}
        if(ids.size()>3)throw new IllegalArgumentException("最多填写三名受邀玩家的 SteamID。");
        String key=value.optString("roomKey","");
        if((required||!key.isEmpty())&&!key.matches("[a-fA-F0-9]{64}"))throw new IllegalArgumentException("Steam 房间密钥应为 64 位十六进制字符；请由房主生成并分享邀请。");
    }
    private static void validId(String id) {
        try { if(!id.matches("[0-9]{16,20}")||Long.parseUnsignedLong(id)==0)throw new IllegalArgumentException(); }
        catch(Exception e){throw new IllegalArgumentException("请填写有效的数字 SteamID64。");}
    }
    synchronized void remember(JSONObject room) throws Exception {
        if(room.getString("connectionMode").equals("direct")&&config.getString("connectionMode").equals("direct"))return;
        save(new JSONObject().put("confirm",true).put("connectionMode",room.getString("connectionMode")).put("role",room.getString("role")).put("port",room.getInt("port")));
    }
    synchronized void mode(String mode) throws Exception {
        if(mode.equals(config.getString("connectionMode")))return;
        save(new JSONObject().put("confirm",true).put("connectionMode",mode));
    }
    synchronized JSONObject probe(Path root) throws Exception {
        guardGame();stop();
        return run(root,new JSONObject().put("role","host").put("port",7777),true);
    }
    synchronized JSONObject prepare(Path root, JSONObject room) throws Exception {
        guardGame();stop();validate(config,true);
        if(room.getString("role").equals("host")&&config.getString("allowed").isBlank())throw new IllegalArgumentException("请先填写受邀玩家的 SteamID64。");
        if(room.getString("role").equals("guest")&&config.getString("peer").isBlank())throw new IllegalArgumentException("请先填写房主的 SteamID64 或解析 Steam 邀请。");
        return run(root,room,false);
    }
    synchronized void ensureWorldSetup(Path root,JSONObject room)throws Exception {
        if(helper==null||!helper.isAlive())prepare(root,room);
    }
    private JSONObject run(Path root, JSONObject room, boolean probe) throws Exception {
        BrowserPlatform.Layout layout=BrowserPlatform.inspect(root,BrowserPlatform.currentPlatform());
        Path runtime=home.resolve("steam").toRealPath();
        if(!runtime.startsWith(home))throw new IOException("Steam 运行库路径超出当前启动器。");
        Path bridge=runtime.resolve("steam-bridge.jar"), library=runtime.resolve("lib/steamworks4j-1.10.0.jar");
        for(Path p:List.of(bridge,library))if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(p)||!p.toRealPath().startsWith(runtime))throw new IOException("Steam 桥接运行库缺失，请完整解压当前版本。");
        Path ready=state.resolve("ready-"+UUID.randomUUID()+".json");
        List<String> argv=new ArrayList<>(List.of(layout.java().toString(),"-Xms16m","-Xmx128m","-jar",bridge.getFileName().toString(),"--app-id","480","--parent-pid",String.valueOf(ProcessHandle.current().pid()),"--ready-file",ready.toString()));
        if(probe)argv.add("--probe");
        else {
            String role=room.getString("role");argv.addAll(List.of("--role",role));
            if(role.equals("host"))argv.addAll(List.of("--game-port",String.valueOf(room.getInt("port")),"--allow",config.getString("allowed")));
            else argv.addAll(List.of("--local-port","0","--peer",config.getString("peer")));
        }
        Path log=state.resolve("bridge.log");
        if(Files.isSymbolicLink(log))throw new IOException("Steam 日志不能为符号链接。");
        if(Files.exists(log)&&Files.size(log)>1024*1024)Files.delete(log);
        ProcessBuilder builder=new ProcessBuilder(argv).directory(runtime.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        builder.environment().put("SteamAppId","480");builder.environment().put("SteamGameId","480");
        builder.environment().put("COOP_STEAM_ROOM_KEY",config.getString("roomKey"));
        Process started=builder.start();helper=started;
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        try {
            while(System.nanoTime()<until){
                if(Files.isRegularFile(ready,LinkOption.NOFOLLOW_LINKS)){
                    if(Files.isSymbolicLink(ready)||Files.size(ready)>8192)throw new IOException("Steam 桥接就绪信息无效。");
                    JSONObject r=new JSONObject(Files.readString(ready));
                    if(!r.optBoolean("ready",false))throw new IOException("Steam 初始化失败："+r.optString("message","请先登录并运行 Steam 客户端。"));
                    if(r.optInt("appId",480)!=480)throw new IOException("Steam 应用身份不一致。");
                    steamId=r.getString("steamId");validId(steamId);
                    localPort=r.optInt("localPort",0);
                    if(!probe&&(localPort<1||localPort>65535||!started.isAlive()))throw new IOException("Steam 桥接未保持运行。");
                    if(probe&&!started.waitFor(3,TimeUnit.SECONDS))throw new IOException("Steam 检测进程未正常结束。");
                    if(probe&&started.exitValue()!=0)throw new IOException("Steam 检测失败。");
                    message=probe?"Steam 已初始化，可复制本机 SteamID。":"Steam 桥接已就绪；游戏房间和人数以游戏报告为准。";
                    return config().put("ready",true).put("message",message);
                }
                if(!started.isAlive())throw new IOException("Steam 桥接启动失败，请确认 Steam 已登录；详情见 Steam 桥接日志。");
                Thread.sleep(25);
            }
            throw new IOException("Steam 桥接初始化超时，请检查 Steam 客户端。");
        } catch(Exception failure){message=failure.getMessage();stop();throw failure;}
        finally{Files.deleteIfExists(ready);if(probe){if(started.isAlive())started.destroyForcibly();helper=null;}}
    }
    synchronized Map<String,String> launchProperties(JSONObject room) throws Exception {
        if(helper==null||!helper.isAlive())throw new IllegalStateException("Steam 桥接进程没有运行。");
        if(room.getString("role").equals("host"))return Map.of("coop.hostPort",String.valueOf(room.getInt("port")),"coop.portMapping","off");
        return Map.of("coop.connectHost","127.0.0.1","coop.connectPort",String.valueOf(localPort),"coop.portMapping","off");
    }
    synchronized void attach(long pid) {
        if(pid<=0||ProcessHandle.of(pid).isEmpty()){stop();throw new IllegalStateException("未取得实际游戏进程，Steam 桥接已停止。");}
        attachedGame=pid;Process owned=helper;
        ProcessHandle.of(pid).get().onExit().thenRun(()->{synchronized(this){if(helper==owned){attachedGame=0;stop();}}});
    }
    private void guardGame(){if(attachedGame>0&&ProcessHandle.of(attachedGame).map(ProcessHandle::isAlive).orElse(false))throw new IllegalStateException("游戏运行时不能更换 Steam 连接，请先退出游戏。");}
    synchronized void stop(){if(helper!=null){helper.destroy();try{if(!helper.waitFor(1,TimeUnit.SECONDS))helper.destroyForcibly();}catch(InterruptedException e){Thread.currentThread().interrupt();helper.destroyForcibly();}helper=null;}localPort=0;}
    synchronized String log() throws IOException {Path p=state.resolve("bridge.log");if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(p))return "尚无 Steam 桥接日志。";try(var in=Files.newInputStream(p)){return new String(in.readNBytes(256*1024),StandardCharsets.UTF_8);}}
    synchronized JSONObject invite(JSONObject room, BrowserRoomService rooms) throws Exception {
        validate(config,true);if(steamId.isEmpty())throw new IllegalStateException("请先检测 Steam，取得房主 SteamID。");
        JSONObject input=new JSONObject(room.toString()).put("host",steamId);
        JSONObject ordinary=rooms.invite(input);
        String encoded=new JSONObject().put("version",1).put("invite",ordinary.getString("invite")).put("peer",steamId).put("roomKey",config.getString("roomKey")).toString();
        return new JSONObject().put("invite","coopsteam://"+Base64.getUrlEncoder().withoutPadding().encodeToString(encoded.getBytes(StandardCharsets.UTF_8))).put("worldCode",ordinary.getString("worldCode"));
    }
    static JSONObject parse(JSONObject request, BrowserRoomService rooms) throws Exception {
        String raw=request.getString("invite");if(!raw.startsWith("coopsteam://")||raw.length()>coop.config.CoopNexWorldgenData.MAX_INVITE)throw new IllegalArgumentException("Steam 邀请格式无效。");
        JSONObject p;
        try{p=new JSONObject(new String(Base64.getUrlDecoder().decode(raw.substring(12)),StandardCharsets.UTF_8));}catch(Exception e){throw new IllegalArgumentException("Steam 邀请无法解析。");}
        if(p.optInt("version",0)!=1)throw new IllegalArgumentException("Steam 邀请协议版本不受支持。");
        JSONObject steam=new JSONObject().put("peer",p.getString("peer")).put("roomKey",p.getString("roomKey")).put("allowed","");validate(steam,true);
        JSONObject result=rooms.parse(new JSONObject().put("invite",p.getString("invite")));
        if(!result.getString("host").equals(steam.getString("peer")))throw new IllegalArgumentException("Steam 邀请身份不一致。");
        return result.put("connectionMode","steam").put("steam",steam);
    }
    @Override public synchronized void close(){if(attachedGame==0)stop();}
}

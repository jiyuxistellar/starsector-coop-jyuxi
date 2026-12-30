package coop.launcher;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** Optional official frpc adapter. It never creates tunnels or changes game transport/protocol. */
final class BrowserSakuraService implements AutoCloseable {
    private final Path state,settings;
    private JSONObject config=new JSONObject().put("publicHost","").put("publicPort",0).put("localPort",7777).put("tcpTunnel","").put("udpTunnel","");
    private String token="",message="尚未启动樱花客户端。",nonce="";
    private Process supervisor;private Path control;private long attachedGame;private boolean available=true,closed;
    BrowserSakuraService(Path base) throws Exception {
        this(base, false);
    }
    BrowserSakuraService(Path base, boolean explicit) throws Exception {
        state=base.resolve("sakura").toAbsolutePath().normalize();settings=state.resolve("connection.json");
        if (explicit) { BrowserSakuraClient.safe(state); BrowserDataDirectory.checkDirectory(state); }
        else {
            try {BrowserSakuraClient.safe(state);Files.createDirectories(state);if(!Files.isDirectory(state,LinkOption.NOFOLLOW_LINKS)||!Files.isWritable(state))throw new IOException("樱花状态目录不可用");
            try{Files.setPosixFilePermissions(state,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));}catch(UnsupportedOperationException ignored){ }
            } catch(IOException invalidDirectory){available=false;message="樱花运行目录不可用，请检查启动服务状态目录；直连和 Steam 可继续使用。";return;}
        }
        if(Files.exists(settings,LinkOption.NOFOLLOW_LINKS))try {BrowserSakuraClient.safe(settings);if(Files.size(settings)>8192)throw new IOException();JSONObject saved=new JSONObject(Files.readString(settings));validate(saved,false);config=clean(saved);}
        catch(Exception invalid){message="樱花配置无法读取，已使用默认值；原有连接方式仍可使用。";}
    }
    private static JSONObject clean(JSONObject value) throws Exception {JSONObject result=new JSONObject();for(String key:List.of("publicHost","publicPort","localPort","tcpTunnel","udpTunnel"))result.put(key,value.get(key));return result;}
    static void validate(JSONObject v,boolean required) throws Exception {
        String host=v.getString("publicHost");if(host.length()>253||(!host.isEmpty()&&!host.matches("[A-Za-z0-9][A-Za-z0-9.:-]*"))||(required&&host.isEmpty()))throw new IllegalArgumentException("请填写樱花节点的公网主机名或 IP，不要填写网址。");
        for(String key:List.of("publicPort","localPort"))if(v.getInt(key)<(key.equals("publicPort")&&!required?0:1)||v.getInt(key)>65535)throw new IllegalArgumentException("樱花公网和本地端口必须为 1–65535。");
        for(String key:List.of("tcpTunnel","udpTunnel")){String id=v.getString(key);if(!id.isEmpty()||required)if(!id.matches("[1-9][0-9]{0,9}")||Long.parseLong(id)>Integer.MAX_VALUE)throw new IllegalArgumentException("请分别填写有效的 TCP / UDP 隧道 ID。");}
        if(!v.getString("tcpTunnel").isEmpty()&&v.getString("tcpTunnel").equals(v.getString("udpTunnel")))throw new IllegalArgumentException("TCP 和 UDP 必须使用两个不同的隧道 ID。");
    }
    static void validateToken(String token) {if(token.length()>4096||token.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("樱花访问密钥长度或字符无效。");}
    synchronized JSONObject config() throws Exception {
        JSONObject result=new JSONObject(config.toString()).put("tokenPresent",!token.isEmpty()).put("running",supervisor!=null&&supervisor.isAlive()).put("message",supervisor!=null&&!supervisor.isAlive()?"樱花客户端进程已退出，请查看日志；隧道在线状态需另行检查。":message).put("version",BrowserSakuraClient.VERSION);
        result.put("available",available);if(!available)return result.put("clientPresent",false).put("architecture","unavailable");
        try{BrowserSakuraClient.Release release=BrowserSakuraClient.current();Path path=BrowserSakuraClient.binary(state,release);result.put("architecture",release.arch()).put("clientPresent",Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&!Files.isSymbolicLink(path)&&Files.size(path)==release.size());}
        catch(IOException unsupported){result.put("clientPresent",false).put("architecture","unsupported");}
        return result;
    }
    synchronized JSONObject save(JSONObject request) throws Exception {
        requireAvailable();guardGame();JSONObject next=new JSONObject(config.toString());
        for(String key:List.of("publicHost","publicPort","localPort","tcpTunnel","udpTunnel"))if(request.has(key))next.put(key,request.get(key));
        for(String key:List.of("publicHost","tcpTunnel","udpTunnel"))next.put(key,next.getString(key).trim());validate(next,false);
        String nextToken=token;if(request.has("token")&&!request.getString("token").isEmpty())nextToken=request.getString("token");if(request.optBoolean("clearToken",false))nextToken="";validateToken(nextToken);
        BrowserSakuraClient.safe(settings);CoopAtomicFiles.writeAtomically(settings,clean(next).toString(2).getBytes(StandardCharsets.UTF_8));
        if(!next.toString().equals(config.toString())||!nextToken.equals(token)){stop();message="樱花设置已保存，尚未启动客户端。";}config=next;token=nextToken;return config();
    }
    synchronized JSONObject install() throws Exception {requireAvailable();guardGame();if(supervisor!=null&&supervisor.isAlive())throw new IllegalStateException("请先停止樱花客户端再下载安装。");BrowserSakuraClient.install(state);message="官方樱花客户端已下载并通过 SHA256 校验；尚未连接隧道。";return config();}
    static void validatePair(JSONArray tunnels,JSONObject cfg) throws Exception {
        JSONObject tcp=null,udp=null;
        for(int i=0;i<tunnels.length();i++){JSONObject t=tunnels.getJSONObject(i);String id=String.valueOf(t.getLong("id"));if(id.equals(cfg.getString("tcpTunnel")))tcp=t;if(id.equals(cfg.getString("udpTunnel")))udp=t;}
        if(tcp==null||udp==null)throw new IllegalArgumentException("访问密钥中未找到指定的 TCP / UDP 隧道。");
        if(!"tcp".equals(tcp.getString("type"))||!"udp".equals(udp.getString("type")))throw new IllegalArgumentException("请选择普通 TCP 和 UDP 隧道，不能使用其他类型。");
        if(tcp.getInt("node")!=udp.getInt("node"))throw new IllegalArgumentException("TCP / UDP 隧道必须位于同一樱花节点。");
        for(JSONObject t:List.of(tcp,udp))if(t.getInt("status")!=0||!"127.0.0.1".equals(t.getString("local_ip"))||t.getInt("local_port")!=cfg.getInt("localPort")||!String.valueOf(cfg.getInt("publicPort")).equals(t.getString("remote")))throw new IllegalArgumentException("两条隧道须正常可用，均指向 127.0.0.1:本地游戏端口，且公网端口与面板填写的一致。");
    }
    private void checkPair() throws Exception {
        HttpURLConnection c=(HttpURLConnection)URI.create("https://api.natfrp.com/v4/tunnels").toURL().openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(15000);c.setRequestProperty("Authorization","Bearer "+token);c.setRequestProperty("User-Agent","StarsectorCoop/"+BrowserBuildInfo.CORE_VERSION);
        try {int status=c.getResponseCode();if(status!=200)throw new IOException("樱花隧道只读校验失败（HTTP "+status+"）；请检查访问密钥和账号。");
            byte[] data;try(InputStream in=c.getInputStream()){data=in.readNBytes(1024*1024+1);}if(data.length>1024*1024)throw new IOException("樱花隧道列表过大。");validatePair(new JSONArray(new String(data,StandardCharsets.UTF_8)),config);
        } finally {c.disconnect();}
    }
    synchronized JSONObject prepare(Path gameRoot) throws Exception {
        requireAvailable();guardGame();validate(config,true);if(token.isEmpty())throw new IllegalArgumentException("请填写樱花访问密钥；密钥仅保留在本次启动服务内存中。");
        checkPair();stop();BrowserSakuraClient.Release release=BrowserSakuraClient.current();Path binary=BrowserSakuraClient.binary(state,release);BrowserSakuraClient.verify(binary,release);
        BrowserPlatform.Layout layout=BrowserPlatform.inspect(gameRoot,BrowserPlatform.currentPlatform());
        Path code=Path.of(BrowserSakuraSupervisor.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        nonce=UUID.randomUUID().toString();control=state.resolve("control-"+nonce+".properties");Path ready=state.resolve("ready-"+nonce+".properties");writeControl(false,0,"");
        boolean unpackedClasses = Files.isDirectory(code);
        Path workingDirectory = unpackedClasses ? code : code.getParent();
        String classpath = unpackedClasses ? "." : code.getFileName().toString();
        ProcessBuilder b = new ProcessBuilder(layout.java().toString(), "-Xms8m", "-Xmx48m", "-cp", classpath,
                BrowserSakuraSupervisor.class.getName(), state.toString(), binary.toString(),
                String.valueOf(ProcessHandle.current().pid()), nonce,
                config.getString("tcpTunnel") + "," + config.getString("udpTunnel"))
                .directory(workingDirectory.toFile());
        b.environment().put("NATFRP_TOKEN",token);b.redirectOutput(ProcessBuilder.Redirect.DISCARD);b.redirectError(ProcessBuilder.Redirect.DISCARD);try{supervisor=b.start();}catch(IOException failedStart){Files.deleteIfExists(control);control=null;throw new IOException("樱花监督进程无法启动，请检查游戏 Java 和当前客户端安装。",failedStart);}Process owned=supervisor;
        try {long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);while(System.nanoTime()<deadline){Properties r=BrowserSakuraSupervisor.read(ready);if(nonce.equals(r.getProperty("nonce"))&&"true".equals(r.getProperty("started"))&&owned.isAlive()){message="樱花客户端进程已启动，隧道配置只读校验通过；请检查连接。此状态不代表隧道在线或已加入游戏。";return config();}if(!owned.isAlive())throw new IOException("樱花客户端启动失败，请查看樱花日志。");Thread.sleep(50);}throw new IOException("樱花客户端进程启动超时，请查看日志。");}
        catch(Exception failure){stop();throw failure;}finally{Files.deleteIfExists(ready);}
    }
    private void writeControl(boolean stop,long gamePid,String started) throws IOException {Properties p=new Properties();p.setProperty("nonce",nonce);p.setProperty("stop",String.valueOf(stop));if(gamePid>0){p.setProperty("gamePid",String.valueOf(gamePid));p.setProperty("gameStarted",started);}BrowserSakuraSupervisor.write(control,p);}
    synchronized void ensurePrepared(Path root) throws Exception {requireAvailable();if(supervisor==null||!supervisor.isAlive())prepare(root);}
    synchronized void attach(long pid) throws Exception {
        requireAvailable();
        ProcessHandle game=ProcessHandle.of(pid).filter(ProcessHandle::isAlive).orElseThrow(()->new IOException("未取得实际游戏进程，樱花客户端已停止。"));
        String started=game.info().startInstant().orElseThrow(()->new IOException("无法核验游戏进程身份。")).toString();
        if(supervisor==null||!supervisor.isAlive())throw new IOException("樱花客户端已退出，游戏连接无法准备。");writeControl(false,pid,started);attachedGame=pid;Process owned=supervisor;
        game.onExit().thenRun(()->{synchronized(this){if(supervisor==owned){attachedGame=0;stop();}}});
    }
    synchronized JSONObject requestStop() throws Exception {requireAvailable();guardGame();stop();message="樱花客户端已停止。";return config();}
    synchronized void stop() {if(supervisor!=null){try {writeControl(true,0,"");if(!supervisor.waitFor(3500,TimeUnit.MILLISECONDS))supervisor.destroy();if(!supervisor.waitFor(1000,TimeUnit.MILLISECONDS))supervisor.destroyForcibly();}catch(Exception ignored){supervisor.destroyForcibly();}supervisor=null;}if(control!=null)try{Files.deleteIfExists(control);}catch(IOException ignored){}control=null;attachedGame=0;}
    private void requireAvailable(){if(closed)throw new IllegalStateException("樱花连接服务已关闭。");if(!available)throw new IllegalStateException(message);}
    private void guardGame(){if(attachedGame>0&&ProcessHandle.of(attachedGame).map(ProcessHandle::isAlive).orElse(false))throw new IllegalStateException("游戏运行时不能更换或停止樱花连接，请先退出游戏。");}
    synchronized JSONObject invite(JSONObject room,BrowserRoomService rooms) throws Exception {
        String host=config.getString("publicHost");if(host.isEmpty())throw new IllegalArgumentException("请填写樱花公网地址。");
        JSONObject ordinary=rooms.invite(new JSONObject(room.toString()).put("host",host).put("port",config.getInt("publicPort")).put("setupLocalPort",config.getInt("localPort")));
        String encoded=new JSONObject().put("version",1).put("invite",ordinary.getString("invite")).toString();return ordinary.put("invite","coopsakura://"+Base64.getUrlEncoder().withoutPadding().encodeToString(encoded.getBytes(StandardCharsets.UTF_8)));
    }
    static JSONObject parse(JSONObject request,BrowserRoomService rooms) throws Exception {
        String raw=request.getString("invite");if(!raw.startsWith("coopsakura://")||raw.length()>coop.config.CoopNexWorldgenData.MAX_INVITE)throw new IllegalArgumentException("樱花邀请格式无效。");
        try {JSONObject wrapped=new JSONObject(new String(Base64.getUrlDecoder().decode(raw.substring(13)),StandardCharsets.UTF_8));if(wrapped.getInt("version")!=1)throw new Exception();return rooms.parse(new JSONObject().put("invite",wrapped.getString("invite"))).put("connectionMode","sakura");}
        catch(Exception invalid){throw new IllegalArgumentException("樱花邀请无法解析。");}
    }
    synchronized String log() throws Exception {if(!available)return message;Path file=state.resolve("client.log");BrowserSakuraClient.safe(file);if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))return "尚无樱花客户端日志。";try(InputStream in=Files.newInputStream(file)){return BrowserSakuraSupervisor.redact(new String(in.readNBytes(128*1024),StandardCharsets.UTF_8),token);}}
    @Override public synchronized void close(){closed=true;if(attachedGame==0||!ProcessHandle.of(attachedGame).map(ProcessHandle::isAlive).orElse(false))stop();token="";}
}

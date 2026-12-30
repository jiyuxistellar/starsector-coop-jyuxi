package coop.launcher;

import org.json.JSONArray;
import org.json.JSONObject;
import coop.launcher.BrowserSessionStore.Session;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Local-only, versioned business API. No shell or arbitrary file/command endpoint exists. */
public final class BrowserBridge implements AutoCloseable {
    private static final int MAX_BODY = 65536;
    private static final String BRIDGE_VERSION = BrowserBuildInfo.BROWSER_VERSION;
    private final SecureRandom entropy = new SecureRandom();
    private final ServerSocket listener;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4,32,30,TimeUnit.SECONDS,
            new SynchronousQueue<>(),new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService ticks = Executors.newSingleThreadScheduledExecutor();
    private final BrowserSessionStore sessions = new BrowserSessionStore(System::currentTimeMillis,this::random);
    private final String instanceId = random();
    private final Set<Socket> websockets = ConcurrentHashMap.newKeySet();
    private final Path web, state;
    private final Path packageHome, packagePayload;
    private final BrowserGameOperations games;
    private final BrowserRoomService rooms = new BrowserRoomService();
    private final String origin;
    private final BrowserSteamService steam;
    private final BrowserSakuraService sakura;
    private final BrowserTransportSettings transport;
    private BrowserTray tray;
    private volatile boolean closed;
    private volatile String operation = "idle";
    private volatile String lastStatusJson;
    private final Object mutationLock = new Object();
    private record Request(String method, String path, Map<String,String> headers, byte[] body) {}
    private record Failure(int status, String message) {}
    private static final class HttpError extends IOException {
        final int status;
        HttpError(int status,String message){super(message);this.status=status;}
    }
    public BrowserBridge(Path payload,Path state,Path web,int port) throws Exception {
        this(payload,state,web,port,new BrowserGameManager(payload,state));
    }
    /** The public constructor is the composition root; transport uses only the business port. */
    BrowserBridge(Path payload,Path state,Path web,int port,BrowserGameOperations games) throws Exception {
        this(payload,state,web,port,games,false);
    }
    private BrowserBridge(Path payload, Path state, Path web, int port, BrowserGameOperations games,
                          boolean explicit) throws Exception {
        this.web=web.toRealPath(); this.state=state.toAbsolutePath();
        this.packageHome=this.web.getParent().toRealPath();this.packagePayload=payload.toRealPath();
        if (explicit) BrowserDataDirectory.checkDirectory(this.state);
        else {
            Files.createDirectories(this.state);
            try { Files.setPosixFilePermissions(this.state,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")); }
            catch(UnsupportedOperationException ignored) {}
        }
        this.games=Objects.requireNonNull(games,"games");
        steam=new BrowserSteamService(packageHome,this.state,explicit);
        sakura=new BrowserSakuraService(this.state,explicit);
        transport=new BrowserTransportSettings(this.state,steam.config());
        rooms.setGameRunningSupplier(()->{try{JSONObject s=games.status();return !s.optBoolean("statusComplete",true)||s.getJSONObject("process").optBoolean("running",false);}catch(Exception e){return true;}});
        rooms.setGameStartSupplier(()->{try{
            JSONObject status=games.status();
            if(!status.optBoolean("statusComplete",true))return Long.MAX_VALUE;
            return java.time.Instant.parse(status.getJSONObject("process").getString("startedAt")).toEpochMilli();
        }catch(Exception unavailable){return Long.MAX_VALUE;}});
        listener=new ServerSocket();
        try{listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),port),32);}
        catch(IOException e){listener.close();ticks.shutdownNow();workers.shutdownNow();rooms.close();steam.close();sakura.close();throw e;}
        origin="http://127.0.0.1:"+listener.getLocalPort();
        ticks.scheduleAtFixedRate(this::broadcast,1,2,TimeUnit.SECONDS);
    }
    public String url(){return origin;}
    private String random(){byte[] b=new byte[24];entropy.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    private static boolean equal(String a,String b){return a!=null&&b!=null&&MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));}
    private void announce(){
        System.out.println("星际共航浏览器启动器："+origin);
        System.out.println("浏览器会自动连接本机服务；无需输入配对码。");
    }
    public void serve() throws IOException {
        announce();
        while(!closed){
            try { Socket socket=listener.accept(); socket.setSoTimeout(15000);
                try {workers.execute(()->handle(socket));}catch(RejectedExecutionException e){socket.close();}
            }catch(SocketException e){if(!closed)throw e;}
        }
    }
    private static String line(InputStream in,int max) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();int c;
        while((c=in.read())!=-1){if(c=='\n')break;if(out.size()>=max)throw new HttpError(431,"请求头过长");out.write(c);}
        if(c==-1&&out.size()==0)return null;
        byte[] b=out.toByteArray();if(b.length==0||b[b.length-1]!='\r')throw new HttpError(400,"需要 CRLF");
        return new String(b,0,b.length-1,StandardCharsets.US_ASCII);
    }
    private Request read(InputStream in) throws Exception {
        String first=line(in,4096);if(first==null)throw new HttpError(400,"空请求");
        String[] parts=first.split(" ",-1);
        if(parts.length!=3||!parts[2].equals("HTTP/1.1")||!Set.of("GET","POST").contains(parts[0]))throw new HttpError(405,"不支持的请求");
        String path=parts[1];
        if(!path.startsWith("/")||path.startsWith("//")||path.contains("?")||path.contains("#")||path.contains("%")||path.contains("\\")||path.contains(".."))throw new HttpError(400,"非法路径");
        Map<String,String> h=new HashMap<>();int total=0;
        for(;;){String s=line(in,8192);if(s==null)throw new HttpError(400,"不完整请求头");total+=s.length();if(total>16384)throw new HttpError(431,"请求头过长");if(s.isEmpty())break;
            int colon=s.indexOf(':');if(colon<1||s.charAt(0)==' '||s.charAt(0)=='\t')throw new HttpError(400,"非法请求头");
            String k=s.substring(0,colon).toLowerCase(Locale.ROOT);if(!k.matches("[a-z0-9-]+")||h.putIfAbsent(k,s.substring(colon+1).trim())!=null)throw new HttpError(400,"重复或非法请求头");
        }
        if(!equal(h.get("host"),"127.0.0.1:"+listener.getLocalPort()))throw new HttpError(403,"Host 不匹配");
        if(h.containsKey("origin")&&!equal(h.get("origin"),origin))throw new HttpError(403,"Origin 不匹配");
        if(h.containsKey("sec-fetch-site")&&!Set.of("same-origin","none").contains(h.get("sec-fetch-site")))throw new HttpError(403,"禁止跨站请求");
        if(h.containsKey("transfer-encoding"))throw new HttpError(400,"不支持 Transfer-Encoding");
        int length=0;
        try{length=Integer.parseInt(h.getOrDefault("content-length","0"));}catch(NumberFormatException e){throw new HttpError(400,"非法 Content-Length");}
        if(length<0||length>MAX_BODY)throw new HttpError(413,"请求体过大");
        if(parts[0].equals("POST")&&(!equal(h.get("origin"),origin)||!h.getOrDefault("content-type","").toLowerCase(Locale.ROOT).startsWith("application/json")))throw new HttpError(403,"POST 需要同源 JSON");
        byte[] body=in.readNBytes(length);if(body.length!=length)throw new HttpError(400,"不完整请求体");
        return new Request(parts[0],path,h,body);
    }
    private Session auth(Request r) throws HttpError {
        String id=null;
        for(String c:r.headers.getOrDefault("cookie","").split(";"))if(c.trim().startsWith("coop_session=")){if(id!=null)throw new HttpError(401,"重复会话");id=c.trim().substring(13);}
        Session s=sessions.touch(id);
        if(s==null)throw new HttpError(401,"本机连接已过期，请刷新启动器页面自动重连");
        if(r.method.equals("POST")&&!equal(r.headers.get("x-coop-csrf"),s.csrf))throw new HttpError(403,"CSRF 校验失败");
        return s;
    }
    private JSONObject body(Request r) throws Exception {
        try{return new JSONObject(new String(r.body,StandardCharsets.UTF_8));}
        catch(Exception e){throw new HttpError(400,"JSON 请求无效");}
    }
    private synchronized void pair(Request r,OutputStream out) throws Exception {
        try { sessions.checkPairingAllowed(); }
        catch(BrowserSessionStore.PairingRejected rejected) { throw new HttpError(429,"配对次数过多，五分钟后重试"); }
        String supplied = body(r).optString("code");
        BrowserSessionStore.Pairing paired;
        try { paired=sessions.pair(supplied); }
        catch(BrowserSessionStore.PairingRejected rejected) {
            throw switch(rejected.reason()) {
                case RATE_LIMITED -> new HttpError(429,"配对次数过多，五分钟后重试");
                case INVALID_HANDOFF -> new HttpError(401,"本机连接凭据已失效，请刷新启动器页面重试");
                case SESSION_LIMIT -> new HttpError(429,"会话数已达上限，请重启桥接服务");
            };
        }
        json(out,200,new JSONObject().put("csrf",paired.session().csrf).put("apiVersion","v1"),Map.of("Set-Cookie","coop_session="+paired.id()+"; HttpOnly; SameSite=Strict; Path=/"));
        System.out.println("浏览器已安全连接本机服务。");
    }
    private void handle(Socket socket){
        try(socket){InputStream in=new BufferedInputStream(socket.getInputStream());OutputStream out=socket.getOutputStream();
            try {
                Request r=read(in);
                if(r.path.equals("/api/v1/bridge-identity") && r.method.equals("GET")) {
                    json(out,200,instanceIdentity(),Map.of());return;
                }
                if(r.path.equals("/api/v1/session")&&r.method.equals("POST")){pair(r,out);return;}
                if(!r.path.startsWith("/api/")){if(!r.method.equals("GET"))throw new HttpError(405,"只读资源");asset(r.path,out);return;}
                Session s=auth(r);
                if(r.path.equals("/api/v1/events")){websocket(r,s,socket,in,out);return;}
                if(r.path.startsWith("/api/v1/download/")){
                    if(!r.method.equals("GET"))throw new HttpError(405,"下载只支持 GET");
                    var registered=s.downloads.get(r.path.substring("/api/v1/download/".length()));
                    if(registered==null)throw new HttpError(404,"报告不存在");
                    Path p;try{p=registered.validatedPath();}catch(IOException changed){throw new HttpError(404,"报告已变化或不存在，请重新导出");}
                    String filename=p.getFileName().toString();
                    if(!filename.matches("[A-Za-z0-9_.-]{1,160}\\.zip"))filename="coop-diagnostics.zip";
                    respond(out,200,"application/zip",Files.readAllBytes(p),Map.of("Content-Disposition","attachment; filename=\""+filename+"\""));return;
                }
                JSONObject result;
                if(r.method.equals("GET"))result=get(r.path,s);
                else {synchronized(mutationLock){if(lastStatusJson==null){try{status();}catch(Exception ignored){/* diagnostics do not depend on status */}}operation=r.path;try{result=post(r.path,body(r),s);}finally{operation="idle";}}}
                json(out,200,result,Map.of());
            }catch(Exception e){int code=e instanceof HttpError he?he.status:e instanceof IllegalArgumentException?400:409;
                // Error messages are business errors only; never echo request JSON, cookies or tokens.
                String message=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();
                json(out,code,new JSONObject().put("error",message).put("apiVersion","v1"),Map.of());
            }
        }catch(Exception ignored){/* disconnected browser; native game remains independent */}
    }
    private JSONObject get(String path,Session s) throws Exception {
        return switch(path){
            case "/api/v1/session" -> new JSONObject().put("csrf",s.csrf).put("apiVersion","v1");
            case "/api/v1/status" -> status();
            case "/api/v1/game/verify" -> games.verify();
            case "/api/v1/logs" -> games.logs(250);
            case "/api/v1/logs/launcher" -> new JSONObject().put("lines",new JSONArray().put("本地桥接服务 "+BRIDGE_VERSION+"，API v1。当前操作："+operation).put("配对凭据仅保留于内存；未写入服务日志。")).put("source","bridge-status").put("text","本地桥接服务 "+BRIDGE_VERSION+"\n"+steam.log()+"\n"+sakura.log());
            case "/api/v1/steam/config" -> steam.config();
            case "/api/v1/sakura/config" -> sakura.config();
            case "/api/v1/sakura/logs" -> new JSONObject().put("text",sakura.log());
            case "/api/v1/steam/logs" -> new JSONObject().put("text",steam.log());
            case "/api/v1/room/config" -> {syncRoom();yield rooms.config();}
            case "/api/v1/room/status" -> roomObservation();
            case "/api/v1/guide" -> guide();
            default -> throw new HttpError(404,"接口不存在");
        };
    }
    private void syncRoom() throws Exception {
        JSONObject s=games.status();String root=s.optString("root","");
        if(!root.isEmpty())rooms.setGameRoot(Path.of(root));
        rooms.restoreTransport(transport.config());
    }
    private Path steamRoot() throws Exception {
        JSONObject current=games.status();
        if(!current.optBoolean("statusComplete",true))throw new IOException("游戏状态读取不完整，请先完成安装检查。");
        JSONObject process=current.optJSONObject("process");
        if(process!=null&&process.optBoolean("running",false))throw new IOException("游戏正在运行，请退出游戏后更换或检测连接通道。");
        String root=current.optString("root","");if(root.isEmpty())throw new IOException("预览模式不能准备连接通道，请先选择游戏目录。");
        return Path.of(root);
    }
    private void validateSakuraLocalPort(JSONObject room) throws Exception {
        if(!room.optString("connectionMode").equals("sakura")||!room.optString("role").equals("host"))throw new IllegalArgumentException("仅樱花连接的房主需要启动客户端。");
        if(room.getInt("port")!=sakura.config().getInt("localPort"))throw new IllegalArgumentException("房主游戏端口必须与樱花本地游戏端口相同，请保存樱花设置后重试。");
    }
    private JSONObject worldSetupFetch(String revision,boolean confirm)throws Exception {
        syncRoom();JSONObject room=rooms.config();
        String host=room.getString("host");int port=room.getInt("port");
        if(room.optString("connectionMode").equals("steam")){
            steam.ensureWorldSetup(steamRoot(),room);var props=steam.launchProperties(room);
            host=props.get("coop.connectHost");port=Integer.parseInt(props.get("coop.connectPort"));
        }
        return confirm?rooms.confirmWorldSetup(host,port,revision):rooms.fetchWorldSetup(host,port);
    }
    private static void confirmed(JSONObject b) throws HttpError {if(!b.optBoolean("confirm",false))throw new HttpError(409,"此操作需要在页面明确确认");}
    private JSONObject post(String path,JSONObject b,Session s) throws Exception {
        switch(path){
            case "/api/v1/updates/check": {var result=CoopUpdateCheck.check(BrowserBuildInfo.CORE_VERSION);return new JSONObject().put("kind",result.kind().name()).put("version",result.version()).put("url",result.url()).put("reason",result.reason()).put("scope","AyoKeito 上游发布；不代表非官方扩展的最新版本");}
            case "/api/v1/game/detect": {JSONObject r=games.detect(b.optString("path",""));syncRoom();return r;}
            case "/api/v1/game/install": case "/api/v1/game/repair": confirmed(b);return games.install(b.optBoolean("includeOptional",false));
            case "/api/v1/game/rollback": confirmed(b);return games.rollback();
            case "/api/v1/game/launch": {
                confirmed(b);syncRoom();JSONObject room=rooms.config();boolean useSteam=room.optString("connectionMode","direct").equals("steam");
                boolean useSakura=room.optString("connectionMode","direct").equals("sakura")&&room.optString("role").equals("host");
                try{
                    if(useSteam)steam.prepare(steamRoot(),room);
                    if(useSakura){validateSakuraLocalPort(room);sakura.ensurePrepared(steamRoot());}
                    if(room.getString("role").equals("guest")&&!room.optString("worldTicket").isBlank()){
                        String revision=room.optString("worldSetupRevision");
                        JSONObject checked=worldSetupFetch("",false);
                        if(!checked.optBoolean("worldReadyConfirmed",false)||!revision.equals(checked.optString("revision")))throw new IllegalStateException("共享配置已变化或未确认，请重新确认");
                    }
                    rooms.beforeLaunch();
                    JSONObject result;
                    if (useSteam) result = games.launchWithNetwork(steam.launchProperties(room));
                    else if ("sakura".equals(room.optString("connectionMode")) && "guest".equals(room.optString("role")))
                        result = games.launchSakuraGuest(room.getString("host"), room.getInt("port"));
                    else result = games.launch();
                    JSONObject p=result.optJSONObject("process");long pid=result.optLong("startedPid",p==null?0:p.optLong("pid",0));
                    rooms.afterLaunchStarted(pid);if(useSteam)steam.attach(pid);if(useSakura)sakura.attach(pid);return result;
                }catch(Exception e){if(useSteam)steam.stop();if(useSakura)sakura.stop();rooms.afterLaunchFailed();throw e;}
            }
            case "/api/v1/room/world-fetch": return worldSetupFetch("",false);
            case "/api/v1/room/world-confirm": confirmed(b);return worldSetupFetch(b.getString("revision"),true);
            case "/api/v1/room/world-cancel": return rooms.cancelWorldSetup();
            case "/api/v1/room/config": {confirmed(b);syncRoom();JSONObject result=rooms.save(b);if(!result.getString("connectionMode").equals("sakura")||!result.getString("role").equals("host"))sakura.stop();if(!result.getString("connectionMode").equals("sakura"))steam.remember(result);else steam.mode("direct");transport.remember(result);return result;}
            case "/api/v1/steam/config": {confirmed(b);steamRoot();JSONObject saved=steam.save(b);if(b.has("connectionMode")){sakura.stop();transport.remember(saved); }return saved;}
            case "/api/v1/sakura/config": confirmed(b);steamRoot();return sakura.save(b);
            case "/api/v1/sakura/install": confirmed(b);steamRoot();return sakura.install();
            case "/api/v1/sakura/start": confirmed(b);syncRoom();validateSakuraLocalPort(rooms.config());return sakura.prepare(steamRoot());
            case "/api/v1/sakura/stop": confirmed(b);steamRoot();return sakura.requestStop();
            case "/api/v1/sakura/invite": {syncRoom();JSONObject process=games.status().optJSONObject("process");return sakura.invite(process!=null&&process.optBoolean("running",false)?rooms.config():b,rooms);}
            case "/api/v1/sakura/parse": return BrowserSakuraService.parse(b,rooms);
            case "/api/v1/steam/probe": confirmed(b);return steam.probe(steamRoot());
            case "/api/v1/steam/prepare": confirmed(b);syncRoom();return steam.prepare(steamRoot(),rooms.config());
            case "/api/v1/steam/invite": {syncRoom();JSONObject process=games.status().optJSONObject("process");return steam.invite(process!=null&&process.optBoolean("running",false)?rooms.config():b,rooms);}
            case "/api/v1/steam/parse": return BrowserSteamService.parse(b,rooms);
            case "/api/v1/room/invite": return rooms.invite(b);
            case "/api/v1/room/parse": return rooms.parse(b);
            case "/api/v1/room/world-code": return rooms.worldCode(b);
            case "/api/v1/room/seed": return rooms.generateSeed();
            case "/api/v1/connection/public-address": case "/api/v1/connection/public": return rooms.publicAddress();
            case "/api/v1/connection/diagnose": syncRoom();return rooms.diagnose(b);
            case "/api/v1/logs/open-folder": confirmed(b);return games.openLogFolder();
            case "/api/v1/logs/export": {confirmed(b);JSONObject result=games.exportLogs(b.optBoolean("includeSave",false));
                Path p=Path.of(result.getString("path")).toAbsolutePath().normalize();
                var savedReport=coop.diagnostics.CoopSavedReport.capture(p);String id=random();
                // Keep ten recent optional download registrations; already-saved files never become export failures.
                synchronized(s.downloads) {
                    while(s.downloads.size()>=10)s.downloads.remove(s.downloads.keySet().iterator().next());
                    s.downloads.put(id,savedReport);
                }
                result.remove("path");
                return result.put("saved",true).put("localPath",p.toString()).put("directory",p.getParent().toString())
                        .put("reportId",id).put("download","/api/v1/download/"+id);}
            case "/api/v1/logs/export/reveal": {
                confirmed(b);var registered=s.downloads.get(b.optString("reportId",""));
                if(registered==null)throw new HttpError(404,"本会话没有此报告");
                Path report=registered.validatedPath();
                if(!Files.isRegularFile(report,LinkOption.NOFOLLOW_LINKS))throw new HttpError(404,"本会话没有此报告；文件若已保存，可用已显示的路径手动打开");
                return games.revealExport(report.getFileName().toString());}
            default: throw new HttpError(404,"接口不存在");
        }
    }
    private JSONObject status() throws Exception {
        String cached=lastStatusJson;
        if(!operation.equals("idle")&&cached!=null){
            JSONObject progress=games.progress();
            if(!operation.equals("/api/v1/game/install")&&!operation.equals("/api/v1/game/repair"))progress=new JSONObject();
            if(progress.length()==0)progress.put("message","正在处理本机请求："+operation);
            JSONObject stale=new JSONObject(cached).put("snapshotDuringOperation",true).put("progress",progress);
            stale.put("room",new JSONObject().put("verified",false).put("players",JSONObject.NULL)
                    .put("connectionStatus","UNKNOWN").put("role","UNKNOWN")
                    .put("message","本地操作处理中，实时房间观察等待刷新"));
            return stale;
        }
        JSONObject s;
        try { s=games.status(); }
        catch(Exception failure) {
            s=new JSONObject().put("preview",true).put("statusComplete",false).put("canLaunch",false)
                    .put("message","本机状态读取失败（"+failure.getClass().getSimpleName()+"）；请导出诊断报告");
        }
        JSONObject process=s.optJSONObject("process");if(process==null)process=new JSONObject();
        JSONObject engine=s.optJSONObject("engine");
        JSONObject result=new JSONObject().put("apiVersion","v1").put("bridgeVersion",BRIDGE_VERSION)
                .put("system",new JSONObject().put("os",System.getProperty("os.name")).put("arch",System.getProperty("os.arch")))
                .put("preview",s.optBoolean("preview",true))
                .put("game",new JSONObject().put("installed",s.optBoolean("gameDetected",false)).put("version",s.optString("gameVersion","未知"))
                        .put("edition",engine==null?"":engine.optString("edition"))
                        .put("running",process.optBoolean("running",false)).put("statusKnown",s.optBoolean("statusComplete",true)).put("pid",process.optLong("pid",0)).put("lastExit",process.optJSONObject("lastExit")).put("root",s.optString("root","")))
                .put("mod",new JSONObject().put("version",s.optString("coopVersion","未安装")).put("forks",s.opt("forksConfigured"))
                        .put("forksLoaded",s.opt("forksLoaded")).put("dependencies",s.optJSONArray("dependencies")))
                .put("room",s.optBoolean("statusComplete",true) ? roomObservation()
                        : new JSONObject().put("verified",false).put("message","本机状态未完整读取，房间状态待核验"))
                .put("statusComplete",s.optBoolean("statusComplete",true))
                .put("progress",operation).put("observedAt",Instant.now().toString()).put("message",s.optString("message","")).put("details",s);
        lastStatusJson=result.toString();return result;
    }
    private JSONObject guide() throws Exception {
        Path p=web.getParent().resolve("docs/USAGE.md");
        if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))throw new HttpError(404,"使用指南未随包提供");
        return new JSONObject().put("title","跨平台浏览器启动器使用指南").put("text",Files.readString(p)).put("source","本次跨平台工程随包说明；原0.2.63引用的docs/player/INSTALL.md不在恢复源码内");
    }
    private JSONObject roomObservation() throws Exception {
        JSONObject room=games.roomStatus();
        String status=switch(room.optString("connectionStatus")){
            case "NONE" -> "未联机"; case "WAITING" -> "等待玩家加入";
            case "CONNECTING" -> "正在连接房主"; case "HANDSHAKING" -> "正在校验会话";
            case "LOBBY" -> "已进入联机大厅"; case "ACTIVE" -> "联机会话进行中";
            case "RECONNECTING" -> "正在恢复连接"; case "REJECTED" -> "会话被拒绝";
            default -> "尚无可核实的游戏内状态";
        };
        return room.put("status",status);
    }
    private void asset(String path,OutputStream out) throws Exception {
        String f=path.equals("/")?"index.html":path.substring(1);
        if(!Set.of("index.html","app.js","app.css","style.css","assets/appreciation.png","assets/tray-icon.png","assets/startup-portrait.jpg","assets/startup.jpg").contains(f))throw new HttpError(404,"资源不存在");
        Path p=web.resolve(f).toRealPath();if(!p.startsWith(web)||!Files.isRegularFile(p))throw new HttpError(404,"资源不存在");
        String type=f.endsWith(".js")?"text/javascript; charset=utf-8":f.endsWith(".css")?"text/css; charset=utf-8":f.endsWith(".png")?"image/png":f.endsWith(".jpg")?"image/jpeg":"text/html; charset=utf-8";
        byte[] bytes=Files.readAllBytes(p);
        if(f.equals("index.html")) {
            String html=new String(bytes,StandardCharsets.UTF_8);
            String code=sessions.issuePageCode();
            String meta="<meta name=\"coop-local-pairing\" content=\""+code+"\">";
            // Only this same-origin, no-store HTML response carries the one-use local handoff.
            if(html.contains("__COOP_LOCAL_PAIRING__"))html=html.replace("__COOP_LOCAL_PAIRING__",code);
            else if(html.contains("</head>"))html=html.replace("</head>",meta+"</head>");
            else html=meta+html;
            bytes=html.getBytes(StandardCharsets.UTF_8);
        }
        respond(out,200,type,bytes,Map.of());
    }
    private static void json(OutputStream out,int code,JSONObject body,Map<String,String> extra) throws Exception {respond(out,code,"application/json; charset=utf-8",body.toString().getBytes(StandardCharsets.UTF_8),extra);}
    private static void respond(OutputStream out,int code,String type,byte[] bytes,Map<String,String> extra) throws IOException {
        StringBuilder h=new StringBuilder("HTTP/1.1 "+code+" "+(code==200?"OK":"Error")+"\r\nContent-Type: "+type+"\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nCross-Origin-Resource-Policy: same-origin\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'\r\n");
        extra.forEach((k,v)->h.append(k).append(": ").append(v).append("\r\n"));h.append("\r\n");out.write(h.toString().getBytes(StandardCharsets.US_ASCII));out.write(bytes);out.flush();
    }
    private void websocket(Request r,Session s,Socket socket,InputStream in,OutputStream out) throws Exception {
        if(!r.method.equals("GET")||!equal(r.headers.get("origin"),origin)||!"websocket".equalsIgnoreCase(r.headers.get("upgrade"))
                ||!Arrays.asList(r.headers.getOrDefault("connection","").toLowerCase(Locale.ROOT).split("\\s*,\\s*")).contains("upgrade")
                ||!"13".equals(r.headers.get("sec-websocket-version")))throw new HttpError(400,"WebSocket 握手无效");
        byte[] key;try{key=Base64.getDecoder().decode(r.headers.getOrDefault("sec-websocket-key",""));}catch(Exception e){throw new HttpError(400,"WebSocket Key 无效");}
        if(key.length!=16)throw new HttpError(400,"WebSocket Key 无效");
        if(websockets.size()>=12)throw new HttpError(429,"实时连接数已达上限");
        String accept=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((r.headers.get("sec-websocket-key")+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+accept+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();
        websockets.add(socket);socket.setSoTimeout(30_000);
        try {frame(out,1,"{\"type\":\"status\",\"apiVersion\":\"v1\"}".getBytes(StandardCharsets.UTF_8));
            while(!closed&&sessions.streamActive(s)){
                int a;try{a=in.read();}catch(SocketTimeoutException e){continue;}if(a<0)break;
                int b=in.read();if(b<0||(a&0x80)==0||(a&0x70)!=0||(b&0x80)==0)break;
                int op=a&15,len=b&127;if(len>125||!Set.of(8,9,10).contains(op))break;
                byte[] mask=in.readNBytes(4),data=in.readNBytes(len);if(mask.length!=4||data.length!=len)break;
                for(int i=0;i<len;i++)data[i]^=mask[i%4];
                if(op==8){frame(out,8,data);break;}if(op==9)frame(out,10,data);
            }
        }finally{websockets.remove(socket);}
    }
    private static void frame(OutputStream out,int op,byte[] data) throws IOException {synchronized(out){out.write(0x80|op);out.write(data.length);out.write(data);out.flush();}}
    private void broadcast(){
        for(Socket s:websockets){try{frame(s.getOutputStream(),1,"{\"type\":\"status\",\"apiVersion\":\"v1\"}".getBytes(StandardCharsets.UTF_8));}catch(IOException e){websockets.remove(s);try{s.close();}catch(IOException ignored){}}}
    }
    @Override public void close() throws Exception {closed=true;listener.close();ticks.shutdownNow();for(Socket s:websockets)s.close();workers.shutdownNow();rooms.close();steam.close();sakura.close();if(tray!=null)tray.close();/* do not destroy native game */}
    private JSONObject instanceIdentity() throws Exception {
        return new JSONObject().put("product","starsector-coop-browser").put("instanceId",instanceId)
                .put("apiVersion","v1").put("bridgeVersion",BRIDGE_VERSION)
                .put("home",packageHome.toString()).put("payload",packagePayload.toString());
    }
    private static final class PackageMismatch extends IOException {
        PackageMismatch(){super("此状态目录正在由另一份安装或旧版启动器使用，请退出旧启动器后重试；当前安装不会复用其他包的界面与游戏目录。");}
    }
    private static Path defaultState(Path home) throws GeneralSecurityException {
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(home.toString().getBytes(StandardCharsets.UTF_8)));
        return Path.of(System.getProperty("user.home"),".starsector-coop-browser","instances",hash.substring(0,24));
    }
    private static String existingInstance(Path marker,Path expectedHome,Path expectedPayload) throws PackageMismatch {
        try {
            if (!Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS) || Files.size(marker)>8192) return null;
            JSONObject j=new JSONObject(Files.readString(marker,StandardCharsets.UTF_8));
            long pid=j.getLong("pid");
            ProcessHandle p=ProcessHandle.of(pid).orElseThrow();
            if(!p.isAlive() || !p.info().startInstant().orElseThrow().toString().equals(j.getString("started")))return null;
            String endpoint=j.getString("origin");
            URI uri=URI.create(endpoint);
            if(!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort()<1
                    || uri.getRawUserInfo()!=null || !uri.getRawPath().isEmpty() || uri.getRawQuery()!=null || uri.getRawFragment()!=null)return null;
            HttpURLConnection c=(HttpURLConnection)URI.create(endpoint+"/api/v1/bridge-identity").toURL().openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(1000);c.setReadTimeout(1000);
            try {
                if(c.getResponseCode()!=200)return null;
                byte[] bytes=c.getInputStream().readNBytes(8193);if(bytes.length>8192)return null;
                JSONObject id=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
                if(!"starsector-coop-browser".equals(id.optString("product")) || !equal(id.optString("instanceId"),j.optString("instanceId")))return null;
                for(JSONObject candidate:List.of(j,id)) {
                    if(!expectedHome.toString().equals(candidate.optString("home"))
                            || !expectedPayload.toString().equals(candidate.optString("payload"))
                            || !BRIDGE_VERSION.equals(candidate.optString("bridgeVersion")))throw new PackageMismatch();
                }
                return endpoint;
            }finally{c.disconnect();}
        }catch(PackageMismatch mismatch){throw mismatch;}catch(Exception ignored){return null;}
    }
    private static Path legacyState(Path home) throws Exception {
        Path state=Path.of(System.getProperty("coop.browser.state",defaultState(home).toString())).toAbsolutePath().normalize();
        Files.createDirectories(state);
        if(Files.isSymbolicLink(state))throw new IOException("启动器状态目录不能为符号链接");
        try{Files.setPosixFilePermissions(state,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));}catch(UnsupportedOperationException ignored){}
        return state;
    }
    public static void main(String[] args) throws Exception {
        Path home=Path.of(System.getProperty("coop.browser.home",".")).toRealPath();
        Path payload=Path.of(System.getProperty("coop.browser.payload",home.resolve("payload").toString())).toRealPath();
        boolean explicit = args.length > 0 && "--data-dir".equals(args[0]);
        Path requested = BrowserGamePreferences.request(args);
        Path state = explicit ? BrowserDataDirectory.prepare(args[1], home, payload) : legacyState(home);
        BrowserGamePreferences prefs = BrowserGamePreferences.check(home, payload, state, requested);
        Path lockPath=state.resolve("instance.lock"),marker=state.resolve("instance.json");
        if(Files.isSymbolicLink(lockPath)||Files.isSymbolicLink(marker))throw new IOException("启动器状态文件不能为符号链接");
        boolean autoOpen=Boolean.parseBoolean(System.getProperty("coop.browser.open","true"));
        Set<OpenOption> lockOptions = new HashSet<>(Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS));
        if (prefs != null) lockOptions.add(StandardOpenOption.READ);
        try(FileChannel lockFile=FileChannel.open(lockPath,lockOptions)) {
            FileLock lock;
            try{lock=lockFile.tryLock();}catch(OverlappingFileLockException e){lock=null;}
            if(lock==null) {
                if (prefs != null) throw new IOException("本席启动器正在运行，指定偏好目录前请先退出原启动器");
                String existing=null;
                for(int n=0;n<20 && existing==null;n++){existing=existingInstance(marker,home,payload);if(existing==null)Thread.sleep(100);}
                if(existing==null)throw new IOException("另一个本机启动器正在运行但未能核实入口，请稍后重试");
                if (explicit && BrowserDataDirectory.instanceMarker(marker).optBoolean("localGamePrefs"))
                    throw new IOException("本席已启用独立游戏偏好目录，切换前请先退出原启动器");
                System.out.println("星际共航启动器已在运行："+existing);
                if(autoOpen && !BrowserTray.open(existing))System.out.println("请在浏览器打开上述本机地址。");
                return;
            }
            try(FileLock heldLock=lock) {
                if (prefs != null) prefs.bind(heldLock);
                int port=Integer.parseInt(System.getProperty("coop.browser.port","7766"));
                BrowserBridge bridge;
                try{bridge=new BrowserBridge(payload,state,home.resolve("web"),port,new BrowserGameManager(payload,state,prefs),explicit);}
                catch(BindException e){
                    if(port==0)throw e;
                    System.out.println("默认本机端口已占用，正在选择空闲本机端口。");
                    bridge=new BrowserBridge(payload,state,home.resolve("web"),0,new BrowserGameManager(payload,state,prefs),explicit);
                }
                final BrowserBridge active=bridge;
                JSONObject identity=bridge.instanceIdentity().put("pid",ProcessHandle.current().pid())
                        .put("started",ProcessHandle.current().info().startInstant().orElseThrow().toString())
                        .put("origin",bridge.url());
                if (prefs != null) identity.put("localGamePrefs", true);
                Files.writeString(marker,identity.toString(),StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS);
                bridge.tray=BrowserTray.install(bridge.url(),home.resolve("web/assets/tray-icon.png"),()->{try{active.close();}catch(Exception ignored){}});
                Runtime.getRuntime().addShutdownHook(new Thread(()->{try{active.close();}catch(Exception ignored){}}));
                if(autoOpen)new Thread(()->{if(!BrowserTray.open(active.url()))System.out.println("浏览器未能自动打开，请访问："+active.url());},"coop-open-browser").start();
                try{bridge.serve();}finally{bridge.close();Files.deleteIfExists(marker);}
            }
        }
    }
}

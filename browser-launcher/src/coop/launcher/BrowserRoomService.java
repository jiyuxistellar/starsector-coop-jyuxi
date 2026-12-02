package coop.launcher;

import coop.config.CoopOptionsRegistry;
import coop.net.CoopConnectionDoctor;
import coop.net.CoopPortMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Browser-facing adapter over the existing launcher model and network preflight helpers.
 * It never implements the Coop game protocol or reports a preflight as a joined room. */
public final class BrowserRoomService implements AutoCloseable {
    private Path root;
    @FunctionalInterface interface WorldSetupFetcher { String fetch(String host,int port,String ticket)throws Exception; }
    private final WorldSetupFetcher worldFetcher;
    private String confirmedWorld="";
    private String offeredWorld="";
    private long worldFetchedAt;
    private boolean worldCanceled;

    private JSONObject draft = defaults();
    private CoopLauncherProbe.HostListener listener;
    private CoopPortMapper mapper;
    private final ScheduledExecutorService renewal = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "coop-browser-probe-renewal"); t.setDaemon(true); return t;
    });
    private BooleanSupplier gameRunning = () -> false;
    private LongSupplier gameStartedAt = () -> Long.MAX_VALUE;
    private final String modVersion;
    private static final Map<String,String> FIELDS = fields();
    private static final Set<String> ADVANCED_KEYS = Set.of(
        CoopLauncherConfig.FULL_FIDELITY_GUEST_SYSTEM, CoopLauncherConfig.FF_DISABLE,
        CoopLauncherConfig.CLOCK_DISABLE, CoopLauncherConfig.DEBUG_DIAGNOSTICS,
        CoopLauncherConfig.DEBUG_WIRETAP, CoopLauncherConfig.DEBUG_WIRETAP_SAMPLE,
        CoopLauncherConfig.DEBUG_FRAME_PROFILE, CoopLauncherConfig.COMBAT_SYNC_WORKERS,
        CoopLauncherConfig.DEBUG_INTERACTION_DELAY_MS, CoopLauncherConfig.LAUNCHER_BRIDGE_ENABLED,
        CoopLauncherConfig.LAUNCHER_BRIDGE_PORT, CoopLauncherConfig.ALLOW_GAME_VERSION_MISMATCH);
    private static final List<String> PRESERVE_OWNED = List.of(
        CoopLauncherConfig.HOST_PORT, CoopLauncherConfig.CONNECT_HOST, CoopLauncherConfig.CONNECT_PORT,
        CoopLauncherConfig.PASSWORD, CoopLauncherConfig.NEW_GAME_SEED, CoopLauncherConfig.PORT_MAPPING,
        CoopLauncherConfig.NEX_WORLDGEN, CoopLauncherConfig.NEX_WORLDGEN_IDENTITY,
        CoopLauncherConfig.RECONNECT_GRACE_SECONDS, CoopLauncherConfig.HUD_CORNER, CoopLauncherConfig.MARK_KEY,
        CoopLauncherConfig.SECTOR_SIZE, CoopLauncherConfig.SECTOR_AGE,
        CoopLauncherConfig.FULL_FIDELITY_GUEST_SYSTEM, CoopLauncherConfig.FF_DISABLE,
        CoopLauncherConfig.CLOCK_DISABLE, CoopLauncherConfig.DEBUG_DIAGNOSTICS,
        CoopLauncherConfig.DEBUG_BRIDGE, CoopLauncherConfig.LAUNCHER_BRIDGE_ENABLED,
        CoopLauncherConfig.LAUNCHER_BRIDGE_PORT, CoopLauncherConfig.DEBUG_WIRETAP,
        CoopLauncherConfig.DEBUG_WIRETAP_SAMPLE, CoopLauncherConfig.COMBAT_SYNC_WORKERS,
        CoopLauncherConfig.DEBUG_FRAME_PROFILE, CoopLauncherConfig.DEBUG_INTERACTION_DELAY_MS,
        CoopLauncherConfig.ALLOW_GAME_VERSION_MISMATCH, CoopLauncherConfig.EXPECTED_CAMPAIGN_ID);

    public BrowserRoomService() { this(BrowserBuildInfo.CORE_VERSION); }
    public BrowserRoomService(String modVersion) { this(modVersion,BrowserWorldSetupClient::fetch); }
    BrowserRoomService(String modVersion,WorldSetupFetcher fetcher) {
        this.worldFetcher=java.util.Objects.requireNonNull(fetcher);this.modVersion = modVersion;
        renewal.scheduleAtFixedRate(() -> {
            synchronized (this) { if (mapper != null) mapper.tick(System.currentTimeMillis()); }
        }, 1, 1, TimeUnit.SECONDS);
    }
    public synchronized void setGameRunningSupplier(BooleanSupplier supplier) {
        gameRunning = supplier == null ? () -> false : supplier;
    }
    public synchronized void setGameStartSupplier(LongSupplier supplier){
        gameStartedAt=supplier==null?()->Long.MAX_VALUE:supplier;
    }
    /** The game manager supplies its canonical game/data root, not a browser-supplied path. */
    public synchronized void setGameRoot(Path candidate) throws Exception {
        Path next = candidate == null ? null : candidate.toRealPath();
        if (next != null && !Files.isDirectory(next)) throw new IOException("游戏目录不存在。");
        if (java.util.Objects.equals(next, root)) return;
        CoopLauncherConfig cfg = null;
        if (next != null) {
            Path file = next.resolve("saves/common/coop_options.json.data");
            BrowserGameManager.rejectLinks(next, file);
            cfg = CoopLauncherConfig.read(file.toFile());
            if (cfg.readError() != null) throw BrowserConfigFiles.invalid("saves/common/coop_options.json.data", new IOException(cfg.readError()));
        }
        releaseNetwork();
        root = next;
        draft = defaults();confirmedWorld="";offeredWorld="";worldCanceled=false;
        if (root != null) {
            for (Map.Entry<String,String> field : FIELDS.entrySet()) {
                String value = cfg.value(field.getValue());
                if (!value.isEmpty()) draft.put(field.getKey(), value);
            }
            String port = cfg.value(CoopLauncherConfig.HOST_PORT);
            boolean host = !port.isBlank() || cfg.value(CoopLauncherConfig.CONNECT_HOST).isBlank();
            draft.put("role", host ? "host" : "guest");
            draft.put("port", number(host ? port : cfg.value(CoopLauncherConfig.CONNECT_PORT), 7777));
            draft.put("host", cfg.value(CoopLauncherConfig.CONNECT_HOST));
            draft.put("adoptCampaign", false); // Consent is never reconstructed from stale disk state.
            JSONObject advanced = new JSONObject();
            for (String key : ADVANCED_KEYS) {
                String value = cfg.value(key);
                if (!value.isEmpty()) advanced.put(key, value);
            }
            draft.put("advanced", advanced);
        }
        if(root!=null)try{restoreWaiting();}catch(Exception invalid){
            worldCanceled=true;confirmedWorld="";offeredWorld="";
            throw new IOException("等待信息无法恢复，请重新解析房主邀请",invalid);
        }
    }
    private Path waitingFile()throws Exception {
        Path path=root.resolve("saves/common/coop_world_wait.json.data");secure(path);return path;
    }
    private void persistWaiting(JSONObject wanted)throws Exception {
        Path path=waitingFile();
        if("guest".equals(text(wanted,"role"))&&(!text(wanted,"worldTicket").isEmpty()||worldCanceled)){
            JSONObject saved=new JSONObject().put("version",modVersion).put("canceled",worldCanceled).put("config",new JSONObject(wanted.toString()).put("adoptCampaign",false));
            CoopAtomicFiles.writeAtomically(path,saved.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }else Files.deleteIfExists(path);
    }
    private void restoreWaiting()throws Exception {
        Path path=waitingFile();if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))return;
        if(Files.size(path)>65536)throw new IOException("等待配置文件过大，请重新解析邀请");
        var saved=new JSONObject(Files.readString(path));
        saved.getString("version"); // A new core version still restores waiting, never old confirmation.
        var waiting=saved.getJSONObject("config");normalize(waiting);validate(waiting);
        if(!"guest".equals(text(waiting,"role")))throw new IOException("等待配置角色无效");
        waiting.put("adoptCampaign",false);
        draft=waiting;worldCanceled=saved.optBoolean("canceled",false);
        confirmedWorld="";offeredWorld="";worldFetchedAt=0;
    }
    synchronized void connectionMode(String mode) throws Exception {
        if (!Set.of("direct","steam","sakura").contains(mode)) throw new IllegalArgumentException("连接方式无效。 ");
        draft.put("connectionMode",mode);
    }
    synchronized void restoreSteam(JSONObject saved) throws Exception { restoreTransport(saved); }
    synchronized void restoreTransport(JSONObject saved) throws Exception {
        connectionMode(saved.getString("connectionMode"));
        if(!saved.getString("connectionMode").equals("direct")){draft.put("role",saved.getString("role"));draft.put("port",saved.getInt("port"));}
    }
    public synchronized JSONObject config() throws Exception {
        JSONObject result = copy(draft);
        JSONObject options = copy(result.getJSONObject("advanced"));
        for (String key : List.of("portMapping","hudCorner","markKey","reconnectGraceSeconds")) options.put(FIELDS.get(key),result.get(key));
        result.put("options", options);
        result.put("preview", root == null);
        result.put("persisted", root != null);
        result.put("probeListening", listener != null);
        result.put("probePort", listener == null ? 0 : listener.port());
        result.put("worldCanceled",worldCanceled);
        result.put("worldReadyConfirmed",worldConfirmed());
        result.put("worldSetupRevision",offeredWorld);
        result.put("roomStatus", "unobserved");
        result.put("players", JSONObject.NULL);
        result.put("worldCode", CoopWorldSetupCode.create(text(result,"seed"), text(result,"sectorSize"), text(result,"starAge")));
        CoopSaveIndexReader.Index index = index();
        JSONArray campaigns = new JSONArray();
        for (CoopCampaignPicker.Entry entry : CoopCampaignPicker.entries(text(result,"seed"), index, ZoneId.systemDefault())) {
            JSONObject row = new JSONObject();
            row.put("campaignId", entry.campaignId()); row.put("label", entry.label());
            row.put("folderName", entry.folderName()); row.put("seed", entry.seedString());
            row.put("sectorSize", entry.sectorSize()); row.put("starAge", entry.sectorAge());
            campaigns.put(row);
        }
        result.put("campaigns", campaigns);
        result.put("campaignHint", CoopCampaignPicker.hint(text(result,"campaignId"), index, ZoneId.systemDefault()));
        result.put("message", root == null ? "预览模式：仅保存当前服务内的配置草稿，未写入游戏。" : "联机角色为启动配置；真实房间连接和人数由游戏内确认。");
        return result;
    }
    public synchronized JSONObject save(JSONObject request) throws Exception {
        if (!request.optBoolean("confirm", false)) throw new IllegalArgumentException("保存配置需要明确确认。");
        if (gameRunning.getAsBoolean()) throw new IllegalStateException("游戏正在运行，请退出游戏后修改启动配置。");
        JSONObject wanted = merge(draft, request);
        normalize(wanted);
        validate(wanted);
        pinCampaign(wanted);
        if(!worldBinding(draft).equals(worldBinding(wanted)))confirmedWorld="";
        if(!text(wanted,"worldTicket").isEmpty()||"host".equals(text(wanted,"role")))worldCanceled=false;
        if (root == null) { draft = wanted; return config(); }
        write(wanted, false);
        draft = wanted;
        releaseNetwork();
        return config();
    }
    public synchronized JSONObject invite(JSONObject request) throws Exception {
        JSONObject wanted = merge(draft, request);
        normalize(wanted); validate(wanted); pinCampaign(wanted);
        String host = text(wanted,"host");
        if (host.isEmpty()) throw new IllegalArgumentException("请填写供加入者使用的房主地址。");
        String nex=hostNexProfile(wanted);
        int setupPort=request.optInt("setupLocalPort",wanted.getInt("port"));
        String invite = CoopInvite.format(host, wanted.getInt("port"), text(wanted,"seed"), text(wanted,"password"),
            text(wanted,"sectorSize"), text(wanted,"starAge"), text(wanted,"campaignId"),nex);
        JSONObject result = new JSONObject();
        if(root!=null){
            Path ticketFile=root.resolve("saves/common/"+coop.newgame.CoopWorldSetupExchange.FILE+".data");secure(ticketFile);
            String ticket="";
            if(Files.isRegularFile(ticketFile)&&Files.size(ticketFile)<4096){
                try{var previous=new JSONObject(Files.readString(ticketFile));
                    if(previous.getInt("port")==setupPort&&previous.getString("passwordHash").equals(coop.newgame.CoopWorldSetupExchange.revision(text(wanted,"password")))
                            &&System.currentTimeMillis()-previous.getLong("createdAt")<86400000L)ticket=previous.getString("ticket");
                }catch(Exception invalid){ticket="";}
            }
            if(!coop.newgame.CoopWorldSetupExchange.validTicket(ticket)){
                if(gameRunning.getAsBoolean())throw new IllegalStateException("当前游戏未启用等待邀请，请退出游戏后生成一次邀请再启动房主");
                byte[] bytes=new byte[32];new java.security.SecureRandom().nextBytes(bytes);ticket=java.util.HexFormat.of().formatHex(bytes);
                var record=new JSONObject().put("ticket",ticket).put("port",setupPort)
                        .put("passwordHash",coop.newgame.CoopWorldSetupExchange.revision(text(wanted,"password"))).put("createdAt",System.currentTimeMillis());
                Files.createDirectories(ticketFile.getParent());CoopAtomicFiles.writeAtomically(ticketFile,record.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            invite=new CoopInvite(host,wanted.getInt("port"),text(wanted,"seed"),text(wanted,"password"),text(wanted,"sectorSize"),text(wanted,"starAge"),text(wanted,"campaignId"),nex,ticket).format();
        }
        result.put("invite", invite); result.put("worldCode", CoopWorldSetupCode.create(text(wanted,"seed"),text(wanted,"sectorSize"),text(wanted,"starAge")));
        result.put("nexWorldgenIncluded",!nex.isEmpty());
        result.put("message", "邀请链接包含房间密码（若设置）；只分享给受邀玩家。生成链接不表示已建立联机。");
        return result;
    }
    public synchronized JSONObject parse(JSONObject request) throws Exception {
        String raw = text(request,"invite");
        if (raw.length() > coop.config.CoopNexWorldgenData.MAX_INVITE) throw new IllegalArgumentException("邀请链接过长。");
        CoopInvite.Parsed parsed = CoopInvite.parse(raw);
        if (!parsed.ok()) throw new IllegalArgumentException("邀请链接无效：" + parsed.error());
        CoopInvite invite = parsed.invite();
        JSONObject result = copy(draft);
        result.put("role","guest"); result.put("host",invite.host()); result.put("port",invite.port());
        result.put("seed",invite.seed()); result.put("password",invite.password());
        if (!invite.sectorSize().isBlank()) result.put("sectorSize",invite.sectorSize());
        if (!invite.sectorAge().isBlank()) result.put("starAge",invite.sectorAge());
        result.put("campaignId",invite.campaignId()); result.put("adoptCampaign",false);
        result.put("nexWorldgen",invite.nexWorldgen());
        result.put("worldTicket",invite.worldTicket());
        result.put("nexWorldgenIdentity",invite.nexWorldgen().isEmpty()?"":coop.config.CoopNexWorldgenData.identity(
                text(result,"seed"),text(result,"sectorSize"),text(result,"starAge"),text(result,"campaignId")));
        normalize(result); validate(result);
        result.put("worldCode",CoopWorldSetupCode.create(text(result,"seed"),text(result,"sectorSize"),text(result,"starAge")));
        result.put("campaignHint",CoopCampaignPicker.hint(invite.campaignId(),index(),ZoneId.systemDefault()));
        result.put("message","已解析邀请，尚未保存配置或连接游戏。重新开始加入房主战役需另行明确勾选。");
        return result;
    }
    /** Real bounded network preflight; callers run this off the HTTP accept/UI threads. */
    public JSONObject diagnose(JSONObject request) throws Exception {
        JSONObject wanted;
        synchronized (this) {
            if (gameRunning.getAsBoolean()) throw new IllegalStateException("游戏正在运行；启动器预检会占用游戏端口，请退出游戏后测试。");
            wanted = merge(draft, request); normalize(wanted); validate(wanted);
        }
        if (!"host".equals(text(wanted,"role"))) {
            CoopLauncherProbe.Result probe = CoopLauncherProbe.GuestProber.probe(text(wanted,"host"), wanted.getInt("port"));
            JSONObject result = new JSONObject();
            result.put("summary", probe.message()); result.put("details", probe.message());
            result.put("tcpReachable",probe.tcpReachable()); result.put("launcherAnswered",probe.launcherAnswered());
            result.put("launcherVersion",probe.launcherVersion()); result.put("udpEchoed",probe.udpEchoed());
            result.put("rttMillis",probe.rttMillis()); result.put("probeOnly",true);
            return result;
        }
        if (!request.optBoolean("confirm",false)) throw new IllegalArgumentException("房主预检会临时开放游戏探测端口；需要明确确认。");
        final CoopPortMapper current;
        synchronized (this) {
            releaseNetwork();
            int port = wanted.getInt("port");
            listener = CoopLauncherProbe.HostListener.open(port,modVersion);
            mapper = CoopPortMapper.start(port,!"off".equals(text(wanted,"portMapping")),System::currentTimeMillis);
            current = mapper;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            synchronized (this) {
                if (mapper != current || gameRunning.getAsBoolean()) throw new IOException("网络预检已因状态变化取消。");
                current.tick(System.currentTimeMillis());
                if (current.result().finished()) break;
            }
            Thread.sleep(50);
        }
        synchronized (this) {
            if (mapper != current) throw new IOException("网络预检已取消。");
            CoopPortMapper.Result mapping = current.result();
            String details = CoopConnectionDoctor.hostReport(wanted.getInt("port"), mapping,
                !text(wanted,"password").isEmpty(), 1);
            JSONObject result = new JSONObject();
            result.put("summary","房主探测监听已就绪；请让加入者测试邀请地址。该结果不表示游戏房间已创建。");
            result.put("details",details); result.put("probeOnly",true); result.put("probeListening",true);
            result.put("port",listener.port()); result.put("mappingTier",mapping.tier().name());
            result.put("externalAddress",mapping.externalAddress()); result.put("externalPort",mapping.externalPort());
            result.put("mapped",mapping.mapped()); result.put("cgnat",mapping.cgnat());
            result.put("finished",mapping.finished()); result.put("failure",mapping.failureText());
            return result;
        }
    }
    public JSONObject publicAddress() throws Exception {
        CoopPublicAddress.Lookup lookup = CoopPublicAddress.lookup();
        JSONObject result = new JSONObject(); result.put("address",lookup.address()); result.put("error",lookup.error()); return result;
    }
    public synchronized JSONObject worldCode(JSONObject request) throws Exception {
        JSONObject wanted = merge(draft, request);
        normalize(wanted);
        String code = CoopWorldSetupCode.create(text(wanted,"seed"),text(wanted,"sectorSize"),text(wanted,"starAge"));
        if (code.isEmpty()) throw new IllegalArgumentException("请填写有效种子、星区大小和恒星年龄。");
        JSONObject result = new JSONObject(); result.put("worldCode",code); return result;
    }
    public JSONObject generateSeed() throws Exception {
        JSONObject result = new JSONObject(); result.put("seed",CoopSeeds.generate()); return result;
    }
    /** Release temporary sockets/mappings before the native game binds its port. */
    public synchronized void beforeLaunch() throws Exception {
        if (root == null) throw new IllegalStateException("预览模式不能启动联机。");
        if (gameRunning.getAsBoolean()) throw new IllegalStateException("游戏已经运行。");
        validate(draft); pinCampaign(draft);
        if(worldCanceled)throw new IllegalStateException("已取消等待，请重新解析房主邀请后启动");
        if(!text(draft,"worldTicket").isEmpty()&&(!worldConfirmed()||System.currentTimeMillis()-worldFetchedAt>15000))throw new IllegalStateException("请等待房主准备好并确认当前共享配置后再启动");
        releaseNetwork();
        write(draft,true);
    }
    public synchronized void afterLaunchFailed() throws Exception { confirmedWorld="";clearConsent(); }
    public synchronized void afterGameExit() throws Exception { confirmedWorld="";clearConsent(); }
    /** The server can attach this to the actual ProcessHandle, without owning game lifetime. */
    public void afterLaunchStarted(long pid) {
        synchronized(this){confirmedWorld="";}
        ProcessHandle.of(pid).ifPresent(process -> process.onExit().thenRun(() -> {
            synchronized (BrowserRoomService.this) {
                try { clearConsent(); } catch (Exception ignored) { /* File retained; launch UI can report the next save failure. */ }
            }
        }));
    }
    private void clearConsent() throws Exception {
        if (root != null) CoopLauncherConfig.clearAdoptCampaignConsent(options().toFile());
        draft.put("adoptCampaign",false);
    }
    private void write(JSONObject wanted, boolean launch) throws Exception {
        Path file = options();
        CoopLauncherConfig cfg = CoopLauncherConfig.read(file.toFile());
        if (cfg.readError() != null) throw BrowserConfigFiles.invalid("saves/common/coop_options.json.data", new IOException(cfg.readError()));
        Map<String,String> owned = new LinkedHashMap<>();
        for (String key : PRESERVE_OWNED) owned.put(key,cfg.value(key));
        boolean host = "host".equals(text(wanted,"role"));
        boolean steam = "steam".equals(text(wanted,"connectionMode"));
        if (!steam) {
        owned.put(CoopLauncherConfig.HOST_PORT,host ? String.valueOf(wanted.getInt("port")) : "");
        owned.put(CoopLauncherConfig.CONNECT_HOST,host ? "" : text(wanted,"host"));
        owned.put(CoopLauncherConfig.CONNECT_PORT,host ? "" : String.valueOf(wanted.getInt("port")));
        }
        for (Map.Entry<String,String> field : FIELDS.entrySet()) owned.put(field.getValue(),text(wanted,field.getKey()));
        if(host){owned.put(CoopLauncherConfig.NEX_WORLDGEN,"");owned.put(CoopLauncherConfig.NEX_WORLDGEN_IDENTITY,"");}
        owned.put(CoopLauncherConfig.ADOPT_CAMPAIGN_ID, launch && !host && wanted.optBoolean("adoptCampaign",false) ? "true" : "");
        JSONObject advanced = wanted.optJSONObject("advanced");
        if (advanced != null) for (String key : ADVANCED_KEYS) if (advanced.has(key)) {
            String value = text(advanced,key);
            CoopOptionsRegistry.Option spec = CoopOptionsRegistry.option(key);
            CoopOptionsRegistry.Coercion coercion = spec.coerce(value);
            if (coercion.warning() != null) throw new IllegalArgumentException(coercion.warning());
            owned.put(key,value);
        }
        boolean bridge = Boolean.parseBoolean(owned.getOrDefault(CoopLauncherConfig.LAUNCHER_BRIDGE_ENABLED,"false"));
        int bridgePort = number(owned.get(CoopLauncherConfig.LAUNCHER_BRIDGE_PORT),0);
        int effective = CoopLauncherConfig.bridgePortFor(bridge,bridgePort,host);
        owned.put(CoopLauncherConfig.DEBUG_BRIDGE,effective == 0 ? "" : String.valueOf(effective));
        if (Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
            Path backup = file.resolveSibling("coop_options.json.data.browser-backup");
            secure(backup); Files.copy(file,backup,StandardCopyOption.REPLACE_EXISTING);
        }
        secure(file);
        boolean savedRole = steam ? !cfg.value(CoopLauncherConfig.HOST_PORT).isBlank() || cfg.value(CoopLauncherConfig.CONNECT_HOST).isBlank() : host;
        cfg.write(file.toFile(),savedRole,owned);
        persistWaiting(wanted);
    }
    private void pinCampaign(JSONObject wanted) throws Exception {
        String campaignId = text(wanted,"campaignId");
        if (campaignId.isEmpty() || !"host".equals(text(wanted,"role"))) return;
        CoopSaveIndexReader.Index index = index();
        CoopSaveIndexReader.Save save = index.newestFor(campaignId);
        if (save == null || !save.hostSide()) throw new IllegalArgumentException("本机未找到可由房主加载的该战役存档；请刷新列表。");
        if (!save.seedString().isEmpty()) wanted.put("seed",save.seedString());
        if (!save.sectorSize().isEmpty()) wanted.put("sectorSize",save.sectorSize());
        if (!save.sectorAge().isEmpty()) wanted.put("starAge",save.sectorAge());
    }
    private CoopSaveIndexReader.Index index() throws Exception {
        if (root == null) return CoopSaveIndexReader.Index.absent();
        Path saves = root.resolve("saves"); secure(saves);
        // The existing reader joins only index-named folders; reject symlinked saves before delegating.
        if (Files.isDirectory(saves)) {
            try (var children = Files.list(saves)) {
                for (Path child : children.toList()) {
                    if (Files.isSymbolicLink(child)) throw new IOException("存档目录含符号链接，拒绝跨目录读取。");
                    if (Files.isDirectory(child)) {
                        secure(child.resolve("descriptor.xml"));
                        secure(child.resolve(CoopSaveIndexReader.INDEX_FILE_NAME));
                    }
                }
            }
        }
        return CoopSaveIndexReader.read(saves);
    }
    private static String worldBinding(JSONObject value){
        var fields=new java.util.ArrayList<String>();
        for(String field:List.of("role","connectionMode","host","port","password","worldTicket","seed","sectorSize","starAge","campaignId","nexWorldgen","nexWorldgenIdentity"))fields.add(text(value,field));
        StringBuilder key=new StringBuilder();for(var field:fields)key.append(field.length()).append(':').append(field);
        return coop.newgame.CoopWorldSetupExchange.revision(key.toString());
    }
    private boolean worldConfirmed(){return !confirmedWorld.isEmpty()&&confirmedWorld.equals(offeredWorld+":"+worldBinding(draft));}
    public synchronized JSONObject fetchWorldSetup(String host,int port)throws Exception{
        String ticket=text(draft,"worldTicket");
        if(!"guest".equals(text(draft,"role"))||!coop.newgame.CoopWorldSetupExchange.validTicket(ticket))throw new IllegalArgumentException("请先解析等待邀请");
        if(gameRunning.getAsBoolean())throw new IllegalStateException("游戏已运行，不能替换开局配置");
        try{
            String payload=worldFetcher.fetch(host,port,ticket);var offer=new JSONObject(payload);
            if(!offer.optBoolean("ready",true)){confirmedWorld="";offeredWorld="";return offer.put("ready",false);}
            if(!modVersion.equals(offer.getString("coreVersion")))throw new IllegalArgumentException("房主与客机版本不同，请整包更新到相同版本");
            var wanted=copy(draft);
            for(String field:List.of("seed","sectorSize","starAge","campaignId","nexWorldgen"))wanted.put(field,offer.getString(field));
            wanted.put("nexWorldgenIdentity",text(wanted,"nexWorldgen").isEmpty()?"":coop.config.CoopNexWorldgenData.identity(text(wanted,"seed"),text(wanted,"sectorSize"),text(wanted,"starAge"),text(wanted,"campaignId")));
            normalize(wanted);validate(wanted);
            String revision=coop.newgame.CoopWorldSetupExchange.revision(payload);
            if(!revision.equals(offeredWorld)||!worldBinding(draft).equals(worldBinding(wanted)))confirmedWorld="";
            draft=wanted;offeredWorld=revision;worldFetchedAt=System.currentTimeMillis();
            return copy(wanted).put("ready",true).put("revision",revision).put("worldSetupRevision",revision).put("worldReadyConfirmed",worldConfirmed());
        }catch(Exception unavailable){confirmedWorld="";offeredWorld="";worldFetchedAt=0;
            if(unavailable instanceof org.json.JSONException)throw new IllegalArgumentException("房主开局配置格式无效，请重新获取",unavailable);
            throw unavailable;}
    }
    public synchronized JSONObject confirmWorldSetup(String host,int port,String revision)throws Exception{
        JSONObject current=fetchWorldSetup(host,port);
        if(!current.optBoolean("ready",false)||!revision.equals(offeredWorld))throw new IllegalStateException("房主配置已变化，请查看并重新确认");
        confirmedWorld=offeredWorld+":"+worldBinding(draft);
        if(root!=null)write(draft,false);
        return current.put("worldReadyConfirmed",true);
    }
    public synchronized JSONObject cancelWorldSetup()throws Exception{
        confirmedWorld="";offeredWorld="";worldFetchedAt=0;worldCanceled=true;
        draft.put("worldTicket","");draft.put("nexWorldgen","");draft.put("nexWorldgenIdentity","");
        if(root!=null)persistWaiting(draft);
        return config();
    }
    private String hostNexProfile(JSONObject wanted) throws Exception {
        if(root==null)return "";
        Path path=root.resolve("saves/common/coop_nex_worldgen.json.data");secure(path);
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))return "";
        if(Files.size(path)>65536)throw new IOException("势力争霸开局配置文件过大。");
        JSONObject exported=new JSONObject(Files.readString(path));
        if(!text(exported,"seed").equals(text(wanted,"seed")))return "";
        for(String field:List.of("sectorSize","starAge")){
            if(!text(exported,field).isEmpty()&&!text(exported,field).equals(text(wanted,field)))return "";
        }
        String campaign=text(wanted,"campaignId");
        if(campaign.isEmpty()?!gameRunning.getAsBoolean():!campaign.equals(text(exported,"campaignId")))return "";
        if(campaign.isEmpty()&&exported.optLong("publishedAtMillis",0)<gameStartedAt.getAsLong())return "";
        String profile=text(exported,"profile");
        if(!profile.isEmpty())coop.config.CoopNexWorldgenData.decode(profile);
        return profile;
    }
    private CoopLauncherConfig readConfig() throws Exception { return CoopLauncherConfig.read(options().toFile()); }
    private Path options() throws Exception {
        Path path = root.resolve("saves/common/coop_options.json.data"); secure(path); return path;
    }
    private void secure(Path path) throws Exception {
        if (root == null || !path.toAbsolutePath().normalize().startsWith(root)) throw new IOException("路径超出游戏目录。");
        Path cursor = root;
        for (Path part : root.relativize(path.toAbsolutePath().normalize())) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) throw new IOException("不允许通过符号链接访问游戏目录以外的文件。");
            if (Files.exists(cursor,LinkOption.NOFOLLOW_LINKS) && !cursor.toRealPath().startsWith(root)) throw new IOException("路径超出游戏目录。");
        }
    }
    private static void validate(JSONObject value) throws Exception {
        String ticket=text(value,"worldTicket");
        if(!ticket.isEmpty()&&!coop.newgame.CoopWorldSetupExchange.validTicket(ticket))throw new IllegalArgumentException("等待邀请无效，请重新解析");
        JSONObject advanced = value.optJSONObject("advanced");
        if (advanced != null) {
            var advancedKeys = advanced.keys();
            while (advancedKeys.hasNext()) {
                String key = String.valueOf(advancedKeys.next());
                if (!ADVANCED_KEYS.contains(key)) throw new IllegalArgumentException("不允许修改此开发者配置：" + key);
                CoopOptionsRegistry.Coercion coerced = CoopOptionsRegistry.option(key).coerce(text(advanced,key));
                if (coerced.warning() != null) throw new IllegalArgumentException(coerced.warning());
            }
        }
        if (!Set.of("direct","steam","sakura").contains(text(value,"connectionMode"))) throw new IllegalArgumentException("连接方式无效。");
        String role = text(value,"role");
        if (!Set.of("host","guest").contains(role)) throw new IllegalArgumentException("角色必须为 host 或 guest。");
        int port = value.getInt("port");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("端口必须为 1–65535。");
        String host = text(value,"host");
        if (host.length() > 253 || host.indexOf('/') >= 0 || host.indexOf('\\') >= 0 || host.indexOf('@') >= 0 || host.chars().anyMatch(Character::isWhitespace)) throw new IllegalArgumentException("房主地址格式无效。");
        if (role.equals("guest") && host.isEmpty() && !text(value,"connectionMode").equals("steam")) throw new IllegalArgumentException("请填写房主地址。");
        String seed = text(value,"seed");
        if (seed.length() > 256) throw new IllegalArgumentException("种子过长。");
        String problem = CoopSeeds.validate(seed);
        if (problem != null) throw new IllegalArgumentException("种子无效："+problem);
        if (!Set.of("small","normal").contains(text(value,"sectorSize"))) throw new IllegalArgumentException("星区大小无效。");
        if (!Set.of("young","average","old","mixed").contains(text(value,"starAge"))) throw new IllegalArgumentException("恒星年龄无效。");
        if (!Set.of("auto","off").contains(text(value,"portMapping"))) throw new IllegalArgumentException("端口映射设置无效。");
        if (!Set.of("TR","TL","BR","BL").contains(text(value,"hudCorner"))) throw new IllegalArgumentException("HUD位置无效。");
        int grace = value.getInt("reconnectGraceSeconds");
        if (grace < 0 || grace > 3600) throw new IllegalArgumentException("重连保留时间必须在 0–3600 秒之间。");
        if (text(value,"password").length() > 256 || text(value,"markKey").length() > 32) throw new IllegalArgumentException("密码或标记按键过长。");
        String idProblem = CoopCampaignPicker.campaignIdProblem(text(value,"campaignId"));
        if (idProblem != null) throw new IllegalArgumentException("战役ID无效："+idProblem);
        if(!text(value,"nexWorldgen").isEmpty()&&role.equals("guest")){
            coop.config.CoopNexWorldgenData.decode(text(value,"nexWorldgen"));
            String identity=coop.config.CoopNexWorldgenData.identity(seed,text(value,"sectorSize"),text(value,"starAge"),text(value,"campaignId"));
            if(!identity.equals(text(value,"nexWorldgenIdentity")))throw new IllegalArgumentException("世界设置已改变，请重新解析房主邀请以导入对应的势力争霸配置。");
        }
        if (value.optBoolean("adoptCampaign",false) && (role.equals("host") || text(value,"campaignId").isEmpty())) throw new IllegalArgumentException("重新加入房主战役仅适用于带战役ID的加入邀请。");
    }
    private static void normalize(JSONObject value) throws Exception {
        for (String key : List.of("role","sectorSize","starAge","portMapping")) value.put(key,text(value,key).toLowerCase(java.util.Locale.ROOT));
        value.put("hudCorner",text(value,"hudCorner").toUpperCase(java.util.Locale.ROOT));
        value.put("port",number(text(value,"port"),-1));
        value.put("reconnectGraceSeconds",number(text(value,"reconnectGraceSeconds"),-1));
        if("sakura".equals(text(value,"connectionMode")))value.put("portMapping","off");
    }
    private static JSONObject merge(JSONObject base, JSONObject patch) throws Exception {
        JSONObject result = copy(base);
        JSONObject options = patch.optJSONObject("options");
        if (options != null) {
            JSONObject advanced = copy(result.getJSONObject("advanced"));
            var optionKeys = options.keys();
            while (optionKeys.hasNext()) {
                String key = String.valueOf(optionKeys.next());
                String normalField = null;
                for (Map.Entry<String,String> entry : FIELDS.entrySet()) if (entry.getValue().equals(key)) normalField = entry.getKey();
                if (normalField != null && Set.of("portMapping","hudCorner","markKey","reconnectGraceSeconds").contains(normalField)) {
                    result.put(normalField, options.get(key));
                } else {
                    if (!ADVANCED_KEYS.contains(key)) throw new IllegalArgumentException("不允许修改此开发者配置：" + key);
                    advanced.put(key, options.get(key));
                }
            }
            result.put("advanced", advanced);
        }
        var keys = patch.keys();
        while (keys.hasNext()) {
            String key = String.valueOf(keys.next());
            if (base.has(key)) result.put(key,patch.get(key));
        }
        return result;
    }
    private static JSONObject copy(JSONObject value) throws Exception { return new JSONObject(value.toString()); }
    private static JSONObject defaults() {
        Map<String,Object> map = new LinkedHashMap<>();
        map.put("connectionMode","direct"); map.put("role","host"); map.put("host",""); map.put("port",7777); map.put("password","");
        map.put("seed",CoopSeeds.generate()); map.put("sectorSize","normal"); map.put("starAge","mixed");
        map.put("campaignId",""); map.put("adoptCampaign",false); map.put("portMapping","auto");
        map.put("nexWorldgen","");map.put("nexWorldgenIdentity","");map.put("worldTicket","");map.put("worldSetupRevision","");
        map.put("reconnectGraceSeconds",60); map.put("hudCorner","TR"); map.put("markKey","F11");
        map.put("advanced",new JSONObject());
        return new JSONObject(map);
    }
    private static Map<String,String> fields() {
        Map<String,String> map = new LinkedHashMap<>();
        map.put("password",CoopLauncherConfig.PASSWORD); map.put("seed",CoopLauncherConfig.NEW_GAME_SEED);
        map.put("nexWorldgen",CoopLauncherConfig.NEX_WORLDGEN);map.put("nexWorldgenIdentity",CoopLauncherConfig.NEX_WORLDGEN_IDENTITY);
        map.put("sectorSize",CoopLauncherConfig.SECTOR_SIZE); map.put("starAge",CoopLauncherConfig.SECTOR_AGE);
        map.put("campaignId",CoopLauncherConfig.EXPECTED_CAMPAIGN_ID); map.put("portMapping",CoopLauncherConfig.PORT_MAPPING);
        map.put("reconnectGraceSeconds",CoopLauncherConfig.RECONNECT_GRACE_SECONDS); map.put("hudCorner",CoopLauncherConfig.HUD_CORNER);
        map.put("markKey",CoopLauncherConfig.MARK_KEY); return Map.copyOf(map);
    }
    private static String text(JSONObject value,String key) { Object raw=value.opt(key); return raw==null||JSONObject.NULL.equals(raw)?"":String.valueOf(raw).trim(); }
    private static int number(String value,int fallback) { try { return Integer.parseInt(value); } catch (Exception ex) { return fallback; } }
    private synchronized void releaseNetwork() {
        if (listener != null) { listener.close(); listener = null; }
        if (mapper != null) { mapper.shutdown(); mapper = null; }
    }
    @Override public synchronized void close() {
        renewal.shutdownNow(); releaseNetwork();
        try { clearConsent(); } catch (Exception ignored) { }
    }
}

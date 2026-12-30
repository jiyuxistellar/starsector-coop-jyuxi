package coop.launcher;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Local-only business API. No caller-controlled command, file-read or download operation exists. */
public final class BrowserGameManager implements BrowserGameOperations {
    private final Path payload, stateDir;
    private final BrowserGamePreferences gamePreferences;
    private final java.util.concurrent.Callable<Path> reportDesktop;
    private final Map<String,coop.diagnostics.CoopSavedReport> createdReports = new LinkedHashMap<>();
    private Path root;
    private BrowserPlatform.Layout layout;
    private String lastError = "";
    private volatile String operationProgress = "{}";
    private volatile String lastExitJson;
    public JSONObject progress() throws Exception { return new JSONObject(operationProgress); }
    private void progress(String phase,int current,int total) throws Exception {
        operationProgress=new JSONObject().put("phase",phase).put("current",current).put("total",total)
                .put("message",phase+"："+current+" / "+total+" 个文件").toString();
    }
    private JSONObject engineProfile = new JSONObject();
    private boolean nativeReady;
    private String nativeReadiness = "尚未检查";
    private ProcessHandle launchedGame;
    private String processTrackingWarning = "";
    @FunctionalInterface interface RestoreFault { void beforeWrite(int index, Path target) throws IOException; }
    private RestoreFault restoreFault = (index, target) -> { };
    void restoreFaultForTests(RestoreFault fault) { restoreFault = fault; }
    private static final long LOG_PREVIEW_LIMIT = 2 * 1024 * 1024;
    private static final List<String> DEPENDENCIES = List.of("LazyLib", "MagicLib", "Nexerelin");

    public BrowserGameManager(Path payload, Path stateDir) throws Exception {
        this(payload,stateDir,coop.diagnostics.CoopDesktopDirectory::directory);
    }

    BrowserGameManager(Path payload, Path stateDir, java.util.concurrent.Callable<Path> reportDesktop) throws Exception {
        this(payload, stateDir, reportDesktop, null);
    }

    BrowserGameManager(Path payload, Path stateDir, BrowserGamePreferences prefs) throws Exception {
        this(payload, stateDir, coop.diagnostics.CoopDesktopDirectory::directory, prefs);
    }

    private BrowserGameManager(Path payload, Path stateDir, java.util.concurrent.Callable<Path> reportDesktop,
                               BrowserGamePreferences prefs) throws Exception {
        this.gamePreferences = prefs;
        this.reportDesktop=Objects.requireNonNull(reportDesktop);
        this.payload = payload.toRealPath();
        this.stateDir = stateDir.toAbsolutePath().normalize();
        Files.createDirectories(this.stateDir);
        rejectLinks(this.stateDir, this.stateDir);
        Path selected = this.stateDir.resolve("game.json");
        if (Files.isRegularFile(selected, LinkOption.NOFOLLOW_LINKS)) {
            try {
                JSONObject j = readJson(selected);
                Path r = Path.of(j.getString("root")).toRealPath();
                this.layout = BrowserPlatform.inspect(r, BrowserPlatform.currentPlatform());
                this.root = layout.root().toRealPath();
                refreshNativeReadiness(); engineProfile = fingerprint();
            } catch (Exception e) { lastError = "上次游戏目录无法恢复：" + e.getMessage(); }
        }
    }

    public synchronized JSONObject detect(String path) throws Exception {
        if (path == null || path.isBlank()) {
            // A copied launcher belongs to the install around it, even if another copy was selected earlier.
            // Never move away from an installation whose native process is still tracked as running.
            if (root != null && trackedProcess().optBoolean("running")) return verify();
            String firstFailure = "";
            for (Path candidate : candidates()) {
                if (!Files.exists(candidate)) continue;
                Path install;
                try { install = BrowserPlatform.installRoot(candidate, BrowserPlatform.currentPlatform()); }
                catch (NoSuchFileException ignored) { continue; }
                catch (IOException e) {
                    if (firstFailure.isEmpty()) firstFailure = e.getMessage();
                    continue;
                }
                try { return detect(install.toString()); }
                catch (Exception e) { if (firstFailure.isEmpty()) firstFailure = e.getMessage(); }
            }
            if (root != null) return verify();
            lastError = firstFailure;
            return status().put("message", firstFailure.isEmpty()
                    ? "未找到游戏；将启动器放入游戏的 mods/coop 后重新检测，或手动选择游戏目录。"
                    : "已找到游戏位置，但安装检查未通过：" + firstFailure);
        }
        path = path.trim();
        if (path.length() >= 2 && ((path.startsWith("\"") && path.endsWith("\""))
                || (path.startsWith("'") && path.endsWith("'")))) path = path.substring(1, path.length() - 1).trim();
        if (path.isBlank() || path.length() > 4096 || path.indexOf('\0') >= 0) throw new IllegalArgumentException("无效游戏路径");
        Path selected = Path.of(path).toRealPath();
        BrowserPlatform.Layout found = BrowserPlatform.inspect(selected, BrowserPlatform.currentPlatform());
        Path r = found.root().toRealPath();
        rejectLinks(r, found.core());
        if (root != null && !root.equals(r) && trackedProcess().optBoolean("running"))
            throw new IllegalStateException("游戏运行时不能更换目录");
        root = r; layout = found; lastError = "";
        engineProfile = fingerprint();
        atomic(stateDir.resolve("game.json"), new JSONObject().put("root", root.toString()).toString(2).getBytes(StandardCharsets.UTF_8));
        return verify();
    }

    private List<Path> candidates() {
        LinkedHashSet<Path> list = new LinkedHashSet<>();
        String launcher = System.getProperty("coop.browser.home", "");
        if (!launcher.isBlank()) list.add(Path.of(launcher).toAbsolutePath().normalize());
        list.add(payload);
        list.add(Path.of("").toAbsolutePath().normalize());
        if (root != null) list.add(root);
        boolean mac = BrowserPlatform.currentPlatform().equals("macos");
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            list.add(Path.of(home, "starsector")); list.add(Path.of(home, "Games", "starsector"));
            Path applications = Path.of(home, "Applications");
            list.add(mac ? applications : applications.resolve("Starsector.app"));
        }
        list.add(mac ? Path.of("/Applications") : Path.of("/Applications/Starsector.app"));
        return List.copyOf(list);
    }

    public synchronized JSONObject status() throws Exception {
        try { return statusSnapshot().put("statusComplete", true); }
        catch (Exception failure) {
            String message = failure instanceof IOException ? failure.getMessage()
                    : "本机状态读取失败（" + failure.getClass().getSimpleName() + "）；请导出诊断报告";
            return new JSONObject().put("apiVersion", "1").put("preview", root == null)
                    .put("gameDetected", root != null).put("root", root == null ? "" : root.toString())
                    .put("gameVersion", layout == null ? "未知" : layout.gameVersion())
                    .put("installed", false).put("coopVersion", "").put("dependencies", new JSONArray())
                    .put("process", new JSONObject().put("running", false).put("verified", false).put("statusKnown", false))
                    .put("statusComplete", false).put("canLaunch", false).put("message", message)
                    .put("statusError", new JSONObject().put("message", message).put("type", failure.getClass().getSimpleName()));
        }
    }

    private JSONObject statusSnapshot() throws Exception {
        JSONObject s = new JSONObject().put("apiVersion", "1").put("preview", root == null)
                .put("gameDetected", root != null).put("installed", false).put("platform", BrowserPlatform.currentPlatform())
                .put("architecture", System.getProperty("os.arch")).put("root", root == null ? "" : root.toString())
                .put("gameVersion", root == null ? "未知" : layout.gameVersion()).put("coopVersion", "")
                .put("forksConfigured", false).put("forksLoaded", "unknown")
                .put("gameEntered", "unverified").put("dependencies", new JSONArray()).put("lastError", lastError)
                .put("process", trackedProcess()).put("engine", engineProfile).put("nativeReady", nativeReady)
                .put("nativeReadiness", nativeReadiness).put("processTrackingWarning", processTrackingWarning);
        if (root == null) return s;
        Path mod = safe("mods/coop");
        Path info = safe("mods/coop/mod_info.json");
        JSONObject meta = readModInfo(info);
        boolean installed = Files.isRegularFile(safe("mods/coop/jars/coop.jar"), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(safe("mods/coop/jars/coop-forks.jar"), LinkOption.NOFOLLOW_LINKS)
                && "coop".equals(meta.optString("id"));
        s.put("installed", installed).put("coopVersion", meta.optString("version", ""))
                .put("forksConfigured", installed && nativeReady).put("forksConfiguration", installed && nativeReady ? "browser-launch-argv" : "not-ready")
                .put("java", new JSONObject().put("path", layout.java().toString()).put("version", layout.javaVersion()).put("architecture", layout.javaArch()));
        JSONArray deps = new JSONArray();
        EnabledMods enabled = enabledMods();
        s.put("coopListed", enabled.ids().contains("coop"))
                .put("enabledModsEncodingRepair", enabled.hasUtf8Bom());
        for (String id : DEPENDENCIES) {
            var spec = BrowserOptionalMods.spec(id);
            JSONObject m = dependency(id);
            deps.put(new JSONObject().put("id", id).put("modId", spec.id()).put("version", m.optString("version", ""))
                    .put("supportedVersion", spec.version()).put("supportedVersions", new JSONArray(spec.versions())).put("required", false)
                    .put("enabled", enabled.ids().contains(spec.id()))
                    .put("problem", m.optString("_problem")).put("complete", m.optBoolean("_complete"))
                    .put("installed", m.optBoolean("_installed")));
        }
        s.put("dependencies", deps);
        JSONObject latest = readJson(safe(".coop-browser-backups/latest.json"));
        String tx = latest.optString("transaction");
        if (tx.matches("[a-f0-9-]{36}")) {
            String phase = readJson(safe(".coop-browser-backups/" + tx + "/manifest.json")).optString("state");
            s.put("installTransaction", new JSONObject().put("id",tx).put("state",phase))
                    .put("needsRecovery", Set.of("prepared","rolling-back").contains(phase));
        } else s.put("needsRecovery", false);
        return s;
    }

    public synchronized JSONObject verify() throws Exception {
        if (root == null) return status();
        layout = BrowserPlatform.inspect(root, BrowserPlatform.currentPlatform());
        engineProfile = fingerprint(); refreshNativeReadiness();
        JSONObject s = status();
        JSONArray checks = new JSONArray();
        if (!s.optBoolean("statusComplete", false)) {
            checks.put(check("config", "本机配置文件读取", false, s.optString("message")));
            return s.put("checks", checks).put("canLaunch", false).put("integrity", false);
        }
        checks.put(check("engine", "引擎私有接口适配", engineProfile.optBoolean("coopCompatible"), engineProfile.optString("reason")));
        String localizationWarning = engineProfile.optString("localizationWarning");
        if (!localizationWarning.isEmpty()) {
            checks.put(check("localization", "汉化资源", true, localizationWarning).put("status", "warn"));
        }
        checks.put(check("native", "原生启动参数与依赖", nativeReady, nativeReadiness));
        checks.put(check("gameVersion", "游戏版本", "0.98a-RC8".equals(layout.gameVersion()), layout.gameVersion()));
        checks.put(check("java", "Java 运行环境", !layout.javaVersion().isBlank(), layout.javaVersion() + " / " + layout.javaArch()));
        checks.put(check("coop", "Coop 安装", s.optBoolean("installed"), s.optString("coopVersion")));
        boolean jarIdentity = s.optBoolean("installed") && s.optString("coopVersion").equals(CoopInstallCheck.readJarVersion(safe("mods/coop/jars/coop.jar").toFile()))
                && s.optString("coopVersion").equals(CoopInstallCheck.readJarVersion(safe("mods/coop/jars/coop-forks.jar").toFile()));
        String assetIssue = CoopGameResources.problem(safe("mods/coop"));
        boolean same = assetIssue.isEmpty() && jarIdentity && matchesPayload("jars/coop.jar") && matchesPayload("jars/coop-forks.jar")
                && matchesPayload("mod_info.json");
        checks.put(check("integrity", "Coop 核心、战役数据和图形资源", same, same ? "SHA-256 一致"
                : assetIssue.isEmpty() ? "核心文件缺失或与交付包不同" : assetIssue));
        boolean needsEncodingRepair = s.optBoolean("enabledModsEncodingRepair");
        boolean enabled = s.optBoolean("coopListed") && !needsEncodingRepair;
        String enabledDetail = enabled ? "已启用" : "未启用";
        checks.put(check("enabled", "启用 Coop", enabled, needsEncodingRepair ? ENABLED_MODS_BOM_HELP : enabledDetail));
        checks.put(check("forks", "Forks Classpath 配置", s.optBoolean("forksConfigured"), "仅表示浏览器启动命令配置；不代表游戏内加载已验收"));
        JSONArray deps = s.getJSONArray("dependencies");
        boolean optionalReady = true;
        for (int i = 0; i < deps.length(); i++) {
            JSONObject d = deps.getJSONObject(i);
            var spec = BrowserOptionalMods.spec(d.getString("id"));
            String problem = d.optString("problem");
            if (d.optBoolean("enabled")) {
                if (!d.optBoolean("installed")) problem = "已启用但未找到完整安装，请将压缩包解压到 mods 下的独立模组目录";
                for (String required : spec.requires()) {
                    for (int j = 0; j < deps.length(); j++) {
                        JSONObject other = deps.getJSONObject(j);
                        if (required.equals(other.optString("modId")) && (!other.optBoolean("enabled") || !other.optBoolean("complete")))
                            problem = "需要完整安装并启用 " + other.getString("id") + " " + other.getString("supportedVersion");
                    }
                }
            }
            boolean blocked = d.optBoolean("enabled") && (!problem.isBlank() || !d.optBoolean("complete"));
            optionalReady &= !blocked;
            boolean audited = spec.supports(d.optString("version"));
            String detail = !problem.isBlank() ? problem : !d.optBoolean("installed")
                    ? "未安装；此模组可选，小包不附带可选模组"
                    : "已安装 " + d.optString("version") + (audited && spec.versions().size() > 1 ? "（支持）" : "") + (d.optBoolean("enabled") ? "，已启用" : "，未启用");
            if (d.optBoolean("installed") && !audited) detail += "，已核对版本为 " + String.join("、", spec.versions()) + "，当前版本尚未核对";
            checks.put(check(d.getString("id"), spec.labelWithVersions(), !blocked, detail)
                    .put("status", blocked ? "fail" : !problem.isBlank() || d.optBoolean("installed") && !audited ? "warn" : d.optBoolean("installed") ? "pass" : "optional"));
        }
        boolean canLaunch = optionalReady && !s.optBoolean("needsRecovery") && nativeReady && engineProfile.optBoolean("coopCompatible") && same && enabled && "0.98a-RC8".equals(layout.gameVersion());
        s.put("checks", checks).put("canLaunch", canLaunch).put("integrity", same);
        return s;
    }

    private void refreshNativeReadiness() {
        try { BrowserPlatform.nativeCommand(layout); nativeReady = true; nativeReadiness = "Java、原生库路径和 Classpath 已静态核对；游戏运行待验收"; }
        catch (Exception e) { nativeReady = false; nativeReadiness = e.getMessage(); }
    }

    private JSONObject fingerprint() throws Exception {
        var engine = CoopEngineProfiles.inspect(root, layout.core(), layout.platform());
        boolean pinned = engine.supported();
        String payloadVersion = readModInfo(payload.resolve("mod_info.json")).optString("version");
        boolean candidate = BrowserBuildInfo.CORE_VERSION.equals(payloadVersion)
                && payloadVersion.equals(CoopInstallCheck.readJarVersion(payload.resolve("jars/coop.jar").toFile()))
                && payloadVersion.equals(CoopInstallCheck.readJarVersion(payload.resolve("jars/coop-forks.jar").toFile()));
        boolean compatible = pinned && candidate;
        return new JSONObject().put("sha256", new JSONObject(engine.hashes())).put("profile", engine.profile()).put("edition", engine.edition())
                .put("localizationWarning", engine.localizationWarning()).put("coopCompatible", compatible).put("candidate",candidate).put("payloadVersion",payloadVersion).put("runtimeVerified", false)
                .put("reason", compatible ? "本测试包与已识别的本机引擎指纹匹配。实机联机情况需另行确认。"
                        : pinned ? "当前桥接仅接受核心 " + BrowserBuildInfo.CORE_VERSION + "；交付包版本或核心/Forks JAR 身份不一致"
                        : unknownEngineMessage(layout.platform()));
    }

    private static String unknownEngineMessage(String platform) {
        String directory = switch (platform) {
            case "linux" -> "starsector.sh 所在目录";
            case "macos" -> "游戏应用包内的 Contents/Resources/Java";
            default -> "";
        };
        if (platform.equals("windows")) return "四个引擎 JAR 与已适配的 Windows RC8 组合不匹配。请从同一份游戏本体恢复四个 JAR，普通字体版与优化测试版的 JAR 不能混装。";
        if (directory.isEmpty()) return "此平台/引擎指纹尚未完成当前交付包的私有接口适配与验证，Coop 启动暂时阻止";
        String macHelp = platform.equals("macos") ? "使用 Ivan 整合包时，请从同一份 Starsector.app.7z 恢复四个核心 JAR。" : "";
        return "四个核心 JAR 与已适配的 RC8 组合不匹配。" + macHelp + "使用远星汉化时，请将同一版本普通字体分支的 localization 内容合并到 "
                + directory + "。如需保留本平台原版引擎，请恢复它的四个原版 JAR，仅合并 data 和 graphics。";
    }

    private JSONObject check(String id, String label, boolean ok, String detail) throws Exception {
        return new JSONObject().put("id", id).put("label", label).put("ok", ok).put("status", ok ? "pass" : "fail").put("detail", detail);
    }

    private boolean matchesPayload(String name) throws Exception {
        Path source = payload.resolve(name).normalize();
        Path target = safe("mods/coop/" + name);
        return source.startsWith(payload) && Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) && sha(source).equals(sha(target));
    }

    private JSONObject dependency(String label) throws Exception {
        var spec = BrowserOptionalMods.spec(label);
        Path mods = safe("mods");
        if (!Files.isDirectory(mods, LinkOption.NOFOLLOW_LINKS)) return new JSONObject();
        JSONObject found = null;
        String invalid = "";
        try (var entries = Files.list(mods)) {
            var directories = entries.sorted().limit(513).toList();
            if (directories.size() > 512) throw new IOException("mods 目录数量超出检查上限");
            for (Path dir : directories) {
                if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                JSONObject j;
                try {
                    rejectLinks(root, dir.resolve("mod_info.json"));
                    j = readModInfo(dir.resolve("mod_info.json"));
                } catch (IOException bad) {
                    if (dir.getFileName().toString().toLowerCase(Locale.ROOT).contains(label.toLowerCase(Locale.ROOT)))
                        invalid = "无法读取 " + dir.getFileName() + "/mod_info.json：" + bad.getMessage();
                    continue;
                }
                if (!spec.id().equals(j.optString("id"))) continue;
                if (found != null) { found.put("_problem", "重复安装了相同模组 ID " + spec.id() + "；请仅保留一份").put("_complete", false); continue; }
                found = j.put("_installed", true).put("_complete", true).put("_problem", "");
                try {
                    found.put("version", BrowserOptionalMods.version(j));
                    JSONArray jars = j.optJSONArray("jars");
                    if (jars == null || jars.length() == 0 || jars.length() > 32) throw new IOException("缺少 jars 清单");
                    for (int i = 0; i < jars.length(); i++) {
                        Path jar = dir.resolve(jars.getString(i)).normalize();
                        if (!jar.startsWith(dir)) throw new IOException("JAR 路径超出模组目录");
                        rejectLinks(root, jar);
                        if (!Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS)) throw new IOException("缺少 " + jars.getString(i));
                        try (ZipFile checked = new ZipFile(jar.toFile())) {
                            if (!checked.entries().hasMoreElements()) throw new IOException("空 JAR：" + jars.getString(i));
                        }
                    }
                } catch (IOException bad) {
                    found.put("_problem", dir.getFileName() + "：" + bad.getMessage()).put("_complete", false);
                }
            }
        }
        if (found != null) return found;
        return invalid.isEmpty() ? new JSONObject() : new JSONObject().put("_problem", invalid);
    }

    private static final String ENABLED_MODS_BOM_HELP =
            "enabled_mods.json 带有 UTF-8 BOM，游戏无法读取。请在安装检查中点击“修复安装”。";

    private record EnabledMods(Set<String> ids, boolean hasUtf8Bom) { }

    private EnabledMods enabledMods() throws Exception {
        Path file = safe("mods/enabled_mods.json");
        String label = configLabel(file);
        String text = BrowserConfigFiles.readText(file, label);
        JSONObject j = BrowserConfigFiles.parse(text, label, false);
        JSONArray a = j.optJSONArray("enabledMods");
        Set<String> ids = new LinkedHashSet<>();
        if (a != null) for (int i = 0; i < a.length(); i++) ids.add(a.getString(i));
        return new EnabledMods(ids, CoopLauncherJson.hasUtf8Bom(text));
    }

    /** Copies only the shipped runtime mod assets; existing unrelated mods and saves are untouched. */
    public synchronized JSONObject install() throws Exception { return install(false); }

    public synchronized JSONObject install(boolean includeOptional) throws Exception {
        requireIdle();
        operationProgress = "{}";
        if (!"0.98a-RC8".equals(layout.gameVersion())) throw new IOException("游戏版本不匹配，已阻止安装");
        JSONObject latestTransaction = readJson(safe(".coop-browser-backups/latest.json"));
        String pending = latestTransaction.optString("transaction");
        if (pending.matches("[a-f0-9-]{36}") && Set.of("prepared", "rolling-back").contains(readJson(safe(".coop-browser-backups/" + pending + "/manifest.json")).optString("state")))
            throw new IOException("上次回滚尚未完成，请先继续回滚");
        String payloadIssue = CoopGameResources.problem(payload);
        if (!payloadIssue.isEmpty()) throw new IOException("无法修复，请重新解压完整游玩包。" + payloadIssue);
        JSONObject info = readModInfo(payload.resolve("mod_info.json"));
        if (!"coop".equals(info.optString("id")) || !"0.98a-RC8".equals(info.optString("gameVersion")))
            throw new IOException("交付包身份或目标游戏版本无效");
        LinkedHashMap<String, byte[]> changes = new LinkedHashMap<>();
        addPayload(changes, payload.resolve("mod_info.json"), "mods/coop/mod_info.json");
        // Version Checker remains optional; copy its derived metadata when shipped.
        if (Files.isRegularFile(payload.resolve("coop.version"), LinkOption.NOFOLLOW_LINKS))
            addPayload(changes, payload.resolve("coop.version"), "mods/coop/coop.version");
        for (String folder : List.of("data", "graphics", "jars")) {
            Path source = payload.resolve(folder);
            if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) addTree(changes, source, "mods/coop/" + folder);
        }
        for (String id : DEPENDENCIES) {
            Path bundled = payload.resolve("bundled-mods/" + id);
            if (includeOptional && dependency(id).length() == 0 && !Files.exists(safe("mods/" + id), LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(bundled.resolve("mod_info.json"), LinkOption.NOFOLLOW_LINKS))
                addTree(changes, bundled, "mods/" + id);
        }
        Path enabled = safe("mods/enabled_mods.json");
        String label = configLabel(enabled);
        String text = BrowserConfigFiles.readText(enabled, label);
        BrowserConfigFiles.parse(text, label, false); // Validate exactly the snapshot used to prepare the repair.
        for (String id : DEPENDENCIES) {
            byte[] bundledInfo = changes.get("mods/" + id + "/mod_info.json");
            if (bundledInfo != null) {
                String realId = BrowserOptionalMods.parse(new String(bundledInfo, StandardCharsets.UTF_8)).getString("id");
                String updated = CoopInstallFixer.addEnabledMod(text, realId); if (updated != null) text = updated;
            }
        }
        String updated = CoopInstallFixer.addEnabledMod(text, "coop"); if (updated != null) text = updated;
        changes.put("mods/enabled_mods.json", text.getBytes(StandardCharsets.UTF_8));
        String tx = UUID.randomUUID().toString();
        Path backup = safe(".coop-browser-backups/" + tx);
        Files.createDirectories(backup);
        JSONArray files = new JSONArray();
        // Preflight and backup the entire plan before touching any target.
        int backedUp=0;
        for (Map.Entry<String, byte[]> entry : changes.entrySet()) {
            Path target = safe(entry.getKey());
            boolean existed = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
            if (existed && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("目标不是普通文件：" + entry.getKey());
            JSONObject f = new JSONObject().put("path", entry.getKey()).put("existed", existed)
                    .put("installedSha256", sha(entry.getValue()));
            if (existed) {
                Path copy = safe(".coop-browser-backups/" + tx + "/files/" + entry.getKey());
                Files.createDirectories(copy.getParent()); Files.copy(target, copy);
                f.put("backupSha256", sha(copy));
            }
            files.put(f);
            progress("备份原文件",++backedUp,changes.size());
        }
        JSONObject manifest = new JSONObject().put("transaction", tx).put("root", root.toString())
                .put("createdAt", Instant.now().toString()).put("state", "prepared").put("files", files);
        Path manifestPath = safe(".coop-browser-backups/" + tx + "/manifest.json");
        atomic(manifestPath, manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        // Publish the recoverable transaction before the first game-file mutation.
        atomic(safe(".coop-browser-backups/latest.json"), new JSONObject().put("transaction", tx).toString().getBytes(StandardCharsets.UTF_8));
        try {
            int written=0;
            for (Map.Entry<String, byte[]> entry : changes.entrySet()) {
                atomic(safe(entry.getKey()), entry.getValue());
                progress("写入模组文件",++written,changes.size());
            }
            manifest.put("state", "applied"); atomic(manifestPath, manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            restore(manifest, false); manifest.put("state", "reverted-after-error");
            atomic(manifestPath, manifest.toString(2).getBytes(StandardCharsets.UTF_8)); throw e;
        }
        return verify().put("transaction", tx).put("message", "Coop 已安装；原有文件已备份，可回滚。游戏内 Forks 加载仍待运行验证。");
    }

    public synchronized JSONObject repair() throws Exception { return install(); }

    private void addTree(Map<String, byte[]> changes, Path source, String destination) throws Exception {
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("交付包缺少目录：" + source.getFileName());
        try (var paths = Files.walk(source)) {
            for (Path p : paths.sorted().toList()) {
                if (Files.isSymbolicLink(p)) throw new IOException("交付包包含符号链接");
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    addPayload(changes, p, destination + "/" + source.relativize(p).toString().replace('\\', '/'));
            }
        }
    }

    private void addPayload(Map<String, byte[]> changes, Path source, String target) throws Exception {
        rejectLinks(payload, source); safe(target);
        if (Files.size(source) > 128 * 1024 * 1024) throw new IOException("交付包单文件超出安装限制");
        changes.put(target, Files.readAllBytes(source));
    }

    public synchronized JSONObject rollback() throws Exception {
        requireIdle();
        JSONObject latest = readJson(safe(".coop-browser-backups/latest.json"));
        String tx = latest.optString("transaction");
        if (!tx.matches("[a-f0-9-]{36}")) throw new IOException("没有可回滚的安装事务");
        Path file = safe(".coop-browser-backups/" + tx + "/manifest.json");
        JSONObject manifest = readJson(file);
        if (!root.toString().equals(manifest.optString("root")) || !tx.equals(manifest.optString("transaction"))
                || !Set.of("prepared", "applied", "rolling-back").contains(manifest.optString("state")))
            throw new IOException("回滚事务状态或目录不匹配");
        manifest.put("state", "rolling-back"); atomic(file, manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        restore(manifest, true);
        manifest.put("state", "rolled-back"); atomic(file, manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        return verify().put("message", "已恢复安装前文件。未修改的玩家数据保留。");
    }

    private void restore(JSONObject manifest, boolean requireUnchanged) throws Exception {
        String tx = manifest.getString("transaction");
        if (!tx.matches("[a-f0-9-]{36}")) throw new IOException("无效回滚事务编号");
        JSONArray files = manifest.getJSONArray("files");
        Set<String> seen = new HashSet<>();
        // Accept an already-restored entry so a partial I/O failure can be retried safely.
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.getJSONObject(i); String relative = f.getString("path");
            if (!rollbackPathAllowed(relative, f.getBoolean("existed")) || !seen.add(relative))
                throw new IOException("回滚清单包含未授权或重复路径");
            Path p = safe(relative); String installedSha = f.getString("installedSha256");
            if (!installedSha.matches("[a-f0-9]{64}")) throw new IOException("无效回滚文件校验值");
            String backupSha = f.optString("backupSha256");
            if (f.getBoolean("existed")) {
                Path b = safe(".coop-browser-backups/" + tx + "/files/" + relative);
                if (!backupSha.matches("[a-f0-9]{64}") || !sha(b).equals(backupSha)) throw new IOException("备份校验失败");
            }
            if (requireUnchanged) {
                if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS) && !f.getBoolean("existed")) continue;
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) throw new IOException("回滚目标文件类型发生变化：" + relative);
                String actual = sha(p);
                if (!actual.equals(installedSha) && !(f.getBoolean("existed") && actual.equals(backupSha)))
                    throw new IOException("安装后文件已更改，自动回滚已停止：" + relative);
            }
        }
        for (int i = files.length() - 1; i >= 0; i--) {
            JSONObject f = files.getJSONObject(i); Path p = safe(f.getString("path"));
            if (f.getBoolean("existed")) {
                if (Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) && sha(p).equals(f.getString("backupSha256"))) continue;
                restoreFault.beforeWrite(i,p);
                atomic(p, Files.readAllBytes(safe(".coop-browser-backups/" + tx + "/files/" + f.getString("path"))));
            } else if (Files.exists(p,LinkOption.NOFOLLOW_LINKS)) {
                restoreFault.beforeWrite(i,p); Files.delete(p);
            }
        }
    }

    private boolean rollbackPathAllowed(String path, boolean existed) {
        if (path.contains("..") || path.contains("\\") || path.startsWith("/")) return false;
        if (path.equals("mods/enabled_mods.json") || path.equals("mods/coop/mod_info.json") || path.equals("mods/coop/coop.version")
                || path.startsWith("mods/coop/data/") || path.startsWith("mods/coop/graphics/") || path.startsWith("mods/coop/jars/")) return true;
        if (!existed) for (String id : DEPENDENCIES) if (path.startsWith("mods/" + id + "/")) return true;
        return false;
    }

    public synchronized JSONObject launch() throws Exception { return launch(false); }

    @Override public synchronized JSONObject launchWithNetwork(Map<String,String> properties) throws Exception {
        return launch(false, Map.copyOf(properties), null);
    }

    /** Internal native-game chain validation only; never a claim of Coop compatibility. */
    public synchronized JSONObject launch(boolean nativeOnly) throws Exception {
        return launch(nativeOnly, Map.of(), null);
    }

    @Override public synchronized JSONObject launchSakuraGuest(String host, int port) throws Exception {
        return launch(false, Map.of(), coop.config.CoopSakuraGuestRoute.endpoint(host, port));
    }

    private JSONObject launch(boolean nativeOnly, Map<String,String> properties, String sakuraEndpoint) throws Exception {
        requireIdle(); BrowserPlatform.validateHost(layout); JSONObject s = verify();
        if (s.optBoolean("enabledModsEncodingRepair")) throw new IOException(ENABLED_MODS_BOM_HELP);
        if (nativeOnly && enabledMods().ids().contains("coop"))
            throw new IOException("纯原生链路验证要求没有启用 Coop 的游戏副本");
        if (!nativeOnly && !s.optBoolean("canLaunch"))
            throw new IOException("安装或引擎适配检查未通过：" + engineProfile.optString("reason", "请核对依赖和文件完整性"));
        List<String> command = nativeOnly ? BrowserPlatform.nativeCommand(layout)
                : BrowserPlatform.withBrowserStatus(layout, BrowserPlatform.command(layout, safe("mods/coop/jars/coop-forks.jar")));
        command = BrowserPlatform.withNetworkProperties(layout,command,properties);
        String actualRole = properties.isEmpty() ? null : properties.containsKey("coop.hostPort") ? "HOST" : "GUEST";
        Path output = safe("browser-game-output.log");
        ProcessBuilder builder = gameProcess(layout, command, gamePreferences)
                .redirectInput(ProcessBuilder.Redirect.from(new File(BrowserPlatform.currentPlatform().equals("windows") ? "NUL" : "/dev/null")))
                .redirectOutput(ProcessBuilder.Redirect.appendTo(output.toFile())).redirectErrorStream(true);
        String key = coop.config.CoopSakuraGuestRoute.ENV;
        if (sakuraEndpoint == null) builder.environment().remove(key);
        else builder.environment().put(key, sakuraEndpoint);
        var exitEvidence = BrowserGameExit.beforeStart(output);
        return recordStarted(builder.start(),actualRole,exitEvidence);
    }

    static ProcessBuilder gameProcess(BrowserPlatform.Layout layout, List<String> command,
                                      BrowserGamePreferences prefs) throws Exception {
        if (prefs != null) command = prefs.arguments(layout, command);
        return new ProcessBuilder(detachedCommand(layout, command)).directory(layout.core().toFile());
    }

    static List<String> detachedCommand(BrowserPlatform.Layout layout, List<String> argv) throws Exception {
        ArrayList<String> detached = new ArrayList<>();
        switch(layout.platform()) {
            case "linux" -> {
                Path setsid = Files.isExecutable(Path.of("/usr/bin/setsid")) ? Path.of("/usr/bin/setsid") : Path.of("/bin/setsid");
                if (!Files.isExecutable(setsid)) throw new IOException("系统缺少 setsid；无法保证游戏与桥接终端分离，请安装 util-linux");
                detached.add(setsid.toString()); detached.add("--"); detached.addAll(argv);
            }
            case "macos" -> {
                if (!Files.isExecutable(Path.of("/usr/bin/nohup"))) throw new IOException("系统缺少 nohup；无法保护游戏免受桥接终端挂断影响");
                detached.add("/usr/bin/nohup"); detached.addAll(argv);
            }
            case "windows" -> {
                Path java = windowsGameJava(layout);
                detached.add(java.toString()); detached.addAll(argv.subList(1,argv.size()));
            }
            default -> throw new IOException("不支持此平台的独立进程启动");
        }
        return List.copyOf(detached);
    }

    private static Path windowsGameJava(BrowserPlatform.Layout layout) throws IOException {
        Path javaw = layout.java().resolveSibling("javaw.exe");
        return Files.notExists(javaw, LinkOption.NOFOLLOW_LINKS)
                ? layout.java() : BrowserPlatform.existing(layout.root(), javaw);
    }

    /** Separate from validation so a successfully-created child is never lost on metadata failure. */
    synchronized JSONObject recordStarted(Process process) throws Exception {
        return recordStarted(process,null);
    }

    /** actualRole comes only from the complete, validated command used to create this child. */
    private synchronized JSONObject recordStarted(Process process,String actualRole) throws Exception {
        return recordStarted(process,actualRole,BrowserGameExit.beforeStart(safe("browser-game-output.log")));
    }

    private synchronized JSONObject recordStarted(Process process,String actualRole,BrowserGameExit evidence) throws Exception {
        ProcessHandle handle = process.toHandle();
        launchedGame = handle;
        lastExitJson = null;
        processTrackingWarning = "";
        String launchId = UUID.randomUUID().toString();
        Path launchedRoot = root;
        BrowserPlatform.Layout launchLayout = layout;
        String started = handle.info().startInstant().map(Instant::toString).orElse("");
        evidence.watch(process, launchLayout.platform());
        process.onExit().thenAccept(ended -> {
            synchronized (this) {
                // A late callback from an earlier launch must not replace the new exit record.
                if (launchedGame != handle) return;
                try {
                    JSONObject exit = new JSONObject().put("pid",ended.pid()).put("root",launchedRoot.toString())
                            .put("startedAt",started).put("launchId",launchId).put("exitCode",ended.exitValue()).put("exitedAt",Instant.now().toString());
                    exit.put("evidence",evidence.evidence(launchedRoot,launchLayout.core(),launchLayout.platform(),
                            started,ended.pid(),ended.exitValue()));
                    lastExitJson = exit.toString();
                    atomic(stateDir.resolve("process-exit.json"),lastExitJson.getBytes(StandardCharsets.UTF_8));
                } catch (Exception ignored) { /* Metadata I/O must not affect the game. */ }
            }
        });
        if (started.isBlank()) processTrackingWarning = "系统未提供进程开始时间；当前桥接仍持有进程句柄";
        JSONObject p = new JSONObject().put("pid", process.pid()).put("startedAt", started).put("launchId",launchId)
                .put("root", root.toString()).put("java", layout.java().toString());
        BrowserReportIdentity.Role launchedRole = BrowserReportIdentity.savedRole(diagnosticOptions(new ArrayList<>()));
        if (actualRole != null) launchedRole = new BrowserReportIdentity.Role(actualRole,"managed-steam-launch-argv",false);
        p.put("role",launchedRole.role()).put("roleSource",launchedRole.source())
                .put("coreVersion",diagnosticJarVersion("mods/coop/jars/coop.jar"))
                .put("browserVersion",BrowserBuildInfo.BROWSER_VERSION);
        try { atomic(stateDir.resolve("process.json"), p.toString(2).getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { processTrackingWarning = "游戏进程已创建，但持久追踪记录未能保存；当前桥接仍持有进程句柄：" + e.getClass().getSimpleName(); }
        JSONObject result;
        try { result = status(); }
        catch (Exception e) {
            result = new JSONObject().put("gameDetected",true).put("root",root.toString())
                    .put("process",new JSONObject().put("running",process.isAlive()).put("pid",process.pid())
                            .put("verified",!started.isBlank()).put("startedAt",started).put("source","in-memory-handle"))
                    .put("statusWarning","游戏进程已创建，但部分状态读取失败：" + e.getClass().getSimpleName());
        }
        return result.put("started", true).put("startedPid", process.pid()).put("trackingWarning", processTrackingWarning)
                .put("message", "已创建原生游戏进程；进入游戏、Forks 实际加载和联机状态需分别验证。");
    }

    static boolean sameLaunch(JSONObject launch, JSONObject exit) {
        if (launch.has("launchId") || exit.has("launchId")) {
            String id = launch.optString("launchId","");
            return !id.isEmpty() && id.equals(exit.optString("launchId",""));
        }
        String started = launch.optString("startedAt","");
        if (exit.has("startedAt")) return !started.isEmpty() && started.equals(exit.optString("startedAt",""));
        // Older bridges recorded only an exit time. A reused PID cannot exit before its new launch.
        try { return !Instant.parse(exit.optString("exitedAt")).isBefore(Instant.parse(started)); }
        catch (java.time.DateTimeException invalid) { return false; }
    }

    private JSONObject trackedProcess() throws Exception {
        JSONObject r = new JSONObject().put("running", false).put("verified", false).put("pid", JSONObject.NULL)
                .put("startedAt", "").put("scope", "known-native-executable");
        if (root == null || layout == null) return r;
        if (launchedGame != null && launchedGame.isAlive()) return r.put("running", true)
                .put("verified", launchedGame.info().startInstant().isPresent()).put("source", "in-memory-handle")
                .put("pid", launchedGame.pid()).put("startedAt", launchedGame.info().startInstant().map(Instant::toString).orElse(""));
        Path file = stateDir.resolve("process.json");
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            JSONObject saved = readJson(file); long pid = saved.optLong("pid", -1);
            JSONObject exited=lastExitJson==null?readJson(stateDir.resolve("process-exit.json")):new JSONObject(lastExitJson);
            if (pid > 0 && root.toString().equals(saved.optString("root")) && root.toString().equals(exited.optString("root"))
                    && pid == exited.optLong("pid",-2) && sameLaunch(saved,exited)) r.put("lastExit",exited);
            if (pid > 0 && root.toString().equals(saved.optString("root"))) {
                Optional<ProcessHandle> ph = ProcessHandle.of(pid);
                if (ph.isPresent()) {
                    ProcessHandle handle = ph.get(); String started = handle.info().startInstant().map(Instant::toString).orElse("");
                    boolean verified = !started.isBlank() && started.equals(saved.optString("startedAt"));
                    if (verified && handle.isAlive()) return r.put("running", true).put("verified", true)
                            .put("source", "bridge-launched").put("pid", pid).put("startedAt", started);
                }
            }
        }
        // Also protect an instance started outside this bridge when its exact native executable is visible.
        try (var handles = ProcessHandle.allProcesses()) {
            for (ProcessHandle handle : handles.toList()) {
                String command = handle.info().command().orElse("");
                if (command.isBlank()) continue;
                Path executable;
                try { executable = Path.of(command).toRealPath(); } catch (Exception e) { continue; }
                if (handle.pid() == ProcessHandle.current().pid()) continue;
                boolean gameMain = Arrays.asList(handle.info().arguments().orElse(new String[0]))
                        .contains("com.fs.starfarer.StarfarerLauncher");
                boolean sameJava = gameMain && (executable.equals(layout.java().toRealPath())
                        || (layout.platform().equals("windows") && executable.equals(windowsGameJava(layout))));
                boolean sameExe = layout.platform().equals("windows") && executable.equals(root.resolve("starsector.exe").toRealPath());
                if ((sameJava || sameExe) && handle.isAlive()) return r.put("running", true).put("verified", true)
                        .put("source", "external-native-executable").put("pid", handle.pid())
                        .put("startedAt", handle.info().startInstant().map(Instant::toString).orElse(""));
            }
        } catch (SecurityException e) { r.put("externalProcessScan", "permission-denied"); }
        return r;
    }

    /** Reads only fresh observations emitted by the currently verified native game process. */
    public synchronized JSONObject roomStatus() throws Exception {
        JSONObject unknown = BrowserObservationPolicy.unknown();
        try {
            if (root == null) return unknown.put("message","尚未选择真实游戏目录");
            JSONObject process = trackedProcess();
            if (!process.optBoolean("running") || !process.optBoolean("verified"))
                return unknown.put("message","没有可核实的正在运行的游戏进程");
            long pid = process.optLong("pid",-1); String started = process.optString("startedAt");
            if (pid < 1 || started.isBlank()) return unknown.put("message","无法核实游戏进程开始时间");
            Optional<ProcessHandle> observed = ProcessHandle.of(pid);
            if (observed.isEmpty() || !observed.get().isAlive()
                    || !started.equals(observed.get().info().startInstant().map(Instant::toString).orElse("")))
                return unknown.put("message","游戏进程身份已失效");
            Path file = safe("saves/common/coop_browser_status.json");
            if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return unknown.put("message","游戏尚未发布浏览器状态");
            JSONObject data;
            try (FileChannel channel = FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
                if (channel.size() < 2 || channel.size() > 16*1024) return unknown.put("message","游戏状态文件大小无效");
                ByteBuffer bytes = ByteBuffer.allocate(16*1024+1);
                while(bytes.hasRemaining() && channel.read(bytes) >= 0) { }
                if (bytes.position() > 16*1024) return unknown.put("message","游戏状态文件超出大小限制");
                String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .decode((ByteBuffer)bytes.flip()).toString();
                data = new JSONObject(json);
            }
            JSONObject observation = BrowserObservationPolicy.evaluate(data,pid,started,System.currentTimeMillis());
            if (!observation.optBoolean("verified")) return observation;
            // The process may have exited while its atomic status file was being read.
            if (!observed.get().isAlive()
                    || !started.equals(observed.get().info().startInstant().map(Instant::toString).orElse("")))
                return unknown.put("message","游戏进程已结束");
            return observation;
        } catch (Exception e) { return unknown.put("message","游戏状态不可核实："+e.getClass().getSimpleName()); }
    }

    public synchronized JSONObject logs(int maxLines) throws Exception {
        JSONArray lines = new JSONArray();
        if (root != null) for (Path log : logFiles()) {
            if (!Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) continue;
            String[] split = scrub(tail(log)).split("\\R", -1); int from = Math.max(0, split.length - Math.max(1, Math.min(1000, maxLines)));
            for (int i = from; i < split.length; i++) lines.put("[" + log.getFileName() + "] " + split[i]);
        }
        return new JSONObject().put("lines", lines).put("preview", root == null).put("truncated", true);
    }

    public synchronized JSONObject exportLogs() throws Exception { return exportLogs(false); }

    public synchronized JSONObject exportLogs(boolean includeSave) throws Exception {
        return exportLogs(includeSave,System.currentTimeMillis(),ZoneId.systemDefault());
    }

    /** Timestamp/zone seam for report identity tests; save consistency guards still use current I/O time. */
    synchronized JSONObject exportLogs(boolean includeSave,long createdAt,ZoneId zone) throws Exception {
        requireRoot();
        ArrayList<String> reportNotes = new ArrayList<>();
        JSONObject optionsSnapshot = diagnosticOptions(reportNotes);
        boolean optionsSnapshotAvailable=false;
        try { optionsSnapshotAvailable=reportNotes.isEmpty() && Files.isRegularFile(safe("saves/common/coop_options.json.data"),LinkOption.NOFOLLOW_LINKS); }
        catch(Exception ignored) { /* No unsafe or invented configuration entry is packed. */ }
        JSONObject lastLaunch;
        try { rejectLinks(stateDir,stateDir.resolve("process.json")); lastLaunch=readJson(stateDir.resolve("process.json")); }
        catch(Exception ignored) { lastLaunch=new JSONObject(); }
        JSONObject live;
        try { live=roomStatus(); } catch(Exception ignored) { live=new JSONObject(); }
        BrowserReportIdentity.Role identity = BrowserReportIdentity.role(live,lastLaunch,optionsSnapshot,root.toString());
        String coreVersion=diagnosticJarVersion("mods/coop/jars/coop.jar");
        String forksVersion=diagnosticJarVersion("mods/coop/jars/coop-forks.jar");
        JSONObject reportIdentity=new JSONObject().put("role",identity.role()).put("rolePrefix",identity.prefix())
                .put("roleSource",identity.source()).put("roleLiveVerified",identity.liveVerified())
                .put("coreVersion",coreVersion).put("forksVersion",forksVersion)
                .put("browserVersion",BrowserBuildInfo.BROWSER_VERSION).put("createdAt",Instant.ofEpochMilli(createdAt).toString())
                .put("localTime",DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(createdAt).atZone(zone)))
                .put("timeZone",zone.getId()).put("lastLaunchCoreVersion",BrowserReportIdentity.version(lastLaunch.optString("coreVersion","")));
        Path save = null; String saveNote = "未请求附加存档"; List<Path> saveFiles = List.of();
        if (includeSave) {
            Path saves = safe("saves"); File newest = CoopBugReport.newestSave(saves.toFile());
            if (newest == null) saveNote = "没有找到 save_* 存档目录";
            else {
                save = newest.toPath(); rejectLinks(root, save);
                if (CoopBugReport.saveInFlight(newest, System.currentTimeMillis())) {
                    saveNote = "最新存档正在写入或刚刚保存，已跳过；稍后可再次导出"; save = null;
                } else {
                    ArrayList<Path> selected = new ArrayList<>(); long total = 0;
                    try (var stream = Files.walk(save)) {
                        for (Path p : stream.sorted().toList()) {
                            rejectLinks(root,p);
                            if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                                total += Files.size(p); selected.add(p);
                                if (total > 256L * 1024 * 1024 || selected.size() > 1024)
                                    throw new IOException("最新存档超出诊断包 256MiB/1024文件限制，请手动提供存档");
                            }
                        }
                    }
                    saveFiles = List.copyOf(selected); saveNote = "已附加最新静止存档；请注意存档包含游戏数据";
                }
            }
        }
        Path folder = reportDesktop.call().toRealPath(); rejectLinks(folder,folder);
        if(!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))throw new IOException("桌面不是可用目录，未改存到其他文件夹");
        Object desktopIdentity=Files.readAttributes(folder,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey();
        String name=null; Path out=null; OutputStream created=null;
        for(int attempt=0;attempt<32;attempt++) {
            name=BrowserReportIdentity.filename(identity,coreVersion,createdAt,zone,UUID.randomUUID().toString().replace("-","").substring(0,12));
            out=folder.resolve(name); rejectLinks(folder,out);
            try { created=Files.newOutputStream(out,StandardOpenOption.CREATE_NEW); break; }
            catch(FileAlreadyExistsException collision) { /* Keep the older report; choose a fresh suffix. */ }
        }
        if(created==null)throw new IOException("无法分配唯一报告文件名，请重试");
        try (ZipOutputStream zip = new ZipOutputStream(created)) {
            zipEntry(zip, "report.txt", "Starsector co-op bug report\n"
                    + "Written            " + reportIdentity.getString("localTime") + "\n"
                    + "Written UTC        " + reportIdentity.getString("createdAt") + "\n"
                    + "Role               " + identity.role().toLowerCase(Locale.ROOT) + "\n"
                    + "Role source        " + identity.source() + "\n"
                    + "Live role verified " + identity.liveVerified() + "\n"
                    + "Mod version        " + coreVersion + "\nForks version      " + forksVersion
                    + "\nBrowser version    " + BrowserBuildInfo.BROWSER_VERSION
                    + "\nLast launch core   " + reportIdentity.getString("lastLaunchCoreVersion")
                    + "\nGame version       " + layout.gameVersion()
                    + "\nFile name          " + name + "\nSave selection     " + saveNote
                    + "\nNotes              " + String.join("; ",reportNotes)
                    + "\nSaved locally; no automatic sending. Logs/settings are redacted; optional saves retain game data.\n");
            zipEntry(zip, "report-identity.json", reportIdentity.toString(2));
            zipEntry(zip, "status.json", diagnosticStatus().toString(2));
            zipEntry(zip, "README.txt", "导出当前可读取的游戏日志、轮转日志、启动控制台和联机诊断日志，并在 logs/export-ranges.json 记录原文件的字节范围。"
                    + saveNote + "。日志与设置已对已知房间密码和常见令牌字段脱敏。可选存档原样附加。\n");
            var logExport = new CoopReportLog(optionsSnapshot.optString(CoopLauncherConfig.PASSWORD, ""));
            List<String> ranges = new ArrayList<>();
            for (Path log : logFiles()) {
                String entry = "logs/" + log.getFileName();
                var range = logExport.pack(zip, entry, log);
                if (range != null) ranges.add(range.json(entry));
            }
            zipEntry(zip, "logs/export-ranges.json", CoopReportLog.formatRanges(ranges));
            // Reuse only a parsed safe snapshot; malformed/unreadable options never block a diagnostic report.
            if(optionsSnapshotAvailable) {
                String redacted=CoopBugReport.blankPassword(optionsSnapshot.toString());
                if(redacted!=null)zipEntry(zip,"coop_options.redacted.json",logExport.redact(redacted));
            }
            for (Path file : saveFiles) {
                BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!before.isRegularFile()) throw new IOException("存档文件类型发生变化");
                String entry = "saves/" + save.getFileName() + "/" + save.relativize(file).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(entry));
                try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { in.transferTo(zip); }
                zip.closeEntry();
                BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                        || !Objects.equals(before.fileKey(), after.fileKey())) throw new IOException("存档在导出时发生变化，请稍后重试");
            }
            if (save != null && CoopBugReport.saveInFlight(save.toFile(), System.currentTimeMillis()))
                throw new IOException("存档在导出时开始写入，请稍后重试");
        } catch (Exception e) { Files.deleteIfExists(out); throw e; }
        if(!folder.toRealPath().equals(folder) || desktopIdentity!=null && !Objects.equals(desktopIdentity,Files.readAttributes(folder,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey()))
            throw new IOException("桌面目录在导出时发生变化，请重新导出");
        createdReports.put(name,coop.diagnostics.CoopSavedReport.capture(out));
        while(createdReports.size()>512)createdReports.remove(createdReports.keySet().iterator().next());
        return new JSONObject().put("path", out.toString()).put("filename", name).put("size", Files.size(out)).put("destination","desktop")
                .put("saved",true).put("identity",reportIdentity).put("includeSave", !saveFiles.isEmpty()).put("note", saveNote)
                .put("message","报告已直接保存到桌面；可复制路径或打开桌面。没有自动发送。");
    }

    public synchronized JSONObject openLogFolder() throws Exception {
        requireRoot();
        Path directory = BrowserPlatform.logDirectory(layout);
        rejectLinks(root, directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("游戏日志目录尚未生成，请先启动游戏。");
        if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN))
            java.awt.Desktop.getDesktop().open(directory.toFile());
        else {
            List<String> command = switch (BrowserPlatform.currentPlatform()) {
                case "linux" -> List.of("xdg-open", directory.toString());
                case "macos" -> List.of("open", "--", directory.toString());
                case "windows" -> List.of("explorer.exe", directory.toString());
                default -> throw new IOException("不支持打开本机文件管理器");
            };
            Process process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() != 0)
                throw new IOException("系统文件管理器未能打开日志目录");
        }
        return new JSONObject().put("requested", true).put("path", directory.toString());
    }

    @Override public synchronized JSONObject revealExport(String name) throws Exception {
        Path file=exportFile(name),folder=file.getParent();
        if(java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN))
            java.awt.Desktop.getDesktop().open(folder.toFile());
        else {
            List<String> command=switch(BrowserPlatform.currentPlatform()) {
                case "linux" -> List.of("xdg-open",folder.toString());
                case "macos" -> List.of("open","--",folder.toString());
                case "windows" -> List.of("explorer.exe",folder.toString());
                default -> throw new IOException("不支持打开本机报告文件夹");
            };
            Process process=new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if(process.waitFor(3,java.util.concurrent.TimeUnit.SECONDS) && process.exitValue()!=0)
                throw new IOException("文件已保存，但系统文件管理器未能打开报告文件夹；可复制路径手动打开");
        }
        return new JSONObject().put("requested",true).put("directory",folder.toString()).put("filename",name);
    }

    private JSONObject diagnosticOptions(List<String> notes) {
        try { return readJson(safe("saves/common/coop_options.json.data")); }
        catch(Exception failure) {
            notes.add("联机配置不可解析或未通过路径检查，已略过原始配置（"+failure.getClass().getSimpleName()+"）");
            return new JSONObject();
        }
    }
    private String diagnosticJarVersion(String relative) {
        try { return BrowserReportIdentity.version(CoopInstallCheck.readJarVersion(safe(relative).toFile())); }
        catch(Exception failure) { return "unknown"; }
    }
    private JSONObject diagnosticStatus() throws Exception {
        try { return status(); }
        catch(Exception failure) {
            return new JSONObject().put("root",root.toString()).put("statusAvailable",false)
                    .put("errorType",failure.getClass().getSimpleName()).put("message","状态读取失败；报告保留其他可取得的诊断内容");
        }
    }

    /** Desktop reports require creation by this manager; old private-directory reports remain compatible. */
    public synchronized Path exportFile(String name) throws Exception {
        if (!BrowserReportIdentity.allowedFilename(name)) throw new IOException("无效诊断报告名");
        var created=createdReports.get(name);
        if(created!=null)return created.validatedPath();
        Path out = stateDir.resolve("exports").resolve(name); rejectLinks(stateDir, out);
        if (!Files.isRegularFile(out, LinkOption.NOFOLLOW_LINKS)) throw new FileNotFoundException(name);
        return out;
    }

    public synchronized Path optionsPath() throws Exception { requireRoot(); return safe("saves/common/coop_options.json.data"); }
    public synchronized Path gameRoot() throws Exception { requireRoot(); return root; }

    private List<Path> logFiles() throws Exception {
        ArrayList<Path> logs = new ArrayList<>();
        try {
            addLogFiles(logs, BrowserPlatform.logDirectory(layout), "starsector.log", "starsector.log.1");
        } catch (IOException ignored) {
            // The game log directory can be unavailable independently of the launcher logs.
        }
        addLogFiles(logs, layout.core(), coop.util.CoopPerformanceHistory.CURRENT, coop.util.CoopPerformanceHistory.PREVIOUS);
        logs.add(safe("mods/coop/coop-launcher.log")); logs.add(safe("browser-game-output.log"));
        return logs;
    }

    private void addLogFiles(List<Path> logs, Path directory, String... names) {
        for (String name : names) {
            Path file = directory.resolve(name);
            try {
                rejectLinks(root, file);
                logs.add(file);
            } catch (IOException ignored) {
                // Skip an unsafe optional log without discarding the other attachments.
            }
        }
    }

    private String scrub(String text) throws Exception {
        String secret = "";
        if (root != null) {
            try {
                Path p = safe("saves/common/coop_options.json.data");
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    secret = CoopBugReport.passwordIn(Files.readString(p));
                }
            } catch(Exception unavailable) { /* Do not read unsafe/malformed options; structured secret patterns are still scrubbed below. */ }
        }
        return new CoopReportLog(secret).redact(text);
    }

    private static String tail(Path file) throws Exception {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long length = channel.size(); int size = (int)Math.min(LOG_PREVIEW_LIMIT, length); ByteBuffer b = ByteBuffer.allocate(size);
            channel.position(length - size); while (b.hasRemaining() && channel.read(b) >= 0) { }
            return StandardCharsets.UTF_8.decode((ByteBuffer)b.flip()).toString();
        }
    }

    private static void zipEntry(ZipOutputStream z, String name, String value) throws Exception {
        z.putNextEntry(new ZipEntry(name)); z.write(value.getBytes(StandardCharsets.UTF_8)); z.closeEntry();
    }
    private void requireRoot() throws IOException { if (root == null) throw new IOException("尚未选择真实游戏目录；当前为预览模式"); }
    private void requireIdle() throws Exception { requireRoot(); if (trackedProcess().optBoolean("running")) throw new IOException("游戏运行时不能执行此操作"); }
    private Path safe(String relative) throws Exception {
        requireRoot(); Path p = root.resolve(relative).normalize(); rejectLinks(root, p); return p;
    }
    static void rejectLinks(Path base, Path target) throws IOException {
        Path b = base.toAbsolutePath().normalize(), t = target.toAbsolutePath().normalize();
        if (!t.startsWith(b)) throw new IOException("路径超出已授权游戏目录");
        Path current = b;
        if (Files.isSymbolicLink(current)) throw new IOException("受管路径包含符号链接");
        for (Path part : b.relativize(t)) {
            current = current.resolve(part); if (Files.isSymbolicLink(current)) throw new IOException("受管路径包含符号链接：" + part);
        }
    }
    private String configLabel(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        if (absolute.startsWith(stateDir)) return "启动器状态/" + stateDir.relativize(absolute).toString().replace('\\', '/');
        if (root != null && absolute.startsWith(root)) return root.relativize(absolute).toString().replace('\\', '/');
        if (absolute.startsWith(payload)) return "交付包/" + payload.relativize(absolute).toString().replace('\\', '/');
        return "配置文件";
    }
    private JSONObject readJson(Path path) throws IOException {
        return BrowserConfigFiles.read(path, configLabel(path), false);
    }
    private JSONObject readModInfo(Path path) throws IOException {
        return BrowserConfigFiles.read(path, configLabel(path), true);
    }
    private static void atomic(Path path, byte[] bytes) throws IOException { CoopAtomicFiles.writeAtomically(path, bytes); }
    private static String sha(Path path) throws Exception {
        return CoopEngineProfiles.sha256(path);
    }
    private static String sha(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
}

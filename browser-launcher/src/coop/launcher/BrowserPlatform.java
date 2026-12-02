package coop.launcher;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/** Native game layouts and literal argv extraction. No shell is ever evaluated. */
public final class BrowserPlatform {
    public static final String TARGET_VERSION = "0.98a-RC8";
    private static final String MAIN = "com.fs.starfarer.StarfarerLauncher";
    private static final Set<String> STOCK_XX_FLAGS = Set.of(
            "UnlockDiagnosticVMOptions", "UnlockExperimentalVMOptions", "ShowCodeDetailsInExceptionMessages",
            "ExtensiveErrorReports", "ShowMessageBoxOnError", "PrintCommandLineFlags", "TieredCompilation",
            "UseCondCardMark", "UseFastStosb", "AlwaysCompileLoopMethods", "TieredStopAtLevel",
            "TrimNativeHeapInterval", "UseAVX", "AVX3Threshold", "UseSSE", "UseSSE42Intrinsics",
            "UseCompressedOops", "UseCompressedClassPointers", "UseFMA", "UseBMI1Instructions", "UseBMI2Instructions",
            "UseCLMUL", "UseFastUnorderedTimeStamps", "UseUnalignedLoadStores", "UseXMMForArrayCopy",
            "UseXMMForObjInit", "UseXmmI2D", "UseXmmI2F", "DisableExplicitGC", "AlwaysPreTouch",
            "ParallelRefProcEnabled", "UseShenandoahGC", "ShenandoahGCMode", "ShenandoahGCHeuristics",
            "ShenandoahAllocationThreshold", "ShenandoahGuaranteedGCInterval", "ZeroTLAB", "SegmentedCodeCache",
            "AlwaysAtomicAccesses", "UseStringDeduplication", "DontCompileHugeMethods", "Tier0Delay",
            "UseFPUForSpilling", "EnableVectorAggressiveReboxing", "EnableVectorReboxing", "EnableVectorSupport",
            "AlignVector", "TieredOldPercentage", "Tier0ProfilingStartPercentage", "IncreaseFirstTierCompileThresholdAt",
            "InterpreterProfilePercentage", "UseVectorCmov", "UseVectorStubs", "ReferencesPerThread",
            "MaxGCPauseMillis", "EnableThreadSMRStatistics", "UseUnalignedAccesses", "PerMethodRecompilationCutoff",
            "ProfileMaturityPercentage", "NmethodSweepActivity", "ThreadPriorityPolicy", "ReservedCodeCacheSize",
            "PrintCodeCache", "UseDynamicNumberOfCompilerThreads", "BytecodeVerificationLocal", "BytecodeVerificationRemote");

    public record Layout(Path root, Path core, Path java, Path script, String platform,
                         List<String> nativeArgs, List<String> classpath, String mainClass,
                         String javaVersion, String javaArch, String gameVersion) { }

    private BrowserPlatform() { }

    public static String currentPlatform() {
        String name = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (name.contains("mac") || name.contains("darwin")) return "macos";
        if (name.contains("win")) return "windows";
        if (name.contains("linux")) return "linux";
        return "unsupported";
    }

    private static boolean isMacBundle(Path directory) {
        return Files.isDirectory(directory.resolve("Contents/Resources/Java"))
                && Files.isRegularFile(directory.resolve("Contents/MacOS/starsector_mac.sh"));
    }

    /** Resolve only a bounded chain of parents; selecting a core/mod/launcher directory is supported. */
    static Path installRoot(Path requested, String os) throws IOException {
        Path selected = requested.toAbsolutePath().normalize().toRealPath();
        if (!Files.isDirectory(selected)) selected = selected.getParent();
        String platform = normalizePlatform(os);
        Path initial = selected;
        for (int depth = 0; selected != null && depth < 10; depth++, selected = selected.getParent()) {
            if (platform.equals("windows") && Files.isDirectory(selected.resolve("starsector-core"))
                    && Files.isRegularFile(selected.resolve("vmparams"))
                    && Files.isRegularFile(selected.resolve("starsector.exe"))) return selected;
            if (platform.equals("linux") && Files.isRegularFile(selected.resolve("starsector.sh"))
                    && Files.isRegularFile(selected.resolve("starfarer.api.jar"))) return selected;
            if (platform.equals("macos") && isMacBundle(selected)) return selected;
        }
        if (platform.equals("macos")) {
            Path parent = initial;
            for (int depth = 0; parent != null && depth < 10; depth++, parent = parent.getParent()) {
                Path bundle = neighboringMacGame(parent);
                if (bundle != null) return bundle;
            }
        }
        throw new NoSuchFileException("此目录及其上级未找到当前系统的 Starsector 安装；可选择游戏目录、starsector-core 或 mods/coop 目录");
    }

    private static Path neighboringMacGame(Path parent) throws IOException {
        Path found = null;
        try (var apps = Files.newDirectoryStream(parent, "*.app")) {
            for (Path app : apps) {
                if (!isMacBundle(app)) continue;
                Path real = app.toRealPath();
                if (found != null && !found.equals(real))
                    throw new IOException("此目录有多套游戏，请直接选择要启动的 Starsector 应用包。");
                found = real;
            }
        } catch (java.nio.file.AccessDeniedException inaccessible) {
            // A protected ancestor is not evidence of a second installation.
            return null;
        }
        return found;
    }

    /** Accepts an existing install, its .app, core, mods, or a nested launcher directory. */
    public static Layout inspect(Path requestedRoot, String os) throws IOException {
        Path root = installRoot(requestedRoot, os);
        String platform = normalizePlatform(os);
        Path core, java, script;
        switch (platform) {
            case "linux" -> {
                core = root;
                java = existing(root, root.resolve("jre_linux/bin/java"));
                script = existing(root, root.resolve("starsector.sh"));
            }
            case "windows" -> {
                core = existing(root, root.resolve("starsector-core"));
                java = existing(root, root.resolve("jre/bin/java.exe"));
                script = existing(root, root.resolve("vmparams"));
                existing(root, root.resolve("starsector.exe"));
            }
            case "macos" -> {
                core = existing(root, root.resolve("Contents/Resources/Java"));
                java = existing(root, root.resolve("Contents/Home/bin/java"));
                script = existing(root, root.resolve("Contents/MacOS/starsector_mac.sh"));
            }
            default -> throw new IOException("不支持此操作系统：" + os);
        }
        existing(root, core.resolve("starfarer.api.jar"));
        existing(root, core.resolve("starfarer_obf.jar"));
        Path release = existing(root, java.getParent().getParent().resolve("release"));
        Map<String, String> runtime = release(release);
        String javaVersion = runtime.getOrDefault("JAVA_VERSION", "unknown");
        String javaArch = runtime.getOrDefault("OS_ARCH", "unknown");
        String gameVersion = gameVersion(core.resolve("starfarer_obf.jar"));
        String scriptText = Files.readString(script, StandardCharsets.UTF_8).replace("\uFEFF", "");
        List<String> tokens = platform.equals("windows")
                ? literalTokens(scriptText, false) : scriptArguments(scriptText, platform);
        int cpAt = tokens.indexOf("-classpath");
        if (cpAt < 0) cpAt = tokens.indexOf("-cp");
        int mainAt = tokens.indexOf(MAIN);
        int firstArg = 1;
        if (platform.equals("windows") && !tokens.isEmpty() && tokens.get(0).startsWith("-")) firstArg = 0;
        if (cpAt < firstArg || cpAt + 2 != mainAt || mainAt != tokens.size() - 1)
            throw new IOException("启动配置不能安全识别；需要 classpath 和原生启动主类");
        if (platform.equals("windows") && firstArg == 1
                && !tokens.get(0).replace('\\', '/').matches("(?i)(.*/)?javaw?(\\.exe)?"))
            throw new IOException("vmparams 的首项不是 Java 启动命令");
        List<String> nativeArgs = new ArrayList<>(tokens.subList(firstArg, cpAt));
        List<String> classpath = List.of(tokens.get(cpAt + 1).split(platform.equals("windows") ? ";" : ":", -1));
        Layout layout = new Layout(root, core, java, script, platform,
                List.copyOf(nativeArgs), classpath, MAIN, javaVersion, javaArch, gameVersion);
        // Resolve every input now, so detection cannot register a symlink escape.
        validatedArguments(layout);
        for (String entry : classpath) classpathEntry(layout, entry, false);
        return layout;
    }

    /** A validated direct-Java launch plan; the game remains an independent native process. */
    public static List<String> command(Layout layout, Path forks) throws IOException {
        validateRuntime(layout);
        Path checkedForks = existing(layout.root(), forks);
        if (!checkedForks.getFileName().toString().equals("coop-forks.jar"))
            throw new IOException("引擎扩展路径不正确");
        return commandWithClasspath(layout, checkedForks);
    }

    /** Adds only the fixed, contained game-to-browser status file to a validated bridge launch. */
    public static List<String> withBrowserStatus(Layout layout, List<String> argv) throws IOException {
        if (argv.isEmpty() || !argv.get(argv.size()-1).equals(layout.mainClass()))
            throw new IOException("无效的原生游戏启动计划");
        Path status = contained(layout.root(),layout.root().resolve("saves/common/coop_browser_status.json"));
        Path part = layout.root();
        if (Files.isSymbolicLink(part)) throw new IOException("状态文件路径包含符号链接");
        for (Path child : layout.root().relativize(status)) {
            part = part.resolve(child); if (Files.isSymbolicLink(part)) throw new IOException("状态文件路径包含符号链接");
        }
        String property = "-Dcoop.browser.statusFile="+status;
        ArrayList<String> result = new ArrayList<>();
        for (String argument : argv) {
            if (argument.startsWith("-Dcoop.browser.statusFile")) {
                if (!argument.equals(property)) throw new IOException("启动计划包含非受管的游戏状态文件参数");
            } else result.add(argument);
        }
        result.add(result.size()-1,property);
        return List.copyOf(result);
    }

    /**
     * Overrides only the complete role tuple for one managed loopback tunnel launch.
     * The saved direct configuration, game files and every unrelated JVM argument are untouched.
     */
    public static List<String> withNetworkProperties(Layout layout, List<String> argv,
                                                      Map<String,String> properties) throws IOException {
        if (properties == null) throw new IOException("缺少受管联机启动参数");
        if (properties.isEmpty()) return argv;
        if (argv.isEmpty() || !argv.get(argv.size()-1).equals(layout.mainClass()))
            throw new IOException("无效的原生游戏启动计划");
        Set<String> keys = Set.of("coop.hostPort","coop.connectHost","coop.connectPort","coop.portMapping");
        if (properties.size() > keys.size() || !keys.containsAll(properties.keySet()))
            throw new IOException("不允许的联机启动参数");
        boolean host = properties.containsKey("coop.hostPort");
        Set<String> required = host ? Set.of("coop.hostPort","coop.portMapping")
                : Set.of("coop.connectHost","coop.connectPort","coop.portMapping");
        if (!required.equals(properties.keySet()) || !"off".equals(properties.get("coop.portMapping")))
            throw new IOException("Steam 联机必须提供完整角色参数并关闭端口映射");
        if (!host && !"127.0.0.1".equals(properties.get("coop.connectHost")))
            throw new IOException("Steam 加入连接仅允许使用本机隧道");
        String port = properties.get(host ? "coop.hostPort" : "coop.connectPort");
        if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535)
            throw new IOException("Steam 本机隧道端口必须为 1–65535");
        ArrayList<String> result = new ArrayList<>();
        for (String argument : argv) {
            boolean replaced = false;
            for (String key : keys)
                if (argument.equals("-D"+key) || argument.startsWith("-D"+key+"=")) { replaced=true; break; }
            if (!replaced) result.add(argument);
        }
        // Fixed insertion order makes complete role replacement explicit and reproducible.
        for (String key : List.of("coop.hostPort","coop.connectHost","coop.connectPort","coop.portMapping"))
            if (properties.containsKey(key)) result.add(result.size()-1,"-D"+key+"="+properties.get(key));
        return List.copyOf(result);
    }

    /** For explicit native-only diagnostic use; the caller must ensure Coop is disabled. */
    public static List<String> nativeCommand(Layout layout) throws IOException {
        validateRuntime(layout);
        return commandWithClasspath(layout, null);
    }

    /** A launch guard separate from static plan construction and foreign-package inspection. */
    public static void validateHost(Layout layout) throws IOException {
        if (!currentPlatform().equals(layout.platform()))
            throw new IOException("不能在当前系统启动 " + layout.platform() + " 游戏包");
        String arch = System.getProperty("os.arch", "unknown").toLowerCase(java.util.Locale.ROOT);
        if (!List.of("x86_64", "amd64").contains(arch)
                && !(layout.platform().equals("macos") && List.of("aarch64","arm64").contains(arch)))
            throw new IOException("此游戏包仅有 x86_64 原生运行环境，当前 CPU 架构为 " + arch);
        // On Apple Silicon the selected bundled JVM remains x86_64, so macOS must provide Rosetta.
        // Starting the actual bundled JVM is the runtime check; native ARM Java is never substituted.
    }

    private static void validateRuntime(Layout layout) throws IOException {
        if (!TARGET_VERSION.equals(layout.gameVersion()))
            throw new IOException("仅支持 Starsector " + TARGET_VERSION + "，检测为 " + layout.gameVersion());
        int major;
        try { major = Integer.parseInt(layout.javaVersion().split("[.\\-+]")[0]); }
        catch (RuntimeException e) { throw new IOException("无法验证游戏 Java 版本", e); }
        if (major != 17) throw new IOException("当前启动参数仅验配游戏自带 Java 17，请恢复对应游戏运行环境");
        if (!List.of("x86_64", "amd64").contains(layout.javaArch().toLowerCase(java.util.Locale.ROOT)))
            throw new IOException("当前原生库要求 x86_64 Java；Apple Silicon 需要完整 x86_64/Rosetta 游戏环境");
        CoopNativeLibraries.verify(layout.root(), layout.core(), layout.platform(), layout.nativeArgs());
    }

    private static List<String> commandWithClasspath(Layout layout, Path checkedForks) throws IOException {
        List<String> cp = new ArrayList<>();
        if (checkedForks != null) cp.add(pathListEntry(layout, checkedForks));
        for (String entry : layout.classpath()) {
            // The supplied mac JRE 17 modules already include com.apple.eawt/eio (472 classes).
            // Only this exact legacy optional classpath entry may be absent; all others fail closed.
            if (layout.platform().equals("macos")
                    && layout.core().resolve(entry).normalize().equals(layout.core().resolve("AppleJavaExtensions.jar"))
                    && !Files.exists(layout.core().resolve(entry),LinkOption.NOFOLLOW_LINKS)) continue;
            Path path = classpathEntry(layout, entry, true);
            if (!path.getFileName().toString().equals("coop-forks.jar")) cp.add(pathListEntry(layout, path));
        }
        List<String> argv = new ArrayList<>();
        argv.add(existing(layout.root(), layout.java()).toString());
        argv.addAll(validatedArguments(layout));
        argv.add("-classpath");
        argv.add(String.join(layout.platform().equals("windows") ? ";" : ":", cp));
        argv.add(layout.mainClass());
        return List.copyOf(argv);
    }

    // Java splits class and native-library path lists even when ProcessBuilder supplies one argument.
    // Game processes run in core. Only use a relative entry when the installation name needs it.
    private static String pathListEntry(Layout layout, Path file) throws IOException {
        char separator = layout.platform().equals("windows") ? ';' : ':';
        String absolute = file.toString();
        if (absolute.indexOf(separator) < 0) return absolute;
        String relative = layout.core().relativize(file).toString();
        if (relative.indexOf(separator) >= 0)
            throw new IOException("游戏依赖文件名含有 Java 路径分隔符：" + file.getFileName());
        return relative.isEmpty() ? "." : relative;
    }

    static String normalizePlatform(String os) {
        String s = os.toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("win")) return "windows";
        if (s.contains("mac") || s.contains("darwin")) return "macos";
        if (s.contains("linux")) return "linux";
        return s;
    }

    private static Path classpathEntry(Layout layout, String entry, boolean mustExist) throws IOException {
        if (entry.isBlank() || entry.contains("*") || !entry.endsWith(".jar"))
            throw new IOException("classpath 包含不支持的项目");
        String normalized = layout.platform().equals("windows") ? entry.replace('\\', '/') : entry;
        Path path = contained(layout.root(), layout.core().resolve(normalized));
        return mustExist || Files.exists(path,LinkOption.NOFOLLOW_LINKS) ? existing(layout.root(),path) : path;
    }

    private static final String LOGS_ARGUMENT = "-Dcom.fs.starfarer.settings.paths.logs=";

    static Path logDirectory(Layout layout) throws IOException {
        String value = ".";
        for (String arg : layout.nativeArgs())
            if (arg.startsWith(LOGS_ARGUMENT)) value = arg.substring(LOGS_ARGUMENT.length());
        return resolveNativePath(layout, value, false);
    }

    private static Path resolveNativePath(Layout layout, String value, boolean mustExist) throws IOException {
        if (layout.platform().equals("windows")) value = value.replace('\\', '/');
        Path path = layout.core().resolve(value).normalize();
        return mustExist ? existing(layout.root(), path) : contained(layout.root(), path);
    }

    /** Resolves all file-valued JVM flags under the registered install. */
    private static List<String> validatedArguments(Layout layout) throws IOException {
        List<String> result = new ArrayList<>();
        for (String argument : layout.nativeArgs()) {
            if (argument.indexOf('\0') >= 0 || argument.indexOf('\n') >= 0 || argument.contains("${")
                    || argument.contains("`")) throw new IOException("启动配置含有动态表达式");
            // The desktop-only decoration no longer exists; do not forward this obsolete UI preference to the game.
            if (argument.equals("-Dcoop.launcher.skipStartupAnimation=true")
                    || argument.equals("-Dcoop.launcher.skipStartupAnimation=false")) continue;
            String prefix = null;
            boolean mustExist = false;
            if (argument.startsWith("-Djava.library.path=")) { prefix = "-Djava.library.path="; mustExist = true; }
            else if (argument.startsWith("-XX:CompilerDirectivesFile=")) { prefix = "-XX:CompilerDirectivesFile="; mustExist = true; }
            else if (argument.startsWith("-Xdock:icon=")) { prefix = "-Xdock:icon="; mustExist = true; }
            else if (argument.startsWith("-Dcom.fs.starfarer.settings.paths.")) {
                int eq = argument.indexOf('=');
                if (eq < 0) throw new IOException("游戏路径参数无效");
                String key = argument.substring(0, eq);
                if (!List.of("-Dcom.fs.starfarer.settings.paths.saves", "-Dcom.fs.starfarer.settings.paths.mods",
                        "-Dcom.fs.starfarer.settings.paths.screenshots", "-Dcom.fs.starfarer.settings.paths.logs").contains(key))
                    throw new IOException("启动配置含未知游戏路径参数");
                prefix = argument.substring(0, eq + 1);
            }
            if (prefix != null) {
                String value = argument.substring(prefix.length());
                Path file = resolveNativePath(layout, value, mustExist);
                result.add(prefix + (prefix.equals("-Djava.library.path=") ? pathListEntry(layout, file) : file.toString()));
                continue;
            }
            if (!(allowedXX(argument) || argument.matches("-Xm[sx][0-9]+[kKmMgG]?") || argument.matches("-Xss[0-9]+[kKmMgG]?")
                    || argument.equals("-noverify") || argument.equals("--enable-preview")
                    || argument.equals("-Xlog:async") || argument.matches("--add-(opens|exports)=[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+=ALL-UNNAMED")
                    || argument.startsWith("-Xdock:name=")
                    || argument.equals("-Dfile.encoding=UTF-8")
                    || argument.equals("-Djava.util.Arrays.useLegacyMergeSort=true")
                    || argument.equals("-Dapple.laf.useScreenMenuBar=false")
                    || argument.equals("-Dcom.apple.macos.useScreenMenuBar=false")
                    || argument.equals("-Dapple.awt.showGrowBox=false")
                    || argument.equals("-Dcom.fs.starfarer.settings.linux=true")
                    || argument.equals("-Dcom.fs.starfarer.settings.osx=true")))
                throw new IOException("无法安全迁移 JVM 参数：" + argument);
            // Arbitrary auxiliary bytecode or native agents are never accepted.
            if (argument.contains("AgentPath") || argument.contains("AgentLibrary") || argument.startsWith("-XX:OnError=")
                    || argument.startsWith("-XX:OnOutOfMemoryError=")) throw new IOException("禁止 JVM 外部命令或代理参数");
            result.add(argument);
        }
        return List.copyOf(result);
    }

    private static boolean allowedXX(String argument) {
        if (!argument.startsWith("-XX:")) return false;
        String option = argument.substring(4);
        if (option.startsWith("+") || option.startsWith("-")) option = option.substring(1);
        int eq = option.indexOf('=');
        if (eq >= 0) {
            if (!option.substring(eq+1).matches("[A-Za-z0-9_.+-]+")) return false;
            option = option.substring(0,eq);
        }
        return STOCK_XX_FLAGS.contains(option);
    }

    /** Existing symlinks may stay inside the install, but may never escape it. */
    public static Path contained(Path root, Path path) throws IOException {
        Path base = root.toRealPath();
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(base)) throw new IOException("文件路径超出游戏目录");
        Path existingParent = normalized;
        while (existingParent != null && !Files.exists(existingParent, LinkOption.NOFOLLOW_LINKS)) existingParent = existingParent.getParent();
        if (existingParent == null || !existingParent.toRealPath().startsWith(base))
            throw new IOException("符号链接超出游戏目录");
        return normalized;
    }

    public static Path existing(Path root, Path path) throws IOException {
        Path normalized = contained(root, path);
        Path real = normalized.toRealPath();
        if (!real.startsWith(root.toRealPath())) throw new IOException("符号链接超出游戏目录");
        return real;
    }

    private static Map<String,String> release(Path release) throws IOException {
        java.util.HashMap<String,String> values = new java.util.HashMap<>();
        for (String line : Files.readAllLines(release, StandardCharsets.UTF_8)) {
            int eq = line.indexOf('=');
            if (eq < 1) continue;
            String value = line.substring(eq + 1).trim();
            if (value.startsWith("\"") && value.endsWith("\"")) value = value.substring(1, value.length() - 1);
            values.put(line.substring(0, eq), value);
        }
        return values;
    }

    /** Reads a version constant from the actual engine class, without loading proprietary code. */
    static String gameVersion(Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry("com/fs/starfarer/Version.class");
            if (entry == null) return "unknown";
            if (entry.getSize() < 0 || entry.getSize() > 1024 * 1024) throw new IOException("引擎版本类过大");
            try (DataInputStream in = new DataInputStream(zip.getInputStream(entry))) {
                if (in.readInt() != 0xcafebabe) return "unknown";
                in.readUnsignedShort(); in.readUnsignedShort();
                int count = in.readUnsignedShort();
                String found = "unknown";
                for (int i=1;i<count;i++) {
                    switch(in.readUnsignedByte()) {
                        case 1 -> { String value=in.readUTF(); if(value.matches("0\\.[0-9]+[a-z]-RC[0-9]+")) found=value; }
                        case 3,4,9,10,11,12,17,18 -> in.skipNBytes(4);
                        case 5,6 -> { in.skipNBytes(8); i++; }
                        case 7,8,16,19,20 -> in.skipNBytes(2);
                        case 15 -> in.skipNBytes(3);
                        default -> throw new IOException("无法识别引擎版本常量");
                    }
                }
                return found;
            }
        }
    }

    static List<String> scriptArguments(String text, String platform) throws IOException {
        String marker = platform.equals("linux") ? "./jre_linux/bin/java" : "\"$JAVA_HOME/bin/java\"";
        int start = text.indexOf(marker);
        if (start < 0 || text.indexOf(marker,start+marker.length()) >= 0) throw new IOException("不支持的游戏启动脚本");
        int end = text.indexOf(MAIN,start);
        if (end < 0) throw new IOException("未找到游戏启动主类");
        String command = text.substring(start,end+MAIN.length()).replace("\\\r\n", " ").replace("\\\n", " ");
        command = command.replace("\"$JAVA_HOME/bin/java\"", "java");
        // The stock mac script's optional environment injection is intentionally not evaluated.
        command = command.replace("${EXTRAARGS}", "");
        if (command.contains("$") || command.contains("`")) throw new IOException("启动参数含有不能静态解析的环境表达式");
        return literalTokens(command,true);
    }

    static List<String> literalTokens(String text, boolean posix) throws IOException {
        return CoopLaunchTokens.literalTokens(text, posix);
    }
}

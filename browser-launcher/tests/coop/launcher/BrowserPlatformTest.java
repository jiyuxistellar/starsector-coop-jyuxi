package coop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

/** Standalone native launch-plan tests. Fixture bytes come from the supplied game archives. */
public final class BrowserPlatformTest {
    private static int assertions;
    private static void check(boolean ok, String message) {
        assertions++;
        if (!ok) throw new AssertionError(message);
    }
    private static void refused(RunnableWithException action, String message) throws Exception {
        assertions++;
        try { action.run(); throw new AssertionError(message); }
        catch (IOException expected) { }
    }
    @FunctionalInterface interface RunnableWithException { void run() throws Exception; }

    public static void main(String[] argv) throws Exception {
        Path inputs = Path.of(argv.length == 0 ? "../inputs" : argv[0]);
        Path work = Files.createTempDirectory("coop-platform-test-");
        for (String os : List.of("linux", "windows", "macos")) {
            String needle = os.equals("windows") ? "starsector_win" : os.equals("macos") ? "starsector_mac" : "starsector_linux";
            Path archive;
            try (var stream = Files.list(inputs)) {
                archive = stream.filter(p -> p.getFileName().toString().contains(needle) && p.toString().endsWith(".zip")).findFirst().orElseThrow();
            }
            Path install = work.resolve(os);
            Files.createDirectories(install);
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    String suffix = name;
                    if (os.equals("linux")) suffix = name.startsWith("starsector/") ? name.substring("starsector/".length()) : name;
                    if (os.equals("macos")) suffix = name.startsWith("Starsector.app/") ? name.substring("Starsector.app/".length()) : name;
                    if (entry.isDirectory()) continue;
                    if (!(suffix.contains("native/") || name.endsWith(".jar") || name.endsWith("starsector.sh") || name.endsWith("starsector_mac.sh")
                            || name.endsWith("/release") || name.endsWith("/bin/java") || name.endsWith("/bin/java.exe")
                            || name.equals("vmparams") || name.equals("starsector.exe")
                            || name.endsWith("compiler_directives.txt") || name.endsWith("s_icon128.icns"))) continue;
                    Path target = install.resolve(suffix).normalize();
                    if (!target.startsWith(install)) throw new IOException("Invalid archive fixture path");
                    Files.createDirectories(target.getParent());
                    try (var in = zip.getInputStream(entry)) { Files.copy(in, target); }
                }
            }
            String nativeDir = os.equals("linux") ? "native/linux" : os.equals("windows") ? "starsector-core/native/windows" : "Contents/Resources/Java/native/macosx";
            Files.createDirectories(install.resolve(nativeDir));
            BrowserPlatform.Layout layout = BrowserPlatform.inspect(install, os);
            Path nestedLauncher = install.resolve("mods/coop/CoopBrowser/platforms/" + os);
            Files.createDirectories(nestedLauncher);
            check(BrowserPlatform.inspect(nestedLauncher,os).root().equals(install.toRealPath()), os + " nested mod launcher resolves owning game");
            check(BrowserPlatform.inspect(layout.core(),os).root().equals(install.toRealPath()), os + " core directory resolves owning game");
            if (os.equals("windows")) {
                String original = Files.readString(layout.script());
                Files.writeString(layout.script(), original.replaceFirst("^java\\.exe\\s+", ""));
                BrowserPlatform.Layout noJava = BrowserPlatform.inspect(install,os);
                check(noJava.nativeArgs().equals(layout.nativeArgs()), "Windows vmparams without Java prefix preserves first JVM flag");
                Files.writeString(layout.script(), "\uFEFF" + original.replace(" -classpath ", " -Dcoop.launcher.skipStartupAnimation=true -classpath "));
                check(BrowserPlatform.nativeCommand(BrowserPlatform.inspect(install,os)).stream().noneMatch(s -> s.startsWith("-Dcoop.launcher.skipStartupAnimation=")), "obsolete desktop animation flag ignored without changing vmparams");
                Files.writeString(layout.script(), original);
            }
            check(layout.gameVersion().equals("0.98a-RC8"), os + " engine version constant");
            check(layout.javaVersion().equals("17.0.10"), os + " bundled Java version");
            check(layout.javaArch().equals("x86_64"), os + " bundled Java architecture");
            check(layout.nativeArgs().contains("-XX:+UseShenandoahGC"), os + " original JVM flags preserved");
            Path forks = install.resolve("mods/coop/jars/coop-forks.jar");
            Files.createDirectories(forks.getParent());
            Files.write(forks, new byte[] {1,2,3});
            if (os.equals("macos")) {
                check(!Files.exists(layout.core().resolve("AppleJavaExtensions.jar")),"mac archive omits legacy extension already supplied by JRE modules");
            }
            List<String> command = BrowserPlatform.command(layout, forks);
            check(command.get(0).equals(layout.java().toString()), os + " bundled Java command");
            int cp = command.indexOf("-classpath");
            String separator = os.equals("windows") ? ";" : ":";
            check(command.get(cp+1).startsWith(forks.toRealPath() + separator), os + " forks precedence");
            check(command.get(command.size()-1).equals("com.fs.starfarer.StarfarerLauncher"), os + " native main class");
            check(command.stream().anyMatch(s -> s.startsWith("-Djava.library.path=" + install)), os + " native library path absolute");
            check(command.stream().anyMatch(s -> s.startsWith("-Dcom.fs.starfarer.settings.paths.mods=" + install.resolve("mods"))), os + " mods stay in install");
            if (os.equals("macos")) check(!command.get(cp+1).contains("AppleJavaExtensions.jar"), "only audited legacy Apple extension omitted");
            Path requiredJar = layout.core().resolve("json.jar"); Path heldJar = requiredJar.resolveSibling("json.jar.held");
            Files.move(requiredJar,heldJar);
            try { refused(() -> BrowserPlatform.command(layout,forks), os + " missing required classpath still refused"); }
            finally { Files.move(heldJar,requiredJar); }
            List<String> nativeCommand = BrowserPlatform.nativeCommand(layout);
            check(!nativeCommand.get(nativeCommand.indexOf("-classpath")+1).contains("coop-forks.jar"),os + " native-only diagnostic excludes forks");
            BrowserPlatform.Layout wrongJava = new BrowserPlatform.Layout(layout.root(),layout.core(),layout.java(),layout.script(),layout.platform(),layout.nativeArgs(),layout.classpath(),layout.mainClass(),"21.0.0",layout.javaArch(),layout.gameVersion());
            refused(() -> BrowserPlatform.command(wrongJava,forks), os + " reject incompatible JVM flags on JDK21");
            BrowserPlatform.Layout wrongVersion = new BrowserPlatform.Layout(layout.root(),layout.core(),layout.java(),layout.script(),layout.platform(),layout.nativeArgs(),layout.classpath(),layout.mainClass(),layout.javaVersion(),layout.javaArch(),"0.99a-RC1");
            refused(() -> BrowserPlatform.command(wrongVersion,forks), os + " reject unsupported game version");
            var injected = new java.util.ArrayList<>(layout.nativeArgs());
            injected.add("-XX:OnError=touch /tmp/coop-must-not-execute");
            BrowserPlatform.Layout commandInjection = new BrowserPlatform.Layout(layout.root(),layout.core(),layout.java(),layout.script(),layout.platform(),injected,layout.classpath(),layout.mainClass(),layout.javaVersion(),layout.javaArch(),layout.gameVersion());
            refused(() -> BrowserPlatform.nativeCommand(commandInjection), os + " JVM command hook refused");
            injected.set(injected.size()-1,"-Djava.library.path=/etc");
            BrowserPlatform.Layout libraryEscape = new BrowserPlatform.Layout(layout.root(),layout.core(),layout.java(),layout.script(),layout.platform(),injected,layout.classpath(),layout.mainClass(),layout.javaVersion(),layout.javaArch(),layout.gameVersion());
            refused(() -> BrowserPlatform.nativeCommand(libraryEscape), os + " native library path escape refused");
            injected.set(injected.size()-1,"-Xlog:gc:file=/tmp/coop-must-not-write");
            BrowserPlatform.Layout logEscape = new BrowserPlatform.Layout(layout.root(),layout.core(),layout.java(),layout.script(),layout.platform(),injected,layout.classpath(),layout.mainClass(),layout.javaVersion(),layout.javaArch(),layout.gameVersion());
            refused(() -> BrowserPlatform.nativeCommand(logEscape), os + " arbitrary JVM log path refused");
            refused(() -> BrowserPlatform.existing(layout.root(),Path.of("/etc/passwd")), os + " path escape");
            Path link = install.resolve("escape");
            Files.createSymbolicLink(link, Path.of("/etc"));
            refused(() -> BrowserPlatform.contained(layout.root(),link.resolve("future-file")), os + " symlink parent escape");
            System.out.println("PASS " + os + " actual-archive launch plan; no game process executed");
        }
        refused(() -> BrowserPlatform.literalTokens("java -cp a.jar;touch /tmp/no",true),"shell operator");
        refused(() -> BrowserPlatform.literalTokens("java \"missing",true),"unbalanced quotes");
        refused(() -> BrowserPlatform.scriptArguments("./jre_linux/bin/java -Dfoo=$(id) -classpath a.jar com.fs.starfarer.StarfarerLauncher", "linux"),"substitution");
        String priorOs = System.getProperty("os.name");
        try { System.setProperty("os.name","Darwin"); check(BrowserPlatform.currentPlatform().equals("macos"),"Darwin is macOS, not Windows"); }
        finally { System.setProperty("os.name",priorOs); }
        System.out.println("PASS " + assertions + " platform assertions (static argv/path tests, not cross-platform runtime tests)");
    }
}

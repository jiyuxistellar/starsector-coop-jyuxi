package coop.launcher;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.prefs.Preferences;

/** Offline. Only the Marker class is executed as a child, always on new test roots. */
public final class BrowserGamePreferencesTest {
    private static final String PROPERTY = "-Djava.util.prefs.userRoot=";
    private static final String OPTION = "--game-prefs-dir";

    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }
    @FunctionalInterface interface Action { void run() throws Exception; }
    private static void refused(String name, Action action) throws Exception {
        try { action.run(); }
        catch (IOException expected) {
            check(!expected.getMessage().isBlank(), "missing error");
            System.out.println("STOP " + name + " reported");
            return;
        }
        throw new AssertionError(name);
    }

    /** Compiled separately from the implementation. Also run against the sealed original JAR. */
    public static final class Control {
        static List<String> plan(BrowserPlatform.Layout layout) throws Exception {
            Path forks = layout.root().resolve("mods/coop/jars/coop-forks.jar");
            return BrowserPlatform.withBrowserStatus(layout, BrowserPlatform.command(layout, forks));
        }
        static String digest(List<String> argv, Path cwd) throws Exception {
            String value = cwd + "\0" + String.join("\0", argv);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        }
        public static void main(String[] args) throws Exception {
            var layout = BrowserPlatform.inspect(Path.of(args[0]), "linux");
            System.out.println(digest(BrowserGameManager.detachedCommand(layout, plan(layout)), layout.core()));
        }
    }

    public static final class Marker {
        public static void main(String[] args) throws Exception {
            if (Runtime.version().feature() != 17 || !args[0].equals(System.getProperty("java.util.prefs.userRoot"))
                    || !Path.of(args[0]).startsWith("/workspace") || !Files.isRegularFile(Path.of(args[0])
                            .getParent().resolve("test-only.flag"))) throw new AssertionError("fixture root");
            Preferences node = Preferences.userRoot().node("coop-launcher-test-only");
            if (args[1].equals("write")) {
                if (node.get("seat", null) != null) throw new AssertionError("shared test store");
                node.put("seat", args[2]);
                node.flush();
            } else {
                node.sync();
                if (!args[2].equals(node.get("seat", null))) throw new AssertionError("wrong marker");
            }
            System.out.println("MARKER " + args[2] + " " + args[1] + " OK");
        }
    }

    private record Seat(String label, Path root, Path state, Path prefs, String baseline) {
        Path home() { return root.resolve("mods/coop/CoopBrowser"); }
        Path payload() { return home().resolve("payload"); }
        Path requested(Path dir) throws Exception {
            return BrowserGamePreferences.request(new String[]{"--data-dir", state.toString(), OPTION, dir.toString()});
        }
        BrowserGamePreferences inspect(Path dir) throws Exception {
            return BrowserGamePreferences.check(home(), payload(), state, requested(dir));
        }
        BrowserPlatform.Layout layout() throws Exception { return BrowserPlatform.inspect(root, "linux"); }
    }

    private static void round(Seat seat, String phase) throws Exception {
        var layout = seat.layout();
        var command = Control.plan(layout);
        check(layout.root().equals(seat.root()), "own game root");
        Path state = BrowserDataDirectory.prepare(seat.state().toString(), seat.home(), seat.payload());
        for (String[] args : List.of(new String[0], new String[]{"--data-dir", state.toString()})) {
            var prefs = BrowserGamePreferences.check(seat.home(), seat.payload(), state, BrowserGamePreferences.request(args));
            check(prefs == null, "legacy option");
            ProcessBuilder old = BrowserGameManager.gameProcess(layout, command, prefs);
            String digest = Control.digest(old.command(), old.directory().toPath());
            check(seat.baseline().equals(digest), "legacy command or cwd changed");
            System.out.println("UNCHANGED " + seat.label() + " " + (args.length==0 ? "default" : "state-only") + " " + digest);
        }
        var prefs = seat.inspect(seat.prefs());
        try (var channel = FileChannel.open(state.resolve("instance.lock"), StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            check(lock != null, "seat busy");
            prefs.bind(lock);
            ProcessBuilder plan = BrowserGameManager.gameProcess(layout, command, prefs);
            var argv = new ArrayList<>(plan.command());
            var flags = argv.stream().filter(a -> a.startsWith(PROPERTY)).toList();
            check(flags.equals(List.of(PROPERTY + seat.prefs())), "pref root not exact");
            check(argv.get(argv.size()-2).equals(flags.get(0)) && argv.get(argv.size()-1).equals(layout.mainClass()), "placement");
            String first = argv.get(argv.indexOf("-classpath")+1).split(":", 2)[0];
            check(first.equals(seat.root().resolve("mods/coop/jars/coop-forks.jar").toString()), "Forks order");
            String fingerprint = Control.digest(argv, plan.directory().toPath());
            argv.remove(flags.get(0));
            check(Control.digest(argv, plan.directory().toPath()).equals(seat.baseline()), "other arguments or cwd changed");
            check(System.getProperty("java.util.prefs.userRoot")==null, "bridge changed");
            System.out.println("PLAN " + seat.label() + " " + phase + " count=1 match=true forksFirst=true cwd=true remainder=true " + fingerprint);
            // Never start plan. Only the single checked property is reused by this small Java 17 process.
            Path testClasses = Path.of(Marker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            var child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    flags.get(0), "-cp", testClasses.toString(), Marker.class.getName(), seat.prefs().toString(), phase, seat.label());
            int status = child.inheritIO().start().waitFor();
            System.out.println("CHILD " + seat.label() + " " + phase + " exit=" + status);
            check(status==0, "probe failed");
            check(Files.isDirectory(seat.prefs().resolve(".java/.userPrefs"), LinkOption.NOFOLLOW_LINKS), "wrong root level");
            check(Files.notExists(state.resolve(".java")), "store in launcher state");
            check(BrowserDataDirectory.prepare(state.toString(),seat.home(),seat.payload()).equals(state),"state reopen");
        }
        if (phase.equals("read")) {
            List<String> conflict = new ArrayList<>(command);
            conflict.add(1, PROPERTY + seat.prefs());
            refused(seat.label()+" duplicate property", () -> BrowserGameManager.gameProcess(layout, conflict, prefs));
        }
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]).toRealPath();
        check(out.startsWith("/workspace") && Files.isRegularFile(out.resolve("test-only.flag")), "test directory");
        Seat h = new Seat("H",out.resolve("H"),Path.of(args[1]),out.resolve("prefs H 房主"),args[3]);
        Seat a = new Seat("A",out.resolve("A"),Path.of(args[2]),out.resolve("prefs A 客机"),args[4]);
        for (Seat s : List.of(h,a)) check(Files.isDirectory(s.prefs(),LinkOption.NOFOLLOW_LINKS),"missing dedicated root");
        for (Seat s : List.of(h,a)) round(s,"write");
        for (Seat s : List.of(a,h)) round(s,"read");
        refused("H using A", () -> h.inspect(a.prefs()));
        refused("A using H", () -> a.inspect(h.prefs()));
        refused("A using H state", () -> BrowserDataDirectory.prepare(h.state().toString(),a.home(),a.payload()));
        refused("wrong game selection", () -> BrowserGameManager.gameProcess(a.layout(), Control.plan(a.layout()), h.inspect(h.prefs())));
        refused("missing state flag", () -> BrowserGamePreferences.request(new String[]{OPTION,h.prefs().toString()}));
        refused("repeated option", () -> BrowserGamePreferences.request(new String[]{"--data-dir",h.state().toString(),OPTION,"x",OPTION,"y"}));
        refused("state as prefs", () -> h.inspect(h.state()));
        refused("relative path", () -> h.requested(Path.of("relative")));
        refused("outside workspace", () -> h.requested(Path.of("/tmp")));
        refused("noncanonical path", () -> h.requested(out.resolve("H/../A")));
        refused("inside game", () -> h.inspect(h.home()));
        refused("nested Java store", () -> h.requested(h.prefs().resolve(".java/.userPrefs")));
        refused("missing root", () -> h.inspect(out.resolve("absent")));
        refused("file in place of root", () -> h.inspect(out.resolve("test-only.flag")));
        Path other = Files.createTempDirectory(out, "unrelated");
        Files.createFile(other.resolve("unrelated"));
        refused("unrelated directory", () -> h.inspect(other));
        Path blank = Files.createTempDirectory(out, "blank");
        refused("state switching to an unclaimed root", () -> h.inspect(blank));
        check(Files.notExists(blank.resolve(".coop-game-prefs")), "refusal claimed a root");
        Path alias = Files.createSymbolicLink(out.resolve("alias"), blank);
        refused("link", () -> h.inspect(alias));
        // Only blank, disposable fixtures are used below. Do not move or alter either Java store.
        Path otherState = Path.of(args[1] + "-binding-check");
        Seat temp = new Seat("test", h.root(), otherState, blank, h.baseline());
        BrowserDataDirectory.prepare(otherState.toString(),temp.home(),temp.payload());
        Path instance = otherState.resolve("instance.json");
        var local = new org.json.JSONObject().put("home",temp.home().toString()).put("payload",temp.payload().toString())
                .put("localGamePrefs",true);
        Files.writeString(instance, local.toString(), StandardOpenOption.CREATE_NEW);
        BrowserDataDirectory.recheck(otherState,temp.home(),temp.payload());
        check(BrowserDataDirectory.instanceMarker(instance).optBoolean("localGamePrefs"),"local mode");
        Files.writeString(instance, local.put("home",a.home().toString()).toString());
        refused("different installation marker", () -> BrowserDataDirectory.recheck(otherState,temp.home(),temp.payload()));
        Files.writeString(instance, local.put("home",temp.home().toString()).toString());
        Path replaced = Files.createTempDirectory(out,"replace");
        var empty = temp.inspect(blank);
        var bound = temp.inspect(replaced);
        try (var channel = FileChannel.open(otherState.resolve("instance.lock"), StandardOpenOption.CREATE_NEW,
                     StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            check(lock!=null, "temporary seat busy");
            Files.createSymbolicLink(blank.resolve(".java"), other);
            refused("Java directory replaced before binding", () -> empty.bind(lock));
            check(Files.notExists(blank.resolve(".coop-game-prefs")), "failed check left a binding");
            bound.bind(lock);
            Files.move(replaced,out.resolve("moved"));
            Files.createDirectory(replaced);
            refused("changed root before child", () -> BrowserGameManager.gameProcess(h.layout(), Control.plan(h.layout()),bound));
        }
        Files.writeString(instance, "x".repeat(8193), StandardOpenOption.TRUNCATE_EXISTING);
        refused("oversized local instance marker", () -> BrowserDataDirectory.instanceMarker(instance));
        System.out.println("PASS two seats, four isolated marker JVMs, no game or bridge started");
    }
}

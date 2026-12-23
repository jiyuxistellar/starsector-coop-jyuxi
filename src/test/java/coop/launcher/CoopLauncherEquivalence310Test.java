package coop.launcher;

import java.awt.HeadlessException;
import java.awt.Color;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.swing.*;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static org.junit.jupiter.api.Assertions.*;

/** Validate incomplete-install preflight, then separately exercise config through settings write only.
 * Swing lightweight controls work headlessly. A dialog is an observed HeadlessException, not a
 * simulated YES. The fake game file has no executable bit: no native game/process is launched.
 * The status pane's wall-clock decoration is excluded at capture; its entire business text remains.
 */
class CoopLauncherEquivalence310Test {
    @TestFactory Stream<DynamicTest> launchAndConfigScenarios() {
        var cases = new ArrayList<Scenario>();
        for (boolean host : List.of(true, false)) {
            String role = host ? "host-" : "guest-";
            for (String port : List.of("", "bad", "0", "65536", " 1 ", " 65535 "))
                cases.add(new Scenario(role + "port-" + cases.size(), host, port, "MN-310", "saved-310", ""));
            for (String seed : List.of("", "  ", "a\nb", "MN-310", "MN-9223372036854775808"))
                cases.add(new Scenario(role + "seed-" + cases.size(), host, "7777", seed, "saved-310", ""));
            cases.add(new Scenario(role + "new-confirmation", host, "7777", "MN-310", "", ""));
            cases.add(new Scenario(role + "saved-process-failure", host, "7777", "MN-310", "saved-310", ""));
            cases.add(new Scenario(role + "flags-off", host, "7777", "MN-310", "saved-310", "flags-off"));
            cases.add(new Scenario(role + "bridge-explicit", host, "7777", "MN-310", "saved-310", "bridge-explicit"));
            cases.add(new Scenario(role + "write-failure", host, "7777", "MN-310", "saved-310", "write-failure"));
            cases.add(new Scenario(role + "settings-unreadable", host, "7777", "MN-310", "saved-310", "invalid-settings"));
            cases.add(new Scenario(role + "install-missing", host, "bad", "", "saved-310", "missing-exe"));
            cases.add(new Scenario(role + "no-layout", host, "bad", "", "saved-310", "no-layout"));
        }
        cases.add(new Scenario("guest-empty-address-before-port", false, "bad", "", "saved-310", "empty-address"));
        cases.add(new Scenario("guest-nex-mismatch-before-write", false, "7777", "MN-310", "saved-310", "nex-mismatch"));
        cases.add(new Scenario("guest-nex-valid-saved", false, "7777", "MN-310", "saved-310", "nex-valid"));
        cases.add(new Scenario("guest-nex-valid-new", false, "7777", "MN-310", "", "nex-valid"));
        var tests = new ArrayList<DynamicTest>();
        for (Scenario scenario : cases) tests.add(DynamicTest.dynamicTest(scenario.id, () -> launch(scenario)));
        for (boolean host : List.of(true, false)) for (int variant = 0; variant < 4; variant++) {
            final int n = variant;
            tests.add(DynamicTest.dynamicTest("compose-" + host + "-" + variant, () -> config(host, n)));
        }
        return tests.stream();
    }

    private record Scenario(String id, boolean host, String port, String seed, String campaign, String mode) { }

    private static void launch(Scenario s) throws Exception {
        Path dir = Files.createTempDirectory("coop-launcher-" + s.id + "-").toAbsolutePath();

        var trace = new ArrayList<String>();
        var app = new CoopLauncherApp();
        CoopInstallLayout layout = install(dir, s.mode);
        set(app, "layout", s.mode.equals("no-layout") ? null : layout);
        set(app, "hostSegment", new JToggleButton("host", s.host));
        set(app, "guestSegment", new JToggleButton("guest", !s.host));
        set(app, "hostPortField", new TraceText("hostPort", s.port, trace));
        set(app, "guestPortField", new TraceText("guestPort", s.port, trace));
        set(app, "hostSeedField", new TraceText("hostSeed", s.seed, trace));
        set(app, "guestSeedField", new TraceText("guestSeed", s.seed, trace));
        set(app, "hostPasswordField", new TracePassword("hostPassword", " host-secret ", trace));
        set(app, "guestPasswordField", new TracePassword("guestPassword", " guest-secret ", trace));
        set(app, "guestHostField", new TraceText("guestHost", s.mode.equals("empty-address") ? "  " : " 127.0.0.1 ", trace));
        set(app, "campaignBox", new JComboBox<>(new CoopCampaignPicker.Entry[]{new CoopCampaignPicker.Entry(s.campaign, "campaign", "", s.seed, "small", "old")}));
        set(app, "invitedCampaignId", s.campaign);
        set(app, "guestSectorSizeValue", "small"); set(app, "guestSectorAgeValue", "old");
        set(app, "sectorSizeBox", new JComboBox<>(new String[]{"small"}));
        set(app, "sectorAgeBox", new JComboBox<>(new String[]{"old"}));
        set(app, "portMappingBox", new JComboBox<>(new String[]{"auto"}));
        set(app, "hudCornerBox", new JComboBox<>(new String[]{"top-left"}));
        set(app, "markKeyField", new TraceText("markKey", " M ", trace));
        set(app, "reconnectGraceSpinner", new JSpinner(new SpinnerNumberModel(90, 0, 3600, 1)));
        set(app, "bridgePortSpinner", new JSpinner(new SpinnerNumberModel(0, 0, 65535, 1)));
        set(app, "wiretapSampleSpinner", new JSpinner(new SpinnerNumberModel(5, 1, 65535, 1)));
        set(app, "interactionDelaySpinner", new JSpinner(new SpinnerNumberModel(17, 0, 60000, 1)));
        for (String f : List.of("bridgeEnabledBox", "diagnosticsBox", "wiretapBox", "combatSyncWorkersBox", "frameProfileBox", "fullFidelityBox", "ffDisableBox", "clockDisableBox", "allowGameVersionMismatchBox", "adoptCampaignBox"))
            set(app, f, new JCheckBox(f, !s.mode.equals("flags-off")));
        if (s.mode.equals("bridge-explicit")) ((JSpinner) get(app, "bridgePortSpinner")).setValue(8500);
        set(app, "installSummary", new CoopTheme.StatusLabel("", Color.BLACK));
        set(app, "rowsPanel", new JPanel()); set(app, "showAllButton", new JButton());
        set(app, "launchButton", new JButton("launch"));
        set(app, "statusArea", new TraceArea(trace));
        set(app, "checkGeneration", 7);
        set(app, "checkTimer", new TraceTimer("check", trace));
        set(app, "mappingRenewalTimer", new TraceTimer("mapping", trace));
        if (s.mode.startsWith("nex-")) {
            set(app, "invitedNexWorldgen", "nex-payload");
            String identity = coop.config.CoopNexWorldgenData.identity(s.seed.trim(), "small", "old", s.campaign);
            set(app, "invitedNexIdentity", s.mode.equals("nex-valid") ? identity : "stale-identity");
        }
        Logger logger = Logger.getLogger(CoopLauncherApp.class);
        var appender = new AppenderSkeleton() {
            @Override protected void append(LoggingEvent event) {
                trace.add("log:" + event.getLevel() + ":" + event.getRenderedMessage());
            }
            @Override public void close() { }
            @Override public boolean requiresLayout() { return false; }
        };
        logger.addAppender(appender);
        try {
            trace.clear();
            Throwable failure = null;
            try { call(app, "launch"); } catch (Throwable ex) { failure = ex; }
            assertInstanceOf(HeadlessException.class, failure, "headless dialog is the intended terminal boundary; no native game executes");
            var out = new JSONArray().put(new JSONArray(trace));
            out.put(failure.getClass().getName());
            Path options = layout.coopOptions().toPath();
            out.put(Files.isRegularFile(options) ? Files.readString(options) : Files.isDirectory(options) ? "directory" : "absent");
            out.put(get(app, "checkGeneration")).put(get(app, "checkTimer") == null).put(get(app, "mappingRenewalTimer") == null);
            out.put(get(app, "gameProcess") == null).put(get(app, "gameRunning"));
            if (s.mode.equals("no-layout")) {
                assertNull(get(app,"gameProcess"));assertEquals(7,get(app,"checkGeneration"));
                assertTrue(trace.stream().noneMatch(v->v.startsWith("read:")));
                emit("no-layout/"+s.id,out);return;
            }
            assertTrue(trace.stream().anyMatch(v->v.startsWith("log:WARN:启动被阻止")));
            assertTrue(trace.stream().noneMatch(v->v.startsWith("read:")));
            assertNull(get(app,"gameProcess"));
            assertEquals(7,get(app,"checkGeneration"));
            if (s.mode.equals("missing-exe") || s.mode.equals("invalid-settings")) {
                emit("install-reject/"+s.id,out);
                return;
            }
            for(String missing:List.of("starfarer_obf.jar","data/campaign/abilities.csv","游戏原生库"))
                assertTrue(trace.stream().anyMatch(v->v.contains("[FAIL]")&&v.contains(missing)),missing);
            trace.clear();
            // An empty game tree must not reach handoff. Exercise the isolated configuration
            // stages with the original Swing controls, stopping before any process creation.
            boolean saved=false;
            var owned=new LinkedHashMap<String,String>();
            try {
                for(String method:List.of("collectLaunchConnection","prepareLaunchCampaign","collectLaunchOptions","saveLaunchSettings")){
                    var stage=CoopLauncherApp.class.getDeclaredMethod(method,boolean.class,Map.class);
                    stage.setAccessible(true);
                    Object result=stage.invoke(app,s.host,owned);
                    if(Boolean.FALSE.equals(result))break;
                    if(method.equals("saveLaunchSettings"))saved=Boolean.TRUE.equals(result);
                }
            } catch(InvocationTargetException problem){assertInstanceOf(HeadlessException.class,problem.getCause());}
            out.put(new JSONArray(trace)).put(saved);
            boolean validPort;
            try { int port = Integer.parseInt(s.port.trim()); validPort = port >= 1 && port <= 65535; } catch (NumberFormatException ex) { validPort = false; }
            boolean expectedLaunch = validPort && CoopSeeds.validate(s.seed.replace('\n', ' ').trim()) == null
                    && !s.campaign.isEmpty() && List.of("", "nex-valid", "flags-off", "bridge-explicit").contains(s.mode);
            assertEquals(expectedLaunch,saved,"configuration write boundary");
            if(saved)assertTrue(Files.readString(options).contains("custom-preserved"));
            if (s.mode.equals("write-failure"))
                assertTrue(trace.stream().anyMatch(v -> v.startsWith("status:无法将设置保存至 ")), "exercise the actual save failure exit");
            if (s.mode.equals("nex-mismatch"))
                assertTrue(trace.stream().anyMatch(v -> v.contains("世界设置已改变，请重新解析房主邀请。")));
            if (s.mode.equals("empty-address")) {
                assertTrue(trace.stream().anyMatch(v -> v.contains("请粘贴房主的邀请链接，或手动输入房主地址。")));
                assertFalse(trace.stream().anyMatch(v -> v.startsWith("read:guestPort:")), "address check precedes port reading");
            }
            assertNull(get(app,"gameProcess"));assertEquals(7,get(app,"checkGeneration"));
            emit("launch/" + s.id, out);
        } finally {
            logger.removeAppender(appender);
            java.util.concurrent.ExecutorService worker = (java.util.concurrent.ExecutorService) get(app, "background");
            worker.shutdownNow();
            remove(dir);
        }
    }

    private static CoopInstallLayout install(Path root, String mode) throws Exception {
        CoopInstallLayout l = CoopInstallLayout.ofInstallRoot(root.toFile());
        Files.createDirectories(l.starsectorCore().toPath()); Files.createDirectories(l.javaw().toPath().getParent());
        if (!mode.equals("missing-exe")) Files.writeString(l.starsectorExe().toPath(), "not an executable");
        Files.writeString(l.javaw().toPath(), "not an executable");
        Files.createDirectories(l.coopJar().toPath().getParent());
        Manifest manifest = new Manifest(); manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Implementation-Version", "eq-310");
        manifest.getMainAttributes().putValue("Coop-Git-Commit", "fixed-310");
        for (File jar : List.of(l.coopJar(), l.forksJar())) try (var stream = new JarOutputStream(Files.newOutputStream(jar.toPath()), manifest)) { }
        Files.writeString(l.vmparams().toPath(), "-Xmx1g -classpath ../mods/coop/jars/coop-forks.jar;starfarer.api.jar");
        Files.writeString(l.enabledMods().toPath(), "{\"enabledMods\":[\"coop\"]}");
        Files.writeString(l.modInfo().toPath(), "{\"version\":\"eq-310\",\"gameVersion\":\"0.98a-RC8\"}");
        Files.createDirectories(l.coopOptions().toPath().getParent());
        if (mode.equals("write-failure")) {
            Files.delete(l.coopOptions().toPath().getParent());
            Files.writeString(l.coopOptions().toPath().getParent(), "not a directory: deterministic pre-temp write failure");
        } else Files.writeString(l.coopOptions().toPath(), mode.equals("invalid-settings") ? "broken {" : "{\"custom-preserved\":17,\"coop.adoptCampaignId\":\"true\"}");
        return l;
    }

    private static void config(boolean host, int variant) throws Exception {
        String existing = switch (variant) {
            case 0 -> "{}";
            case 1 -> "{\"custom\":true,\"object\":{\"nested\":3},\"array\":[1,2],\"nil\":null,\"coop.password\":\"old\"}";
            case 2 -> "{\"coop.hostPort\":7777,\"coop.connectHost\":\"old-host\",\"coop.debug.wiretap\":true}";
            default -> "broken {";
        };
        CoopLauncherConfig c = CoopLauncherConfig.parse(existing);
        var owned = new LinkedHashMap<String,String>();
        owned.put(CoopLauncherConfig.HOST_PORT, " 7777 "); owned.put(CoopLauncherConfig.CONNECT_HOST, " new-host "); owned.put(CoopLauncherConfig.CONNECT_PORT, " 7778 ");
        owned.put(CoopLauncherConfig.PASSWORD, variant % 2 == 0 ? "   " : " secret ");
        owned.put(CoopLauncherConfig.NEW_GAME_SEED, " MN-310 ");
        owned.put(CoopLauncherConfig.DEBUG_DIAGNOSTICS, " true ");
        var out = new JSONArray().put(c.fileExisted()).put(c.readError() == null ? JSONObject.NULL : c.readError()).put(new JSONArray(c.keys()));
        out.put(c.compose(host, owned));
        emit("config/" + host + "-" + variant, out);
    }

    private static void emit(String id, JSONArray value) {
        System.out.println("COOP_EQUIVALENCE launcher/" + id + " " + Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private static void set(Object value, String field, Object content) throws Exception {
        Field f = CoopLauncherApp.class.getDeclaredField(field); f.setAccessible(true); f.set(value, content);
    }
    private static Object get(Object value, String field) throws Exception {
        Field f = CoopLauncherApp.class.getDeclaredField(field); f.setAccessible(true); return f.get(value);
    }
    private static Object call(Object value, String method) throws Throwable {
        Method m = CoopLauncherApp.class.getDeclaredMethod(method); m.setAccessible(true);
        try { return m.invoke(value); } catch (InvocationTargetException ex) { throw ex.getCause(); }
    }
    private static void remove(Path path) throws Exception {
        if (!Files.exists(path)) return;
        try (var paths = Files.walk(path)) { for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p); }
    }
    private static final class TraceText extends JTextField {
        final String label; final List<String> trace;
        TraceText(String label, String text, List<String> trace) { super(text); this.label=label; this.trace=trace; }
        @Override public String getText() { String v=super.getText(); if(trace!=null)trace.add("read:"+label+":"+v); return v; }
    }
    private static final class TracePassword extends JPasswordField {
        final String label; final List<String> trace;
        TracePassword(String label, String text, List<String> trace) { super(text); this.label=label; this.trace=trace; }
        @Override public char[] getPassword() { char[] v=super.getPassword(); if(trace!=null)trace.add("read:"+label+":"+new String(v)); return v; }
    }
    private static final class TraceArea extends JTextArea {
        final List<String> trace;
        TraceArea(List<String> trace) { this.trace=trace; }
        @Override public void append(String value) { trace.add("status:"+value.substring(10)); }
    }
    private static final class TraceTimer extends javax.swing.Timer {
        final String label; final List<String> trace;
        TraceTimer(String label, List<String> trace) { super(1000, null); this.label=label; this.trace=trace; }
        @Override public void stop() { trace.add("timer-stop:"+label); super.stop(); }
    }
}

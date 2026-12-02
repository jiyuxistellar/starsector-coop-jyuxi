package coop.launcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real local HTTP contracts with an injected business port; no native game is started. */
public final class BrowserGameOperationsTest {
    private static int assertions;

    private static void check(boolean ok, String reason) {
        assertions++;
        if (!ok) throw new AssertionError(reason);
    }

    private record Session(String cookie, String csrf) { }
    private record Response(int status, Map<String,String> headers, byte[] body) {
        JSONObject json() throws Exception { return new JSONObject(new String(body, StandardCharsets.UTF_8)); }
    }

    private static final class RecordingGames implements BrowserGameOperations {
        private final Path game;
        private final Path report;
        private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean failLaunch;
        private volatile boolean consentSeenAtLaunch;
        private volatile CountDownLatch installEntered;
        private volatile CountDownLatch installRelease;

        RecordingGames(Path game, Path report) { this.game = game; this.report = report; }
        private void record(String call) { calls.add(call); }
        int count(String call) { synchronized(calls) { return Collections.frequency(calls, call); } }
        int total() { return calls.size(); }

        public JSONObject progress() throws Exception {
            record("progress");
            return new JSONObject().put("message", "recording-install-progress").put("percent", 25);
        }
        public JSONObject status() throws Exception {
            record("status");
            return new JSONObject().put("root", game.toString()).put("gameDetected", true)
                    .put("preview", false).put("gameVersion", "0.98a-RC8").put("coopVersion", "port-fixture")
                    .put("process", new JSONObject().put("running", false));
        }
        public JSONObject verify() throws Exception {
            record("verify");
            return new JSONObject().put("source", "recording-verify").put("canLaunch", false);
        }
        public JSONObject logs(int maxLines) throws Exception {
            record("logs:" + maxLines);
            return new JSONObject().put("lines", new JSONArray().put("recording-log-line"));
        }
        public JSONObject roomStatus() throws Exception {
            record("roomStatus");
            return new JSONObject().put("verified", false).put("players", JSONObject.NULL)
                    .put("connectionStatus", "UNKNOWN").put("role", "UNKNOWN");
        }
        public JSONObject detect(String path) throws Exception {
            record("detect:" + path);
            return new JSONObject().put("source", "recording-detect").put("root", game.toString());
        }
        public JSONObject install(boolean includeOptional) throws Exception {
            record("install:" + includeOptional);
            CountDownLatch entered = installEntered, release = installRelease;
            if (entered != null && release != null) {
                entered.countDown();
                if (!release.await(8, TimeUnit.SECONDS)) throw new IOException("recording-install-wait-timeout");
            }
            return new JSONObject().put("source", "recording-install").put("includeOptional", includeOptional);
        }
        public JSONObject rollback() throws Exception {
            record("rollback");
            return new JSONObject().put("source", "recording-rollback");
        }
        public JSONObject launch() throws Exception {
            record("launch");
            Path options = game.resolve("saves/common/coop_options.json.data");
            consentSeenAtLaunch = new JSONObject(Files.readString(options))
                    .optBoolean(CoopLauncherConfig.ADOPT_CAMPAIGN_ID, false);
            if (failLaunch) throw new IOException("recording-launch-failure");
            // An absent PID prevents attaching any native process to this business-port fixture.
            return new JSONObject().put("source", "recording-launch").put("started", true)
                    .put("startedPid", Long.MAX_VALUE);
        }
        public JSONObject openLogFolder() throws Exception {
            record("openLogFolder");
            return new JSONObject().put("source", "recording-open-folder");
        }
        public JSONObject exportLogs(boolean includeSave) throws Exception {
            record("exportLogs:" + includeSave);
            return new JSONObject().put("path", report.toString()).put("source", "recording-report");
        }
    }

    private static final class LocalBridge implements AutoCloseable {
        private final BrowserBridge bridge;
        private final Thread server;
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final URI origin;

        LocalBridge(Path temp, RecordingGames games) throws Exception {
            Path payload = Files.createDirectories(temp.resolve("payload"));
            Path web = Files.createDirectories(temp.resolve("web"));
            Files.writeString(web.resolve("index.html"), "<!doctype html><html><head></head><body>port contract</body></html>");
            bridge = new BrowserBridge(payload, temp.resolve("state"), web, 0, games);
            origin = URI.create(bridge.url());
            server = new Thread(() -> {
                try { bridge.serve(); }
                catch(Throwable error) { failure.set(error); }
            }, "browser-game-operations-test");
            server.start();
        }

        Response request(String method, String path, JSONObject body, Session session) throws Exception {
            byte[] bytes = body == null ? new byte[0] : body.toString().getBytes(StandardCharsets.UTF_8);
            StringBuilder request = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: "
                    + origin.getRawAuthority() + "\r\nOrigin: " + origin + "\r\nConnection: close\r\n");
            if (session != null) request.append("Cookie: ").append(session.cookie()).append("\r\n")
                    .append("X-Coop-CSRF: ").append(session.csrf()).append("\r\n");
            if (body != null) request.append("Content-Type: application/json\r\nContent-Length: ")
                    .append(bytes.length).append("\r\n");
            request.append("\r\n");
            byte[] response;
            try (Socket socket = new Socket(origin.getHost(), origin.getPort())) {
                socket.setSoTimeout(10_000);
                socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(bytes);
                socket.getOutputStream().flush();
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                socket.getInputStream().transferTo(output);
                response = output.toByteArray();
            }
            int divider = -1;
            for (int i = 0; i + 3 < response.length; i++) {
                if (response[i] == '\r' && response[i+1] == '\n' && response[i+2] == '\r' && response[i+3] == '\n') {
                    divider = i; break;
                }
            }
            if (divider < 0) throw new IOException("HTTP response has no header boundary");
            String[] lines = new String(response, 0, divider, StandardCharsets.US_ASCII).split("\r\n");
            Map<String,String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                headers.put(lines[i].substring(0, colon).toLowerCase(java.util.Locale.ROOT), lines[i].substring(colon+1).trim());
            }
            return new Response(Integer.parseInt(lines[0].split(" ")[1]), headers,
                    java.util.Arrays.copyOfRange(response, divider + 4, response.length));
        }

        Session pair() throws Exception {
            Response page = request("GET", "/", null, null);
            Matcher matcher = Pattern.compile("name=\"coop-local-pairing\" content=\"([^\"]+)\"")
                    .matcher(new String(page.body(), StandardCharsets.UTF_8));
            if (!matcher.find()) throw new AssertionError("same-origin page did not contain its local handoff");
            Response paired = request("POST", "/api/v1/session", new JSONObject().put("code", matcher.group(1)), null);
            if (paired.status() != 200) throw new AssertionError("local handoff did not establish session");
            return new Session(paired.headers().get("set-cookie").split(";", 2)[0], paired.json().getString("csrf"));
        }

        public void close() throws Exception {
            bridge.close(); server.join(5_000);
            check(!server.isAlive(), "closing transport stops its accept loop");
            check(failure.get() == null, "closing transport produces no accept-loop failure");
        }
    }

    private static void unauthenticatedRequestDoesNotCallPort(LocalBridge bridge, RecordingGames games) throws Exception {
        int before = games.total();
        check(bridge.request("GET", "/api/v1/game/verify", null, null).status() == 401,
                "unauthenticated business endpoint is rejected");
        check(games.total() == before, "rejected unauthenticated request never reaches the business port");
    }

    private static void routesUseInjectedOperations(LocalBridge bridge, RecordingGames games, Session session) throws Exception {
        Response verified = bridge.request("GET", "/api/v1/game/verify", null, session);
        check(verified.status() == 200 && verified.json().getString("source").equals("recording-verify"),
                "verification uses the injected implementation");
        check(games.count("verify") == 1, "verification invokes the port once");
        Response logs = bridge.request("GET", "/api/v1/logs", null, session);
        check(logs.status() == 200 && logs.json().getJSONArray("lines").getString(0).equals("recording-log-line"),
                "log response uses the injected implementation");
        check(games.count("logs:250") == 1, "transport passes its bounded log tail request");
        Response room = bridge.request("GET", "/api/v1/room/status", null, session);
        check(room.status() == 200 && !room.json().getBoolean("verified") && room.json().isNull("players"),
                "unobserved port response never invents online player count");
        check(!room.json().getString("status").isBlank(), "transport adds display text to the room observation");
        String supplied = "  \"" + games.game + "\"  ";
        Response detected = bridge.request("POST", "/api/v1/game/detect", new JSONObject().put("path", supplied), session);
        check(detected.status() == 200 && detected.json().getString("root").equals(games.game.toString()),
                "detection returns the business implementation's canonical root");
        check(games.count("detect:" + supplied) == 1, "transport leaves path interpretation to the game port");
        Response config = bridge.request("GET", "/api/v1/room/config", null, session);
        check(config.status() == 200 && !config.json().getBoolean("preview"),
                "room configuration receives the canonical detected game root");
    }

    private static void mutationsRequireConfirmation(LocalBridge bridge, RecordingGames games, Session session) throws Exception {
        for (String endpoint : List.of("install", "repair", "rollback", "launch")) {
            int before = endpoint.equals("repair") ? games.count("install:false") : games.count(endpoint.equals("install") ? "install:false" : endpoint);
            Response response = bridge.request("POST", "/api/v1/game/" + endpoint, new JSONObject(), session);
            check(response.status() == 409, endpoint + " requires explicit confirmation");
            int after = endpoint.equals("repair") ? games.count("install:false") : games.count(endpoint.equals("install") ? "install:false" : endpoint);
            check(before == after, endpoint + " rejection performs no business mutation");
        }
        Response installed = bridge.request("POST", "/api/v1/game/install",
                new JSONObject().put("confirm", true).put("includeOptional", true), session);
        check(installed.status() == 200 && installed.json().getBoolean("includeOptional"), "install forwards optional dependency choice");
        check(games.count("install:true") == 1, "confirmed install invokes the port once");
        Response repaired = bridge.request("POST", "/api/v1/game/repair", new JSONObject().put("confirm", true), session);
        check(repaired.status() == 200 && !repaired.json().getBoolean("includeOptional"), "repair keeps the same installation contract");
        check(games.count("install:false") == 1, "confirmed repair delegates to install without optional dependencies");
        Response rolledBack = bridge.request("POST", "/api/v1/game/rollback", new JSONObject().put("confirm", true), session);
        check(rolledBack.status() == 200 && games.count("rollback") == 1, "confirmed rollback delegates once");
        int folders = games.count("openLogFolder");
        check(bridge.request("POST", "/api/v1/logs/open-folder", new JSONObject(), session).status() == 409,
                "opening a native folder still requires confirmation");
        check(games.count("openLogFolder") == folders, "unconfirmed folder operation never reaches native implementation");
        check(bridge.request("POST", "/api/v1/logs/open-folder", new JSONObject().put("confirm", true), session).status() == 200
                && games.count("openLogFolder") == folders + 1, "confirmed folder operation uses the port");
    }

    private static void launchFailureClearsConsent(LocalBridge bridge, RecordingGames games, Session session) throws Exception {
        JSONObject wanted = new JSONObject().put("confirm", true).put("role", "guest").put("host", "127.0.0.1")
                .put("port", 7777).put("seed", "MN-42").put("campaignId", "recording-campaign").put("adoptCampaign", true);
        check(bridge.request("POST", "/api/v1/room/config", wanted, session).status() == 200, "guest one-time consent can be prepared");
        games.failLaunch = true;
        Response failed = bridge.request("POST", "/api/v1/game/launch", new JSONObject().put("confirm", true), session);
        check(failed.status() == 409 && failed.json().getString("error").equals("recording-launch-failure"),
                "launch failure is returned without replacing its business error");
        check(games.count("launch") == 1 && games.consentSeenAtLaunch, "room launch preparation occurs before the injected launch call");
        JSONObject options = new JSONObject(Files.readString(games.game.resolve("saves/common/coop_options.json.data")));
        check(!options.has(CoopLauncherConfig.ADOPT_CAMPAIGN_ID), "failed injected launch clears one-time disk consent");
        check(!bridge.request("GET", "/api/v1/room/config", null, session).json().getBoolean("adoptCampaign"),
                "failed injected launch clears in-memory consent too");
        games.failLaunch = false;
        Response started = bridge.request("POST", "/api/v1/game/launch", new JSONObject().put("confirm", true), session);
        check(started.status() == 200 && started.json().getBoolean("started") && games.count("launch") == 2,
                "successful business response passes through without the transport starting a process");
    }

    private static void exportsRemainSessionScoped(LocalBridge bridge, RecordingGames games, Session session) throws Exception {
        check(bridge.request("POST", "/api/v1/logs/export", new JSONObject(), session).status() == 409,
                "diagnostic export requires confirmation");
        check(games.count("exportLogs:true") == 0, "unconfirmed export does not collect saves");
        Response result = bridge.request("POST", "/api/v1/logs/export",
                new JSONObject().put("confirm", true).put("includeSave", true), session);
        check(result.status() == 200 && games.count("exportLogs:true") == 1, "confirmed export forwards save inclusion choice");
        check(!result.json().has("path") && result.json().getString("localPath").equals(games.report.toString())
                        && result.json().getBoolean("saved"),
                "authenticated export explicitly exposes its saved local path while the private adapter field is removed");
        String download = result.json().getString("download");
        Response downloaded = bridge.request("GET", download, null, session);
        check(downloaded.status() == 200 && java.util.Arrays.equals(downloaded.body(), Files.readAllBytes(games.report)),
                "originating session downloads the exact exported report");
        check(bridge.request("GET", download, null, null).status() == 401, "unauthenticated report download is denied");
        Session other = bridge.pair();
        check(bridge.request("GET", download, null, other).status() == 404, "a second local session cannot claim another session's download");
    }

    private static void progressUsesThePortDuringInstall(LocalBridge bridge, RecordingGames games, Session session) throws Exception {
        games.installEntered = new CountDownLatch(1); games.installRelease = new CountDownLatch(1);
        ExecutorService request = Executors.newSingleThreadExecutor();
        try {
            Future<Response> installing = request.submit(() -> bridge.request("POST", "/api/v1/game/install",
                    new JSONObject().put("confirm", true), session));
            check(games.installEntered.await(5, TimeUnit.SECONDS), "injected install starts without blocking all HTTP workers");
            Response progress = bridge.request("GET", "/api/v1/status", null, session);
            check(progress.status() == 200 && progress.json().getBoolean("snapshotDuringOperation"),
                    "status remains available while the business operation is in progress");
            check(progress.json().getJSONObject("progress").getString("message").equals("recording-install-progress")
                    && games.count("progress") == 1, "in-progress response obtains progress through the business port");
            games.installRelease.countDown();
            check(installing.get(5, TimeUnit.SECONDS).status() == 200, "business operation finishes after release");
            check(!bridge.request("GET", "/api/v1/status", null, session).json().optBoolean("snapshotDuringOperation"),
                    "transport clears its operation state after completion");
        } finally {
            games.installRelease.countDown(); games.installEntered = null; games.installRelease = null;
            request.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("coop-game-port-http-");
        try {
            Path game = Files.createDirectories(temp.resolve("game"));
            Path report = temp.resolve("fixture-report.zip");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(report))) {
                zip.putNextEntry(new ZipEntry("fixture.txt"));
                zip.write("business-port-fixture".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
            RecordingGames games = new RecordingGames(game, report);
            LocalBridge bridge = new LocalBridge(temp, games);
            int beforeClose;
            try {
                unauthenticatedRequestDoesNotCallPort(bridge, games);
                Session session = bridge.pair();
                routesUseInjectedOperations(bridge, games, session);
                mutationsRequireConfirmation(bridge, games, session);
                launchFailureClearsConsent(bridge, games, session);
                exportsRemainSessionScoped(bridge, games, session);
                progressUsesThePortDuringInstall(bridge, games, session);
                beforeClose = games.total();
            } finally { bridge.close(); }
            check(games.total() == beforeClose, "transport shutdown does not invoke or own game-management lifecycle");
        } finally {
            try (var paths = Files.walk(temp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS " + assertions + " assertions (real local HTTP with injected game operations; no game process)");
    }
}

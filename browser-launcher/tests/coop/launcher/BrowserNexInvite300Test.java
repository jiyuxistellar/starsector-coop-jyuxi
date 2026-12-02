package coop.launcher;

import coop.config.CoopNexWorldgenData;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real export/config files and invitation adapters, without launching game or tunnel processes. */
public final class BrowserNexInvite300Test {
    private static final String SEED = "MN-300";
    private static final String CAMPAIGN = "nex-campaign-300";
    private static final String STEAM_HOST = "76561198000000001";
    private static int assertions;

    @FunctionalInterface
    interface CheckedAction {
        void run() throws Exception;
    }

    private static void check(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }

    private static void refused(CheckedAction action, String message) throws Exception {
        assertions++;
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static String profile() {
        Map<String,Object> fields = new LinkedHashMap<>();
        for (String key : CoopNexWorldgenData.FIELDS) fields.put(key, 0L);
        fields.put("numSystems", 16L);
        fields.put("numPlanets", 36L);
        fields.put("numStations", 12L);
        fields.put("maxPlanetsPerSystem", 3L);
        fields.put("maxMarketsPerSystem", 4L);
        fields.put("randomColoniesMaxSize", 4L);
        fields.put("factions", Map.of("hegemony", 1L, "pirates", 1L, "tritachyon", 0L));
        fields.put("corvusMode", 1L);
        fields.put("startRelationsMode", "DEFAULT");
        fields.put("homeworldPickMode", "ANY");
        fields.put("homeworldAllowNeighbors", 1L);
        fields.put("prismMarketPresent", 1L);
        fields.put("randomAntiochEnabled", 1L);
        fields.put("useFactionWeights", 1L);
        fields.put("startScenario", "<unset>");
        Map<String,Object> quests = Map.of("galatia", Map.of("intro", 1L, "academy", 0L));
        return new CoopNexWorldgenData(fields, quests, true).encode();
    }

    private static JSONObject hostRequest(String seed, String campaign) throws Exception {
        return new JSONObject().put("role", "host").put("host", "host.example.net")
                .put("port", 7777).put("seed", seed).put("sectorSize", "normal")
                .put("starAge", "mixed").put("campaignId", campaign);
    }

    private static void writeExport(Path root, String seed, String campaign, String profile) throws Exception {
        JSONObject value = new JSONObject().put("seed", seed).put("campaignId", campaign)
                .put("sectorSize", "normal").put("starAge", "mixed").put("profile", profile);
        value.put("publishedAtMillis",1000L);
        Files.writeString(root.resolve("saves/common/coop_nex_worldgen.json.data"), value.toString());
    }

    private static void writeIndex(Path root) throws Exception {
        Files.createDirectories(root.resolve("saves/host-save"));
        JSONObject row = new JSONObject().put("campaignId", CAMPAIGN).put("saveDirName", "host-save")
                .put("characterName", "Host").put("level", 1).put("gameDateTimestamp", 100L)
                .put("savedAtMillis", 1000L).put("role", "HOST").put("seedString", SEED)
                .put("sectorSize", "normal").put("sectorAge", "mixed");
        JSONObject index = new JSONObject().put("version", 1).put("saves", new JSONArray().put(row));
        Files.writeString(root.resolve("saves/common/coop_saves.json.data"), index.toString());
    }

    private static CoopInvite decoded(JSONObject result) throws Exception {
        CoopInvite.Parsed parsed = CoopInvite.parse(result.getString("invite"));
        check(parsed.ok(), "ordinary invitation parses successfully");
        return parsed.invite();
    }

    private static void directAndPersistence(Path host, Path guest, String profile) throws Exception {
        try (BrowserRoomService hostRoom = new BrowserRoomService();
             BrowserRoomService guestRoom = new BrowserRoomService()) {
            hostRoom.setGameRoot(host);
            guestRoom.setGameRoot(guest);
            AtomicBoolean running = new AtomicBoolean(false);
            hostRoom.setGameRunningSupplier(running::get);
            hostRoom.setGameStartSupplier(()->500L);
            writeExport(host, SEED, "", profile);
            check(decoded(hostRoom.invite(hostRequest(SEED, ""))).nexWorldgen().isEmpty(),
                    "stopped game cannot lend an unbound previous campaign export");

            running.set(true);
            hostRoom.setGameStartSupplier(()->2000L);
            check(decoded(hostRoom.invite(hostRequest(SEED, ""))).nexWorldgen().isEmpty(),
                    "new same-seed process at the main menu cannot borrow the previous process export");
            hostRoom.setGameStartSupplier(()->500L);
            check(decoded(hostRoom.invite(hostRequest("MN-301", ""))).nexWorldgen().isEmpty(),
                    "running game export is not attached to an invitation for a different seed");
            check(decoded(hostRoom.invite(hostRequest(SEED, "").put("sectorSize", "small"))).nexWorldgen().isEmpty(),
                    "running game export is not attached to a different sector size");
            check(decoded(hostRoom.invite(hostRequest(SEED, "").put("starAge", "old"))).nexWorldgen().isEmpty(),
                    "running game export is not attached to a different sector age");

            JSONObject invitation = hostRoom.invite(hostRequest(SEED, ""));
            check(decoded(invitation).nexWorldgen().equals(profile),
                    "matching live world export reaches the actual invitation record");
            check(invitation.getString("invite").contains("nex=" + profile),
                    "ordinary invitation carries the bounded Base64url profile");
            JSONObject parsed = guestRoom.parse(new JSONObject().put("invite", invitation.getString("invite")));
            check(parsed.getString("nexWorldgen").equals(profile),
                    "browser invitation parser returns the same shared settings and quest selections");
            check(parsed.getString("role").equals("guest"), "invitation remains a guest configuration");
            check(guestRoom.config().getString("nexWorldgen").isEmpty(),
                    "parsing alone does not overwrite the guest's saved launch configuration");
            JSONObject saved = guestRoom.save(new JSONObject(parsed.toString()).put("confirm", true));
            check(saved.getString("nexWorldgen").equals(profile), "confirmed save retains the parsed profile");
            Path options = guest.resolve("saves/common/coop_options.json.data");
            JSONObject onDisk = new JSONObject(Files.readString(options));
            check(onDisk.getString(CoopNexWorldgenData.OPTION).equals(profile),
                    "actual startup options file contains the profile for the game to consume");
            check(onDisk.getString("unowned").equals("retained"), "profile save preserves unrelated settings");

            try (BrowserRoomService restarted = new BrowserRoomService()) {
                restarted.setGameRoot(guest);
                check(restarted.config().getString("nexWorldgen").equals(profile),
                        "profile survives the browser service restarting");
            }

            String before = Files.readString(options);
            refused(() -> guestRoom.save(new JSONObject(guestRoom.config().toString())
                            .put("seed", "MN-302").put("confirm", true)),
                    "editing the seed cannot silently reuse a profile bound to the original invitation");
            check(Files.readString(options).equals(before), "refused stale configuration leaves the saved file intact");

            String legacy = CoopInvite.format("host.example.net", 7777, SEED, "", "normal", "mixed", "");
            JSONObject clean = guestRoom.parse(new JSONObject().put("invite", legacy));
            check(clean.getString("nexWorldgen").isEmpty(),
                    "parsing an invitation without a profile clears the old parsed profile");
            guestRoom.save(new JSONObject(clean.toString()).put("confirm", true));
            check(guestRoom.config().getString("nexWorldgen").isEmpty(),
                    "saving the new legacy invitation clears the previously saved profile");
            check(!new JSONObject(Files.readString(options)).has(CoopNexWorldgenData.OPTION),
                    "cleared profile is removed from actual startup options");
        }
    }

    private static void selectedCampaign(Path host, String profile) throws Exception {
        writeIndex(host);
        try (BrowserRoomService room = new BrowserRoomService()) {
            room.setGameRoot(host);
            writeExport(host, SEED, CAMPAIGN, profile);
            check(decoded(room.invite(hostRequest(SEED, CAMPAIGN))).nexWorldgen().equals(profile),
                    "exact selected campaign can reuse its recorded export while the game is stopped");
            writeExport(host, SEED, "different-campaign", profile);
            check(decoded(room.invite(hostRequest(SEED, CAMPAIGN))).nexWorldgen().isEmpty(),
                    "matching seed does not borrow another campaign's exported settings");
            writeExport(host, "MN-303", CAMPAIGN, profile);
            check(decoded(room.invite(hostRequest(SEED, CAMPAIGN))).nexWorldgen().isEmpty(),
                    "selected campaign export must also match the index-pinned seed");
            writeExport(host, SEED, "", profile);
            check(decoded(room.invite(hostRequest(SEED, CAMPAIGN))).nexWorldgen().isEmpty(),
                    "unbound previous export cannot stand in for a named saved campaign");
        }
    }

    private static void transportParsers(String profile) throws Exception {
        String ordinary = CoopInvite.format(STEAM_HOST, 7777, SEED, "secret", "normal", "mixed", "", profile);
        CoopInvite.Parsed decoded = CoopInvite.parse(ordinary);
        check(decoded.ok() && decoded.invite().nexWorldgen().equals(profile),
                "extended ordinary formatter round-trips the exported profile");
        CoopInvite oldRecord = new CoopInvite("host.example.net", 7777, SEED, "", "normal", "mixed", "");
        check(oldRecord.nexWorldgen().isEmpty(), "existing seven-component invitation constructor remains usable");
        try (BrowserRoomService rooms = new BrowserRoomService()) {
            String steamJson = new JSONObject().put("version", 1).put("invite", ordinary)
                    .put("peer", STEAM_HOST).put("roomKey", "ab".repeat(32)).toString();
            String steam = "coopsteam://" + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(steamJson.getBytes(StandardCharsets.UTF_8));
            JSONObject steamParsed = BrowserSteamService.parse(new JSONObject().put("invite", steam), rooms);
            check(steamParsed.getString("nexWorldgen").equals(profile), "Steam wrapper preserves the shared profile");
            check(steamParsed.getString("connectionMode").equals("steam"), "Steam wrapper retains its transport selection");

            String sakuraJson = new JSONObject().put("version", 1).put("invite", ordinary).toString();
            String sakura = "coopsakura://" + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(sakuraJson.getBytes(StandardCharsets.UTF_8));
            JSONObject sakuraParsed = BrowserSakuraService.parse(new JSONObject().put("invite", sakura), rooms);
            check(sakuraParsed.getString("nexWorldgen").equals(profile), "Sakura wrapper preserves the shared profile");
            check(sakuraParsed.getString("connectionMode").equals("sakura"), "Sakura wrapper retains its transport selection");
        }
    }

    public static void main(String[] ignored) throws Exception {
        Path temporary = Files.createTempDirectory("coop-nex-invite300-");
        try {
            Path host = temporary.resolve("host"), guest = temporary.resolve("guest");
            Files.createDirectories(host.resolve("saves/common"));
            Files.createDirectories(guest.resolve("saves/common"));
            Files.writeString(guest.resolve("saves/common/coop_options.json.data"), "{\"unowned\":\"retained\"}");
            String profile = profile();
            directAndPersistence(host, guest, profile);
            selectedCampaign(host, profile);
            transportParsers(profile);
        } finally {
            try (var paths = Files.walk(temporary)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS " + assertions + " assertions (Nex exports, invitations and startup files; native multiplayer unverified)");
    }
}

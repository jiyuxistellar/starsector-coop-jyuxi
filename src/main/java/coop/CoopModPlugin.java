package coop;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.Global;
import com.thoughtworks.xstream.XStream;
import coop.campaign.CoopAllyToggleAbility;
import coop.compat.CoopNexerelinCompat;
import coop.compat.CoopFleetInteractionCampaignPlugin;
import coop.campaign.CoopStoryChainGate;
import coop.fleet.CoopFullFidelitySystemDriver;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopGuestPresence;
import coop.fleet.CoopLocations;
import coop.fleet.CoopMirrorOrphanSweeper;
import coop.config.CoopOptionsRegistry;
import coop.debug.CoopAgentBridge;
import coop.handshake.CoopGameVersionCheck;
import coop.fleet.CoopSystemDriveFrameHook;
import coop.newgame.CoopWorldSettings;
import coop.net.CoopNetPump;
import coop.net.CoopNetPumpInstaller;
import coop.net.CoopNetService;
import coop.net.CoopNetStartupConfig;
import coop.net.CoopStallNotice;
import coop.ui.CoopSessionIntelFeed;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopCampaignGuard;
import coop.save.CoopSaveCheckpoint;
import coop.save.CoopSaveIndex;
import coop.seed.CoopSeedSync;
import coop.stats.CoopSessionStats;
import coop.stats.CoopSessionStatsStore;
import coop.ui.CoopCampaignNotice;
import coop.ui.CoopLinkHud;
import coop.ui.CoopSessionIntel;
import coop.config.CoopOptionsPolicy;
import coop.ui.CoopOptionsPage;
import coop.ui.CoopSessionStatsIntel;
import coop.ui.CoopNexerelinOperationsIntel;
import coop.util.CoopLog;

public class CoopModPlugin extends BaseModPlugin {
    private CoopNetService netService;
    /**
     * The previous game's pump, kept only so its router mapping can be released on the next load.
     * {@code onGameLoad} is the sole teardown hook the engine offers a mod — there is no quit or exit
     * callback — so a process that never loads another game leaves the mapping to expire on its own
     * one-hour lease. That is why the lease is short.
     */
    private CoopNetPump netPump;
    private boolean roomReadBlocked;
    private final CoopSaveVeto veto = new CoopSaveVeto();
    private final CoopSavePublication publication = new CoopSavePublication();

    public static void observeLocalInstall() {
        if(coop.presence.Flight.on()){
            coop.presence.Flight.loaded(CoopModPlugin.class,"MAIN");
            coop.presence.Flight.loaded(coop.presence.Flight.class,"FORKS");
            try {
                var settings=Global.getSettings();
                if(settings==null){
                    coop.presence.Flight.log("SESSION","RUNTIME_UNAVAILABLE","READ","UNKNOWN","NO_SETTINGS","","","","");
                    return;
                }
                coop.presence.Flight.log("SESSION","RUNTIME_CONFIG","READ","INFO","EFFECTIVE","","","","","rc8","0.98a-RC8".equals(settings.getGameVersion()),"remote",Boolean.getBoolean("coop.remoteBattleControl"),"prepare",Boolean.getBoolean("coop.remoteBattlePrepare"));
                var manager=settings.getModManager();
                for(String id:java.util.List.of("coop","coop_v2_single01","nexerelin","lw_lazylib","MagicLib")){
                    boolean enabled=manager.isModEnabled(id);
                    String version=enabled?manager.getModSpec(id).getVersion():"";
                    String expected=switch(id){case "coop"->"0.3.3"; case "coop_v2_single01"->"0.1.0";case "nexerelin"->"0.12.2d";case "lw_lazylib"->"3.0.0";default->"1.5.6";};
                    coop.presence.Flight.log("SESSION","MOD_EFFECTIVE","READ",!enabled?"SKIP":expected.equals(version)?"OK":"HOLD",id.toUpperCase(java.util.Locale.ROOT),"","","","","enabled",enabled,"expectedVersion",expected.equals(version),"version",coop.presence.Flight.hash("version",version));
                }
            }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("RUNTIME_READ","UNAVAILABLE",ex);}
        }
    }

    @Override
    public void onApplicationLoad() throws Exception {
        super.onApplicationLoad();
        CoopLog.info(CoopModPlugin.class, "CoopModPlugin loaded");
        if (Global.getSettings() != null) {
            coop.compat.CoopNativeAllianceVoteHook.install(Global.getSettings().getModManager());
        }
        coop.ui.CoopNativeChineseFonts.install();
        publishLauncherProperties();
        checkGameVersion();
        coop.career.CoopTechMining.install();
        String newGameSeed = CoopNetStartupConfig.newGameSeedFromSystemProperties();
        if (!newGameSeed.isEmpty()) {
            CoopLog.info(CoopModPlugin.class,
                    "Coop new-game seed override configured via "
                            + CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY
                            + "=" + newGameSeed);
            publishSeedForTheForks(newGameSeed);
        }
    }

    /**
     * Phase 31: every {@code -D}-only key the launcher wrote into the settings file becomes a real
     * system property, unless the command line already carries one (a real {@code -D} stays the top
     * of the stack). The debug hatches and kill switches ({@code coop.debug.*}, {@code coop.ff.disable},
     * {@code coop.clock.disable}, {@code coop.fullFidelityGuestSystem}, {@code coop.adoptCampaignId})
     * are read with {@code System.getProperty} by their owners and nothing else; this is the one
     * place that lets a launcher-written value reach them. The seed goes through
     * {@link #publishSeedForTheForks} instead, because it has to be validated first.
     */
    private static void publishLauncherProperties() {
        java.util.Map<String, String> overrides;
        try {
            overrides = coop.config.CoopOptionsStore.system().launcherOverrides();
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopModPlugin.class, "Coop could not read the launcher overrides", ex);
            return;
        }
        for (java.util.Map.Entry<String, String> entry : overrides.entrySet()) {
            String key = entry.getKey();
            if (CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY.equals(key)) {
                continue;
            }
            if (System.getProperty(key) != null) {
                CoopLog.info(CoopModPlugin.class, "Coop keeps the command line's -D" + key
                        + "; the settings file's value is ignored");
                continue;
            }
            System.setProperty(key, entry.getValue());
            CoopLog.info(CoopModPlugin.class, "Coop published the settings-file flag -D" + key
                    + "=" + entry.getValue() + " for readers that only see system properties");
        }
        consumePublishedConsentKeys(overrides.keySet());
    }

    /**
     * The {@code dOnly} keys that are a one-time gesture rather than a setting.
     *
     * <p>The launcher cannot set a {@code -D}, so a ticked consent box is written into
     * {@code saves/common/coop_options.json.data} - and only a launcher-driven launch rewrites that
     * file. Started any other way (the desktop shortcut, {@code launch-guest.ps1}) the game would
     * inherit the previous launcher session's {@code true} and silently override the Phase 6b seed
     * lock again, which is the one thing typed consent exists to prevent: adopting an in-flight
     * campaign id throws the other player's progress away. So the key is published for this launch
     * like every other flag and then struck from the file. The launcher clears it too - on game exit
     * and at its own startup - and the two compose: whichever runs first, the next launch starts
     * clean.
     *
     * <p>{@code coop.expectedCampaignId} is here for the same reason, one step milder: it is the
     * campaign id an invite is for, and it makes the mod tell a player who loads a different save
     * that it is the wrong one ({@code coop.save.CoopCampaignGuard}). Left standing in the file it
     * would keep saying that on every unrelated launch afterwards, about an invite nobody is acting
     * on any more, which is precisely how a warning turns into something players learn to click past.
     */
    private static final java.util.Set<String> ONE_SHOT_CONSENT_KEYS =
            java.util.Set.of(CoopOptionsRegistry.ADOPT_CAMPAIGN_ID,
                    CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID);

    /** Package-private for the test: the set above must never grow a standing setting. */
    static java.util.Set<String> oneShotConsentKeys() {
        return ONE_SHOT_CONSENT_KEYS;
    }

    /**
     * Strikes the consent keys just published out of the user file, so they apply to this launch and
     * no other. Total: a file that cannot be written leaves the flag where it was, which is exactly
     * today's behaviour, and says so once.
     */
    private static void consumePublishedConsentKeys(java.util.Set<String> published) {
        for (String key : ONE_SHOT_CONSENT_KEYS) {
            if (!published.contains(key)) {
                continue;
            }
            try {
                if (coop.config.CoopOptionsStore.system().consumeOneShot(key)) {
                    CoopLog.info(CoopModPlugin.class, "Coop consumed the one-shot consent flag "
                            + key + " from " + coop.config.CoopOptionsStore.COMMON_PATH
                            + ": it is a one-time gesture, so it will not apply to a later launch");
                }
            } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
                CoopLog.warn(CoopModPlugin.class, "Coop could not clear the one-shot consent flag "
                        + key + " from " + coop.config.CoopOptionsStore.COMMON_PATH
                        + "; it would apply again on the next launch", ex);
            }
        }
    }

    /**
     * Phase 31: is this the Starsector the mod was built for?
     *
     * <p>Runs right after {@link #publishLauncherProperties()} so a launcher-written
     * {@code coop.allowGameVersionMismatch} is already a system property by the time it is read
     * here. The verdict is remembered on {@link CoopGameVersionCheck} and enforced by the pump,
     * which is where sockets are opened; nothing is refused at load time, because a player who
     * cannot start a session still has a perfectly good single-player campaign to load.
     *
     * <p>Total. A settings API that will not answer, or a mod manager that does not know its own
     * spec, leaves the verdict {@link CoopGameVersionCheck.Verdict#UNKNOWN} and lets the session
     * run: refusing on the strength of a read that failed would be the mod breaking itself.
     */
    private static void checkGameVersion() {
        String gameVersion = "";
        String modGameVersion = "";
        try {
            gameVersion = Global.getSettings().getGameVersion();
            com.fs.starfarer.api.ModSpecAPI spec =
                    Global.getSettings().getModManager().getModSpec(COOP_MOD_ID);
            modGameVersion = spec == null ? "" : spec.getGameVersion();
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopModPlugin.class,
                    "Coop could not read the game version to compare against the mod's", ex);
        }
        boolean allowed = allowGameVersionMismatch();
        CoopGameVersionCheck.Result result =
                CoopGameVersionCheck.check(modGameVersion, gameVersion, allowed);
        CoopGameVersionCheck.remember(result);
        switch (result.verdict()) {
            case MATCH -> CoopLog.info(CoopModPlugin.class,
                    "Coop game version check: mod built for " + result.modGameVersion()
                            + ", game is " + result.gameVersion());
            case UNKNOWN -> CoopLog.warn(CoopModPlugin.class,
                    "Coop could not compare game versions (mod says \"" + result.modGameVersion()
                            + "\", game says \"" + result.gameVersion()
                            + "\"); co-op will run without the check");
            case ALLOWED -> {
                // The ERROR still goes out: the mismatch is a real fact about this install and the
                // one thing a support thread needs, whether or not a tester chose to run anyway.
                CoopLog.error(CoopModPlugin.class, result.mismatchMessage());
                CoopLog.warn(CoopModPlugin.class, "Coop is running on a mismatched game version"
                        + " because " + CoopOptionsRegistry.ALLOW_GAME_VERSION_MISMATCH
                        + " is set. The forks are compiled against "
                        + result.modGameVersion() + "; expect anything.");
            }
            case REFUSED -> CoopLog.error(CoopModPlugin.class, result.mismatchMessage());
        }
    }

    /** The mod id, which is also the folder name the install check enforces. */
    private static final String COOP_MOD_ID = "coop";

    /**
     * The developer escape hatch, read the way every other {@code dOnly} key is read: straight off
     * the system properties, which {@link #publishLauncherProperties()} has already topped up from
     * the settings file.
     */
    private static boolean allowGameVersionMismatch() {
        try {
            return Boolean.parseBoolean(
                    System.getProperty(CoopOptionsRegistry.ALLOW_GAME_VERSION_MISMATCH));
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            return false;
        }
    }

    /**
     * Phase 31: republish the resolved seed as a JVM system property when it did not come from one.
     *
     * <p>{@code coop.rng.CoopRandom} lives in {@code coop-forks.jar}, which the JVM system
     * classloader owns; it cannot see {@code CoopOptionsStore} in the mod classloader, so it reads
     * {@code coop.newGameSeed} as a plain property and nothing else. Before the launcher existed
     * that was always true, because the only way to set the seed was a {@code -D} in
     * {@code vmparams}. The launcher writes the seed into
     * {@code saves/common/coop_options.json.data} instead, and without this bridge every forked
     * procgen path would fall back to {@code new Random()} and the two sectors would diverge in
     * exactly the places the Phase 6 audit added the fork for.
     *
     * <p>Runs in {@code onApplicationLoad}, which is long before any new game, and never overwrites
     * a real {@code -D}: the command line stays the top of the stack. It is <em>not</em> before every
     * fork, though - see {@link #rebindTheForkedSharedRandom()} for the one that reads the property
     * at class-init time and therefore has to be rebound rather than published to.
     */
    static void publishSeedForTheForks(String newGameSeed) {
        if (System.getProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY) != null) {
            return;
        }
        System.setProperty(CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY, newGameSeed);
        CoopLog.info(CoopModPlugin.class,
                "Coop published the settings-file seed as -D"
                        + CoopNetStartupConfig.NEW_GAME_SEED_PROPERTY
                        + " so coop-forks.jar (system classloader) can see it");
        rebindTheForkedSharedRandom();
    }

    /**
     * Where the rebound shared {@link java.util.Random} goes. Production writes the forked
     * {@code Misc.random} field; a test swaps this, because merely touching {@code Misc} outside a
     * running game runs its {@code Global.getSettings()}-reading static initialiser.
     */
    static java.util.function.Consumer<java.util.Random> sharedRandomSink =
            random -> com.fs.starfarer.api.util.Misc.random = random;

    /**
     * The one fork the property bridge above cannot reach by setting a property: {@code Misc.random}
     * is a <em>static field initialiser</em> ({@code = CoopRandom.ofOrDefault("Misc.random")}) that
     * runs while the engine loads its data, some ten seconds before this plugin exists. A real
     * {@code -D} from a launch script is there in time; the Phase 31 launcher's settings-file seed is
     * not, so on a launcher-started game that field was built from "no seed" - a plain
     * {@code new Random()} - and every gen-time draw off it rolled differently on the two installs
     * while the log claimed the seed had been published. Rebinding it from the same
     * {@code CoopRandom} stream the fork would have used closes that, and only on the settings-file
     * path: {@link #publishSeedForTheForks} returns before this when a real {@code -D} is present,
     * and there the field is already right.
     *
     * <p>A plain public-field write, deliberately: the script classloader refuses
     * {@code java.lang.reflect}. The {@code [COOP-FORK] Misc fork active} probe line further up the
     * log was written before the seed existed and still reads {@code coopSession=false} on this path;
     * this line is the one that says the seed took.
     */
    private static void rebindTheForkedSharedRandom() {
        try {
            sharedRandomSink.accept(coop.rng.CoopRandom.ofOrDefault("Misc.random"));
            CoopLog.info(CoopModPlugin.class,
                    "Coop reseeded the forked Misc.random from the settings-file seed (the"
                            + " [COOP-FORK] probe line above was logged before the seed existed, so"
                            + " it reads coopSession=false on this path)");
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopModPlugin.class,
                    "Coop could not reseed the forked Misc.random, so gen-time RNG stays unseeded"
                            + " on this client; is coop-forks.jar on the JVM classpath?", ex);
        }
    }

    /**
     * Runs before the sector is generated, which is the only reason this override exists: the
     * process-wide statics cleared below are read by the forked spawners <em>during</em> procgen, and
     * {@code onGameLoad} is too late for a new game (the engine calls it after procgen and the
     * initial time pass).
     */
    private coop.seed.CoopHomeworldRandom homeworldRandom;

    private void finishHomeworldRandom() {
        if (homeworldRandom == null) return;
        homeworldRandom.finish();
        homeworldRandom = null;
    }

    @Override
    public void onNewGameAfterEconomyLoad() {
        if(Boolean.getBoolean("coop.cutAudit"))coop.career.DebrisTransmitter.observe(Global.getSector(),"ECONOMY");
        if (homeworldRandom == null) homeworldRandom = coop.seed.CoopHomeworldRandom.begin();
    }

    @Override
    public void onNewGameAfterTimePass() {
        if(Boolean.getBoolean("coop.cutAudit"))coop.career.DebrisTransmitter.observe(Global.getSector(),"TIME_PASS");
        if (homeworldRandom == null) return;
        try {
            coop.campaign.CoopGeneratedHomeSites.finishNewHomeworld(Global.getSector());
        } finally {
            finishHomeworldRandom();
        }
    }

    @Override
    public void onNewGame() {
        finishHomeworldRandom();
        finishPreviousGameRuntime();
        coop.seed.CoopWorldIdentityRegistry.invalidate();
        beginGameSession();
    }

    @Override
    public void onGameLoad(boolean newGame) {
        coop.presence.Flight.log("SESSION","CAMPAIGN","CALLBACK","INFO",newGame?"NEW_GAME":"LOAD","","","","");
        if(Boolean.getBoolean("coop.cutAudit"))coop.career.DebrisTransmitter.observe(Global.getSector(),"LOAD");
        finishHomeworldRandom();
        veto.clear();
        if (publication.active()) publication.complete(null, false, () -> {});
        roomReadBlocked=!newGame && (!coop.presence.Flight.resume(coop.rewards.CoopCrGuard.canResume(Global.getSector().getPersistentData())) || !CoopNetPump.verifySavedRoom(Global.getSector().getPersistentData()));
        coop.presence.Flight.log("SAVE","LOAD_GUARD","CHECK",roomReadBlocked?"HOLD":"OK",newGame?"NEW_GAME":roomReadBlocked?"ROOM_CLOSED":"CHECK_PASSED","","","","","load",!newGame);
        coop.career.CareerMissionAdapters.register(Global.getSettings());
        coop.colony.CoopColonyCapacity.apply(Global.getSector(), 1);
        if (!newGame) coop.colony.CoopColonyConditions.recoverLoadedMarkets(Global.getSector());
        if (newGame) {
            coop.compat.CoopNexWorldgenProfile.captureNewCampaign();
            coop.compat.CoopNexOpeningGrants.afterTimePass(Global.getSector());
        }
        coop.compat.CoopNexWorldgenProfile.publishCurrent();
        beginGameSession();
        try {
            CoopNexerelinCompat.logRuntimeStatus(Global.getSettings().getModManager());
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopModPlugin.class, "Coop could not inspect optional Nexerelin compatibility", ex);
        }
        finishPreviousGameRuntime();
        // The held guest snapshot belongs to the session that just ended; the copy already written
        // into the previous save is untouched, which is the point of it.
        CoopGuestSnapshotStore.clear();
        // Same shape: the previous session's tally belongs to the game that just ended. The copy
        // already written into that save is untouched; the new pump reads its own back.
        CoopSessionStatsStore.clear();
        // Process-wide caches keyed to the game that just ended: the location id map (ids are only
        // unique within a campaign) and the handle on the previous session's mirror fleet.
        CoopLocations.invalidate();
        CoopGuestMirrorHandle.clear();
        coop.career.DebrisVisitSave.loaded(Global.getSector());
        if (roomReadBlocked) {
            String warning="联机存档切点与个人档案不符。本次未开启联机，请保留原档并核对上一次有效保存。";
            CoopLog.warn(CoopModPlugin.class,warning);
            try {
                var ui=Global.getSector().getCampaignUI();
                if (ui!=null) ui.addMessage(warning);
            } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
                CoopLog.warn(CoopModPlugin.class,"Unable to display save verification failure",ex);
            }
            return;
        }
        // Phase 33: both players carry the ally toggle from the first co-op load, whether the save
        // predates 0.1.4 or not. Idempotent, and the toggle's own state persists with the fleet, so
        // this only ever adds the ability and never resets the player's answer.
        ensureAllyAbility(Global.getSector());
        netService = new CoopNetService(coop.net.CoopNetStartupConfig.maxGuestsFromSystemProperties());
        netService.setWorldSetupExchange(coop.newgame.CoopWorldSetupPublisher.capture());
        // Before the pump installs: no session can be active yet, so this only ever sees mirrors
        // orphaned by a previous session's save (see CoopMirrorOrphanSweeper).
        CoopMirrorOrphanSweeper.sweep(Global.getSector());
        // Before the pump, so it sits earlier in the transient script list and runs first each frame:
        // it captures the engine's per-frame delta for the full-fidelity guest-system drive and is the
        // always-on observer that releases the drive when the pump stops ticking it.
        CoopSystemDriveFrameHook.install(Global.getSector());
        CoopNetPump pump = CoopNetPumpInstaller.install(Global.getSector(), netService);
        netPump = pump;
        // Phase 34D3: wrap only ordinary hostile fleet interactions during a live host session, so
        // the explicit Engage option can announce the encounter before the native plugin starts it.
        // The wrapper delegates all options to the vanilla/Nexerelin dialog implementation.
        CoopFleetInteractionCampaignPlugin.install(Global.getSector());
        // Phase 20.6 milestone 0: the always-on link status line. Cosmetic and self-disabling, so it
        // goes in right after the pump it reads from and before anything that could fail on its own.
        CoopLinkHud.install(Global.getSector(), pump);
        // Phase 20.6: the "Coop Session" intel page. Registered after the pump because the pump's
        // constructor installs the feed the page reads. Transient since Phase 21: removed before
        // every save and recreated here and after one, so no instance of it ever reaches XStream and
        // a solo load of a coop save has nothing to hide.
        CoopSessionIntel.ensureRegistered(Global.getSector());
        // Phase 21: the "Coop Stats" page, on the same transient lifecycle. The counters themselves
        // live in the save under CoopSessionStats.PERSISTENT_KEY; only the page is recreated.
        CoopSessionStatsIntel.ensureRegistered(Global.getSector());
        // D11-E: transient, read-only InvasionIntel/NexRaidIntel status mirror.
        CoopNexerelinOperationsIntel.ensureRegistered(Global.getSector());
        coop.ui.CoopNexerelinCommandIntel.ensureRegistered(Global.getSector());
        // Phase 28 milestone 3: the "Coop Options" page, same transient lifecycle again. The values
        // it edits live in the campaign's persistent data (policy) and in saves/common (local
        // preferences); the page itself is pure UI and holds nothing.
        CoopOptionsPage.ensureRegistered(Global.getSector());
        // Phase 30 dev tooling, dormant unless -Dcoop.debug.bridge=<port> is set: no socket, no log
        // line and no script when it is absent. Installed here rather than inside the pump because it
        // has to answer before and without a coop session, and always as a TRANSIENT script — it owns
        // live channels and XStream must never walk it into a save. Installed after the pump so the
        // scan that finds the pump's capture code has something to find on the first bridged frame.
        CoopAgentBridge.install(Global.getSector());
        CoopSeedSync.storeCurrentSectorFingerprint();
        // Phase 31: "is this the save the invite is for?", answered here rather than at the seed lock
        // minutes later. Warns and proceeds - the check itself decides nothing, and the seed lock on
        // connect still has the final say. Last in the method because it is advisory: nothing below
        // depends on it, and it must not stand between a load and a working session.
        installExpectedCampaignNotice(newGame);
        coop.compat.CoopNexUpdateNotice.installGuest(Global.getSector());
        CoopLog.info(CoopModPlugin.class, "CoopNetPump registered");
    }

    /**
     * Gives the local player the {@code coop_ally} toggle the way vanilla grants an ability
     * (Phase 33): through {@code CharacterDataAPI.addAbility}, which the engine mirrors onto the
     * player fleet, plus a free ability-bar slot so the toggle is visible without a trip through the
     * bar editor. The first build added it to the fleet only; the fleet held the ability, the bar
     * never showed it, and nobody could turn it on.
     *
     * <p>Every load rather than only a new game, because the ability has to appear in saves that
     * predate it, and because it is the only way a player who started the campaign solo, before
     * enabling the mod, ever gets the toggle. Each step is guarded by its own presence check: the
     * plugin instance on the fleet holds the player's on/off answer, and a slot the player moved
     * the toggle to is theirs to keep.
     *
     * <p>Total: a sector, character or fleet that cannot be read costs a log line. The snapshot
     * capture reads the toggle through {@code getAbility}, which answers null for an absent
     * ability, so the worst case of this failing is a player whose fleet is never pulled into their
     * partner's fights. A bar with no free slot leaves the ability known but unplaced; the log says
     * so, and the bar editor lists it.
     *
     * @return true when this call changed anything: the character list, the fleet or a bar slot
     *         (test seam)
     */
    static boolean ensureAllyAbility(com.fs.starfarer.api.campaign.SectorAPI sector) {
        String id = CoopAllyToggleAbility.ABILITY_ID;
        try {
            if (sector == null) {
                return false;
            }
            com.fs.starfarer.api.campaign.CampaignFleetAPI fleet = sector.getPlayerFleet();
            com.fs.starfarer.api.campaign.CharacterDataAPI character = sector.getCharacterData();
            if (fleet == null || character == null) {
                return false;
            }
            boolean changed = false;
            java.util.Set<String> known = character.getAbilities();
            if (known == null || !known.contains(id)) {
                character.addAbility(id);
                changed = true;
            }
            if (fleet.getAbility(id) == null) {
                fleet.addAbility(id);
                changed = true;
            }
            String slot = ensureAbilitySlot(sector.getUIData(), id);
            if (slot != null) {
                changed = true;
            }
            if (changed) {
                CoopLog.info(CoopModPlugin.class, "Coop gave the player the " + id + " toggle"
                        + (slot == null ? "" : " on ability bar slot " + slot)
                        + "; it is off until the player turns it on");
            }
            return changed;
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopModPlugin.class, "Coop could not add the ally toggle to the player fleet;"
                    + " this fleet will never be pulled into the partner's battles", ex);
            return false;
        }
    }

    /** How many ability bars the campaign UI keeps; vanilla's {@code AddAbility} scans this many. */
    static final int ABILITY_BARS = 5;

    /**
     * Places {@code abilityId} in the first empty ability-bar slot unless some slot on some bar
     * already holds it. Mirrors vanilla's {@code AddAbility} rule command, including restoring the
     * bar the player had selected.
     *
     * @return "bar/slot" of the slot written, or null when nothing was written (already placed, no
     *         free slot, or no UI data to write to)
     */
    static String ensureAbilitySlot(com.fs.starfarer.api.campaign.PersistentUIDataAPI uiData,
                                    String abilityId) {
        if (uiData == null) {
            return null;
        }
        com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotsAPI slots = uiData.getAbilitySlotsAPI();
        if (slots == null) {
            return null;
        }
        int current = slots.getCurrBarIndex();
        try {
            for (int bar = 0; bar < ABILITY_BARS; bar++) {
                slots.setCurrBarIndex(bar);
                for (com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI slot : slots.getCurrSlotsCopy()) {
                    if (abilityId.equals(slot.getAbilityId())) {
                        return null;
                    }
                }
            }
            for (int bar = 0; bar < ABILITY_BARS; bar++) {
                slots.setCurrBarIndex(bar);
                for (com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI slot : slots.getCurrSlotsCopy()) {
                    if (slot.getAbilityId() == null) {
                        slot.setAbilityId(abilityId);
                        return bar + "/" + slot.getSlotId();
                    }
                }
            }
            CoopLog.warn(CoopModPlugin.class, "Coop found no free ability-bar slot for " + abilityId
                    + "; the player can place it from the ability bar editor");
            return null;
        } finally {
            slots.setCurrBarIndex(current);
        }
    }

    /**
     * Queues the wrong-campaign message when there is one. Total: a guard that cannot read anything
     * says nothing, and a notice that cannot be queued is already in the log.
     *
     * @param newGame the flag {@code onGameLoad} was handed; it picks which of the guard's two
     *                questions is asked
     */
    private static void installExpectedCampaignNotice(boolean newGame) {
        try {
            CoopCampaignGuard.Notice notice = CoopCampaignGuard.forGameLoad(newGame);
            if (notice.silent()) {
                return;
            }
            CoopCampaignNotice.install(Global.getSector(), notice.message());
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopModPlugin.class,
                    "Coop could not check this game against the invite's campaign id", ex);
        }
    }

    /** Ends only the runtime captured at this campaign-entry boundary. */
    private void finishPreviousGameRuntime() {
        CoopNetService previousService = netService;
        CoopNetPump previousPump = netPump;
        // Detach before callbacks: repeated or reentrant entry cannot end this runtime twice.
        netService = null;
        netPump = null;
        try {
            if (previousService != null) {
                try {
                    // Notice only: the outgoing campaign was not autosaved, and Global may already
                    // name the entering sector. This path must not capture its fleet or write a save.
                    CoopSaveCheckpoint.notifySessionEnding();
                    if (previousPump != null) {
                        previousPump.sendSessionLeaveInline(coop.net.CoopMessages.LEAVE_REASON_MENU);
                    }
                } finally {
                    previousService.shutdown();
                }
            }
        } finally {
            if (previousPump != null) {
                tearDownPreviousPump(previousPump);
            }
        }
    }

    /**
     * The prologue both campaign-entry hooks share. {@code onNewGame} runs before procgen and
     * {@code onGameLoad} runs after it (and is also the one the engine calls for a new game, with
     * {@code newGame} true), so this is the earliest point at which either kind of entry is known to
     * have a sector — and it is before the first campaign frame, which is what the rules engine needs
     * for {@link CoopStoryChainGate}: a rule fired against a stale flag would be reading the role of
     * the previous game.
     *
     * <p>Package-private and static so a test can run the whole prologue without an engine; both
     * halves of it are static for the same reason.
     */
    static void beginGameSession() {
        clearPreviousGameStatics();
        coop.combat.CoopEncounterTargetHolds.clearSavedHolds(Global.getSector());
        coop.career.NativeDiktatOwnerTransfer.restoreNativeSaveAliases(Global.getSector());
        CoopStoryChainGate.publish(Global.getSector());
    }

    /**
     * Statics that belong to the game that just ended and that no engine hook clears on its own.
     *
     * <p>The guest-presence slot is the one that matters: it lives in {@code coop-forks.jar} on the
     * system classloader, the forked spawners read it every pass, and its only release is a frame
     * boundary that needs a campaign frame in which the pump did not tick. Quitting to the title
     * screen produces no such frame, so the previous sector's mirror fleet stayed published - through
     * the next game's procgen and its first frames - and route fleets materialised around a
     * hyperspace point belonging to a campaign that no longer exists. The full-fidelity drive is
     * cleared for the same reason: {@code saveInProgress} is a static that only {@code afterGameSave}
     * clears, and a failed save must not carry it into the next campaign.
     */
    static void clearPreviousGameStatics() {
        CoopGuestPresence.clearForGameLoad();
        CoopFullFidelitySystemDriver.reset();
    }

    /**
     * Everything the outgoing pump owns that the engine will not clean up for us. Package-private and
     * static so it can be tested: {@code onGameLoad} itself needs a live {@code Global.getSector()}.
     *
     * @param previous the pump being replaced; null is accepted so the static handles can be cleared
     *                 without one
     */
    static void tearDownPreviousPump(CoopNetPump previous) {
        if (previous != null) {
            // Close the outgoing runtime before the new pump reopens its port and publishes its
            // own engine-edge callbacks. Socket shutdown and the final leave happened above.
            previous.close();
        }
        // Red-team B6: the intel page's feed handle is installed by every pump and was never taken
        // down, so the page kept rendering the previous game's session - role, partner name, RTT and
        // all - over a save that has no coop session in it at all. The new pump installs its own
        // feed; this is the window between the two.
        CoopSessionIntelFeed.uninstall();
        // Phase 32 addition B: same window, same argument, and money makes it sharper — the options
        // page's Send button must not be live against the outgoing pump's session, and the pending
        // amount must not carry into the next campaign.
        coop.campaign.CoopCreditTransfer.uninstall();
        // Same window, different failure: CoopStorageUnlock caches a MethodHandle onto vanilla's
        // private StoragePlugin.playerPaidToUnlock in a JVM-lifetime static, and a single failed
        // resolve (a classloader not ready during an early load) would otherwise pin every later
        // read to "not paid" for the rest of the process, warning about it exactly once. Between two
        // campaigns is the right place to let it try again.
        coop.campaign.CoopStorageUnlock.resetHandlesForReload();
        // Phase 28: same window, same argument. The policy belongs to the campaign the outgoing pump
        // was playing, and the options page must not edit it into the next one.
        CoopOptionsPolicy.uninstall();
        // Phase 21, same argument for the stats page: its source is a lambda closed over the outgoing
        // pump's tally, and leaving it installed would render the previous game's counters over a
        // save that has no coop session in it.
        CoopSessionStatsIntel.clearSource();
        CoopNexerelinOperationsIntel.clearSource();
        coop.ui.CoopNexerelinCommandIntel.clearSource();
        // Same shape for the stall hook: with no pump there is nothing to route beforeGameSave to.
        CoopStallNotice.setActive(null);
    }

    @Override
    public void onNewGameAfterProcGen() {
        if(Boolean.getBoolean("coop.cutAudit"))coop.career.DebrisTransmitter.observe(Global.getSector(),"GENERATED");
        CoopSeedSync.storeCurrentSectorFingerprint();
        // Sector size and star age have no getter on a generated sector, so the pair the new-game
        // dialog pinned is written down here or lost. Nothing pending means nothing recorded.
        CoopWorldSettings.storePendingIntoCurrentSector();
    }

    /**
     * Aliases for the Phase 16 guest snapshot, so the entry the host save carries under
     * {@code coop.guestFleetSnapshot} is named rather than spelled as a package path — a rename would
     * otherwise make every existing save unreadable.
     */
    @Override
    public void configureXStream(XStream x) {
        super.configureXStream(x);
        CoopSaveVeto.install(x);
        x.alias("coopGuestSnap", CoopGuestSnapshot.class);
        x.alias("coopGuestSnapStack", CoopGuestSnapshot.CargoStack.class);
        x.alias("coopGuestSnapShip", CoopGuestSnapshot.Ship.class);
        x.alias("coopGuestSnapOfficer", CoopGuestSnapshot.Officer.class);
        // Phase 21 session stats, same argument: the tally rides the save under
        // CoopSessionStats.PERSISTENT_KEY, and a package rename without these aliases would make
        // every save carrying one unreadable.
        x.alias("coopStats", CoopSessionStats.class);
        x.alias("coopStatsPlayer", CoopSessionStats.PlayerStats.class);
        x.alias("coopStatsLoss", CoopSessionStats.ShipLoss.class);
        coop.fleet.CoopNativeFleetLoot.configureXStream(x);
    }

    /**
     * Belt and braces for the full-fidelity guest-system drive. The drive never removes anything from
     * the engine, so a save taken mid-drive is already correct; this just guarantees nothing of ours
     * reorders a list or advances a location while XStream is walking the sector.
     *
     * <p>Also the moment the guest's snapshot is folded into the host save (Phase 16) — write-only
     * disaster-recovery material, see {@link CoopGuestSnapshotStore}.
     */
    @Override
    public void beforeGameSave() {
        coop.presence.Flight.log("SAVE","NATIVE_CALLBACK","CALLBACK","INFO","BEFOREGAMESAVE","","","","");
        var sector = Global.getSector();
        try {
            coop.save.CoopNativeWrite.begin(sector);
            prepareSave(sector);
        } catch (RuntimeException refused) {coop.presence.Flight.caught("CATCH_MOD_PLUGIN","EXISTING_HANDLER",refused);
            if (sector == null) throw refused;
            coop.save.CoopNativeWrite.fail();
            veto.arm(sector.getPersistentData(), refused);
            // The RC8 temporary writer may take longer than the link-death interval even on veto.
            // This is a bounded stall notice, never a successful checkpoint or a lease renewal.
            CoopStallNotice.notifyLocalStall(CoopStallNotice.REASON_LOCAL_SAVE,
                    CoopStallNotice.SAVE_EXPECTED_MILLIS);
            CoopLog.warn(CoopModPlugin.class, "Rejected co-op save before publication", refused);
        }
    }

    private void prepareSave(com.fs.starfarer.api.campaign.SectorAPI sector) {
        var pump = netPump;
        publication.prepare(sector, published -> {
            if (pump != null) pump.finishRoomSave(published);
        }, () -> {
            coop.career.CareerAssetCheckpoint.requireStable();
            if (pump != null) pump.preflightRoomSave(sector);
            if (!roomReadBlocked && (pump==null || !pump.preparingRoomSave()))
                publication.restoreWith(CoopNetPump.localSaveMarker(sector.getPersistentData()));
            coop.save.CoopGuestFleetImage.recordCargoChange(sector, CoopSeedSync.currentLocalPlayerId());
            coop.colony.CoopColonyCapacity.apply(sector, 1);
            coop.career.CoopCareerIntel.prepareMilestonesForSave(sector);
            coop.compat.CoopNexWorldgenProfile.publishCurrent();
            coop.campaign.CoopHyperspaceWeatherSync.restoreNativePulses();
            if (pump != null) {
                publication.restoreWith(pump::afterMarketRestockSave);
                pump.beforeMarketRestockSave();
            }
            publication.restoreWith(CoopFullFidelitySystemDriver::endSave);
            CoopFullFidelitySystemDriver.beginSave();
            CoopGuestSnapshotStore.writeIntoCurrentSector();
            publication.restoreWith(() -> coop.career.DebrisVisitSave.restore(sector));
            coop.career.DebrisVisitSave.before(sector);
            CoopSessionStatsStore.writeIntoCurrentSector();
            publication.restoreWith(() -> CoopSessionIntel.ensureRegistered(sector));
            publication.restoreWith(() -> CoopSessionStatsIntel.ensureRegistered(sector));
            publication.restoreWith(() -> CoopNexerelinOperationsIntel.ensureRegistered(sector));
            publication.restoreWith(coop.career.CoopCareerIntel.afterSave(sector));
            publication.restoreWith(() -> coop.ui.CoopNexerelinCommandIntel.ensureRegistered(sector));
            publication.restoreWith(() -> CoopOptionsPage.ensureRegistered(sector));
            CoopSessionIntel.remove(sector);
            CoopSessionStatsIntel.remove(sector);
            CoopNexerelinOperationsIntel.remove(sector);
            coop.career.CoopCareerIntel.remove(sector);
            coop.ui.CoopNexerelinCommandIntel.remove(sector);
            CoopOptionsPage.remove(sector);
            publication.restoreWith(() -> coop.career.NativeDiktatOwnerTransfer.restoreNativeSaveAliases(sector));
            coop.career.NativeDiktatOwnerTransfer.prepareNativeSave(sector);
            if (pump != null) pump.captureRoomSave(sector);
            CoopStallNotice.notifyLocalStall(CoopStallNotice.REASON_LOCAL_SAVE,
                    CoopStallNotice.SAVE_EXPECTED_MILLIS);
        });
    }

    @Override
    public void onGameSaveFailed() {
        coop.presence.Flight.log("SAVE","NATIVE_CALLBACK","CALLBACK","FAIL","ONGAMESAVEFAILED","","","","");
        coop.save.CoopNativeWrite.fail();
        veto.clear();
        if (publication.active()) publication.complete(Global.getSector(), false, () -> {});
        else CoopFullFidelitySystemDriver.endSave();
        CoopLog.warn(CoopModPlugin.class, "Save failed. No co-op checkpoint was announced.");
    }

    @Override
    public void afterGameSave() {
        coop.presence.Flight.log("SAVE","NATIVE_CALLBACK","CALLBACK","OK","AFTERGAMESAVE","","","","");
        if (veto.clear()) {
            coop.save.CoopNativeWrite.fail();
            CoopLog.warn(CoopModPlugin.class, "Unexpected success after a rejected save. Suppressing checkpoint.");
            if (publication.active()) publication.complete(Global.getSector(), false, () -> {});
            return;
        }
        // Only the matching engine success may publish. The folder name is valid inside this hook.
        publication.complete(Global.getSector(), true, () -> {
            coop.save.CoopNativeWrite.complete(Global.getSector());
            CoopSaveIndex.recordCurrentSave();
            if (netPump==null || !netPump.announcePublication())
                CoopSaveCheckpoint.notifyLocalGameSaved(CoopSaveCheckpoint.REASON_HOST_SAVE);
        });
    }
}

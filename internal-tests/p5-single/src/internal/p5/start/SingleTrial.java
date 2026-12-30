package internal.p5.start;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.fleet.*;
import coop.handshake.CoopHandshakeManifest;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import coop.newgame.CoopWorldSettings;
import java.util.*;

/** Test addon. The new-game selection is the only source of a launch ticket. */
public final class SingleTrial extends BaseModPlugin {
    static final String SCENE = "V2_SINGLE_01";
    static final String MOD = "coop_v2_single01";
    static final String KEY = MOD + ":" + SCENE + ":";
    static final String CONFIG = "fa7b4dbf62370feba732409981bb24ea4a1907239dda2c2e60982b6e25d44c9a";
    static final String SEED = "MN-987654321";
    static final String SYSTEM = "Corvus";
    static final String WOLF = "wolf_Assault", KITE = "kite_Standard";
    static final String WOLF_NAME = "单敌试航·先锋", KITE_NAME = "单敌试航·护航";
    static final int START_X = 11500, HOST_Y = 8500, GUEST_Y = 8620;
    static final int FUEL = 20, SUPPLIES = 24, CREW = 24, CREDITS = 20000;
    static SectorAPI fresh;
    static boolean saving;

    @Override public void onApplicationLoad() throws Exception {
        super.onApplicationLoad();
        coop.presence.Flight.loaded(SingleTrial.class,"SINGLE");
    }
    @Override public void onGameLoad(boolean newGame) {
        coop.presence.Flight.log("START","SINGLE_LOADED","CALLBACK","INFO",newGame?"FRESH":"EXISTING","","","","");
        fresh = newGame ? Global.getSector() : null;
        saving = false;
    }
    @Override public void beforeGameSave() { saving = true; }
    @Override public void afterGameSave() { saving = false; }
    @Override public void onGameSaveFailed() { saving = false; }

    static boolean host(CoopConnectionRole role) { return role == CoopConnectionRole.HOST; }

    static boolean exactConfig(String input) {
        return input != null && CONFIG.equals(coop.handshake.CoopChecksum.sha256Text(
                input.replace("\r\n","\n").stripTrailing()+"\n"));
    }

    static boolean supported() {
        try {
            boolean valid=verifyInstall();
            coop.presence.Flight.log("START","TRIAL_CONFIG","CHANGE",valid?"OK":"HOLD","VERSION_AND_MODE","","","","","verified",valid);
            return valid;
        }
        catch (Exception | LinkageError e) { log("HALT settings "+e.getClass().getSimpleName()); return false; }
    }

    private static boolean verifyInstall() throws Exception {
        var settings = Global.getSettings();
        if (settings == null || !"0.98a-RC8".equals(settings.getGameVersion())
                || !coop.build.CoopBuildInfo.GIT_COMMIT.equals(CoopHandshakeManifest.capture().coopGitCommit())
                || Boolean.getBoolean("coop.remoteBattleControl") || Boolean.getBoolean("coop.remoteBattlePrepare"))
            return false;
        var mods = settings.getModManager();
        return mods.isModEnabled(MOD) && mods.isModEnabled("coop") && !mods.isModEnabled("nexerelin")
                && "0.1.0".equals(mods.getModSpec(MOD).getVersion())
                && exactConfig(settings.loadText("data/config/coop_v2_single01.json",MOD));
    }

    public static boolean available(CharacterCreationData data, CoopNetStartupConfig cfg) {
        return supported() && (host(cfg.role()) || cfg.role() == CoopConnectionRole.GUEST)
                && SEED.equals(cfg.newGameSeed()) && SEED.equals(data.getSeedString())
                && "normal".equals(data.getSectorSize()) && "mixed".equals(CoopWorldSettings.starAgeToken(data.getSectorAge()))
                && data.getStartingShips().isEmpty() && data.getStartingCargo() != null;
    }

    public static boolean claimed(CharacterCreationData data) {
        return data.getCustomData().containsKey(KEY + "choice");
    }

    public static void choose(CharacterCreationData data, CoopConnectionRole role, Runnable nativeStart) {
        if (data.isDone() || claimed(data) || !data.getStartingShips().isEmpty()
                || (!host(role) && role != CoopConnectionRole.GUEST)) return;
        data.getCustomData().put(KEY + "choice", role.name());
        coop.presence.Flight.log("START","SINGLE_CHOICE","CALLBACK","OK","MANUAL_SELECTED","","","","","role",role,"config",CONFIG,"seed",SEED,"size","STANDARD","age","MIXED");
        data.addStartingFleetMember(WOLF, FleetMemberType.SHIP);
        data.addStartingFleetMember(KITE, FleetMemberType.SHIP);
        var initial = data.getStartingCargo();
        initial.addCrew(CREW);
        initial.addSupplies(SUPPLIES);
        initial.addFuel(FUEL);
        initial.getCredits().add(CREDITS);
        nativeStart.run();
        // The normal Coop rule installs the native autofill script and sets Corvus first.
        data.setStartingLocationName(SYSTEM);
        data.getStartingCoordinates().set(START_X, host(role) ? HOST_Y : GUEST_Y);
        data.addScript(() -> {
            if (!data.isDone() || !role.name().equals(data.getCustomData().get(KEY + "choice"))) return;
            data.getCustomData().put(KEY + "choice", "consumed");
            initialize(Global.getSector(), role);
        });
    }

    static void initialize(SectorAPI sector, CoopConnectionRole role) {
        if (sector == null || !SEED.equals(sector.getSeedString())
                || (!host(role) && role != CoopConnectionRole.GUEST)) return;
        var journal = sector.getPersistentData();
        String origin = KEY + "origin";
        if (journal.containsKey(origin)) return;
        journal.put(origin, "INITIALIZING");
        try {
            CampaignFleetAPI fleet = sector.getPlayerFleet();
            if (fleet == null || fleet.getContainingLocation() != sector.getStarSystem(SYSTEM)
                    || fleet.getContainingLocation() == null || !SceneSpace.atStart(fleet, host(role))) {
                log("HALT initial location"); return;
            }
            var party = SceneSpace.party(fleet, false, null);
            if (party == null) { log("HALT starting roster"); return; }
            CargoAPI cargo = fleet.getCargo();
            if (cargo == null || cargo.getMaxCapacity() < SUPPLIES || cargo.getMaxFuel() < FUEL
                    || cargo.getMaxPersonnel() < CREW) { log("HALT cargo capacity"); return; }
            // Only in this selected character's final initialization callback, after native autofill.
            set(cargo, "fuel", FUEL);
            set(cargo, "supplies", SUPPLIES);
            set(cargo, "crew", CREW);
            cargo.getCredits().set(CREDITS);
            party.wolf().setShipName(WOLF_NAME);
            party.kite().setShipName(KITE_NAME);
            if (cargo.getFuel() != FUEL || cargo.getSupplies() != SUPPLIES || cargo.getCrew() != CREW
                    || cargo.getCredits().get() != CREDITS || !party.marked()) {
                log("HALT opening totals"); return;
            }
            journal.put(origin, role.name() + "/" + CONFIG);
            coop.presence.Flight.log("START","START_TOTALS","READBACK","OK","ORIGINAL_CHECK","","","","","role",role,"fuel",FUEL,"supplies",SUPPLIES,"crew",CREW,"credits",CREDITS,"config",CONFIG);
            hull("WOLF",party.wolf());hull("KITE",party.kite());
            sector.addTransientScript(new FirstContact(sector, role, fleet, party));
            log("GRANTED " + role + " Wolf/Kite fuel=20 supplies=24 crew=24 credits=20000"
                    + " pos=" + fleet.getLocation() + " config=" + CONFIG);
        } catch (RuntimeException | LinkageError error) {
            log("HALT opening " + error.getClass().getSimpleName());
        }
    }

    static void hull(String kind,FleetMemberAPI ship){
        if(!coop.presence.Flight.on())return;
        try {
            coop.presence.Flight.log("START","ORIGINAL_FIT","READ","INFO",kind,"","","","",
                "member",coop.presence.Flight.ref(ship),"basis","EXISTING_CHECK_ONLY");
        }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("FIT_UNAVAILABLE","KEEP_SCENE",ex);}
    }

    private static void set(CargoAPI cargo, String item, float target) {
        float delta = target - cargo.getCommodityQuantity(item);
        if (delta > 0) cargo.addCommodity(item, delta);
        if (delta < 0) cargo.removeCommodity(item, -delta);
    }

    static void log(String line) {
        if(coop.presence.Flight.on()&&line.startsWith("HALT"))coop.presence.Flight.log("START","START_HALT","STOP","HOLD","CHECK_FAILED","","","","");
        Global.getLogger(SingleTrial.class).info("P5_SINGLE_01 " + line); }
}

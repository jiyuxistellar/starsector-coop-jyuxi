package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Starts the stock pilgrimage from the curate's actual navigation-data scene. */
final class NativePilgrimageStart {
    static final String OPTION = "lpp_hookCurateUpload2";
    static final String REQUEST = "LPP_CURATE_REQUEST";
    static final String REPLY = "LPP_CURATE_REPLY";
    static final String VIEW = "LPP_CURATE_VIEW";
    private static final String ARRIVAL = "$lpp_finishPilgrimage";
    private static final String IN_PROGRESS = "$lpp_inProgress";
    private static final String PROJECTED = "$coopLppProjection";
    private static final String RECORD = "coop.career.pilgrimageCurateApproval.v1";
    private static final String MISSION = "coop.career.pilgrimageCurateMission.v1";

    record Introduction(String request, String shrine) {
        Introduction {
            if (!UUID.fromString(request).toString().equals(request)) throw new IllegalArgumentException("Invalid curate request");
            CareerBoard.word(shrine, 200);
        }
        Map<String, Object> wire() { return Map.of("request", request, "shrine", shrine); }
        static Introduction read(Map<String, Object> row) {
            return new Introduction((String) row.get("request"), (String) row.get("shrine"));
        }
    }

    private NativePilgrimageStart() { }

    static Introduction fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog || !(dialog.getPlugin() instanceof RuleBasedDialog nativeRules)
                || nativeRules.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != sector.getMemoryWithoutUpdate()) return null;
        var shrine = dialog.getInteractionTarget();
        var speaker = shrine == null ? null : shrine.getActivePerson();
        var local = scopes.get(MemKeys.LOCAL);
        if (!isShrine(shrine) || speaker == null || !People.SHRINE_CURATE.equals(speaker.getId()) || local == null
                || !OPTION.equals(local.getString("$option")) || !dialog.getOptionPanel().hasOption(OPTION)) return null;
        String address = CoopWorldIdentityRegistry.entityKey(shrine);
        return address == null || address.isBlank() ? null : new Introduction(UUID.randomUUID().toString(), address);
    }

    private static boolean isShrine(SectorEntityToken site) {
        return site != null && site.isAlive() && (site.hasTag(Tags.LUDDIC_SHRINE)
                || site.getMarket() != null && site.getMarket().isInEconomy() && site.getMarket().hasTag(Tags.LUDDIC_SHRINE));
    }

    static String accept(SectorAPI sector, String actor, Introduction introduction) {
        var data = sector.getPersistentData();
        if (data.get(RECORD) instanceof String prior) {
            var saved = CoopJson.parseObject(prior);
            if (!actor.equals(saved.get("actor")) || !introduction.request().equals(saved.get("request"))) return "TAKEN";
            return resume(sector) ? "ACCEPTED" : null;
        }
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean("$lpp_completed") || memory.getBoolean("$lpp_missionCompleted")
                || memory.getBoolean("$lpp_inProgress") || memory.get(NativePilgrimVisits.REF) != null) return "TAKEN";
        var site = CoopWorldIdentityRegistry.resolveEntity(sector, introduction.shrine());
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!isShrine(site)) return "UNAVAILABLE";
        if (fleet == null || !fleet.isAlive() || fleet.getBattle() != null || !NativeCareerMissions.near(fleet, site)) return null;
        data.put(RECORD, json(Map.of("actor", actor, "request", introduction.request(), "shrine", introduction.shrine())));
        return resume(sector) ? "ACCEPTED" : null;
    }

    static boolean resume(SectorAPI sector) {
        var data = sector.getPersistentData();
        if (!(data.get(RECORD) instanceof String raw)) return false;
        var row = CoopJson.parseObject(raw);
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean("$lpp_completed") || memory.getBoolean("$lpp_missionCompleted")) return true;
        LuddicPilgrimsPath mission;
        var current = memory.get(NativePilgrimVisits.REF);
        if (data.get(MISSION) instanceof LuddicPilgrimsPath retained) {
            if (current != retained) return false;
            mission = retained;
        } else {
            if (current != null || memory.getBoolean("$lpp_inProgress") || sector.getIntelManager() == null
                    || sector.getScripts() == null || sector.getStarSystem("yma") == null
                    || sector.getStarSystem("kumari kandam") == null) return false;
            var site = CoopWorldIdentityRegistry.resolveEntity(sector, (String) row.get("shrine"));
            mission = new LuddicPilgrimsPath();
            mission.setMissionId("lpp");
            mission.setGenRandom(new Random());
            try {
                mission.createAndAbortIfFailed(site == null ? null : site.getMarket(), false);
            } catch (RuntimeException | LinkageError failure) {
                mission.abort();
                throw failure;
            }
            if (mission.isMissionCreationAborted()) return false;
            data.put(MISSION, mission);
        }
        if (!NativeCareerMissions.registerPilgrimage(sector, mission, (String) row.get("actor"))) return false;
        if (mission.getCurrentStage() == null) mission.accept(null, null);
        if (!mission.isEnding() && !mission.isEnded()) {
            if (!sector.getIntelManager().getIntel().contains(mission)) sector.getIntelManager().addIntel(mission, true);
            if (!sector.getScripts().contains(mission)) sector.addScript(mission);
        }
        return mission.getCurrentStage() != null;
    }

    static Map<String, Object> view(SectorAPI sector, String actor) {
        var memory = sector.getMemoryWithoutUpdate();
        if (!(memory.get(NativePilgrimVisits.REF) instanceof LuddicPilgrimsPath mission) || mission.isEnding() || mission.isEnded())
            return Map.of("active", 0);
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || !actor.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id))) return Map.of("active", 0);
        var economy = sector.getEconomy();
        var world = economy == null ? null : economy.getMarket(NativePilgrimFinale.MARKET);
        int finale = mission.getCurrentStage() == LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD && world != null
                && world.getMemoryWithoutUpdate().getBoolean(ARRIVAL) ? 1 : 0;
        return Map.of("active", 1, "gilead", finale);
    }

    static void project(SectorAPI sector, Map<String, Object> body) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.get(NativePilgrimVisits.REF) != null) return;
        var world = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(NativePilgrimFinale.MARKET);
        var gilead = world == null ? null : world.getMemoryWithoutUpdate();
        boolean active = body.get("active") instanceof Number number && number.intValue() == 1;
        boolean finale = active && body.get("gilead") instanceof Number number && number.intValue() == 1;
        projectFlag(memory, IN_PROGRESS, active);
        if (gilead != null) projectFlag(gilead, ARRIVAL, finale);
    }

    private static void projectFlag(MemoryAPI memory, String flag, boolean active) {
        if (active) {
            if (memory.getBoolean(PROJECTED) || !memory.getBoolean(flag)) {
                memory.set(flag, true, .15f);
                memory.set(PROJECTED, true, .15f);
            }
        } else if (memory.getBoolean(PROJECTED)) {
            memory.unset(flag);
            memory.unset(PROJECTED);
        }
    }
}

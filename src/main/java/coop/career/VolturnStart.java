package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.ANewHope;
import com.fs.starfarer.api.impl.campaign.rulecmd.BeginMission;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Takes the actual Asharu bar offer into the room, preserving the original destination and fares. */
final class VolturnStart {
    static final String ASHARU = "asharu";
    static final String OPTION = "anh_cantinaAccept";
    static final String REQUEST = "ANH_PASSAGE_REQUEST";
    static final String REPLY = "ANH_PASSAGE_REPLY";
    private static final String RECORD = "coop.career.asharuApprovedPassage.v1";
    private static final String MISSION = "coop.career.asharuPassageMission.v1";
    private static final String STARTED = "coop.career.asharuPassageStarted.v1";
    private static final String HIGH_FARE = "$anh_chargeMore";

    record Passage(String request, boolean highFare) {
        Passage {
            if (!UUID.fromString(request).toString().equals(request)) throw new IllegalArgumentException("Invalid Asharu request");
        }
        Map<String, Object> wire() { return Map.of("request", request, "highFare", highFare ? 1 : 0); }
        static Passage read(Map<String, Object> row) {
            if (!(row.get("highFare") instanceof Number value) || value.longValue() < 0 || value.longValue() > 1)
                throw new IllegalArgumentException("Invalid Asharu fare");
            return new Passage((String) row.get("request"), value.longValue() == 1);
        }
    }

    private VolturnStart() { }

    private static MarketAPI market(SectorAPI sector, String id) {
        var economy = sector.getEconomy();
        var port = economy == null ? null : economy.getMarket(id);
        return port == null || port.isHidden() || !port.isInEconomy() ? null : port;
    }

    static Passage fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        var global = sector.getMemoryWithoutUpdate();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog || !(dialog.getPlugin() instanceof RuleBasedDialog rules)
                || rules.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != global || dialog.getOptionPanel() == null
                || !dialog.getOptionPanel().hasOption(OPTION)) return null;
        var target = dialog.getInteractionTarget();
        var asharu = market(sector, ASHARU);
        var speaker = target == null ? null : target.getActivePerson();
        var local = scopes.get(MemKeys.LOCAL);
        var player = scopes.get(MemKeys.PLAYER);
        if (asharu == null || target != asharu.getPrimaryEntity() || speaker == null || !People.ROBEDMAN.equals(speaker.getId())
                || local == null || !OPTION.equals(local.getString("$option")) || !local.getBoolean("$madeOffer")
                || player == null || Factions.DIKTAT.equals(player.getString("$fcm_faction"))) return null;
        var preview = global.get(BeginMission.TEMP_MISSION_KEY);
        if (!(preview instanceof ANewHope mission) || mission != global.get(VolturnInterception.REF)
                || mission.getCurrentStage() != null || mission.isMissionCreationAborted()) return null;
        return new Passage(UUID.randomUUID().toString(), local.getBoolean("$chargeMoreTerror") && global.getBoolean(HIGH_FARE));
    }

    static void discardPreview(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.get(BeginMission.TEMP_MISSION_KEY) instanceof ANewHope preview && preview.getCurrentStage() == null
                && preview == memory.get(VolturnInterception.REF)) {
            memory.unset(BeginMission.TEMP_MISSION_KEY);
            memory.unset(HIGH_FARE);
            preview.abort();
        }
    }

    static String accept(SectorAPI sector, VolturnPassage passage, String actor, Passage offer, boolean docked) {
        var data = sector.getPersistentData();
        if (data.get(RECORD) instanceof String raw) {
            var saved = CoopJson.parseObject(raw);
            if (!actor.equals(saved.get("actor")) || !offer.equals(Passage.read(saved))) return "TAKEN";
            return resume(sector, passage) ? "ACCEPTED" : null;
        }
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean("$anh_missionCompleted") || memory.getBoolean("$anh_inProgress")
                || memory.get(VolturnInterception.REF) != null) return "TAKEN";
        var source = market(sector, ASHARU);
        var destination = market(sector, "volturn");
        var people = sector.getImportantPeople();
        if (source == null || destination == null || !Factions.DIKTAT.equals(destination.getFactionId())
                || people == null || people.getPerson(People.ROBEDMAN) == null || memory.getFloat("$daysSinceStart") <= 30f
                || Factions.DIKTAT.equals(PersonalCommissions.forPlayer(sector, actor))) return "UNAVAILABLE";
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!docked || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || fleet.getBattle() != null || !NativeCareerMissions.near(fleet, source.getPrimaryEntity())) return null;
        if (NativeFieldContracts.combatCapital(fleet)) return "UNAVAILABLE";
        var receipt = new LinkedHashMap<>(offer.wire());
        receipt.put("actor", actor);
        data.put(RECORD, json(receipt));
        return resume(sector, passage) ? "ACCEPTED" : null;
    }

    static boolean resume(SectorAPI sector, VolturnPassage passage) {
        var data = sector.getPersistentData();
        if (!(data.get(RECORD) instanceof String raw)) return false;
        if (Boolean.TRUE.equals(data.get(STARTED))) return true;
        var saved = CoopJson.parseObject(raw);
        String actor = (String) saved.get("actor");
        var memory = sector.getMemoryWithoutUpdate();
        var source = market(sector, ASHARU);
        var intel = sector.getIntelManager();
        if (source == null || intel == null || sector.getScripts() == null) return false;
        ANewHope mission;
        if (data.get(MISSION) instanceof ANewHope retained) {
            if (memory.get(VolturnInterception.REF) != retained) return false;
            mission = retained;
        } else {
            if (memory.get(VolturnInterception.REF) != null || memory.getBoolean("$anh_inProgress")) return false;
            mission = new ANewHope();
            mission.setMissionId("anh");
            mission.setGenRandom(new Random());
            try {
                mission.createAndAbortIfFailed(source, false);
            } catch (RuntimeException | LinkageError failure) {
                mission.abort();
                throw failure;
            }
            if (mission.isMissionCreationAborted()) return false;
            data.put(MISSION, mission);
        }
        if (mission.getCurrentStage() == null) {
            String id = NativeCareerMissions.registerVolturn(sector, mission, actor);
            if (id == null || !passage.assign(id, mission, actor)) return false;
            if (Passage.read(saved).highFare()) memory.set(HIGH_FARE, true);
            else memory.unset(HIGH_FARE);
            mission.accept(null, null);
        }
        if (mission.getCurrentStage() != ANewHope.Stage.GO_TO_VOLTURN || mission.isEnding() || mission.isEnded()) return false;
        if (!intel.getIntel().contains(mission)) intel.addIntel(mission, true);
        if (!sector.getScripts().contains(mission)) sector.addScript(mission);
        data.put(STARTED, true);
        return true;
    }
}

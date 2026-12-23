package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Binds Ram's original post-raid proposal to the actual captain in a Diktat port. */
final class UsurpersOpening {
    static final String REQUEST = "SDTU_RAM_REQUEST";
    static final String REPLY = "SDTU_RAM_REPLY";
    static final String PROPOSAL = "$sdtu_ramDidProposal";
    static final String REF = "$sdtu_ref";
    private static final String WRAP = "sdtu_ramWrap";
    private static final String START = "sdtu_ramStartMission";
    private static final String RECORD = "coop.career.ramOfferApproval.v1";
    private static final String MISSION = "coop.career.ramOriginalMission.v1";
    private static final String STARTED = "coop.career.ramMissionStarted.v1";

    record Proposal(String request, String port) {
        Proposal {
            if (!UUID.fromString(request).toString().equals(request)) throw new IllegalArgumentException("Invalid Ram proposal");
            CareerBoard.word(port, 160);
        }
        Map<String, Object> wire() { return Map.of("request", request, "port", port); }
        static Proposal read(Map<String,Object> row) { return new Proposal((String) row.get("request"), (String) row.get("port")); }
    }

    private UsurpersOpening() { }

    private static MarketAPI diktatPort(SectorAPI sector, String id) {
        var economy = sector.getEconomy();
        var port = economy == null ? null : economy.getMarket(id);
        return port != null && port.isInEconomy() && !port.isHidden() && Factions.DIKTAT.equals(port.getFactionId()) ? port : null;
    }

    static Proposal fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        var global = sector.getMemoryWithoutUpdate();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog || !(dialog.getPlugin() instanceof RuleBasedDialog rules)
                || rules.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != global || !global.getBoolean("$didSDBarRaid")
                || global.getBoolean("$SDTU_barRaidDelay") || global.getFloat("$daysSinceStart") <= 60f || closed(global)) return null;
        var target = dialog.getInteractionTarget();
        var port = target == null ? null : target.getMarket();
        var ram = target == null ? null : target.getActivePerson();
        var local = scopes.get(MemKeys.LOCAL);
        var choices = dialog.getOptionPanel();
        var people = sector.getImportantPeople();
        if (port == null || diktatPort(sector, port.getId()) != port || target != port.getPrimaryEntity()
                || ram == null || people == null || people.getPerson(People.RAM) != ram || local == null || !START.equals(local.getString("$option"))
                || choices == null || !choices.hasOption(WRAP)) return null;
        return new Proposal(UUID.randomUUID().toString(), port.getId());
    }

    private static boolean closed(MemoryAPI memory) {
        return memory.getBoolean(PROPOSAL) || memory.getBoolean("$sdtu_missionCompleted")
                || memory.getBoolean("$sdtu_inProgress") || memory.get(REF) != null;
    }

    static String accept(SectorAPI sector, String actor, Proposal proposal, boolean docked) {
        var data = sector.getPersistentData();
        if (data.get(RECORD) instanceof String raw) {
            var saved = CoopJson.parseObject(raw);
            if (!actor.equals(saved.get("actor")) || !proposal.equals(Proposal.read(saved))) return "TAKEN";
            return resume(sector) ? "ACCEPTED" : null;
        }
        var memory = sector.getMemoryWithoutUpdate();
        if (closed(memory)) return "TAKEN";
        var port = diktatPort(sector, proposal.port());
        var people = sector.getImportantPeople();
        var faction = sector.getFaction(Factions.DIKTAT);
        if (port == null || faction == null || people == null || people.getPerson(People.RAM) == null
                || memory.getFloat("$daysSinceStart") <= 60f) return "UNAVAILABLE";
        var traveller = CoopGuestMirrorHandle.current(actor);
        if (!docked || traveller == null || !traveller.isAlive() || traveller.isDespawning() || traveller.isInHyperspaceTransition()
                || traveller.getBattle() != null || !NativeCareerMissions.near(traveller, port.getPrimaryEntity())) return null;
        var receipt = new LinkedHashMap<>(proposal.wire());
        receipt.put("actor", actor);
        data.put(RECORD, json(receipt));
        return resume(sector) ? "ACCEPTED" : null;
    }

    static boolean resume(SectorAPI sector) {
        var data = sector.getPersistentData();
        if (!(data.get(RECORD) instanceof String raw)) return false;
        if (Boolean.TRUE.equals(data.get(STARTED))) return true;
        var approved = CoopJson.parseObject(raw);
        var port = diktatPort(sector, Proposal.read(approved).port());
        var memory = sector.getMemoryWithoutUpdate();
        var intel = sector.getIntelManager();
        if (port == null || intel == null || sector.getScripts() == null) return false;
        TheUsurpers mission;
        if (data.get(MISSION) instanceof TheUsurpers retained) {
            if (memory.get(REF) != retained) return false;
            mission = retained;
        } else {
            if (closed(memory)) return false;
            mission = new TheUsurpers();
            mission.setMissionId("sdtu");
            mission.setGenRandom(new Random());
            try {
                mission.createAndAbortIfFailed(port, false);
            } catch (RuntimeException | LinkageError failure) {
                mission.abort();
                throw failure;
            }
            if (mission.isMissionCreationAborted()) return false;
            data.put(MISSION, mission);
        }
        if (mission.getCurrentStage() == null) {
            String actor = (String) approved.get("actor");
            if (!NativeCareerMissions.registerUsurpers(sector, mission, actor)) return false;
            mission.accept(null, null);
        }
        if (mission.getCurrentStage() == null || mission.isEnding() || mission.isEnded()) return false;
        memory.set(PROPOSAL, true);
        if (!intel.getIntel().contains(mission)) intel.addIntel(mission, true);
        if (!sector.getScripts().contains(mission)) sector.addScript(mission);
        data.put(STARTED, true);
        return true;
    }
}

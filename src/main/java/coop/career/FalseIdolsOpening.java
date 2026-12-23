package coop.career;

import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Starts Bornanew's original follow-up for the guest who answered his call. */
final class FalseIdolsOpening {
    static final String REQUEST = "BFFI_BORNANEW_REQUEST";
    static final String REPLY = "BFFI_BORNANEW_REPLY";
    static final String VIEW = "BFFI_BORNANEW_VIEW";
    private static final String CALL_PORT = "$coopFalseIdolsCallPort";
    private static final String INVITE = "$coopFalseIdolsInvite";
    private static final String REPRISE = "$coopFalseIdolsReprise";
    private static final String DID_START = "$bfin_didStart";
    private static final String SAID_LATER = "$bfin_saidNotNow";
    private static final String DONE = "$bfin_missionCompleted";
    private static final String BOARDING_PORT = "$bffi_bornanewLocation";
    private static final String MISSION = "coop.career.falseIdolsOriginalMission.v1";
    private static final String ACCEPT = "BFFI_accept";

    enum Step { DEFER, ACCEPT }

    record Decision(String id, String port, Step step) {
        Decision {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Invalid Bornanew decision");
            CareerBoard.word(port, 160);
        }
        Map<String, Object> wire() { return Map.of("id", id, "port", port, "step", step.name()); }
        static Decision read(Map<String, Object> body) {
            return new Decision((String) body.get("id"), (String) body.get("port"), Step.valueOf((String) body.get("step")));
        }
    }

    private record Approval(Decision decision, String player) {
        static Approval read(String value) {
            var row = CoopJson.parseObject(value);
            return new Approval(Decision.read(row), (String) row.get("player"));
        }
        String wire() {
            var row = new LinkedHashMap<>(decision.wire());
            row.put("player", player);
            return json(row);
        }
    }

    private FalseIdolsOpening() { }

    private static Map<String, String> approvals(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "falseIdolsOpening");
    }

    private static MarketAPI churchPort(SectorAPI sector, String port) {
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(port);
        return market != null && market.isInEconomy() && !market.isHidden()
                && Factions.LUDDIC_CHURCH.equals(market.getFactionId()) ? market : null;
    }

    private static PersonAPI bornanew(SectorAPI sector) {
        var people = sector.getImportantPeople();
        return people == null ? null : people.getPerson(People.BORNANEW);
    }

    private static CommDirectoryEntryAPI gileadContact(SectorAPI sector) {
        var person = bornanew(sector);
        var port = churchPort(sector, "gilead");
        return person != null && port != null && person.getMarket() == port && port.getCommDirectory() != null
                ? port.getCommDirectory().getEntryForPerson(People.BORNANEW) : null;
    }

    private static boolean available(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory.getBoolean("$lke_missionCompleted") && memory.getFloat("$daysSinceStart") > 90f
                && !memory.getBoolean("$lke_helpedFakeBornanewDeath") && !memory.getBoolean("$lke_fakeBornanewDeathButTold")
                && !memory.getBoolean("$lke_fakeBornanewDeathButToldWasJerk") && !memory.getBoolean("$bfin_delay")
                && !memory.getBoolean(DONE) && !memory.getBoolean("$bffi_missionCompleted") && !memory.getBoolean("$bffi_inProgress")
                && memory.get(FalseIdolsChoices.REF) == null && bornanew(sector) != null;
    }

    private static MarketAPI dialogPort(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog || !(dialog.getPlugin() instanceof RuleBasedDialog rules)
                || rules.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != sector.getMemoryWithoutUpdate()) return null;
        var target = dialog.getInteractionTarget();
        var port = target == null ? null : target.getMarket();
        return port != null && target == port.getPrimaryEntity() && churchPort(sector, port.getId()) == port ? port : null;
    }

    private static boolean qualified(SectorAPI sector) {
        var fleet = sector.getPlayerFleet();
        var personal = sector.getPlayerMemoryWithoutUpdate();
        var faction = sector.getPlayerFaction();
        return fleet != null && fleet.isTransponderOn() && personal != null && personal.getInt("$atrocities") == 0
                && faction != null && faction.isAtWorst(Factions.LUDDIC_CHURCH, RepLevel.SUSPICIOUS);
    }

    static boolean rememberCall(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var port = dialogPort(sector, dialog, scopes);
        var memory = sector.getMemoryWithoutUpdate();
        if (port == null || !memory.getBoolean(INVITE) || !qualified(sector)) return false;
        memory.set(CALL_PORT, port.getId());
        return true;
    }

    static Decision fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var port = dialogPort(sector, dialog, scopes);
        var local = scopes.get(MemKeys.LOCAL);
        var person = bornanew(sector);
        if (port == null || local == null || person == null || dialog.getInteractionTarget().getActivePerson() != person
                || dialog.getOptionPanel() == null) return null;
        String option = local.getString("$option");
        if (option == null || !dialog.getOptionPanel().hasOption(option)) return null;
        var memory = sector.getMemoryWithoutUpdate();
        boolean reprise = memory.getBoolean(REPRISE) && "gilead".equals(port.getId()) && gileadContact(sector) != null;
        boolean incoming = memory.getBoolean(INVITE) && memory.getBoolean(DID_START)
                && port.getId().equals(memory.getString(CALL_PORT)) && qualified(sector);
        if (!reprise && !incoming) return null;
        Step step = switch (option) {
            case ACCEPT -> Step.ACCEPT;
            case "BFIN_notNow", "BFIN_notNow2" -> Step.DEFER;
            default -> null;
        };
        return step == null ? null : new Decision(UUID.randomUUID().toString(), port.getId(), step);
    }

    static boolean blocksHost(SectorAPI sector, String option) {
        return option != null && (ACCEPT.equals(option) || "BFFI_shuttleBornanew".equals(option) || "BFFI_shuttleBornanew2".equals(option))
                && !approvals(sector).isEmpty();
    }

    static String decide(SectorAPI sector, String actor, Decision decision, boolean docked) {
        var ledger = approvals(sector);
        var accepted = ledger.get(Step.ACCEPT.name());
        if (accepted != null) {
            if (!new Approval(decision, actor).equals(Approval.read(accepted))) return "UNAVAILABLE";
            return resume(sector) ? "ACCEPTED" : null;
        }
        var deferred = ledger.get(Step.DEFER.name());
        if (deferred != null && !actor.equals(Approval.read(deferred).player())) return "UNAVAILABLE";
        var memory = sector.getMemoryWithoutUpdate();
        var port = churchPort(sector, decision.port());
        if (!available(sector) || port == null || (deferred == null && memory.getBoolean(DID_START))) return "UNAVAILABLE";
        if (deferred != null && decision.step() == Step.DEFER && decision.equals(Approval.read(deferred).decision())) return "DEFERRED";
        var traveller = CoopGuestMirrorHandle.current(actor);
        if (!docked || traveller == null || !traveller.isAlive() || traveller.isDespawning() || traveller.isInHyperspaceTransition()
                || traveller.getBattle() != null || !NativeCareerMissions.near(traveller, port.getPrimaryEntity())) return null;
        if (deferred == null && !traveller.isTransponderOn()) return "UNAVAILABLE";
        if (deferred != null && (!"gilead".equals(decision.port()) || gileadContact(sector) == null)) return "UNAVAILABLE";

        var approval = new Approval(decision, actor);
        if (decision.step() == Step.DEFER) {
            if (gileadContact(sector) == null) return "UNAVAILABLE";
            ledger.putIfAbsent(Step.DEFER.name(), approval.wire());
            memory.set(DID_START, true);
            return "DEFERRED";
        }
        if (sector.getIntelManager() == null || sector.getScripts() == null) return null;
        var mission = new BornanewFilesFalseIdols();
        mission.setMissionId("bffi");
        mission.setGenRandom(new Random());
        try {
            mission.createAndAbortIfFailed(port, false);
        } catch (RuntimeException | LinkageError failure) {
            mission.abort();
            throw failure;
        }
        if (mission.isMissionCreationAborted()) return "UNAVAILABLE";
        sector.getPersistentData().put(MISSION, mission);
        ledger.put(Step.ACCEPT.name(), approval.wire());
        return resume(sector) ? "ACCEPTED" : null;
    }

    static boolean resume(SectorAPI sector) {
        var ledger = approvals(sector);
        if (ledger.containsKey("accepted")) return true;
        var receipt = ledger.get(Step.ACCEPT.name());
        var memory = sector.getMemoryWithoutUpdate();
        var intel = sector.getIntelManager();
        var data = sector.getPersistentData();
        if (receipt == null || intel == null || sector.getScripts() == null
                || !(data.get(MISSION) instanceof BornanewFilesFalseIdols mission) || memory.get(FalseIdolsChoices.REF) != mission) return false;
        var approval = Approval.read(receipt);
        var transfers = new CareerTransfers(data, approval.player());
        if (mission.getCurrentStage() == null) {
            if (!NativeCareerMissions.registerFalseIdols(sector, mission, approval.player())) return false;
            NexMissionTravel.bind(mission, approval.player());
            mission.accept(null, null);
        }
        if (mission.getCurrentStage() != BornanewFilesFalseIdols.Stage.PICK_UP_BORNANEW) return false;
        if (!intel.getIntel().contains(mission)) intel.addIntel(mission, true);
        if (!sector.getScripts().contains(mission)) sector.addScript(mission);
        memory.set(DID_START, true);
        memory.set(DONE, true);
        memory.unset(SAID_LATER);
        memory.set(BOARDING_PORT, approval.decision().port());
        PersonalStoryStanding.queue(transfers, approval.decision().id(), approval.player(), bornanew(sector),
                Factions.LUDDIC_CHURCH, .05f, RepLevel.FRIENDLY, 0);
        ledger.put("accepted", approval.decision().id());
        return true;
    }

    static MarketAPI boardingPort(SectorAPI sector, BornanewFilesFalseIdols mission) {
        if (sector.getPersistentData().get(MISSION) != mission) return null;
        var port = sector.getMemoryWithoutUpdate().getString(BOARDING_PORT);
        return port == null ? null : churchPort(sector, port);
    }

    static void recordBoarding(SectorAPI sector, BornanewFilesFalseIdols mission, String actor) {
        if (sector.getPersistentData().get(MISSION) != mission) return;
        var ledger = approvals(sector);
        String id = ledger.get("accepted");
        if (id == null || ledger.containsKey("boarded")) return;
        CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(id + ".bffi.pickup", actor, "CREDITS", "", "", 50_000));
        var memory = sector.getMemoryWithoutUpdate();
        memory.unset(BOARDING_PORT);
        memory.set("$bornanewBadBoy", 0);
        ledger.put("boarded", actor);
    }

    static Map<String, Object> view(SectorAPI sector, String actor) {
        if (!available(sector)) return Map.of();
        var deferred = approvals(sector).get(Step.DEFER.name());
        if (deferred != null) return actor.equals(Approval.read(deferred).player()) ? Map.of("reprise", 1) : Map.of();
        return sector.getMemoryWithoutUpdate().getBoolean(DID_START) ? Map.of() : Map.of("invite", 1);
    }

    static void project(SectorAPI sector, Map<String, Object> body) {
        var memory = sector.getMemoryWithoutUpdate();
        if (body.get("invite") instanceof Number value && value.intValue() == 1) memory.set(INVITE, true, .15f);
        else memory.unset(INVITE);
        if (body.get("reprise") instanceof Number value && value.intValue() == 1) {
            memory.set(REPRISE, true, .15f);
            var contact = gileadContact(sector);
            if (contact != null) contact.setHidden(false);
        } else memory.unset(REPRISE);
    }
}

package coop.career;

import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The original Gilead audience and Jaspis commission, with one authoritative receipt for each payment. */
final class NativeKnightStart {
    static final String REQUEST = "LKE_JASPIS_REQUEST";
    static final String REPLY = "LKE_JASPIS_REPLY";
    static final String VIEW = "LKE_JASPIS_VIEW";
    static final String MARKET = "gilead";
    static final String WRAP_UP = "lpp_jaspisWrapUp5";
    static final String START_DIALOG = "lke_jaspisStart";
    static final String ACCEPT = "lke_jaspisStartEnd1";
    static final String ACCEPT_TRY = "lke_jaspisStartEnd1b";
    private static final String INVITE = "$coopKnightShrineInvite";
    private static final String OFFER = "$jaspisMadeOffer";
    private static final String PROJECTED_OFFER = "$coopJaspisProjection";
    private static final String MISSION = "coop.career.originalKnightMission.v1";

    enum Step { AUDIENCE, COMMISSION }

    record Request(String id, Step step) {
        Request {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("Invalid Jaspis request");
        }
        Map<String, Object> wire() { return Map.of("id", id, "step", step.name()); }
        static Request read(Map<String, Object> body) {
            return new Request((String) body.get("id"), Step.valueOf((String) body.get("step")));
        }
    }

    private record Approval(String actor, String request) {
        static Approval read(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Approval((String) row.get("actor"), (String) row.get("request"));
        }
        String wire() { return json(Map.of("actor", actor, "request", request)); }
        boolean matches(String actor, Request request) { return this.actor.equals(actor) && this.request.equals(request.id); }
    }

    private NativeKnightStart() { }

    private static Map<String, String> approvals(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "jaspisApprovals");
    }

    private static MarketAPI gilead(SectorAPI sector) {
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(MARKET);
        return market != null && market.isInEconomy() && !market.isHidden()
                && Factions.LUDDIC_CHURCH.equals(market.getFactionId()) && market.hasTag(Tags.LUDDIC_SHRINE) ? market : null;
    }

    private static PersonAPI person(SectorAPI sector) {
        var people = sector.getImportantPeople();
        return people == null ? null : people.getPerson(People.JASPIS);
    }

    private static CommDirectoryEntryAPI contact(SectorAPI sector, MarketAPI market) {
        var person = person(sector);
        return person != null && market != null && person.getMarket() == market && market.getCommDirectory() != null
                ? market.getCommDirectory().getEntryForPerson(People.JASPIS) : null;
    }

    static Request fromDialog(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var ui = sector.getCampaignUI();
        if (ui == null || ui.getCurrentInteractionDialog() != dialog || !(dialog.getPlugin() instanceof RuleBasedDialog nativeRules)
                || nativeRules.getMemoryMap() != scopes || scopes.get(MemKeys.GLOBAL) != sector.getMemoryWithoutUpdate()) return null;
        var target = dialog.getInteractionTarget();
        var market = gilead(sector);
        var local = scopes.get(MemKeys.LOCAL);
        if (market == null || target == null || target.getMarket() != market || local == null || dialog.getOptionPanel() == null)
            return null;
        String option = local.getString("$option");
        if (option == null || !dialog.getOptionPanel().hasOption(option)) return null;
        if (WRAP_UP.equals(option)) return new Request(UUID.randomUUID().toString(), Step.AUDIENCE);
        if ((ACCEPT.equals(option) || ACCEPT_TRY.equals(option)) && target.getActivePerson() == person(sector)
                && contact(sector, market) != null) return new Request(UUID.randomUUID().toString(), Step.COMMISSION);
        return null;
    }

    static boolean blocksHost(SectorAPI sector, String option) {
        if (WRAP_UP.equals(option)) return NativePilgrimFinale.guestFinished(sector) != null;
        return (START_DIALOG.equals(option) || ACCEPT.equals(option) || ACCEPT_TRY.equals(option))
                && (approvals(sector).containsKey(Step.AUDIENCE.name()) || approvals(sector).containsKey(Step.COMMISSION.name()));
    }

    static String decide(SectorAPI sector, String actor, Request request, boolean docked) {
        var ledger = approvals(sector);
        String raw = ledger.get(request.step().name());
        if (raw != null) {
            if (!Approval.read(raw).matches(actor, request)) return "UNAVAILABLE";
            return resume(sector, request.step()) ? "DONE" : null;
        }
        var market = gilead(sector);
        var entry = contact(sector, market);
        var memory = sector.getMemoryWithoutUpdate();
        if (entry == null || closed(memory)) return "UNAVAILABLE";
        var fleet = CoopGuestMirrorHandle.current(actor);
        if (!docked || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.isInHyperspaceTransition()
                || fleet.getBattle() != null || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())) return null;
        String audience = ledger.get(Step.AUDIENCE.name());
        if (request.step() == Step.AUDIENCE) {
            if (memory.getBoolean(OFFER) || !actor.equals(NativePilgrimFinale.guestFinished(sector))) return "UNAVAILABLE";
        } else if (!memory.getBoolean(OFFER) || entry.isHidden()
                || audience != null && !actor.equals(Approval.read(audience).actor())) {
            return "UNAVAILABLE";
        }
        ledger.put(request.step().name(), new Approval(actor, request.id()).wire());
        return resume(sector, request.step()) ? "DONE" : null;
    }

    private static boolean closed(MemoryAPI memory) {
        return memory.getBoolean("$lke_missionCompleted") || memory.getBoolean("$lke_inProgress") || memory.get(NativeKnightOptions.REF) != null;
    }

    static boolean resume(SectorAPI sector) {
        resume(sector, Step.AUDIENCE);
        return resume(sector, Step.COMMISSION);
    }

    private static boolean resume(SectorAPI sector, Step step) {
        var ledger = approvals(sector);
        String saved = ledger.get(step.name());
        if (saved == null) return false;
        if (ledger.containsKey(step.name() + ".done")) return true;
        var approval = Approval.read(saved);
        var data = sector.getPersistentData();
        var market = gilead(sector);
        var entry = contact(sector, market);
        if (entry == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (step == Step.AUDIENCE) {
            entry.setHidden(false);
            memory.set(OFFER, true);
            memory.unset("$lpp_playerRejectedJaspisRoute");
            memory.unset("$lpp_playerRejectedFirstJaspisMeeting");
            CareerTransfers.queue(data, new CareerTransfers.Effect(approval.request() + ".jaspis.story", approval.actor(), "STORY", "", "", 1));
        } else {
            if (!startMission(sector, market, approval.actor())) return false;
            memory.unset(OFFER);
            CareerTransfers.queue(data, new CareerTransfers.Effect(approval.request() + ".jaspis.advance", approval.actor(), "CREDITS", "", "", 25_000));
        }
        ledger.put(step.name() + ".done", approval.request());
        return true;
    }

    private static boolean startMission(SectorAPI sector, MarketAPI market, String actor) {
        var data = sector.getPersistentData();
        var manager = sector.getIntelManager();
        if (manager == null || sector.getScripts() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        LuddicKnightErrant mission;
        if (data.get(MISSION) instanceof LuddicKnightErrant retained) {
            if (memory.get(NativeKnightOptions.REF) != retained) return false;
            mission = retained;
        } else {
            if (closed(memory) || !memory.getBoolean(OFFER)) return false;
            mission = new LuddicKnightErrant();
            mission.setMissionId("lke");
            mission.setGenRandom(new Random());
            try {
                mission.createAndAbortIfFailed(market, false);
            } catch (RuntimeException | LinkageError failure) {
                mission.abort();
                throw failure;
            }
            if (mission.isMissionCreationAborted()) return false;
            data.put(MISSION, mission);
        }
        if (mission.getCurrentStage() == null) {
            if (!NativeCareerMissions.registerKnight(sector, mission, actor)) return false;
            NexMissionTravel.bind(mission, actor);
            mission.accept(null, null);
        }
        if (mission.getCurrentStage() == null || mission.isEnding() || mission.isEnded()) return false;
        if (!manager.getIntel().contains(mission)) manager.addIntel(mission, true);
        if (!sector.getScripts().contains(mission)) sector.addScript(mission);
        return true;
    }

    static Map<String, Object> view(SectorAPI sector, String actor) {
        var market = gilead(sector);
        var memory = sector.getMemoryWithoutUpdate();
        if (market == null || closed(memory)) return Map.of();
        String audience = approvals(sector).get(Step.AUDIENCE.name());
        if (memory.getBoolean(OFFER) && (audience == null || actor.equals(Approval.read(audience).actor())))
            return Map.of("offer", 1);
        return !memory.getBoolean(OFFER) && audience == null && actor.equals(NativePilgrimFinale.guestFinished(sector))
                ? Map.of("invite", 1) : Map.of();
    }

    static void project(SectorAPI sector, Map<String, Object> body) {
        var memory = sector.getMemoryWithoutUpdate();
        if (body.get("invite") instanceof Number invite && invite.intValue() == 1) memory.set(INVITE, true, .15f);
        else memory.unset(INVITE);
        if (body.get("offer") instanceof Number offer && offer.intValue() == 1 && !closed(memory)) {
            var entry = contact(sector, gilead(sector));
            if (entry != null) entry.setHidden(false);
            if (!memory.getBoolean(OFFER) || memory.getBoolean(PROJECTED_OFFER)) {
                memory.set(OFFER, true, .15f);
                memory.set(PROJECTED_OFFER, true, .15f);
            }
        } else if (memory.getBoolean(PROJECTED_OFFER)) {
            memory.unset(OFFER);
            memory.unset(PROJECTED_OFFER);
        }
    }
}

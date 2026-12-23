package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseManager;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;
import coop.colony.CoopColonyProvenance;
import coop.combat.CoopBattleResult;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Starts the original, unique planetkiller mission when the exact Nexus defeat returns to campaign. */
public final class NativePlanetkillerStart {
    private static final String RECEIPT = "coop.career.planetkillerNexusStart.v1";
    private static final String PATHER_RECEIPT = "coop.career.planetkillerPatherStart.v1";
    private static final String START_MISSION = "coop.career.planetkillerStartMission.v1";
    private static final String SOLO_PERMITS = "planetkillerNexusSolo";
    private static final String NEXUS = "$core_pkNexus";
    private static final String DISCOVERED = "$pk_startedAtNexus";
    private static final String COORDINATES = NativePlanetkillerRelay.COORDINATES;
    static final String LEAD = "pkPather_where";
    static final String ACCEPT = "coopPkLeadAccept";
    static final String LIE = "coopPkLeadLie";
    static final String REQUEST = "PK_PATHER_LEAD";
    static final String REPLY = "PK_PATHER_LEAD_REPLY";

    record PatherLead(String request, String market, String speaker, String promise) {
        PatherLead {
            if (!UUID.fromString(request).toString().equals(request) || !List.of("TRUE", "LIE").contains(promise))
                throw new IllegalArgumentException("Invalid planetkiller lead");
            CareerBoard.word(market, 160);
            CareerBoard.word(speaker, 160);
        }
        Map<String, Object> wire() { return Map.of("request", request, "market", market, "speaker", speaker, "promise", promise); }
        static PatherLead read(Map<String, Object> row) {
            return new PatherLead((String) row.get("request"), (String) row.get("market"),
                    (String) row.get("speaker"), (String) row.get("promise"));
        }
    }

    private NativePlanetkillerStart() { }

    static PatherLead localPatherLead(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option) {
        var ui = sector.getCampaignUI();
        if (ui == null || dialog == null || ui.getCurrentInteractionDialog() != dialog
                || !(dialog.getPlugin() instanceof RuleBasedDialog nativeRules) || nativeRules.getMemoryMap() != scopes
                || scopes.get(MemKeys.GLOBAL) != sector.getMemoryWithoutUpdate() || !dialog.getOptionPanel().hasOption(option)) return null;
        var target = dialog.getInteractionTarget();
        var person = target == null ? null : target.getActivePerson();
        var market = target == null ? null : target.getMarket();
        var local = scopes.get(MemKeys.LOCAL);
        if (market == null || market.getPrimaryEntity() != target || person == null || local == null
                || !option.equals(local.getString("$option")) || person.getMemoryWithoutUpdate() == null
                || !person.getMemoryWithoutUpdate().getBoolean(LuddicPathBaseIntel.PATHER_BASE_COMMANDER)) return null;
        return new PatherLead(UUID.randomUUID().toString(), market.getId(), person.getId(), LIE.equals(option) ? "LIE" : "TRUE");
    }

    static boolean showPatherOffer(InteractionDialogAPI dialog) {
        dialog.getOptionPanel().clearOptions();
        dialog.getTextPanel().addPara("左径指挥官愿意提供余晖巢穴的线索，条件是你答应带回行星杀手。");
        dialog.getOptionPanel().addOption("答应交回行星杀手", ACCEPT);
        dialog.getOptionPanel().addOption("假意答应，先查线索", LIE);
        dialog.getOptionPanel().addOption("切断通讯", "cutCommLink");
        return true;
    }

    static String acceptPather(SectorAPI sector, String actor, PatherLead lead) {
        var data = sector.getPersistentData();
        if (data.get(PATHER_RECEIPT) instanceof String raw) {
            var saved = CoopJson.parseObject(raw);
            if (!actor.equals(saved.get("actor")) || !lead.request().equals(saved.get("request")))
                return "TAKEN";
            return resumePather(sector, actor) ? "ACCEPTED" : null;
        }
        var memory = sector.getMemoryWithoutUpdate();
        if (data.containsKey(RECEIPT) || memory.getBoolean("$pk_recovered") || memory.getBoolean("$pk_missionCompleted")
                || memory.getBoolean("$pk_inProgress") || memory.get(NativePlanetkillerRelay.REF) != null)
            return "TAKEN";
        var fleet = CoopGuestMirrorHandle.current(actor);
        var market = sector.getEconomy().getMarket(lead.market());
        if (market == null || fleet == null || !fleet.isAlive() || fleet.getBattle() != null
                || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())) return null;
        var directory = market.getCommDirectory();
        boolean commander = directory != null && directory.getEntriesCopy().stream().anyMatch(entry ->
                entry.getEntryData() instanceof com.fs.starfarer.api.characters.PersonAPI person
                        && lead.speaker().equals(person.getId()) && NativePatherPlanetkiller.leadCommander(sector, market.getPrimaryEntity(), person));
        if (!commander || !hasActiveCells(sector, actor)) return "INELIGIBLE";
        if (!(data.get(NEXUS) instanceof CampaignFleetAPI nexus) || !nexus.isAlive())
            return "NEXUS_GONE";
        var row = new java.util.LinkedHashMap<>(lead.wire());
        row.put("actor", actor);
        data.put(PATHER_RECEIPT, json(row));
        return resumePather(sector, actor) ? "ACCEPTED" : null;
    }

    private static boolean hasActiveCells(SectorAPI sector, String actor) {
        return sector.getEconomy().getMarketsCopy().stream().anyMatch(market ->
                market.isPlayerOwned() && market.isInEconomy() && actor.equals(CoopColonyProvenance.owner(market))
                        && market.hasCondition(Conditions.PATHER_CELLS)
                        && LuddicPathBaseManager.getLuddicPathMarketInterest(market) > 0f);
    }

    private static boolean resumePather(SectorAPI sector, String actor) {
        var data = sector.getPersistentData();
        var receipt = CoopJson.parseObject((String) data.get(PATHER_RECEIPT));
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean("$pk_recovered") || memory.getBoolean("$pk_missionCompleted")) return true;
        var mission = startMission(sector, sector.getEconomy().getMarket((String) receipt.get("market")));
        if (mission == null) return false;
        memory.set("$pk_startedAtPather", true);
        if ("TRUE".equals(receipt.get("promise"))) memory.set("$toldPathWillGiveThemPK", true);
        return accept(sector, mission, actor);
    }

    public static void beginGuestSolo(SectorAPI sector, String round, String actor, String target) {
        if (sector == null || !(sector.getPersistentData().get(NEXUS) instanceof CampaignFleetAPI nexus)
                || !target.equals(nexus.getId()) || sector.getEntityById(target) != nexus || !nexus.isAlive() || nexus.getMemoryWithoutUpdate() == null
                || !nexus.getMemoryWithoutUpdate().getBoolean(NEXUS)) return;
        var permits = CareerBoard.table(sector.getPersistentData(), SOLO_PERMITS);
        if (permits.size() < 64) permits.putIfAbsent(round, solo(actor, target));
    }

    private static String solo(String actor, String target) { return json(Map.of("actor", actor, "target", target)); }

    public static void recordGuestNexusVictory(SectorAPI sector, CoopBattleResult result) {
        if (sector == null || sector != Global.getSector() || !"WIN".equals(result.outcome())) return;
        var data = sector.getPersistentData();
        if (!(data.get(NEXUS) instanceof CampaignFleetAPI nexus) || nexus.getId() == null
                || nexus.getMemoryWithoutUpdate() == null || !nexus.getMemoryWithoutUpdate().getBoolean(NEXUS)
                || !result.destroyedFleetIds().contains(nexus.getId()))
            return;
        String actor = result.engagingPlayerId();
        String round = result.battleId();
        String target = nexus.getId();
        var defeat = CoopEncounterRounds.defeat(data, round, target);
        if (defeat == null && result.destroyedFleetIds().equals(List.of(target)) && result.survivingFleets().isEmpty()
                && solo(actor, target).equals(CareerBoard.table(data, SOLO_PERMITS).get(round))) {
            var scope = CoopEncounterRounds.get(data, round);
            if (scope == null) scope = CoopEncounterRounds.seal(data, round, "", actor, actor, Set.of(actor), Set.of(target));
            if (Set.of(actor).equals(scope.players()) && Set.of(target).equals(scope.targets()) && actor.equals(scope.authority())) {
                CoopEncounterRounds.confirmDefeat(data, round, actor, target, sector.getClock().getTimestamp());
                CoopEncounterRounds.settleDefeatReturn(data, round, actor, target);
                defeat = CoopEncounterRounds.defeat(data, round, target);
            }
        }
        if (defeat == null || !defeat.returnSettled() || !result.engagingPlayerId().equals(defeat.authority())) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (data.containsKey(PATHER_RECEIPT) || memory.getBoolean("$pk_recovered") || memory.getBoolean("$pk_missionCompleted")
                || memory.get(NativePlanetkillerRelay.REF) != null && !data.containsKey(RECEIPT)) return;
        data.putIfAbsent(RECEIPT, json(Map.of("actor", defeat.authority(), "round", result.battleId(), "target", nexus.getId())));
        CareerBoard.table(data, SOLO_PERMITS).remove(round);
    }

    static void resume(SectorAPI sector) {
        var data = sector.getPersistentData();
        if (data.get(PATHER_RECEIPT) instanceof String pather) {
            resumePather(sector, (String) CoopJson.parseObject(pather).get("actor"));
            return;
        }
        if (!(data.get(RECEIPT) instanceof String raw)) return;
        var receipt = CoopJson.parseObject(raw);
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean("$pk_recovered") || memory.getBoolean("$pk_missionCompleted")) return;
        var nexus = data.get(NEXUS);
        if (!(nexus instanceof CampaignFleetAPI fleet) || !fleet.getId().equals(receipt.get("target"))
                || fleet.isAlive() && !fleet.isDespawning() && !fleet.isExpired()) return;
        var defeat = CoopEncounterRounds.defeat(data, (String) receipt.get("round"), fleet.getId());
        if (defeat == null || !defeat.returnSettled() || !defeat.authority().equals(receipt.get("actor"))) return;
        var current = memory.get(NativePlanetkillerRelay.REF);
        if (current != null && current != data.get(START_MISSION)) return;
        memory.set(DISCOVERED, true);
        memory.set(COORDINATES, true);
        var mission = startMission(sector, null);
        if (mission != null) accept(sector, mission, defeat.authority());
    }

    private static RecoverAPlanetkiller startMission(SectorAPI sector, MarketAPI source) {
        var memory = sector.getMemoryWithoutUpdate();
        var data = sector.getPersistentData();
        var current = memory.get(NativePlanetkillerRelay.REF);
        var retained = data.get(START_MISSION);
        if (retained instanceof RecoverAPlanetkiller mission) return current == mission ? mission : null;
        if (current != null || memory.getBoolean("$pk_inProgress") || sector.getIntelManager() == null || sector.getScripts() == null)
            return null;
        var mission = create(source);
        if (mission != null) data.put(START_MISSION, mission);
        return mission;
    }

    static RecoverAPlanetkiller create(MarketAPI source) {
        var mission = new RecoverAPlanetkiller();
        mission.setMissionId("pk");
        mission.setGenRandom(new Random());
        try {
            mission.createAndAbortIfFailed(source, false);
        } catch (RuntimeException | LinkageError failure) {
            mission.abort();
            throw failure;
        }
        return mission.isMissionCreationAborted() ? null : mission;
    }

    static boolean accept(SectorAPI sector, RecoverAPlanetkiller mission, String actor) {
        if (!NativeCareerMissions.registerPlanetkillerLead(sector, mission, actor)) return false;
        if (mission.getCurrentStage() == null) mission.accept(null, null);
        if (!mission.isEnding() && !mission.isEnded()) {
            if (!sector.getIntelManager().getIntel().contains(mission)) sector.getIntelManager().addIntel(mission, true);
            if (!sector.getScripts().contains(mission)) sector.addScript(mission);
        }
        return mission.getCurrentStage() != null;
    }
}

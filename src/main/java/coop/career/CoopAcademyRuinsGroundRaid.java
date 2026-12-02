package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.GroundRaidObjectivesListener.RaidResultData;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjective;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjectiveAdder;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.HostileFleetNearbyAndAware;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Executes the stock DECIV non-market raid locally and hands the resulting data to the authorized executor. */
public final class CoopAcademyRuinsGroundRaid {
    static final String KIND = "ACADEMY_DECIV_GROUND_RAID";
    static final String CHOICE = "OPEN_DECIV_NATIVE_GROUND_RAID";
    private static final String GOT_DATA = "$gaData_gotData";
    private static final String GAVE_COORDINATES = "$gaData_gaveCoordsToPirates";
    private static final String OBJECTIVE = "gaData";
    private static final int XP = 5000;
    private static final String RETURN_MENU = "CoopDecivGroundRaidMenu";
    private static final String SUCCESS_TRIGGER = "CoopDecivGroundRaidFinished";
    private static final String NATIVE_RESULT = "coop.career.decivGroundNativeResult.";
    private static final String NATIVE_TEMP = "$MarketCMD_temp";
    private static final Set<String> TARGETS = Set.of("library", "datavault", "archive", "laboratory");

    private enum State { PERMITTED, RESOLVING, READY, APPLIED, REFUSED }

    private record Attempt(String owner, String planet, String target, String token, boolean received) {
        Attempt receivedData() { return new Attempt(owner, planet, target, token, true); }
        CareerTransfers.Effect effect() { return new CareerTransfers.Effect(token, owner, KIND, target, planet, 1); }
        String wire() { return json(Map.of("owner", owner, "planet", planet, "target", target, "token", token, "received", received ? 1 : 0)); }
        static Attempt read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Attempt((String) row.get("owner"), (String) row.get("planet"), (String) row.get("target"),
                    (String) row.get("token"), ((Number) row.get("received")).intValue() == 1);
        }
    }

    private record Permit(String token, String owner, String planet, String target, String hash, State state, int losses) {
        Permit next(State state, int losses) { return new Permit(token, owner, planet, target, hash, state, losses); }
        String wire() { return json(Map.of("token", token, "owner", owner, "planet", planet, "target", target,
                "hash", hash, "state", state.name(), "losses", losses)); }
        static Permit read(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Permit((String) row.get("token"), (String) row.get("owner"), (String) row.get("planet"), (String) row.get("target"),
                    (String) row.get("hash"), State.valueOf((String) row.get("state")), ((Number) row.get("losses")).intValue());
        }
    }

    private static Map<String, String> attempts(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyRuinsGroundRaids"); }
    private static Map<String, String> permits(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyRuinsGroundPermits"); }
    private static Map<String, String> sites(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), "academyRuinsGroundPermitSites"); }

    static boolean pending(SectorAPI sector, String missionId) { return attempts(sector).containsKey(missionId); }

    private static boolean owns(SectorAPI sector, String id, String owner) {
        return owner.equals(CareerBoard.table(sector.getPersistentData(), "owners").get(id));
    }

    private static PlanetAPI target(SectorAPI sector, CoopAcademyRuinsMission mission) {
        var world = sector.getMemoryWithoutUpdate();
        var site = mission.distractionTarget();
        if (world == null || world.get(CoopAcademyRuinsMission.REFERENCE) != mission || world.getBoolean(GOT_DATA)
                || world.getBoolean(GAVE_COORDINATES) || mission.isEnding() || mission.isEnded()
                || !validPlanet(sector, site)) return null;
        return (PlanetAPI) site;
    }

    static boolean available(SectorAPI sector, CoopAcademyRuinsMission mission, String id, String owner,
                             CampaignFleetAPI actor, ResearchCustody.Entry entry) {
        return entry != null && "BEFORE".equals(entry.state()) && owns(sector, id, owner)
                && id.equals(NativeCareerMissions.savedIdentity(sector, mission)) && !pending(sector, id)
                && !CoopAcademyRuinsDistraction.pending(sector, id) && !CoopAcademyRuinsParley.pending(sector, id)
                && attempts(sector).size() < 4096
                && actor != null && actor != sector.getPlayerFleet() && actor.isAlive() && !actor.isDespawning() && actor.getBattle() == null
                && NativeCareerMissions.near(actor, target(sector, mission)) && !CoopAcademyRuinsMission.adjacentThreat(actor);
    }

    static boolean begin(SectorAPI sector, CoopAcademyRuinsMission mission, String id, String owner, CampaignFleetAPI actor,
                         ResearchCustody custody, CareerTransfers transfers) {
        if (!available(sector, mission, id, owner, actor, custody.get(id)) || Global.getFactory() == null) return false;
        var context = Global.getFactory().createMemory();
        var site = target(sector, mission);
        if (site == null || context == null || Float.compare(GADataFromRuins.RAID_DIFFICULTY, 100f) != 0) return false;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, context));
        String value = context.getString("$gaData_target");
        if (!valid(value, site.getId(), 1) || !"DECIV".equals(context.getString("$gaData_variation"))) return false;
        var row = new Attempt(owner, site.getId(), value, "deciv-ground." + UUID.randomUUID(), false);
        attempts(sector).put(id, row.wire());
        transfers.queue(row.effect());
        return true;
    }

    static void advance(SectorAPI sector, CoopAcademyRuinsMission mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var journal = attempts(sector);
        var row = Attempt.read(journal.get(id));
        if (row == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission)) || !owns(sector, id, row.owner())) return;
        if (!row.received()) {
            switch (transfers.status(row.effect().id())) {
                case "PENDING" -> { transfers.queue(row.effect()); return; }
                case "REFUSED" -> { journal.remove(id); return; }
                case "APPLIED" -> {
                    var site = target(sector, mission);
                    if (site == null || !row.planet().equals(site.getId())) return;
                    row = row.receivedData();
                    journal.put(id, row.wire());
                }
                default -> { return; }
            }
        }
        var world = sector.getMemoryWithoutUpdate();
        var site = mission.originalPlanet();
        if (world == null || world.get(CoopAcademyRuinsMission.REFERENCE) != mission || site == null
                || !row.planet().equals(site.getId()) || sector.getEntityById(row.planet()) != site || !site.isAlive()) return;
        if (mission.getCurrentStage() == Stage.GO_TO_RUINS) {
            world.set(GOT_DATA, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (mission.getCurrentStage() != Stage.GET_IN_COMMS_RANGE || !world.getBoolean(GOT_DATA)) return;
        var entry = custody.observe(id, Stage.GET_IN_COMMS_RANGE.name(), true, true, row.owner());
        if (row.owner().equals(entry.holder())) journal.remove(id);
    }

    static boolean valid(String item, String planet, int quantity) {
        return item != null && TARGETS.contains(item) && planet != null && !planet.isBlank() && planet.length() <= 160 && quantity == 1;
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI actor) {
        var sector = Global.getSector();
        if (!guest(sector) || actor == null || sector.getPlayerFleet() != actor || !localOwner(sector, effect.player())) return "WAIT";
        var row = Permit.read(permits(sector).get(effect.id()));
        if (row != null) return hash.equals(row.hash()) ? switch (row.state()) {
            case APPLIED -> "APPLIED";
            case REFUSED -> "REFUSED";
            default -> "WAIT";
        } : "REVIEW";
        var planet = sector.getEntityById(effect.payload());
        if (!validPlanet(sector, planet) || permits(sector).size() >= 4096) return "WAIT";
        var active = localPermit(sector, planet);
        if (active != null && active.state() != State.APPLIED && active.state() != State.REFUSED) return "WAIT";
        row = new Permit(effect.id(), effect.player(), effect.payload(), effect.item(), hash, State.PERMITTED, 0);
        save(sector, row);
        sites(sector).put(row.planet(), row.token());
        return "WAIT";
    }

    private static boolean localOwner(SectorAPI sector, String owner) {
        return owner.equals(sector.getPersistentData().get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
    }

    private static boolean guest(SectorAPI sector) {
        return sector != null && sector.getPersistentData() != null && sector.getMemoryWithoutUpdate() != null
                && sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG);
    }

    private static boolean validPlanet(SectorAPI sector, SectorEntityToken target) {
        return target instanceof PlanetAPI planet && planet.isAlive() && planet.hasCondition(Conditions.DECIVILIZED)
                && planet.getMarket() != null && !planet.getMarket().isInEconomy()
                && planet.getId() != null && sector.getEntityById(planet.getId()) == planet;
    }

    private static Permit localPermit(SectorAPI sector, SectorEntityToken site) {
        if (!guest(sector) || !validPlanet(sector, site)) return null;
        var token = sites(sector).get(site.getId());
        var row = token == null ? null : Permit.read(permits(sector).get(token));
        return row != null && site.getId().equals(row.planet()) && localOwner(sector, row.owner()) ? row : null;
    }

    private static void save(SectorAPI sector, Permit row) { permits(sector).put(row.token(), row.wire()); }

    /** The companion rule only opens the original non-market menu for the physically present permit owner. */
    public static boolean rule(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (dialog == null || sector == null) return false;
        var site = dialog.getInteractionTarget();
        if ("isolated".equals(action)) {
            var row = localPermit(sector, site);
            if (row != null && row.state() == State.READY) return true;
            var temp = !guest(sector) || site == null ? null : tempFor(site);
            return temp != null && temp.objectives != null && temp.objectives.stream().anyMatch(
                    candidate -> candidate instanceof CustomRaidObjective objective && objective.adder instanceof ScopedObjective);
        }
        var row = localPermit(sector, site);
        if (row == null) return false;
        var player = sector.getPlayerFleet();
        boolean nearby = player != null && player.isAlive() && !player.isDespawning() && player.getBattle() == null
                && NativeCareerMissions.near(player, site);
        return switch (action) {
            case "open" -> nearby && (row.state() != State.REFUSED && row.state() != State.APPLIED);
            case "menu" -> show(sector, dialog, memoryMap, row, nearby);
            case "prepare" -> nearby && row.state() == State.PERMITTED && prepare(sector, dialog, memoryMap, row);
            case "confirm" -> nearby && new NativeMarketRaid(sector, row).execute(null, dialog, Misc.tokenize("raidConfirm"), memoryMap);
            case "continue" -> nearby && row.state() == State.READY && restoreObjective(sector, site, row)
                    && new NativeMarketRaid(sector, row).execute(null, dialog, Misc.tokenize("raidConfirmContinue"), memoryMap);
            case "cancel" -> nearby && cancel(sector, dialog, row);
            default -> false;
        };
    }

    private static boolean show(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap, Permit row, boolean nearby) {
        if (!nearby) return false;
        var options = dialog.getOptionPanel();
        options.clearOptions();
        if (row.state() == State.PERMITTED) {
            options.addOption("考虑派遣陆战队回收学院资料", "coopDecivNativeRaidPrepare");
            if (hostile(dialog, memoryMap)) options.setEnabled("coopDecivNativeRaidPrepare", false);
            options.addOption("撤回本机突袭授权", "coopDecivNativeRaidCancel");
        } else if (row.state() == State.READY && restoreObjective(sector, dialog.getInteractionTarget(), row)) {
            options.addOption("查看原版地面行动结果", MarketCMD.RAID_CONFIRM_CONTINUE);
        } else {
            dialog.getTextPanel().addPara("地面行动结果待核对。");
        }
        options.addOption("离开", "defaultLeave");
        return true;
    }

    private static boolean cancel(SectorAPI sector, InteractionDialogAPI dialog, Permit row) {
        if (row.state() != State.PERMITTED) return false;
        save(sector, row.next(State.REFUSED, 0));
        if (sector.getListenerManager() != null) {
            for (var adder : List.copyOf(sector.getListenerManager().getListeners(ScopedObjective.class))) {
                if (adder.matches(row, dialog.getInteractionTarget())) adder.retire(sector);
            }
        }
        dialog.dismiss();
        return true;
    }

    private static boolean prepare(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap, Permit row) {
        if (sector.getListenerManager() == null || hostile(dialog, memoryMap)) return false;
        var entity = dialog.getInteractionTarget();
        var memory = BaseCommandPlugin.getEntityMemory(memoryMap);
        if (memory == null || memory != entity.getMemoryWithoutUpdate()) return false;
        memory.set("$raidDifficulty", 100f);
        memory.set("$raidGoBackTrigger", RETURN_MENU);
        memory.set("$raidRestrictToTrigger", SUCCESS_TRIGGER, 0f);
        var existing = sector.getListenerManager().getListeners(ScopedObjective.class);
        if (existing == null || existing.stream().noneMatch(adder -> adder.matches(row, entity))) new ScopedObjective(entity, row);
        return new NativeMarketRaid(sector, row).execute(null, dialog, Misc.tokenize("raidNonMarket"), memoryMap);
    }

    private static boolean hostile(InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
        return new HostileFleetNearbyAndAware().execute(null, dialog, List.of(), memoryMap);
    }

    private static MarketCMD.TempData tempFor(SectorEntityToken site) {
        var memory = site.getMarket() == null ? site.getMemoryWithoutUpdate() : site.getMarket().getMemoryWithoutUpdate();
        return memory != null && memory.get(NATIVE_TEMP) instanceof MarketCMD.TempData temp ? temp : null;
    }

    private static ScopedObjective objective(MarketCMD.TempData temp, Permit row, SectorEntityToken site) {
        if (temp == null || !temp.nonMarket || temp.raidType != MarketCMD.RaidType.VALUABLE || temp.objectives == null
                || temp.objectives.size() != 1 || !(temp.objectives.get(0) instanceof CustomRaidObjective objective)
                || !(objective.adder instanceof ScopedObjective adder) || !adder.matches(row, site)) return null;
        return adder;
    }

    private static boolean restoreObjective(SectorAPI sector, SectorEntityToken site, Permit row) {
        var saved = sector.getPersistentData().get(NATIVE_RESULT + row.token());
        if (!(saved instanceof MarketCMD.TempData result) || sector.getListenerManager() == null) return false;
        var adder = objective(result, row, site);
        if (adder == null) return false;
        site.getMarket().getMemoryWithoutUpdate().set(NATIVE_TEMP, result, 0f);
        adder.restore(sector);
        return true;
    }

    private static final class NativeMarketRaid extends MarketCMD {
        private final SectorAPI sector;
        private final Permit permit;

        NativeMarketRaid(SectorAPI sector, Permit permit) { this.sector = sector; this.permit = permit; }

        @Override protected void raidConfirm(boolean secret) {
            if (secret || permit.state() != State.PERMITTED || playerCargo == null || sector.getPlayerStats() == null
                    || objective(temp, permit, entity) == null || hostile(dialog, memoryMap)) return;
            var selected = temp.objectives.get(0);
            if (selected.getMarinesAssigned() < selected.getMarinesRequired() || selected.getMarinesAssigned() > getNumMarineTokens()) return;
            int marines = playerCargo.getMarines();
            save(sector, permit.next(State.RESOLVING, 0));
            super.raidConfirm(false);
            if (temp.xpGained == XP && temp.raidLoot != null && temp.marinesLost >= 0 && temp.marinesLost <= marines
                    && playerCargo.getMarines() == marines - temp.marinesLost) {
                sector.getPersistentData().put(NATIVE_RESULT + permit.token(), temp);
                save(sector, permit.next(State.READY, temp.marinesLost));
            }
        }

        @Override public void raidConfirmContinue() {
            var current = localPermit(sector, entity);
            if (current == null || current.state() != State.READY || temp.xpGained != XP || current.losses() != temp.marinesLost
                    || sector.getPersistentData().get(NATIVE_RESULT + current.token()) != temp) return;
            var adder = objective(temp, current, entity);
            if (adder == null) return;
            adder.reporting = temp;
            try {
                super.raidConfirmContinue();
            } finally {
                adder.reporting = null;
            }
        }
    }

    private static final class ScopedObjective extends CustomRaidObjectiveAdder {
        private final String permit;
        private transient MarketCMD.TempData reporting;

        ScopedObjective(SectorEntityToken site, Permit row) {
            super(site.getMarket(), site, OBJECTIVE, "Retrieve the data from the " + row.target(), SUCCESS_TRIGGER,
                    XP, MarketCMD.RaidDangerLevel.LOW, true, null);
            permit = row.token();
        }

        boolean matches(Permit row, SectorEntityToken site) {
            return site == entity && permit.equals(row.token()) && OBJECTIVE.equals(icon) && xp == XP
                    && danger == MarketCMD.RaidDangerLevel.LOW && SUCCESS_TRIGGER.equals(trigger) && showInCustomOnly;
        }

        void restore(SectorAPI sector) {
            var listeners = sector.getListenerManager();
            if (!listeners.hasListener(this)) {
                done = false;
                listeners.addListener(this);
            }
        }

        void retire(SectorAPI sector) {
            sector.getListenerManager().removeListener(this);
            done = true;
        }

        @Override public void reportRaidObjectivesAchieved(RaidResultData data, InteractionDialogAPI dialog, Map<String, MemoryAPI> memoryMap) {
            var sector = Global.getSector();
            if (dialog == null || !guest(sector) || sector.getCampaignUI() == null
                    || sector.getCampaignUI().getCurrentInteractionDialog() != dialog || data == null || data.entity != entity
                    || dialog.getInteractionTarget() != entity || data.market != market || data.type != MarketCMD.RaidType.VALUABLE
                    || reporting == null || data.objectives != reporting.objectives || data.objectives.size() != 1 || data.xpGained != XP
                    || !(data.objectives.get(0) instanceof CustomRaidObjective objective) || objective.adder != this) return;
            var row = localPermit(sector, entity);
            if (row == null || row.state() != State.READY || row.losses() != data.marinesLost || !matches(row, entity)) return;
            save(sector, row.next(State.APPLIED, data.marinesLost));
            sector.getPersistentData().remove(NATIVE_RESULT + row.token());
            super.reportRaidObjectivesAchieved(data, dialog, memoryMap);
        }
    }

    private CoopAcademyRuinsGroundRaid() {}
}

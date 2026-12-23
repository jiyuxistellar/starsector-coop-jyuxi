package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAFindingCoureuse.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** Independent use of the original probes, their stolen component and the Fikenhild contacts. */
final class AcademyCoureuseLeads {
    static final String PREFIX = "COUREUSE.";
    private static final String REF = "$gaFC_ref";
    private static final String COUNT = "$gaFC_probesDone";
    private static final String EMPTY = "$coopCoureuseExamined";
    private static final String DROPPED = "$gaFC_scavengerDroppedProbe";
    private static final String COMPONENT = "gaFC_lootedProbe";
    private static final VarHandle SYSTEM = NativeIndependentStory.field(GAFindingCoureuse.class, "probeSystem", StarSystemAPI.class);
    private static final VarHandle BRIBE = NativeIndependentStory.field(GAFindingCoureuse.class, "bribeCost", int.class);
    private static final Set<String> GUEST_SCENES = Set.of("gaFC_BairdSwitchToFikenhildFinal", "gaFC_BairdSwitchToProbesFinal",
            "gaFC_laicailleEnd2", "gaFC_return9a", "gaFC_return14b");
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final BiPredicate<String, String> docked;
    private final AcademyCoureuseSearch search;
    private final AcademyCoureuseReturn returnTrip;

    AcademyCoureuseLeads(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
        this.sector = sector;
        this.transfers = transfers;
        this.docked = docked;
        search = new AcademyCoureuseSearch(sector, docked);
        returnTrip = new AcademyCoureuseReturn(sector, transfers, docked);
    }

    static boolean usesActorAction(String option) { return GUEST_SCENES.contains(option); }

    List<CareerBoard.Choice> choices(String id, GAFindingCoureuse mission, String actor, CampaignFleetAPI fleet) {
        if (!valid(mission) || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null) return List.of();
        var global = sector.getMemoryWithoutUpdate();
        var result = new ArrayList<CareerBoard.Choice>();
        var stage = mission.getCurrentStage();
        if (stage == Stage.FOLLOW_THE_EXPERIMENTS) {
            if (mission.getData(stage) != null && fleet.getContainingLocation() != null && !CoopAcademyRuinsMission.adjacentThreat(fleet)) {
                for (var marker : mission.getData(stage).important) {
                    var site = marker.entity;
                    if ("$gaFC_probe".equals(marker.flag) && nearProbe(fleet, site))
                        add(result, "PROBE." + site.getId(), site.hasTag("empty") ? "检查已被拆空的实验探测器" : "读取这枚原实验探测器");
                }
                var pod = component(mission);
                if (nearProbe(fleet, pod)) add(result, "PROBE." + pod.getId(), "回收拾荒者抛出的原探测器部件");
            }
            var salvageFleet = scavenger(mission);
            if (pending().get(id) == null && salvageFleet != null && NativeCareerMissions.near(fleet, salvageFleet)
                    && salvageFleet.getBattle() == null) {
                add(result, "WAIT", "在原拾荒舰队旁等待他们交出探测器部件");
                add(result, "THREATEN", "要求原拾荒舰队立即抛出探测器部件");
                if (price(mission)>0) add(result, "BRIBE", "支付原价 " + price(mission) + " 信用点，请拾荒者交出部件");
            }
        } else if (stage == Stage.INVESTIGATE_FIKENHILD) {
            var fikenhild = originalMarket(mission, Stage.INVESTIGATE_FIKENHILD, "$gaFC_coureuseInvestigation");
            if (AcademyGateJourney.atPort(sector, docked, actor, fleet, fikenhild)) {
                if (!global.getBoolean("$gaFC_gotZalContactFromCavin") && cavin(fikenhild) != null)
                    add(result, "CAVIN", "向卡文询问库鲁兹，取得伊莉莎·扎尔的通讯资料");
                if (!global.getBoolean("$gaFC_knowSiyavongContact") && registered("siyavong") != null)
                    add(result, "FINLAY", "就卡文的线索向芬莱表明来意，取得通讯资料");
                if (global.getBoolean("$gaFC_knowSiyavongContact") && registered("siyavong") != null)
                    add(result, "SIYAVONG", "向芬莱说明拜尔德的委托，核实伊西拉线索");
                var zal = registered("zal");
                if (global.getBoolean("$gaFC_gotZalContactFromCavin") && zal != null && !global.getBoolean("$gaFC_gotIsirahLeadFromZal"))
                    add(result, "ZAL", "使用卡文给的通讯资料，向扎尔核实伊西拉线索");
            }
        } else if (stage == Stage.SEARCH_ISIRAH || stage == Stage.CONFRONT_ARCHON) {
            result.addAll(search.choices(mission, actor, fleet));
        } else if (stage == Stage.VISIT_COUREUSE || stage == Stage.RETURN_TO_ACADEMY) {
            result.addAll(returnTrip.choices(id, mission, actor, fleet));
        }
        return result;
    }

    private static void add(List<CareerBoard.Choice> choices, String action, String label) {
        choices.add(new CareerBoard.Choice(PREFIX + action, label));
    }

    boolean choose(String id, GAFindingCoureuse mission, String actor, CampaignFleetAPI fleet, String key) {
        if (choices(id, mission, actor, fleet).stream().noneMatch(choice -> key.equals(choice.id()))) return false;
        String action = key.substring(PREFIX.length());
        if (action.startsWith("PROBE.")) return recordProbe(mission, action.substring("PROBE.".length()), fleet);
        var global = sector.getMemoryWithoutUpdate();
        switch (action) {
            case "WAIT", "THREATEN" -> { return releaseProbe(id, mission, actor, scavenger(mission), action); }
            case "BRIBE" -> {
                int price = price(mission);
                var target = scavenger(mission);
                if (target == null || price < 1) return false;
                var effect = new CareerTransfers.Effect(UUID.randomUUID() + ".coureuse.debit", actor, "CREDITS", "", "", -price);
                if (!transfers.canQueue(effect)) return false;
                pending().put(id, json(List.of(target.getId(), effect.wire())));
                transfers.queue(effect);
            }
            case "CAVIN" -> {
                var zal = registered("zal");
                if (zal == null) return false;
                global.set("$gaFC_knowElissasName", true);
                global.set("$gaFC_gotZalContactFromCavin", true);
                setHidden(zal, false, "zal2");
            }
            case "FINLAY" -> {
                global.set("$gaFC_knowFinlaysName", true);
                global.set("$gaFC_knowSiyavongContact", true);
                setHidden(registered("siyavong"), false, "");
            }
            case "SIYAVONG" -> {
                global.set("$gaFC_gotIsirahLeadFromSiyavong", true);
                global.set("$gaFC_isirahClues", global.getInt("$gaFC_isirahClues") + 1);
                return isirah(mission);
            }
            case "ZAL" -> {
                var zal = registered("zal");
                if (zal == null) return false;
                setHidden(zal, true, "zal");
                var hideout = sector.getEconomy().getMarket("kantas_den");
                if (hideout != null && zal.getMarket() != hideout && Global.getSector() == sector)
                    Misc.moveToMarket(zal, hideout, false);
                global.set("$gaFC_gotIsirahLeadFromZal", true);
                global.set("$gaFC_gotAlamangForScylla", true);
                return isirah(mission);
            }
            case AcademyCoureuseReturn.EMBARK, AcademyCoureuseReturn.REPORT -> {
                return returnTrip.choose(id, mission, actor, action);
            }
            default -> { return search.act(mission, actor, fleet, action); }
        }
        return true;
    }

    private boolean recordProbe(GAFindingCoureuse mission, String key, CampaignFleetAPI fleet) {
        var global = sector.getMemoryWithoutUpdate();
        var site = mission.getData(Stage.FOLLOW_THE_EXPERIMENTS).important.stream().filter(mark -> "$gaFC_probe".equals(mark.flag)
                && mark.entity != null && key.equals(mark.entity.getId())).map(mark -> mark.entity).findFirst().orElse(null);
        var recovered = component(mission);
        if (site == null && recovered != null && key.equals(recovered.getId())) site = recovered;
        if (!nearProbe(fleet, site)) return false;
        site.getMemoryWithoutUpdate().set(EMPTY, true);
        if (site.hasTag("empty")) {
            if (scavenger(mission) != null) NativeIndependentStory.call(mission, "foundEmptyProbe");
        } else if (global.getInt(COUNT) >= 2) {
            global.set("$gaFC_gotIsirahLeadFromProbes", true);
            if (!isirah(mission)) {
                site.getMemoryWithoutUpdate().unset(EMPTY);
                global.unset("$gaFC_gotIsirahLeadFromProbes");
                return false;
            }
            global.unset(COUNT);
            global.unset("$gaFC_discoveredFirstProbe");
        } else {
            global.set(COUNT, Math.max(0, global.getInt(COUNT)) + 1);
            global.set("$gaFC_discoveredFirstProbe", true);
        }
        Misc.fadeAndExpire(site);
        return true;
    }

    private boolean isirah(GAFindingCoureuse mission) {
        sector.getMemoryWithoutUpdate().set("$gaFC_searchIsirah", true);
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == Stage.SEARCH_ISIRAH;
    }

    void advance(String id, GAFindingCoureuse mission, String actor) {
        returnTrip.advance(id, mission);
        if (valid(mission)) NexMissionTravel.bind(mission, actor);
        String raw = pending().get(id);
        var target = scavenger(mission);
        if (raw == null) {
            target = originalScavenger();
            if (target != null && mission.getCurrentStage() == Stage.FOLLOW_THE_EXPERIMENTS
                    && CoopEncounterRounds.casualtiesForTarget(sector.getPersistentData(), target.getId()).stream().anyMatch(proof -> {
                        var round = CoopEncounterRounds.get(sector.getPersistentData(), proof.round());
                        return proof.returnSettled() && round != null && actor.equals(round.initiator());
                    })) releaseProbe(id, mission, actor, target, "DEFEAT");
            return;
        }
        var row = (List<?>) CoopJson.parse(raw);
        var effect = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get(1)));
        transfers.queue(effect);
        switch (transfers.status(effect.id())) {
            case "APPLIED" -> {
                if (target == null || !actor.equals(effect.player()) || !target.getId().equals(row.get(0))
                        || !releaseProbe(effect.id().substring(0, 36), mission, actor, target, "BRIBE")) {
                    transfers.queue(new CareerTransfers.Effect(effect.id() + ".refund", effect.player(), "CREDITS", "", "", -effect.quantity()));
                }
                pending().remove(id);
            }
            case "REFUSED" -> pending().remove(id);
            default -> { }
        }
    }

    boolean pending(String id) { return pending().containsKey(id) || returnTrip.pending(id); }

    private Map<String, String> pending() { return CareerBoard.table(sector.getPersistentData(), "coureuseProbePayments"); }

    private boolean releaseProbe(String id, GAFindingCoureuse mission, String actor, CampaignFleetAPI target, String action) {
        if (target == null || target.isAlive() && target.getBattle() != null || !valid(mission) || mission.getCurrentStage() != Stage.FOLLOW_THE_EXPERIMENTS
                || Global.getSector() != sector || !NativeIndependentStory.call(mission, "dropStolenProbe")) return false;
        var global = sector.getMemoryWithoutUpdate();
        global.set(DROPPED, true);
        if ("WAIT".equals(action)) {
            global.set("$gaFC_triggerPatherAmbush", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        var flags = target.getMemoryWithoutUpdate();
        flags.set("$gafcProbe_finishedEncounter", true);
        flags.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
        flags.set(MemFlags.MEMORY_KEY_AVOID_PLAYER_SLOWLY, true);
        Misc.setFlagWithReason(flags, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaFC", true, 99f);
        if (target.isAlive() && target.getContainingLocation() != null) Misc.giveStandardReturnToSourceAssignments(target, true);
        if (("BRIBE".equals(action) || "THREATEN".equals(action)) && target.getFaction() != null) {
            boolean bribe = "BRIBE".equals(action);
            var faction = target.getFaction().getId();
            String reference = CareerBoard.hash(id + ".coureuse.scavenger");
            var limit = bribe ? RepLevel.COOPERATIVE : RepLevel.INHOSPITABLE;
            if (target.getCommander() != null) PersonalStoryStanding.queue(transfers, reference, actor, target.getCommander(), faction, bribe ? .10f : -.20f, limit, 0);
            PersonalStoryStanding.queue(transfers, reference, actor, null, faction, bribe ? .01f : -.01f, limit, 1);
        }
        return true;
    }

    private boolean valid(GAFindingCoureuse mission) {
        return sector.getMemoryWithoutUpdate().get(REF) == mission && mission.getResult() == null && !mission.isEnded() && !mission.isEnding();
    }

    private CampaignFleetAPI scavenger(GAFindingCoureuse mission) {
        var fleet = originalScavenger();
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getContainingLocation() == SYSTEM.get(mission)
                ? fleet : null;
    }

    private CampaignFleetAPI originalScavenger() {
        var state = sector.getMemoryWithoutUpdate();
        if (state.getBoolean(DROPPED) || !(state.get("$gaFC_probeScavenger") instanceof CampaignFleetAPI fleet)
                || !fleet.getMemoryWithoutUpdate().getBoolean("$gaFCProbe_scavengerPermanentFlag")) return null;
        return fleet;
    }

    private SectorEntityToken component(GAFindingCoureuse mission) {
        if (!sector.getMemoryWithoutUpdate().getBoolean(DROPPED)) return null;
        if (!(SYSTEM.get(mission) instanceof StarSystemAPI system)) return null;
        var list = system.getEntitiesWithTag(COMPONENT).stream().filter(SectorEntityToken::isAlive).toList();
        return list.size() == 1 ? list.get(0) : null;
    }

    private static boolean nearProbe(CampaignFleetAPI fleet, SectorEntityToken site) {
        return site != null && site.isAlive() && site.getMemoryWithoutUpdate().getBoolean("$gaProbeGeneric")
                && !site.getMemoryWithoutUpdate().getBoolean(EMPTY) && NativeCareerMissions.near(fleet, site);
    }

    private static int price(GAFindingCoureuse mission) { return (int) BRIBE.get(mission); }

    private static MarketAPI originalMarket(GAFindingCoureuse mission, Stage stage, String flag) {
        return mission.getData(stage).important.stream().filter(mark -> flag.equals(mark.flag) && mark.market != null)
                .map(mark -> mark.market).findFirst().orElse(null);
    }

    private PersonAPI registered(String id) {
        return sector.getImportantPeople() == null ? null : sector.getImportantPeople().getPerson(id);
    }

    private PersonAPI cavin(MarketAPI market) {
        var person = registered("cavin_pharoh");
        return person != null && (person.getMarket() == null || person.getMarket() == market) ? person : null;
    }

    private static void setHidden(PersonAPI person, boolean hidden, String portrait) {
        var market = person.getMarket();
        var entry = market == null || market.getCommDirectory() == null ? null : market.getCommDirectory().getEntryForPerson(person.getId());
        if (entry != null) entry.setHidden(hidden);
        if (!portrait.isEmpty() && Global.getSettings() != null && Global.getSettings().getSpriteName("characters", portrait) != null)
            person.setPortraitSprite(Global.getSettings().getSpriteName("characters", portrait));
    }
}

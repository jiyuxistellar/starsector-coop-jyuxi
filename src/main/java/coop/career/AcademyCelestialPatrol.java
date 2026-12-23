package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;

import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** Negotiations with the exact Left Path patrol assigned to the native celestial scan. */
final class AcademyCelestialPatrol {
    static final String PREFIX = "ACADEMY_CELESTIAL_PATROL.";
    static final String STORY = "gaCO_convince";
    private static final String OPEN = "COOP_CELESTIAL_PATROL";
    private static final String STOCK = "$gaCO_patherPermanentFlag";
    private static final String ACTIVE_PATROL = "$gaCO_patherMissionInProgress";
    private static final String FINISHED = "$coopCelestialPatrolDecision";
    private static final String RESIST = "RESIST";
    private static final Set<String> STOCK_CHOICES = Set.of(OPEN, "gaCO_eject", "gaCO_reject", STORY,
            "gaCO_ejectCont1", "gaCO_ejectCont2", "gaCO_convinceCont1", "gaCO_convinceCont2", "gaCO_convinceCont3",
            "gaCO_ejectAfter", "gaCO_ejectAfterCont1");
    private static final VarHandle TITHE = NativeIndependentStory.field(GACelestialObject.class, "patherTithe", int.class);
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Function<String, CampaignFleetAPI> fleets;
    private final Map<String, GACelestialObject> missions;
    private final Map<String, CampaignFleetAPI> patrols;
    private final Map<String, String> assigned, pending;

    @SuppressWarnings("unchecked")
    AcademyCelestialPatrol(SectorAPI sector, CareerTransfers transfers, Function<String, CampaignFleetAPI> fleets) {
        this.sector = sector;
        this.transfers = transfers;
        this.fleets = fleets;
        var data = sector.getPersistentData();
        missions = (Map<String, GACelestialObject>) data.computeIfAbsent("coop.career.celestialPatrolMissions.v1", key -> new LinkedHashMap<>());
        patrols = (Map<String, CampaignFleetAPI>) data.computeIfAbsent("coop.career.celestialPatrols.v1", key -> new LinkedHashMap<>());
        assigned = CareerBoard.table(data, "celestialPatrolOwners");
        pending = CareerBoard.table(data, "celestialPatrolPayments");
    }

    void observe(String id, GACelestialObject mission, String actor) {
        if (actor == null) {
            assigned.remove(id);
            return;
        }
        if (mission.getCurrentStage() == Stage.GO_TO_OBJECT && sector.getMemoryWithoutUpdate().get("$gaCO_ref") == mission) {
            NexMissionTravel.bind(mission, actor);
        }
        if (missions.containsKey(id) && missions.get(id) != mission) return;
        var known = originalPatrols(mission);
        if (known.size() != 1 && !patrols.containsKey(id)) return;
        if (known.size() == 1) patrols.putIfAbsent(id, known.get(0));
        missions.putIfAbsent(id, mission);
        assigned.put(id, actor);
        var patrol = patrols.get(id);
        if (live(patrol) && patrol.getAI() != null && unresolvedEncounter(patrol)) {
            var visitor = fleets.apply(actor);
            if (sector.getPlayerFleet() != null && sector.getPlayerFleet() != visitor) patrol.getAI().doNotAttack(sector.getPlayerFleet(), 1);
            coop.fleet.CoopGuestMirrorHandle.allCurrent().forEach((seat, mirror) -> {
                if (!seat.equals(actor)) patrol.getAI().doNotAttack(mirror, 1);
            });
        }
    }

    private static List<CampaignFleetAPI> originalPatrols(GACelestialObject mission) {
        return mission.getData(Stage.GO_TO_OBJECT).important.stream().filter(marker -> ACTIVE_PATROL.equals(marker.flag)
                && marker.entity instanceof CampaignFleetAPI fleet && nativePatrol(fleet))
                .map(marker -> (CampaignFleetAPI) marker.entity).distinct().toList();
    }

    boolean reserves(CampaignFleetAPI fleet) {
        return patrols.entrySet().stream().anyMatch(entry -> entry.getValue() == fleet && assigned.containsKey(entry.getKey()));
    }

    static boolean assignedOriginal(GACelestialObject mission, CampaignFleetAPI fleet) {
        var originals = originalPatrols(mission);
        return originals.size() == 1 && originals.get(0) == fleet;
    }

    static boolean stockContact(CampaignFleetAPI fleet, String option) {
        return option != null && STOCK_CHOICES.contains(option) && nativePatrol(fleet);
    }

    static boolean awaitingPayment(SectorAPI sector, String id) {
        return CareerBoard.table(sector.getPersistentData(), "celestialPatrolPayments").containsKey(id);
    }

    List<CareerBoard.Card> cards(String actor) {
        var result = new java.util.ArrayList<CareerBoard.Card>();
        assigned.forEach((id, owner) -> {
            if (!owner.equals(actor) || pending.containsKey(id)) return;
            var mission = missions.get(id);
            var patrol = patrols.get(id);
            var visitor = fleets.apply(actor);
            if (mission == null || !live(patrol) || patrol.getMemoryWithoutUpdate().contains(FINISHED)
                    || visitor == null || visitor.getBattle() != null || !NativeCareerMissions.near(visitor, patrol)) return;
            List<CareerBoard.Choice> choices;
            if (mission.getCurrentStage() == Stage.GO_TO_OBJECT && sector.getMemoryWithoutUpdate().get("$gaCO_ref") == mission) {
                choices = List.of(new CareerBoard.Choice("EJECT", "向原左径巡逻交出仪器，结束本次学院任务"),
                        new CareerBoard.Choice("CONVINCE", "花 1 故事点说服原左径巡逻放行"), new CareerBoard.Choice(RESIST, "拒绝要求，准备应战"));
            } else if (mission.getCurrentStage() == Stage.COMPLETED && price(mission) > 0) {
                choices = List.of(new CareerBoard.Choice("TITHE", "交出已用仪器并缴纳 " + price(mission) + " 信用点"),
                        new CareerBoard.Choice(RESIST, "拒绝要求，准备应战"));
            } else return;
            result.add(CareerBoard.Card.of(PREFIX + id, 5, "原左径观测巡逻", patrol.getName(), actor, patrol.getId(),
                    mission.getCurrentStage().toString(), patrol.getId(), choices));
        });
        return result;
    }

    String choose(CareerBoard.Card card, String actor, String choice) {
        String id = card.id().substring(PREFIX.length());
        if (cards(actor).stream().noneMatch(now -> now.equals(card) && now.choices().stream().anyMatch(c -> choice.equals(c.id()))))
            return "原巡逻舰队、执行者或阶段已变化";
        var mission = missions.get(id);
        var patrol = patrols.get(id);
        if ("EJECT".equals(choice)) {
            if (!AcademyResearchStanding.registered(sector, mission, id, actor)) return "学院观测的原委托与本人声望尚待核对";
            sector.getMemoryWithoutUpdate().set("$gaCO_gaveScannerToPathers", true);
            mission.checkStageChangesAndTriggers(null, null);
            if (mission.getCurrentStage() != Stage.FAILED) {
                sector.getMemoryWithoutUpdate().unset("$gaCO_gaveScannerToPathers");
                return "原任务未确认交出仪器";
            }
            AcademyResearchStanding.finish(sector, id, mission);
            release(id, actor, mission, patrol, "EJECT", .01f);
        } else if (RESIST.equals(choice)) {
            patrol.getMemoryWithoutUpdate().set(FINISHED, RESIST);
            patrol.getMemoryWithoutUpdate().set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
        } else {
            String key = "celestial-patrol." + UUID.randomUUID();
            var effect = "CONVINCE".equals(choice)
                    ? new CareerTransfers.Effect(key + ".story", actor, NativeStoryPointReceipt.KIND, STORY, patrol.getId(), -1)
                    : new CareerTransfers.Effect(key + ".credits", actor, "CREDITS", "", "", -price(mission));
            if (!transfers.canQueue(effect)) return "个人付款暂不可登记";
            pending.put(id, json(List.of(choice, patrol.getId(), effect.wire())));
            transfers.queue(effect);
        }
        return "已登记本人对原巡逻的决定";
    }

    void advance() {
        for (var entry : List.copyOf(pending.entrySet())) {
            String id = entry.getKey();
            var row = (List<?>) CoopJson.parse(entry.getValue());
            String choice = (String) row.get(0);
            var effect = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get(2)));
            transfers.queue(effect);
            String status = transfers.status(effect.id());
            if ("REFUSED".equals(status)) { pending.remove(id); continue; }
            if (!"APPLIED".equals(status)) continue;
            var mission = missions.get(id);
            var patrol = patrols.get(id);
            boolean story = "CONVINCE".equals(choice);
            var desired = story ? Stage.GO_TO_OBJECT : Stage.COMPLETED;
            if (mission != null && mission.getCurrentStage() == desired && effect.player().equals(assigned.get(id))
                    && live(patrol) && patrol.getId().equals(row.get(1)) && !patrol.getMemoryWithoutUpdate().contains(FINISHED)) {
                release(id, effect.player(), mission, patrol, choice, story ? .05f : .02f);
            } else {
                var refund = story ? NativeStoryPointReceipt.refund(effect) : new CareerTransfers.Effect(effect.id() + ".refund",
                        effect.player(), "CREDITS", "", "", -effect.quantity());
                transfers.queue(refund);
            }
            pending.remove(id);
        }
        patrols.entrySet().removeIf(entry -> {
            var fleet = entry.getValue();
            if (pending.containsKey(entry.getKey()) || fleet.isAlive() && !fleet.isDespawning()
                    && unresolvedEncounter(fleet)) return false;
            assigned.remove(entry.getKey());
            missions.remove(entry.getKey());
            return true;
        });
    }

    private static boolean unresolvedEncounter(CampaignFleetAPI patrol) {
        var decision = patrol.getMemoryWithoutUpdate().get(FINISHED);
        return decision == null || RESIST.equals(decision);
    }

    private void release(String id, String actor, GACelestialObject mission, CampaignFleetAPI patrol, String choice, float standing) {
        var memory = patrol.getMemoryWithoutUpdate();
        memory.set(FINISHED, choice);
        memory.set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaCO", true, 99f);
        Misc.clearFlag(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE);
        Misc.giveStandardReturnToSourceAssignments(patrol, true);
        mission.makeUnimportant(patrol);
        PersonalStoryStanding.queue(transfers, CareerBoard.hash(id + ".celestial"), actor, null, Factions.LUDDIC_PATH, standing, RepLevel.COOPERATIVE, 0);
    }

    static boolean localContact(CampaignFleetAPI player, String id) {
        if (player == null || player.getContainingLocation() == null || player.getBattle() != null) return false;
        return player.getContainingLocation().getFleets().stream().filter(fleet -> fleet != player && live(fleet)
                && NativeCareerMissions.near(player, fleet) && (id.equals(fleet.getId()) && nativePatrol(fleet)
                || id.equals(fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG)))).limit(2).count() == 1;
    }

    private static boolean live(CampaignFleetAPI patrol) {
        return patrol != null && patrol.isAlive() && !patrol.isDespawning() && patrol.getBattle() == null
                && patrol.getFaction() != null && Factions.LUDDIC_PATH.equals(patrol.getFaction().getId()) && patrol.getMemoryWithoutUpdate() != null;
    }

    private static boolean nativePatrol(CampaignFleetAPI patrol) { return live(patrol) && patrol.getMemoryWithoutUpdate().getBoolean(STOCK); }
    private static int price(GACelestialObject mission) { return (int) TITHE.get(mission); }
}

package coop.career;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import coop.campaign.CoopStoryChainGate;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;

/** RC8 VIP hand-in retains destination, native docking permission and personal cargo ownership. */
public final class CoopAcademyVipDelivery {
    static final String REFERENCE = "$gaVIP_ref";
    static final String CHOICE = "DELIVER_VIP";
    private static final String DESTINATION = "$gaVIP_target";
    private static final String DELIVERED = "$gaVIP_delivered";
    private static final String FAILED = "$gaVIP_failed";
    private static final String FAILURE_STANDING = "vipFailureStanding";
    private static final String GUEST_HANDOVERS = "academyVipDestinationHandovers";

    record Dock(String market, String mode) {}

    private CoopAcademyVipDelivery() {}

    static boolean validMode(String mode) {
        return "OPEN".equals(mode) || "SNEAK".equals(mode);
    }

    static Dock localDock(SectorAPI sector) {
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog == null || !(dialog.getPlugin() instanceof RuleBasedDialog)) return null;
        var there = dialog.getInteractionTarget();
        if (there == null || there.getMarket() == null || there.getMemoryWithoutUpdate() == null) return null;
        String market = there.getMarket().getId();
        var memory = sector.getMemoryWithoutUpdate();
        // The Academy has its own approved arrival dialog rather than the generic market trade mode.
        if (CoopKallichoreAction.ACADEMY_MARKET.equals(market)) {
            return there == sector.getEntityById(CoopKallichoreAction.ACADEMY) && there.getMarket().getPrimaryEntity() == there
                    && memory != null && !memory.getBoolean("$isInTutorial") ? new Dock(market, "OPEN") : null;
        }
        String mode = there.getMemoryWithoutUpdate().get("$tradeMode") instanceof String value ? value : "";
        return validMode(mode) && market != null && !market.isBlank() ? new Dock(market, mode) : null;
    }

    static MarketAPI destination(GADeliverVIP mission) {
        for (var row : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (DESTINATION.equals(row.flag) && row.market != null) return row.market;
        }
        return null;
    }

    static boolean carrying(SectorAPI sector, GADeliverVIP mission) {
        if (mission.getCurrentStage() != GADeliverVIP.Stage.DELIVER_VIP || mission.isEnded() || mission.isEnding()
                || mission.getElapsedInCurrentStage() > GADeliverVIP.MISSION_DAYS) return false;
        var memory = sector.getMemoryWithoutUpdate();
        var market = destination(mission);
        var anchor = market == null ? null : market.getPrimaryEntity();
        return memory.get(REFERENCE) == mission && !memory.getBoolean(DELIVERED) && !memory.getBoolean(FAILED)
                && market != null && market.isInEconomy() && !market.isPlanetConditionMarketOnly()
                && (anchor == null || anchor.isAlive())
                && market.getMemoryWithoutUpdate().getBoolean(DESTINATION);
    }

    static boolean deliver(SectorAPI sector, GADeliverVIP mission) {
        var person = recipient(sector, mission);
        if (person == null) return false;
        complete(sector, mission);
        sector.adjustPlayerReputation(impact(0.05f), person);
        sector.adjustPlayerReputation(impact(0.01f), person.getFaction().getId());
        return true;
    }

    private static PersonAPI recipient(SectorAPI sector, GADeliverVIP mission) {
        if (!carrying(sector, mission) || Global.getFactory() == null) return null;
        var offerData = Global.getFactory().createMemory();
        if (offerData == null) return null;
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, offerData));
        if (!(offerData.get("$gaVIP_VIP") instanceof PersonAPI person)
                || person.getFaction() == null || person.getFaction().getId() == null) return null;
        return person;
    }

    private static void complete(SectorAPI sector, GADeliverVIP mission) {
        sector.getMemoryWithoutUpdate().set(DELIVERED, true);
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != GADeliverVIP.Stage.COMPLETED) {
            throw new IllegalStateException("The native VIP contract did not settle");
        }
    }

    static boolean beginGuest(SectorAPI sector, GADeliverVIP mission, String id, String actor, ResearchCustody custody) {
        if (!custody.deliverable(custody.get(id), actor)) return false;
        var destinationContact = recipient(sector, mission);
        if (destinationContact == null) return false;
        var effects = new ArrayList<CareerTransfers.Effect>(4);
        String token = UUID.randomUUID().toString();
        String faction = destinationContact.getFaction().getId();
        if (!addStanding(effects, token, actor, destinationContact, faction, .05f, RepLevel.COOPERATIVE)
                || !addStanding(effects, token, actor, null, faction, .01f, RepLevel.COOPERATIVE)) return false;
        var issuer = mission.getPerson();
        if (issuer != null && issuer.getFaction() != null) {
            String issuerFaction = issuer.getFaction().getId();
            if (!addStanding(effects, token, actor, issuer, issuerFaction, mission.getRepRewardSuccessPerson(), mission.getRewardLimitPerson())
                    || !addStanding(effects, token, actor, null, issuerFaction, mission.getRepRewardSuccessFaction(), mission.getRewardLimitFaction())) return false;
        }
        var journal = CareerBoard.table(sector.getPersistentData(), GUEST_HANDOVERS);
        journal.put(id, CoopNexCommandLedger.json(Map.of("actor", actor, "effects", effects.stream().map(CareerTransfers.Effect::wire).toList())));
        if (!custody.beginDelivery(id, actor)) {
            journal.remove(id);
            return false;
        }
        return true;
    }

    static boolean addStanding(List<CareerTransfers.Effect> effects, String token, String actor, PersonAPI person,
                               String faction, float amount, RepLevel limit) {
        if (amount == 0f) return true;
        String effectId = token + ".storyrep." + effects.size();
        String payload = PersonalStoryStanding.payload(person, faction, amount, limit);
        if (payload == null || !PersonalStoryStanding.valid(effectId, "", payload, 1)) return false;
        effects.add(new CareerTransfers.Effect(effectId, actor, PersonalStoryStanding.KIND, "", payload, 1));
        return true;
    }

    static void resumeGuest(SectorAPI sector, GADeliverVIP mission, String id, String host,
                            ResearchCustody custody, CareerTransfers transfers) {
        var journal = CareerBoard.table(sector.getPersistentData(), GUEST_HANDOVERS);
        String raw = journal.get(id);
        if (raw == null) return;
        var reservation = CoopJson.parseObject(raw);
        var record = custody.get(id);
        if (record == null || !record.executor().equals(reservation.get("actor"))) return;
        if (record.deliveryPending() && mission.getCurrentStage() == GADeliverVIP.Stage.DELIVER_VIP) {
            var memory = sector.getMemoryWithoutUpdate();
            if (memory.get(REFERENCE) != mission || memory.getBoolean(FAILED)
                    || !memory.getBoolean(DELIVERED) && !carrying(sector, mission)) return;
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            complete(sector, mission);
        }
        custody.confirmNativeDelivery(id, host, mission);
        var result = custody.confirmNativeVipFailure(id, mission);
        if (result != null && "DELIVERED".equals(result.state())) {
            for (Object effect : (List<?>) reservation.get("effects")) transfers.queue(CareerTransfers.Effect.parse(CoopNexCommandLedger.map(effect)));
            journal.remove(id);
        } else if (result != null && "FAILED".equals(result.state())) journal.remove(id);
    }

    static boolean guestHandoverPending(SectorAPI sector, String id) {
        return CareerBoard.table(sector.getPersistentData(), GUEST_HANDOVERS).containsKey(id);
    }

    private record FailureStanding(String executor, float person, float faction, String nativeTerms) {
        static FailureStanding read(String raw) {
            var row = (List<?>) CoopJson.parse(raw);
            return new FailureStanding((String) row.get(0), Float.parseFloat((String) row.get(1)),
                    Float.parseFloat((String) row.get(2)), (String) row.get(3));
        }

        String wire() {
            return CoopNexCommandLedger.json(List.of(executor, Float.toHexString(person), Float.toHexString(faction), nativeTerms));
        }
    }

    static void routeFailureStanding(SectorAPI sector, GADeliverVIP mission, String id, String host, String executor) {
        var journal = CareerBoard.table(sector.getPersistentData(), FAILURE_STANDING);
        String raw = journal.get(id);
        FailureStanding standing = raw == null ? null : FailureStanding.read(raw);
        if (mission.getCurrentStage() == GADeliverVIP.Stage.DELIVER_VIP && !mission.isEnding() && !mission.isEnded()) {
            if (executor == null || executor.isBlank()) return;
            if (host.equals(executor)) {
                if (standing != null) {
                    mission.setRepPenaltyPerson(standing.person());
                    mission.setRepPenaltyFaction(standing.faction());
                    journal.remove(id);
                }
                return;
            }
            if (standing == null) {
                String terms = CoopGuestMilitaryBountyStanding.nativeTerms(mission);
                if (terms == null) return;
                standing = new FailureStanding(executor, mission.getRepPenaltyFailurePerson(), mission.getRepPenaltyFailureFaction(), terms);
                journal.put(id, standing.wire());
            } else if (!executor.equals(standing.executor())) {
                journal.put(id, new FailureStanding(executor, standing.person(), standing.faction(), standing.nativeTerms()).wire());
            }
            mission.setRepPenaltyPerson(0f);
            mission.setRepPenaltyFaction(0f);
            return;
        }
        var result = mission.getResult();
        if (standing == null || result == null || !(mission.isEnding() || mission.isEnded())) return;
        if (!result.success && mission.getCurrentStage() == GADeliverVIP.Stage.FAILED) {
            var operation = CareerBoard.hash("vip-failure-standing|" + id);
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(), operation, standing.executor(), standing.nativeTerms(), false);
        }
        journal.remove(id);
    }

    private static RepActionEnvelope impact(float amount) {
        var impact = new CustomRepImpact();
        impact.limit = RepLevel.COOPERATIVE;
        impact.delta = amount;
        return new RepActionEnvelope(RepActions.CUSTOM, impact, null, null, true);
    }

    public static boolean blocksLocalCompletion(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        return CoopAcademyResearchAuthority.blocksLocalOperation(sector,
                sector.getMemoryWithoutUpdate().get(REFERENCE));
    }

    public static boolean blocksLocalSurrender(SectorAPI sector, InteractionDialogAPI dialog, String branch) {
        if (sector == null || dialog == null || branch == null) return true;
        String flag = switch (branch) {
            case "pirate" -> "$gaVIP_pirate";
            case "merc" -> "$gaVIP_merc";
            default -> null;
        };
        if (flag == null) return true;
        var memory = sector.getMemoryWithoutUpdate();
        var ui = sector.getCampaignUI();
        if (memory == null || memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                || ui == null || ui.getCurrentInteractionDialog() != dialog
                || !(memory.get(REFERENCE) instanceof GADeliverVIP mission) || !carrying(sector, mission)
                || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet) || !fleet.isAlive()
                || fleet.getMemoryWithoutUpdate() == null || !fleet.getMemoryWithoutUpdate().getBoolean(flag)) {
            return true;
        }
        // The native trigger records the spawned fleet on the mission. A matching flag alone does not identify the instance.
        if (mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important.stream()
                .noneMatch(row -> row.entity == fleet)) return true;

        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null) return false;
        var saved = sector.getPersistentData();
        if (!(saved.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String local) || local.isBlank()
                || !(saved.get(ResearchCustody.KEY) instanceof Map<?, ?> custody)
                || !(custody.get(id) instanceof String raw)) return true;
        try {
            var record = ResearchCustody.Entry.from(raw);
            // Escrow allows hand-in at the destination, while surrender spends the original holder's passenger.
            return !"DELIVER_VIP".equals(record.stage()) || !"HELD".equals(record.state())
                    || record.deliveryPending() || !local.equals(record.holder()) || !local.equals(record.executor());
        } catch (RuntimeException malformedCustody) {
            return true;
        }
    }
}

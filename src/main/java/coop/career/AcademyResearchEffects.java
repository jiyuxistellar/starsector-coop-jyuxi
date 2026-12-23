package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import coop.career.CareerTransfers.Effect;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.Map;

import static java.util.Map.entry;

/** Admission and native application of each Academy receipt kind share one definition. */
final class AcademyResearchEffects {
    @FunctionalInterface
    interface Validator {
        boolean allows(String id, String item, String payload, int quantity);
    }

    @FunctionalInterface
    interface Applicator {
        String apply(Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts);
    }

    @FunctionalInterface
    private interface PayloadValidator {
        boolean allows(String item, String payload, int quantity);
    }

    record Rule(Validator validator, Applicator applicator) { }

    private static final Map<String, Rule> RULES = Map.ofEntries(
            entry(NativeKallichorePatrolChoice.KIND,
                    withPayload(NativeKallichorePatrolChoice::valid, NativeKallichorePatrolChoice::apply)),
            entry(CoopAcademyVipMercDecoy.KIND,
                    new Rule(CoopAcademyVipMercDecoy::valid, CoopAcademyVipMercDecoy::applyFee)),
            entry(CoopAcademyVipMercSurrender.REPUTATION,
                    new Rule(CoopAcademyVipMercSurrender::validReputation, CoopAcademyVipMercSurrender::applyReputation)),
            entry(CoopAcademyProbeEarly.KIND,
                    new Rule(CoopAcademyProbeEarly::validEffect, CoopAcademyProbeEarly::applyFee)),
            entry(CoopAcademyProbePather.KIND,
                    new Rule(CoopAcademyProbePather::validEffect, CoopAcademyProbePather::apply)),
            entry(CoopAcademyRuinsDistraction.KIND,
                    withPayload(CoopAcademyRuinsDistraction::valid, CoopAcademyRuinsDistraction::applyFee)),
            entry(AcademyContactRaid.KIND,
                    withPayload(AcademyContactRaid::valid,
                            (effect, hash, fleet, receipts) -> CoopAcademyRuinsGroundRaid.apply(effect, hash, fleet))),
            entry(AcademyContactRaid.REVOKE, new Rule(AcademyContactRaid::validRevocation,
                    (effect, hash, fleet, receipts) -> CoopAcademyRuinsGroundRaid.revoke(effect,fleet))),
            entry(CoopAcademyRuinsGroundRaid.KIND,
                    withPayload(CoopAcademyRuinsGroundRaid::valid,
                            (effect, hash, fleet, receipts) -> CoopAcademyRuinsGroundRaid.apply(effect, hash, fleet))),
            entry(CoopAcademyRuinsGroundRaid.DATA_SWAP,
                    new Rule((id,item,site,qty) -> id.matches("data-swap\\.[a-f0-9-]{36}\\.raid")
                            && CoopAcademyRuinsGroundRaid.validDataSwap(item,site,qty),
                            (effect,hash,fleet,receipts) -> CoopAcademyRuinsGroundRaid.apply(effect,hash,fleet))),
            entry(CoopAcademyRuinsGroundRaid.DATA_SWAP_REVOKE,
                    new Rule((id,item,site,qty) -> id.matches("data-swap\\.[a-f0-9-]{36}\\.raid\\.cancel")
                            && CoopAcademyRuinsGroundRaid.validDataSwap(item,site,qty),
                            (effect,hash,fleet,receipts) -> CoopAcademyRuinsGroundRaid.revoke(effect,fleet))),
            entry(CoopAcademyRuinsGroundRaid.OUTPOST,
                    new Rule((id,item,site,qty) -> id.matches("outpost\\.[a-f0-9-]{36}\\.raid")
                            && CoopAcademyRuinsGroundRaid.validOutpost(item,site,qty),
                            (effect,hash,fleet,receipts) -> CoopAcademyRuinsGroundRaid.apply(effect,hash,fleet))),
            entry(CoopAcademyRuinsGroundRaid.OUTPOST_REVOKE,
                    new Rule((id,item,site,qty) -> id.matches("outpost\\.[a-f0-9-]{36}\\.raid\\.cancel")
                            && CoopAcademyRuinsGroundRaid.validOutpost(item,site,qty),
                            (effect,hash,fleet,receipts) -> CoopAcademyRuinsGroundRaid.revoke(effect,fleet))),
            entry(CoopAcademyRuinsGroundRaid.NEX_SETTLEMENT,
                    new Rule((id,item,site,qty) -> CoopAcademyRuinsGroundRaid.validSettlement(id,item,site,qty,false),
                            (effect,hash,fleet,receipts) -> CoopAcademyRuinsGroundRaid.apply(effect,hash,fleet))),
            entry(CoopAcademyRuinsGroundRaid.NEX_SETTLEMENT_REVOKE,
                    new Rule((id,item,site,qty) -> CoopAcademyRuinsGroundRaid.validSettlement(id,item,site,qty,true),
                            (effect,hash,fleet,receipts) -> CoopAcademyRuinsGroundRaid.revoke(effect,fleet))),
            entry(CoopAcademyRuinsParley.STORY_FEE,
                    withPayload(CoopAcademyRuinsParley::validFee, CoopAcademyRuinsParley::applyFee)),
            entry(AcademyOutpostParley.EFFECT, new Rule(AcademyOutpostParley::valid, AcademyOutpostParley::apply)),
            entry(NativeStoryPointReceipt.KIND, new Rule(NativeStoryPointReceipt::valid, NativeStoryPointReceipt::apply)),
            entry(NativeOutpostBluff.KIND, new Rule(NativeOutpostBluff::valid,
                    (effect,hash,fleet,receipts) -> NativeOutpostBluff.apply(effect,fleet))),
            entry(NativeAcademyDetector.KIND,
                    withPayload(NativeAcademyDetector::valid, NativeAcademyDetector::apply)),
            entry(NativeTransverseJump.KIND,
                    withPayload(NativeTransverseJump::valid, NativeTransverseJump::apply)),
            entry(CoopKallichoreAction.MEMORY_EFFECT,
                    withPayload((item, payload, qty) -> qty == 1 && payload.isEmpty() && CoopKallichoreAction.allowsPlayerFlag(item),
                            AcademyResearchEffects::applyKallichoreMemory)),
            entry(CoopKallichoreAction.CONTACT_EFFECT,
                    withPayload((item, payload, qty) -> qty == 1 && payload.isEmpty() && CoopKallichoreAction.validChaletContact(item),
                            AcademyResearchEffects::applyKallichoreContact)),
            entry(CoopKallichoreAction.REPUTATION_EFFECT, reputation(People.BAIRD, RepRewards.HIGH)),
            entry(AcademyCoureuseReturn.REPUTATION, reputation(People.BAIRD, RepRewards.HIGH)),
            entry(CoopAcademyProbe.REPUTATION_EFFECT, reputation(People.SEBESTYEN, RepRewards.VERY_HIGH)),
            entry(NativeTransverseJump.REPUTATION_EFFECT, reputation(People.SEBESTYEN, RepRewards.HIGH)));

    private AcademyResearchEffects() { }

    static Rule rule(String kind) {
        return kind == null ? null : RULES.get(kind);
    }

    private static Rule withPayload(PayloadValidator validator, Applicator applicator) {
        return new Rule((id, item, payload, quantity) -> validator.allows(item, payload, quantity), applicator);
    }

    private static Rule reputation(String person, float personalReward) {
        return withPayload((item, payload, qty) -> validAcademyReputation(item, payload, qty, person),
                (effect, hash, fleet, receipts) -> applyAcademyReputation(effect, hash, fleet, receipts, person, personalReward));
    }

    private static boolean validAcademyReputation(String target, String payload, int quantity, String person) {
        return (person.equals(target) || Factions.INDEPENDENT.equals(target)) && payload.isEmpty() && quantity == 1;
    }

    private static String applyAcademyReputation(Effect effect, String hash, CampaignFleetAPI fleet,
            Map<String, String> receipts, String person, float personalReward) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        String saved = receipts.get(effect.id());
        if (saved != null) {
            var result = CoopJson.parseObject(saved);
            return hash.equals(result.get("hash")) && "APPLIED".equals(result.get("state")) ? "APPLIED" : "REVIEW";
        }
        var people = sector.getImportantPeople();
        var contact = people == null ? null : people.getPerson(person);
        if (contact == null || !person.equals(contact.getId()) || contact.getFaction() == null
                || !Factions.INDEPENDENT.equals(contact.getFaction().getId()) || sector.getFaction(Factions.INDEPENDENT) == null) return "WAIT";
        boolean personal = person.equals(effect.item());
        float reward = personal ? personalReward : RepRewards.MEDIUM;
        var nativeReward = new MissionCompletionRep(reward, RepLevel.COOPERATIVE, 0f, RepLevel.VENGEFUL);
        var action = new RepActionEnvelope(RepActions.MISSION_SUCCESS, nativeReward, null, true, false);
        receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLYING")));
        var applied = personal ? sector.adjustPlayerReputation(action, contact)
                : sector.adjustPlayerReputation(action, Factions.INDEPENDENT);
        if (applied == null) return "REVIEW";
        receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }

    private static String applyKallichoreMemory(Effect effect, String hash, CampaignFleetAPI fleet,
            Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var memory = sector.getPlayerMemoryWithoutUpdate();
        if (memory == null) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) {
            var row = CoopJson.parseObject(previous);
            return hash.equals(row.get("hash")) ? (String) row.get("state") : "REVIEW";
        }
        if (!memory.getBoolean(effect.item())) memory.set(effect.item(), true);
        if (!memory.getBoolean(effect.item())) return "WAIT";
        receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }

    private static String applyKallichoreContact(Effect effect, String hash, CampaignFleetAPI fleet,
            Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) {
            var row = CoopJson.parseObject(previous);
            if (!hash.equals(row.get("hash"))) return "REVIEW";
            String state = (String) row.get("state");
            if (!"APPLYING".equals(state)) return state;
        }
        var contact = CoopKallichoreAction.potentialChaletContact(sector);
        if (contact == null || sector.getIntelManager() == null || sector.getMemoryWithoutUpdate() == null) return "WAIT";
        if (previous != null) {
            // The native roll can legitimately create no Intel. An interrupted ambiguous roll stays under review.
            if (ContactIntel.getContactIntel(contact) == null) return "REVIEW";
        } else {
            receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLYING")));
            ContactIntel.addPotentialContact(1f, contact, contact.getMarket(), null);
        }
        receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}

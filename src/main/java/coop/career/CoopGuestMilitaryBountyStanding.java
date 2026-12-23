package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Reapply the issuer's own stock reputation terms to the player who accepted the contract. */
final class CoopGuestMilitaryBountyStanding {
    static final String KIND = "MILITARY_BOUNTY_REPUTATION";

    private CoopGuestMilitaryBountyStanding() {}

    static String terms(BaseCustomBounty mission) {
        return nativeTerms(mission);
    }

    static String nativeTerms(com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission mission) {
        var issuer = mission.getPerson();
        if (issuer == null || issuer.getFaction() == null || issuer.getMarket() == null) return null;
        var identity = NativeKantaParley.Contact.capture(issuer);
        String faction = issuer.getFaction().getId();
        String market = issuer.getMarket().getId();
        if (identity == null || !id(faction) || !id(market)) return null;
        String positivePerson = terms(identity.wire(), faction, market, mission.getRepRewardSuccessPerson(),
                mission.getRewardLimitPerson(), mission.isBarEvent());
        String positiveFaction = terms(List.of(), faction, market, mission.getRepRewardSuccessFaction(), mission.getRewardLimitFaction(), false);
        String negativePerson = terms(identity.wire(), faction, market, -mission.getRepPenaltyFailurePerson(),
                mission.getPenaltyLimitPerson(), mission.isBarEvent());
        String negativeFaction = terms(List.of(), faction, market, -mission.getRepPenaltyFailureFaction(), mission.getPenaltyLimitFaction(), false);
        return json(List.of(positivePerson, positiveFaction, negativePerson, negativeFaction));
    }

    static String regionalTerms(com.fs.starfarer.api.impl.campaign.missions.PirateSystemBounty mission,
                                float personal, float factionChange) {
        var issuer=mission.getPerson();
        if(issuer==null || issuer.getFaction()==null || issuer.getMarket()==null)return null;
        var identity=NativeKantaParley.Contact.capture(issuer);
        String faction=issuer.getFaction().getId(), market=issuer.getMarket().getId();
        if(identity==null || !id(faction) || !id(market))return null;
        return json(List.of(terms(identity.wire(),faction,market,personal,mission.getRewardLimitPerson(),mission.isBarEvent()),
                terms(List.of(),faction,market,factionChange,mission.getRewardLimitFaction(),false),"",""));
    }

    private static String terms(List<?> person, String faction, String market, float delta, RepLevel limit, boolean prospectiveContact) {
        if (!Float.isFinite(delta) || Math.abs(delta) > 1f || limit == null)
            throw new IllegalArgumentException("invalid native reputation terms");
        return delta == 0 ? "" : json(List.of(person, faction, market, Float.toHexString(delta), limit.name(), prospectiveContact ? 1 : 0));
    }

    static void queue(Map<String, Object> save, String contract, String player, String encoded, boolean success) {
        effects(contract,player,encoded,success,effect -> CareerTransfers.queue(save,effect));
    }

    static void effects(String contract,String player,String encoded,boolean success,
                        java.util.function.Consumer<CareerTransfers.Effect> accept) {
        var terms = entries(encoded);
        for (int i = success ? 0 : 2; i < (success ? 2 : 4); i++) {
            String payload = (String) terms.get(i);
            if (!payload.isEmpty()) accept.accept(new CareerTransfers.Effect(
                    contract + ".military-standing." + i, player, KIND, "", payload, 1));
        }
    }

    static boolean valid(String receipt, String item, String payload, int quantity) {
        if (quantity != 1 || !item.isEmpty() || !receipt.matches("[a-f0-9-]{36}\\.military-standing\\.[0-3]")) return false;
        try {
            var row = entries(payload);
            if (row.size() != 6 || !(row.get(0) instanceof List<?> person) || !id(row.get(1)) || !id(row.get(2))) return false;
            if (!person.isEmpty() && !row.get(1).equals(NativeKantaParley.Contact.read(person).faction())) return false;
            float delta = Float.parseFloat((String) row.get(3));
            var limit = RepLevel.valueOf((String) row.get(4));
            int index = receipt.charAt(receipt.length() - 1) - '0';
            int contact = Math.toIntExact(((Number) row.get(5)).longValue());
            return (contact == 0 || contact == 1 && index % 2 == 0) && (index % 2 == 0) == !person.isEmpty()
                    && (index < 2 ? delta > 0 : delta < 0)
                    && Float.toHexString(delta).equals(row.get(3)) && Math.abs(delta) <= 1f && limit != null;
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || fleet.getBattle() != null) return "WAIT";
        var row = entries(effect.payload());
        String faction = (String) row.get(1);
        float delta = Float.parseFloat((String) row.get(3));
        var limit = RepLevel.valueOf((String) row.get(4));
        var descriptor = (List<?>) row.get(0);
        if (descriptor.isEmpty())
            return CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash, faction, delta, limit);
        if (sector.getImportantPeople() == null || sector.getEconomy() == null) return "WAIT";
        var contact = NativeKantaParley.Contact.read(descriptor);
        var market = sector.getEconomy().getMarket((String) row.get(2));
        if (market == null || !market.isInEconomy() || sector.getFaction(faction) == null) return "WAIT";
        boolean barIssuer = ((Number) row.get(5)).intValue() == 1;
        var person = sector.getImportantPeople().getPerson(contact.id());
        if (person == null && barIssuer && Global.getFactory() != null) {
            person = contact.mirror();
            person.setMarket(market);
            market.addPerson(person);
            sector.getImportantPeople().addPerson(person);
            var data = sector.getImportantPeople().getData(person);
            if (data != null && data.getLocation() != null) data.getLocation().setMarket(market);
        }
        if (person == null || !contact.id().equals(person.getId()) || person.getFaction() == null
                || !faction.equals(person.getFaction().getId()) || person.getMarket() != market) return "WAIT";
        String result = CoopPersonalReputation.applyPerson(sector, effect.player(), effect.id(), hash, person, delta, limit);
        if ("APPLIED".equals(result) && barIssuer && delta > 0 && ContactIntel.getContactIntel(person) == null)
            ContactIntel.addPotentialContact(person, market, null);
        return result;
    }

    private static List<?> entries(String saved) {
        return (List<?>) CoopJson.parseObject("{\"fields\":" + saved + "}").get("fields");
    }

    private static boolean id(Object token) {
        return token instanceof String value && !value.isBlank() && value.length() <= 200 && value.indexOf('\0') < 0;
    }
}

package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

record HamatsuCallisto(int price, String person, String faction) {
    static final String KIND = "HAMATSU_CONTACT";

    static HamatsuCallisto terms(GAReturnHamatsu mission) {
        var contact = mission.getPerson();
        if (contact == null || !People.IBRAHIM.equals(contact.getId()) || contact.getFaction() == null
                || mission.getXPReward() != 0 || mission.getCreditsReward() <= 0) return null;
        String faction = contact.getFaction().getId();
        String relation = PersonalStoryStanding.payload(contact, faction, mission.getRepRewardSuccessPerson(), mission.getRewardLimitPerson());
        String standing = PersonalStoryStanding.payload(null, faction, mission.getRepRewardSuccessFaction(), mission.getRewardLimitFaction());
        return relation == null || standing == null ? null : new HamatsuCallisto(mission.getCreditsReward(), relation, standing);
    }

    String encode() { return json(List.of(price, person, faction)); }

    static HamatsuCallisto read(String encoded) {
        var fields = (List<?>) CoopJson.parse(encoded);
        return new HamatsuCallisto(Math.toIntExact(((Number) fields.get(0)).longValue()),
                (String) fields.get(1), (String) fields.get(2));
    }

    static boolean finishNative(SectorAPI sector, GAReturnHamatsu mission) {
        var global = sector.getMemoryWithoutUpdate();
        if (mission.getCurrentStage() == GAReturnHamatsu.Stage.RETURN_HAMATSU && global.get("$gaRH_ref") == mission) {
            mission.setCreditReward(0);
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            mission.setDoNotAutoAddPotentialContactsOnSuccess();
            global.set("$gaRH_completed", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        return mission.getCurrentStage() == GAReturnHamatsu.Stage.COMPLETED && mission.getResult() != null
                && mission.getResult().success && mission.getResult().reward == 0 && global.getBoolean("$gaRH_missionCompleted");
    }

    private List<CareerTransfers.Effect> payments(String player, String tx) {
        return List.of(new CareerTransfers.Effect(tx + ".hamatsu.credits", player, "CREDITS", "", "", price),
                new CareerTransfers.Effect(tx + ".storyrep.0", player, PersonalStoryStanding.KIND, "", person, 1),
                new CareerTransfers.Effect(tx + ".storyrep.1", player, PersonalStoryStanding.KIND, "", faction, 1));
    }

    private static CareerTransfers.Effect contact(String player, String tx, String market) {
        return new CareerTransfers.Effect(tx + ".hamatsu.contact", player, KIND, market, "", 1);
    }

    boolean settled(CareerTransfers transfers, String player, String tx, String market) {
        var payments = payments(player, tx);
        payments.forEach(transfers::queue);
        if (payments.stream().anyMatch(effect -> !"APPLIED".equals(transfers.status(effect.id())))) return false;
        var contact = contact(player, tx, market);
        transfers.queue(contact);
        return "APPLIED".equals(transfers.status(contact.id()));
    }

    void recheck(CareerTransfers transfers, String player, String tx, String market) {
        payments(player, tx).forEach(transfers::recheck);
        transfers.recheck(contact(player, tx, market));
    }

    static boolean valid(String id, String item, String data, int quantity) {
        return quantity == 1 && id.matches("[a-f0-9-]{36}\\.hamatsu\\.contact") && data.isEmpty()
                && !item.isBlank() && item.length() <= 160;
    }

    static String applyContact(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || sector.getImportantPeople() == null || sector.getIntelManager() == null
                || sector.getMemoryWithoutUpdate() == null || sector.getEconomy() == null
                || fleet == null || fleet != sector.getPlayerFleet()) return "WAIT";
        var contact = sector.getImportantPeople().getPerson(People.IBRAHIM);
        var market = sector.getEconomy().getMarket(effect.item());
        if (contact == null || contact.getMarket() != market || market == null) return "WAIT";

        String previous = receipts.get(effect.id());
        if (previous != null) {
            var row = CoopJson.parseObject(previous);
            if (!hash.equals(row.get("hash"))) return "REVIEW";
            if ("APPLIED".equals(row.get("state"))) return "APPLIED";
            if (ContactIntel.getContactIntel(contact) == null) return "REVIEW";
        } else {
            receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING")));
            ContactIntel.addPotentialContact(1f, contact, market, null);
        }
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}

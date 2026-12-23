package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** Both fleets confirm a handoff of an original Academy task flag. */
final class AcademyArtifactHandoff {
    static final String OFFER = "OFFER_WIDGET:";
    static final String ACCEPT = "ACCEPT_WIDGET";
    static final String CANCEL = "CANCEL_WIDGET_OFFER";
    private final ResearchCustody custody;
    private final Predicate<String> online;
    private final Function<String, CampaignFleetAPI> fleets;
    private final Map<String, String> offers;

    private record Offer(String sender, String recipient, long version) {
        static Offer read(String row) {
            var values = (List<?>) CoopJson.parse(row);
            return new Offer((String) values.get(0), (String) values.get(1), ((Number) values.get(2)).longValue());
        }

        String save() { return CoopNexCommandLedger.json(List.of(sender, recipient, version)); }
    }

    AcademyArtifactHandoff(SectorAPI sector, ResearchCustody custody, Predicate<String> online,
                           Function<String, CampaignFleetAPI> fleets) {
        this.custody = custody;
        this.online = online;
        this.fleets = fleets;
        offers = CareerBoard.table(sector.getPersistentData(), "academyArtifactOffers");
    }

    static boolean held(SectorAPI sector, GADerelictArtifact mission, ResearchCustody.Entry record) {
        var memory = sector.getMemoryWithoutUpdate();
        return record != null && "RETURN_TO_ACADEMY".equals(record.stage()) && memory != null
                && mission.getCurrentStage() == GADerelictArtifact.Stage.RETURN_TO_ACADEMY
                && !mission.isEnding() && !mission.isEnded() && memory.get("$gaDA_ref") == mission
                && memory.getBoolean("$gaDA_gotWidget") && !memory.getBoolean("$gaDA_returnedWidget");
    }

    void choices(String id, String cargo, String player, Collection<String> seats,
                 List<CareerBoard.Choice> options) {
        var record = custody.get(id);
        if (record == null) return;
        var offer = validOffer(id, record);
        if (offer != null) {
            if (player.equals(offer.sender())) options.add(new CareerBoard.Choice(CANCEL, "撤回交接请求"));
            if (player.equals(offer.recipient()) && together(offer.sender(), player))
                options.add(new CareerBoard.Choice(ACCEPT, "确认接收" + cargo + "和交付权"));
            return;
        }
        if (!custody.deliverable(record, player)) return;
        for (String teammate : seats) {
            if (!together(player, teammate)) continue;
            String name = fleets.apply(teammate).getName();
            if (name == null || name.isBlank() || name.length() > 140) name = teammate;
            options.add(new CareerBoard.Choice(option(teammate), "请 " + name + " 接收" + cargo));
        }
    }

    String choose(String id, String player, String choice, Collection<String> seats) {
        var record = custody.get(id);
        if (record == null) return "原委托或交付权已变化";
        var offer = validOffer(id, record);
        if (CANCEL.equals(choice) && offer != null && player.equals(offer.sender())) {
            offers.remove(id);
            return "已撤回交接请求";
        }
        if (ACCEPT.equals(choice) && offer != null && player.equals(offer.recipient())
                && together(offer.sender(), player) && custody.transfer(id, offer.version(), offer.sender(), player)) {
            offers.remove(id);
            return "已接收原任务物件和交付权";
        }
        if (offer == null && choice.startsWith(OFFER) && custody.deliverable(record, player)) {
            for (String teammate : seats) {
                if (option(teammate).equals(choice) && together(player, teammate)) {
                    offers.put(id, new Offer(player, teammate, record.version()).save());
                    return "已请求队友确认接收，确认前交付权仍在你手中";
                }
            }
        }
        return "交接请求、队友位置或交付权已变化";
    }

    private Offer validOffer(String id, ResearchCustody.Entry record) {
        String saved = offers.get(id);
        if (saved == null) return null;
        var offer = Offer.read(saved);
        return offer.version() == record.version() && custody.deliverable(record, offer.sender()) ? offer : null;
    }

    private boolean together(String sender, String recipient) {
        if (sender.equals(recipient) || !online.test(sender) || !online.test(recipient)) return false;
        var from = fleets.apply(sender);
        var to = fleets.apply(recipient);
        return available(from) && available(to) && NativeCareerMissions.near(from, to);
    }

    private static boolean available(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null;
    }

    static boolean handles(String choice) {
        return choice.startsWith(OFFER) || ACCEPT.equals(choice) || CANCEL.equals(choice);
    }

    static String option(String player) { return OFFER + CareerBoard.hash(player); }
}

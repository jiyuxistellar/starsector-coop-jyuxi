package internal.p5.start;

import java.util.Map;
import java.util.function.Supplier;
import static internal.p5.start.SingleTrial.*;

/** Only string values, on the campaign thread. Never reconstruct a ticket from saved data. */
final class Journal {
    private Journal() {}
    static String grant(String campaign, String player) { return KEY + "grant:" + campaign + ":" + player; }
    static String target(String campaign) { return KEY + "target:" + campaign + ":T1"; }
    static String once(Map<String,Object> book, String campaign, Supplier<String> create) {
        if (campaign == null || campaign.isBlank()) return null;
        String key = target(campaign);
        if (book.containsKey(key)) {
            coop.presence.Flight.log("START","CREATE_GUARD","CHECK","SKIP","PRIOR_ENTRY",campaign,"","","","dedup",true);
            return null;
        }
        String intent = "CREATING/" + CONFIG;
        book.put(key, intent);
        coop.presence.Flight.log("START","CREATE_PENDING","WRITE","INFO","INTENT_ONLY",campaign,"","","");
        if (!intent.equals(book.get(key))) return null;
        String fleet = create.get();
        if (fleet == null || fleet.isBlank() || !intent.equals(book.get(key))) return null;
        String entry = "CREATED/" + CONFIG + "/" + fleet;
        book.put(key, entry);
        boolean matches=entry.equals(book.get(key));
        coop.presence.Flight.log("START","CREATE_VERIFY","READBACK",matches?"OK":"HOLD","JOURNAL",fleet,"","","","verified",matches);
        return matches ? fleet : null;
    }
}

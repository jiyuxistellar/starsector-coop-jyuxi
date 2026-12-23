package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

interface NexPersonalSpecialForcesOrders {
    String PREFIX = "nex.personal-sf.";

    List<CareerBoard.Card> cards(String actor);
    String execute(String actor, CareerBoard.Card card, String choice);
    void advance();
    void proof(String actor, Map<String, Object> packet);

    static NexPersonalSpecialForcesOrders load(SectorAPI sector, String host, CareerTransfers transfers,
                                               BiPredicate<String, String> docked) {
        if (!NexInvasionReceipts.enabled(sector)) return null;
        try {
            return new NexPersonalSpecialForces(sector,host,transfers,docked);
        } catch (RuntimeException | LinkageError unavailable) {
            coop.util.CoopLog.warn(NexPersonalSpecialForcesOrders.class, "Personal special forces integration unavailable", unavailable);
            return null;
        }
    }
}

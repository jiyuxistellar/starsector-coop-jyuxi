package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.campaign.CoopRepDelta;
import coop.util.CoopLog;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Loading the optional Nex classes is deferred until the mod manager confirms Nex is active. */
interface NexAgentOrders {
    String PREFIX="personalAgent.";
    String STANDING_REPORT = "agentStanding";
    List<CareerBoard.Card> cards(String actor);
    String execute(String actor,CareerBoard.Card card,String choice);
    void advance();
    void observeStanding(String actor, Object encoded);

    static void writeStanding(SectorAPI sector, Map<String, Object> message) {
        var player = sector.getPlayerFaction();
        if (player == null || sector.getAllFactions() == null) return;
        var values = new LinkedHashMap<String, Float>();
        for (var faction : sector.getAllFactions()) if (faction != null && !player.getId().equals(faction.getId())) {
            float standing = player.getRelationship(faction.getId());
            if (Float.isFinite(standing) && standing >= -1f && standing <= 1f) values.put(faction.getId(), standing);
        }
        if (!values.isEmpty()) message.put(STANDING_REPORT, CoopRepDelta.encodeFactionStandings(values));
    }

    static NexAgentOrders load(SectorAPI sector,String host,CareerTransfers transfers) {
        if (!NexInvasionReceipts.enabled(sector)) return null;
        try {
            return new NexAgentRoster(sector,host,transfers);
        } catch (RuntimeException | LinkageError error) {
            CoopLog.warn(NexAgentOrders.class,"Nex agent service unavailable",error); return null;
        }
    }
}

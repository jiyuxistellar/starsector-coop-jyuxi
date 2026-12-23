package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import exerelin.campaign.alliances.AllianceVoter.VoteResult;
import exerelin.campaign.intel.AllianceVoteIntel;

import java.lang.invoke.VarHandle;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Native vote intel is emitted after the allegiance and ceasefire decisions. */
final class NexBallotEvidence {
    private static final VarHandle ALLIANCE=NexMissionSite.field(AllianceVoteIntel.class,"allianceId",String.class);
    private static final VarHandle OTHER=NexMissionSite.field(AllianceVoteIntel.class,"otherPartyId",String.class);
    private static final VarHandle WAR=NexMissionSite.field(AllianceVoteIntel.class,"isWar",boolean.class);
    private static final VarHandle RESULT=NexMissionSite.field(AllianceVoteIntel.class,"result",VoteResult.class);
    private NexBallotEvidence() {}

    static Set<IntelInfoPlugin> before(SectorAPI sector) {
        var result=Collections.newSetFromMap(new IdentityHashMap<IntelInfoPlugin,Boolean>());
        if (sector.getIntelManager()!=null) result.addAll(sector.getIntelManager().getIntel());
        return result;
    }

    static Map<String,Boolean> emitted(SectorAPI sector,Set<IntelInfoPlugin> prior,boolean war) {
        var observed=new java.util.LinkedHashMap<String,Boolean>();
        if (sector.getIntelManager()==null) return observed;
        for (var event:sector.getIntelManager().getIntel()) {
            if (event==null || event.getClass()!=AllianceVoteIntel.class || prior.contains(event) || (boolean)WAR.get(event)!=war) continue;
            var alliance=(String)ALLIANCE.get(event);
            var other=(String)OTHER.get(event);
            var result=(VoteResult)RESULT.get(event);
            if (alliance!=null && other!=null && result!=null
                    && observed.putIfAbsent(key(alliance,other),result.success)!=null) return Map.of();
        }
        return observed;
    }

    static String key(String alliance,String other) {
        return CareerBoard.hash(coop.compat.CoopNexCommandLedger.json(List.of(alliance,other)));
    }
}

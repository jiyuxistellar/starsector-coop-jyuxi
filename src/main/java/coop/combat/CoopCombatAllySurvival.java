package coop.combat;

import com.fs.starfarer.api.combat.*;
import coop.util.CoopLog;
import coop.presence.CoopRetreatReminder;
import java.util.Set;
import java.util.function.Function;

/** Suppress the native automatic retreat reminder during shared spectator play and total defeat.
 * Does not issue retreat, alter allied flags, close dialogs, or decide the battle result.
 */
final class CoopCombatAllySurvival {
    private boolean warned;
    static boolean waitingForPartner(CombatEngineAPI engine,String local,Set<String> accepted,
            Function<ShipAPI,String> owner) {
        return accepted.size()>=2&&suppressReminder(engine,local,"",accepted,Set.of(),owner,false);
    }
    static boolean suppressReminder(CombatEngineAPI engine,String local,CoopBattleTransition battle,
            Function<ShipAPI,String> owner) {
        return suppressReminder(engine,local,battle,Set.of(),owner);
    }
    static boolean suppressReminder(CombatEngineAPI engine,String local,CoopBattleTransition battle,
            Set<String> replicaLedgerPlayers,Function<ShipAPI,String> owner) {
        if(battle==null||battle.phase()!=CoopBattleTransition.Phase.ACTIVE)return false;
        var guests=battle.acceptedParticipantPlayerIds();
        String authority=battle.authorityPlayerId();
        if(guests.isEmpty()||(!authority.equals(local)&&!guests.contains(local)))return false;
        return suppressReminder(engine,local,authority,guests,replicaLedgerPlayers,owner,true);
    }
    private static boolean suppressReminder(CombatEngineAPI engine,String local,String authority,Set<String> accepted,
            Set<String> replicaLedgerPlayers,Function<ShipAPI,String> owner,boolean includeTotalDefeat) {
        if(engine==null||engine.isCombatOver())return false;
        var ships=engine.getShips();if(ships==null)return false;
        boolean partner=false,otherFriendly=false;
        for(var ship:ships){
            if(ship==null||ship.getOwner()!=0||!ship.isAlive()||ship.isHulk()
                    ||ship.isFighter()||ship.isDrone()||ship.isShuttlePod()||ship.getParentStation()!=null)continue;
            String id=owner.apply(ship);
            if(local.equals(id)||((id==null||id.isBlank())&&!ship.isAlly()))return false;
            if(id!=null&&!id.isBlank()&&(id.equals(authority)||accepted.contains(id)||replicaLedgerPlayers.contains(id)))partner=true;
            else otherFriendly=true;
        }
        return partner||(includeTotalDefeat&&!otherFriendly);
    }
    void advance(CombatEngineAPI engine,String local,CoopBattleTransition battle,
            Set<String> replicaLedgerPlayers,Function<ShipAPI,String> owner){
        if(!suppressReminder(engine,local,battle,replicaLedgerPlayers,owner))return;
        try{resetNativeReminder(engine.getCombatUI());}
        catch(RuntimeException|LinkageError ex){
            if(!warned){warned=true;CoopLog.warn(CoopCombatAllySurvival.class,
                "Coop automatic retreat reminder adapter unavailable; native UI retained",ex);}
        }
    }
    static void resetNativeReminder(Object ui) {
        if (ui == null) return;
        if (!(ui instanceof CombatUIAPI nativeUi)) throw new IllegalStateException("Unsupported combat UI");
        CoopRetreatReminder.reset(nativeUi);
    }
}

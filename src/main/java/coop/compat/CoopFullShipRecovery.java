package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import coop.util.CoopLog;
import java.util.*;

/** Coop terminal salvage using public casualty APIs; no native lottery reroll or survivor cloning. */
final class CoopFullShipRecovery {
    private record Loss(FleetMemberAPI member,DataForEncounterSide winner,DataForEncounterSide loser,CampaignFleetAPI enemy,Status status){}
    private static final class Encounter {
        final Map<String,Loss> losses=new LinkedHashMap<>();
        final Map<String,Loss> friendlyLosses=new LinkedHashMap<>();
        final Set<String> captured=new HashSet<>();
        final Map<String,Loss> salvageLosses=new LinkedHashMap<>();
        BattleAPI battle;
    }
    // The native dialog survives pursuit rounds; its per-round side data does not.
    private static final Map<InteractionDialogPlugin,Encounter> encounters=new WeakHashMap<>();
    static void remember(InteractionDialogPlugin plugin) {
        if(!(plugin instanceof FleetInteractionDialogPluginImpl)
                ||!(plugin.getContext() instanceof FleetEncounterContext c)||c.getBattle()==null)return;
        var encounter=encounters.get(plugin);
        // Unwrap temporary presentation views so terminal callbacks retain the same encounter key.
        BattleAPI battle=CoopEncounterSideView.original(c.getBattle());
        if(encounter==null||encounter.battle!=battle){encounter=new Encounter();encounter.battle=battle;encounters.put(plugin,encounter);}
        var winner=c.getWinnerData();var loser=c.getLoserData();
        // A non-total losing engagement can be followed by another round. Its
        // player-side casualties must be retained before per-round side data is
        // replaced, while the enemy salvage journal remains victory-only.
        var sector=Global.getSector();var actual=sector==null?null:sector.getPlayerFleet();
        var own=actual==null?null:c.getDataFor(actual);
        if(c.didPlayerWinLastEngagement()&&winner!=null)own=winner;
        rememberFriendlyLosses(encounter,own,own==winner?loser:winner);
        if(!c.didPlayerWinLastEngagement())return;
        if(winner==null||loser==null)return;
        // A native recovery picker may already have escrowed some of these hulls.
        for(var loss:winner.getEnemyCasualties())if(loss.getMember()!=null&&loss.getStatus()==Status.REPAIRED){
            encounter.losses.remove(loss.getMember().getId());encounter.captured.add(loss.getMember().getId());
        }
        for(var m:candidates(winner))if(!encounter.captured.contains(m.getId()))
            encounter.losses.put(m.getId(),new Loss(m,winner,loser,loser.getFleet(),winner.getEnemyCasualties().stream().filter(x->x.getMember()==m).findFirst().orElseThrow().getStatus()));
    }
    private static void rememberFriendlyLosses(Encounter encounter,DataForEncounterSide own,DataForEncounterSide other){
        if(own==null)return;
        // Native recovery eligibility is a lottery. Verified owner casualties
        // must survive pursuit rounds even when that lottery yielded no entry.
        for(var row:own.getOwnCasualties()){
            var m=row.getMember();if(m==null||m.isFighterWing()||m.isStation())continue;
            if(row.getStatus()==Status.REPAIRED){encounter.friendlyLosses.remove(m.getId());encounter.captured.add(m.getId());}
            else if((row.getStatus()==Status.DISABLED||row.getStatus()==Status.DESTROYED)&&!encounter.captured.contains(m.getId())){
                if(encounter.friendlyLosses.size()>=256&&!encounter.friendlyLosses.containsKey(m.getId()))throw new IllegalStateException("friendly casualty journal full");
                encounter.friendlyLosses.put(m.getId(),new Loss(m,own,other,other==null?null:other.getFleet(),row.getStatus()));
            }
        }
    }
    static List<FleetMemberAPI> soloCandidates(InteractionDialogPlugin plugin){
        remember(plugin);var encounter=encounters.get(plugin);if(encounter==null)return List.of();
        var out=new ArrayList<FleetMemberAPI>();for(var loss:encounter.losses.values())if(!encounter.captured.contains(loss.member().getId()))out.add(loss.member());return out;
    }
    static boolean settlement(Object option) {
        return option==OptionId.RECOVERY_CONTINUE || option==OptionId.CONTINUE_LOOT || option==OptionId.LOOT_THEN_LEAVE;
    }
    static List<FleetMemberAPI> candidates(DataForEncounterSide side) {
        Map<String,FleetMemberAPI> result=new LinkedHashMap<>();
        if(side!=null)for(var loss:side.getEnemyCasualties()) {
            var m=loss.getMember();
            if(m!=null&&!m.isFighterWing()&&!m.isStation()
                    &&(loss.getStatus()==Status.DISABLED||loss.getStatus()==Status.DESTROYED))result.put(m.getId(),m);
        }
        return new ArrayList<>(result.values());
    }
    static boolean capture(InteractionDialogPlugin plugin,CoopSharedRewardService rewards,Set<String> players,Object option) {
        if(!settlement(option)||!(plugin instanceof FleetInteractionDialogPluginImpl)
                ||!(plugin.getContext() instanceof FleetEncounterContext context)||context.getBattle()==null)return false;
        if(!context.didPlayerWinLastEngagement())return false;
        var winnerSide=context.getWinnerData();
        var loserSide=context.getLoserData();
        if(winnerSide==null||loserSide==null)return false;
        remember(plugin);
        var encounter=encounters.get(plugin);
        var losses=new ArrayList<>(encounter.losses.values());
        // A relayed pursuit can advance directly to CONTINUE_LOOT without opening the
        // native recovery selector. Preserve its already-approved friendly candidates too.
        boolean friendlyCaptured=captureFriendlyCandidates((FleetInteractionDialogPluginImpl)plugin,context,rewards,players,encounter);
        var ships=new ArrayList<FleetMemberAPI>();for(var loss:losses)ships.add(loss.member());
        if(ships.isEmpty())return friendlyCaptured;
        rewards.captureShips(ships, selected->{
            var actual=Global.getSector().getPlayerFleet();
            // Terminal menus can outlive uncombine; never recreate a completed battle.
            var recoveryContext=context.getBattle().getCombinedFor(actual)==null?null:context;
            for(var loss:losses)if(selected.contains(loss.member())){
                FleetEncounterContext.recoverShips(List.of(loss.member()),recoveryContext,actual,loss.enemy());
                loss.winner().changeEnemy(loss.member(),Status.REPAIRED);
                loss.loser().changeOwn(loss.member(),Status.REPAIRED);
            }
        },players);
        for(var loss:losses)encounter.salvageLosses.putIfAbsent(loss.member().getId(),loss);
        for(var ship:ships){encounter.captured.add(ship.getId());encounter.losses.remove(ship.getId());}
        // Native recovery adds to the combined fleet too. Escrow must not return on uncombine.
        var actual=Global.getSector().getPlayerFleet();
        var combined=context.getBattle().getCombinedFor(actual);
        if(combined!=null&&combined!=actual)for(var ship:ships)
            if(!actual.getFleetData().getMembersListCopy().contains(ship))combined.getFleetData().removeFleetMember(ship);
        CoopLog.info(CoopFullShipRecovery.class,"Coop full ship recovery captured="+ships.size()+" participants="+players.size()+" option="+option);
        return true;
    }
    /** Solo participants keep native enemy/cargo selection, with the same owner loss form. */
    static boolean captureOwnerLosses(InteractionDialogPlugin plugin,CoopSharedRewardService rewards,Set<String> players,Object option){
        if((!settlement(option)&&option!=OptionId.RECOVERY_SELECT)||players.isEmpty()
                ||!(plugin instanceof FleetInteractionDialogPluginImpl nativePlugin)
                ||!(plugin.getContext() instanceof FleetEncounterContext context)||context.getBattle()==null
                ||!context.didPlayerWinLastEngagement()||context.getWinnerData()==null||context.getLoserData()==null)return false;
        remember(plugin);return captureFriendlyCandidates(nativePlugin,context,rewards,players,encounters.get(plugin));
    }
    private static boolean captureFriendlyCandidates(FleetInteractionDialogPluginImpl plugin,FleetEncounterContext context,CoopSharedRewardService rewards,Set<String> players,Encounter encounter){
        if(players.isEmpty())return false;
        var candidates=coop.presence.CoopRecoveryAccess.initializedCandidates(plugin);
        var possible=new LinkedHashMap<String,FleetMemberAPI>();
        if(candidates!=null)for(var m:candidates)if(m!=null)possible.put(m.getId(),m);
        for(var loss:encounter.friendlyLosses.values())possible.putIfAbsent(loss.member().getId(),loss.member());
        for(var member:rewards.tacticalRecoveryCandidates(context.getBattle())){
            var prior=possible.get(member.getId());if(prior!=null&&prior!=member)throw new IllegalStateException("ambiguous native/tactical casualty");possible.putIfAbsent(member.getId(),member);
        }
        var friendly=new ArrayList<FleetMemberAPI>();var recoveryPlayers=rewards.recoveryPlayers(context.getBattle(),players);
        var actual=Global.getSector().getPlayerFleet();
        var live=actual.getFleetData().getMembersListCopy();
        for(var member:possible.values()){
            if(member.isFighterWing()||member.isStation()||encounter.captured.contains(member.getId()))continue;
            // A casualty can still be in the native source roster until uncombine.
            // Its exact object is safe for the native recovery/escrow route; an
            // already returned replacement with the same ID must never be taken.
            if(live.stream().anyMatch(m->Objects.equals(m.getId(),member.getId())&&m!=member))continue;
            var owner=rewards.recoveryOwnerFor(member);if(owner!=null&&recoveryPlayers.contains(owner.playerId()))friendly.add(member);
        }
        if(friendly.isEmpty())return false;
        rewards.captureShips(friendly,selected->{
            var recoveryContext=context.getBattle().getCombinedFor(actual)==null?null:context;
            // Keep native retained equipment/captain semantics. Do not resurrect
            // prebattle gear that might already have become salvage elsewhere.
            FleetEncounterContext.recoverShips(selected,recoveryContext,actual,context.getLoserData().getFleet());
            for(var member:selected){
                var loss=encounter.friendlyLosses.get(member.getId());
                if(loss!=null){loss.winner().changeOwn(member,Status.REPAIRED);if(loss.loser()!=null)loss.loser().changeEnemy(member,Status.REPAIRED);}
                // An already-uncombined recovery receives no native context; keep
                // friendly casualties out of later weapon/wing salvage as well.
                if(context.getWinnerData().getOwnCasualties().stream().noneMatch(row->row.getMember()==member))context.getWinnerData().addOwn(member,Status.REPAIRED);else context.getWinnerData().changeOwn(member,Status.REPAIRED);
                if(context.getLoserData().getEnemyCasualties().stream().noneMatch(row->row.getMember()==member))context.getLoserData().addEnemy(member,Status.REPAIRED);else context.getLoserData().changeEnemy(member,Status.REPAIRED);
            }
        },players,()->{
            // Orphaned native combined membership is part of escrow completion.
            // A failure stays CAPTURING; never publish READY or replay native recovery.
            var combined=context.getBattle().getCombinedFor(actual);
            if(combined!=null&&combined!=actual)for(var member:friendly){
                if(actual.getFleetData().getMembersListCopy().contains(member))throw new IllegalStateException("owner recovery still in actual fleet");
                combined.getFleetData().removeFleetMember(member);
                if(combined.getFleetData().getMembersListCopy().contains(member))throw new IllegalStateException("owner recovery still in native combined fleet");
            }
        });
        var ids=new HashSet<String>();for(var member:friendly){ids.add(member.getId());encounter.captured.add(member.getId());encounter.friendlyLosses.remove(member.getId());}
        coop.presence.CoopRecoveryAccess.removeEscrowedCandidates(plugin,ids);
        CoopLog.info(CoopFullShipRecovery.class,"Coop terminal friendly recovery escrowed count="+ids.size()+" participants="+players.size());return true;
    }
    /** The 100% hull pool must not turn all enemy salvage inputs into REPAIRED
     * before vanilla generatePlayerLoot sees them. Friendly repairs are untouched. */
    static void withSalvageCasualties(InteractionDialogPlugin plugin,Runnable action){
        var encounter=encounters.get(plugin);
        if(encounter==null){action.run();return;}
        var restore=new ArrayList<Runnable>();
        try{
            for(var loss:encounter.salvageLosses.values()){
                for(var row:loss.winner().getEnemyCasualties())if(row.getMember()==loss.member()&&row.getStatus()==Status.REPAIRED){
                    row.setStatus(loss.status());
                    restore.add(()->{if(row.getStatus()==loss.status())row.setStatus(Status.REPAIRED);});
                }
            }
            action.run();
        }finally{for(int i=restore.size()-1;i>=0;i--)restore.get(i).run();}
    }

}

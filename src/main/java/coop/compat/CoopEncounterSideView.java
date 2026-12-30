package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import java.util.*;

/** Temporary UI-only side reads after native cleanup; mutations still reach the original battle. */
final class CoopEncounterSideView {
    static BattleAPI original(BattleAPI battle){return battle instanceof CoopBattleSideSnapshotView view?view.original():battle;}
    static boolean settlement(Object option) {
        if(!(option instanceof Enum<?> id))return false;
        return Set.of("LET_THEM_GO","AUTORESOLVE_PURSUE","HARRY_PURSUE","LEAVE","LOOT_THEN_LEAVE","CONTINUE_LOOT",
                "CONTINUE_FROM_VICTORY_TRIGGERS","RECOVERY_SELECT","RECOVERY_CONTINUE","CONTINUE",
                "CONTINUE_FROM_CLEAN_DISENGAGE","CONTINUE_LEAVE","GO_TO_MAIN","GO_TO_PRE_BATTLE","REINIT_CONTINUE","CONTINUE_ONGOING_BATTLE","ATTEMPT_TO_DISENGAGE","DISENGAGE","CLEAN_DISENGAGE").contains(id.name());
    }
    private record History(List<CampaignFleetAPI> player,List<CampaignFleetAPI> other,List<CampaignFleetAPI> one,List<CampaignFleetAPI> two) {}
    private static final Map<BattleAPI,History> remembered=Collections.synchronizedMap(new WeakHashMap<>());
    static void remember(BattleAPI raw) {
        if(raw==null)return;
        List<CampaignFleetAPI> p=copy(raw.getPlayerSideSnapshot()),o=copy(raw.getNonPlayerSideSnapshot());
        if(p==null)p=copy(raw.getPlayerSide());
        if(o==null)o=copy(raw.getNonPlayerSide());
        if(p!=null&&!p.isEmpty()){
            synchronized(remembered){
                var prior=remembered.get(raw);if(o==null&&prior!=null)o=prior.other();
                var one=historical(raw.getSnapshotSideOne(),raw.getSideOne(),prior==null?null:prior.one());
                var two=historical(raw.getSnapshotSideTwo(),raw.getSideTwo(),prior==null?null:prior.two());
                if(!remembered.containsKey(raw)&&remembered.size()>=8){
                    var oldest=remembered.keySet().iterator();
                    // Weak keys can disappear after size() and before iteration, even under this lock.
                    if(oldest.hasNext()){oldest.next();oldest.remove();}
                    else remembered.clear();
                }
                remembered.put(raw,new History(p,o,one,two));
            }
        }
    }
    private static List<CampaignFleetAPI> historical(List<CampaignFleetAPI> snapshot,List<CampaignFleetAPI> live,List<CampaignFleetAPI> prior) {
        if(snapshot!=null&&!snapshot.isEmpty())return copy(snapshot);
        if(live!=null&&!live.isEmpty())return copy(live);
        return prior;
    }
    static BattleAPI view(BattleAPI raw) {
        remember(raw);
        List<CampaignFleetAPI> player=copy(raw.getPlayerSideSnapshot());
        List<CampaignFleetAPI> other=copy(raw.getNonPlayerSideSnapshot());
        History saved=remembered.get(raw);
        if(saved!=null){if(player==null)player=saved.player();if(other==null)other=saved.other();}
        if(player==null)return raw; // Never invent a side or assume a reward without native evidence.
        return new CoopBattleSideSnapshotView(raw,player,other);
    }
    private static List<CampaignFleetAPI> copy(List<CampaignFleetAPI> side){return side==null?null:new ArrayList<>(side);}
    static void run(InteractionDialogPlugin plugin,Object option,Runnable action) {
        boolean engage=option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CUT_COMM
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.INIT
                ||option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE_INTO_BATTLE;
        if((!settlement(option)&&!engage) || !(plugin.getContext() instanceof FleetEncounterContext context)) {action.run();return;}
        BattleAPI previous=context.getBattle();
        BattleAPI original=original(previous);
        if(original==null){action.run();return;}
        BattleAPI presentation=view(original);
        List<CampaignFleetAPI> affected=new ArrayList<>();
        if(presentation.getPlayerSideSnapshot()!=null)affected.addAll(presentation.getPlayerSideSnapshot());
        if(presentation.getNonPlayerSideSnapshot()!=null)affected.addAll(presentation.getNonPlayerSideSnapshot());
        var history=remembered.get(original);
        var patches=new ArrayList<SnapshotPatch>();
        // CampaignFleet.setBattle accepts BattleAPI but casts it to the concrete engine
        // Battle. NEVER install our API presentation view into a fleet. Native Battle's
        // getSideFor already falls back to snapshot membership; lend only missing
        // historical membership during this callback, never modify live battle sides.
        context.setBattle(presentation);
        try{
            if(history!=null){
                lend(original.getSnapshotSideOne(),history.one(),patches);
                lend(original.getSnapshotSideTwo(),history.two(),patches);
            }
            action.run();
        }finally{
            for(int i=patches.size()-1;i>=0;i--)patches.get(i).restore();
            var ending=context.getBattle();
            coop.rewards.CoopReturnAudit.ending(context,ending);
            if(ending==presentation)context.setBattle(previous);
            // Native winningPath exposes $battle to defeat rules. Never retain this
            // temporary proxy in a fleet memory entry after the UI callback.
            if(presentation!=original)for(CampaignFleetAPI fleet:affected) {
                if(fleet==null)continue;
                var memory=fleet.getMemoryWithoutUpdate();
                if(memory!=null && memory.get("$battle")==presentation)memory.set("$battle",original,0f);
            }
        }
    }
    private record SnapshotPatch(List<CampaignFleetAPI> target,List<CampaignFleetAPI> before,List<CampaignFleetAPI> lent) {
        void restore(){
            // If native code changed this list, preserve its decision. A takeSnapshots()
            // replacement is a different list; cleaning the old one cannot overwrite it.
            if(target.equals(lent)){target.clear();target.addAll(before);}
        }
    }
    private static void lend(List<CampaignFleetAPI> target,List<CampaignFleetAPI> saved,List<SnapshotPatch> patches){
        if(target==null||saved==null||saved.isEmpty())return;
        var before=new ArrayList<>(target);
        var combined=new ArrayList<>(target);
        for(var fleet:saved)if(fleet!=null&&!combined.contains(fleet))combined.add(fleet);
        if(combined.equals(before))return;
        // Native lists are mutable ArrayLists. Other plugins may expose read-only
        // lists: leave those alone, without suppressing exceptions from the action.
        if(!(target instanceof ArrayList<?>))return;
        patches.add(new SnapshotPatch(target,before,combined));
        target.clear();target.addAll(combined);
    }

}

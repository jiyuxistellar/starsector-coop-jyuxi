package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
/** Campaign-thread only. Vanilla selection must not be interrupted by a new invitation. */
public final class CoopRewardUiGuard {
    public static com.fs.starfarer.api.campaign.InteractionDialogAPI observeLoot(
            com.fs.starfarer.api.campaign.InteractionDialogAPI dialog, Runnable beforeLoot) {
        return new CoopRewardDialog(dialog, beforeLoot);
    }

    public static InteractionDialogAPI escrowLoot(InteractionDialogAPI dialog, Runnable observed,
                                                   java.util.function.Predicate<CargoAPI> escrow,
                                                   java.util.function.Consumer<Runnable> complete) {
        return new CoopRewardDialog(dialog, observed, escrow, complete);
    }

    public static InteractionDialogAPI afterLoot(InteractionDialogAPI dialog, Runnable closed) {
        return new CoopRewardDialog(dialog, null, null, null, closed);
    }

 public interface ProtectedRewardDialog {}
 /** UI-only identity: these tokens belong to their reward overlay, never to a native FID. */
 public interface ProtectedRewardOption {}
 // A copied option has a tokenized id. Keep only that id and a weak
 // reference to its exact dialog. A later native page releases the guard.
 private static final Map<InteractionDialogAPI,String> copiedChoice=new WeakHashMap<>();
 public static void copiedChoice(InteractionDialogAPI dialog,String id){copiedChoice.put(dialog,id);}
 public static boolean decisionOwnsFocus(CampaignUIAPI ui,InteractionDialogAPI dialog){
  return decisionOwnsFocus(ui,dialog,false);
 }
 public static boolean decisionOwnsFocus(CampaignUIAPI ui,InteractionDialogAPI dialog,boolean ordinaryPool){
  if(dialog==null)return ui.isShowingDialog() || ui.getCurrentCoreTab()!=null;
  if(fleetSelectionActive(dialog))return true;
  if(!(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper))return false;
  var panel=dialog.getOptionPanel();
  if(panel==null)return true;
  String copied=copiedChoice.get(dialog);
  if(copied!=null){
   if(panel.hasOption(copied))return true;
   copiedChoice.remove(dialog);
  }
  return (panel.hasOption("coop.awaitInitiator") && !(ordinaryPool && wrapper.allowsHeldLoot()))
      ||panel.hasOption(OptionId.PURSUE)
      ||panel.hasOption(OptionId.AUTORESOLVE_PURSUE)||panel.hasOption(OptionId.HARRY_PURSUE)
      ||panel.hasOption(OptionId.LET_THEM_GO);
 }
 private static final Map<InteractionDialogAPI,Integer> open=new WeakHashMap<>();
 // The vanilla pursuit picker finishes asynchronously, including cancel.
 private static final Map<InteractionDialogAPI,Integer> pickers=new WeakHashMap<>();
 static Runnable holdPicker(InteractionDialogAPI dialog){return hold(pickers,dialog);}
 public static boolean fleetSelectionActive(InteractionDialogAPI dialog){return dialog!=null && pickers.containsKey(dialog);}
 static Runnable open(InteractionDialogAPI dialog){return hold(open,dialog);}
 private static Runnable hold(Map<InteractionDialogAPI,Integer> open, InteractionDialogAPI dialog){open.merge(dialog,1,Integer::sum);return new Runnable(){boolean closed;public void run(){if(closed)return;closed=true;int n=open.getOrDefault(dialog,0)-1;if(n<=0)open.remove(dialog);else open.put(dialog,n);}};}
 public static boolean active(InteractionDialogAPI dialog){
  if(dialog==null)return false;if(open.containsKey(dialog)||fleetSelectionActive(dialog))return true;
  var plugin=dialog.getPlugin();if(plugin instanceof ProtectedRewardDialog)return true;if(!(plugin instanceof CoopFleetInteractionDialogWrapper)&&!(plugin instanceof CoopStationMarketDialog))return false;
  var p=dialog.getOptionPanel();return p!=null&&(p.hasOption(OptionId.RECOVERY_SELECT)||p.hasOption(OptionId.RECOVERY_CONTINUE)||p.hasOption(OptionId.CONTINUE_LOOT)||p.hasOption(OptionId.LOOT_THEN_LEAVE));
 }
 private CoopRewardUiGuard(){}
}
